package main

import (
	"bytes"
	"cmp"
	"compress/gzip"
	"crypto/aes"
	"crypto/cipher"
	"encoding/xml"
	"errors"
	"io"
	"log"
	"math/bits"
	"math/rand/v2"
	"net/http"
	"os"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// A film on Usenet is cut into articles of about 700 KB. Any of them can be read at any time, so the film can start, and
// skip, long before SABnzbd has it complete. Plundarr reads what SABnzbd is given to download, with the login SABnzbd has.

const (
	newsAhead = 24       // articles to read ahead while playing
	paceAfter = 32 << 20 // of one read at full speed
	paceLeast = 4 << 20  // bytes a second after that, and at least
	paceWhole = 900      // seconds for the whole film
	newsProbe = 12       // how many articles to look for before calling a release complete
	newsMore  = 36       // and how many more to see how bad it is when one of those is missing
	newsLost  = 15       // percent that can't be repaired any more: most releases come with 5 to 10 percent for that
	nzbMost   = 64 << 20 // no list of articles is larger
	newsFresh = 3 * time.Minute
)

var newsTold = time.Unix(1, 0) // marks a release Jellyfin knows about

type nzbSegment struct {
	Bytes  int64  `xml:"bytes,attr"`
	Number int    `xml:"number,attr"`
	ID     string `xml:",chardata"`
}

type nzbFile struct {
	Subject  string       `xml:"subject,attr"`
	Segments []nzbSegment `xml:"segments>segment"`
}

type nzbDoc struct {
	Meta []struct {
		Type  string `xml:"type,attr"`
		Value string `xml:",chardata"`
	} `xml:"head>meta"`
	Files []nzbFile `xml:"file"`
}

func parseNzb(r io.Reader) (*nzbDoc, error) {
	d := xml.NewDecoder(io.LimitReader(r, nzbMost))
	d.CharsetReader = func(label string, in io.Reader) (io.Reader, error) { return in, nil } // article ids are plain ASCII
	d.Strict = false
	n := &nzbDoc{}
	if err := d.Decode(n); err != nil {
		return nil, errors.New("the list of articles can't be read")
	}
	for i := range n.Files {
		s := n.Files[i].Segments
		slices.SortFunc(s, func(a, b nzbSegment) int { return a.Number - b.Number })
		for j := range s {
			s[j].ID = strings.Trim(strings.TrimSpace(s[j].ID), "<>")
		}
	}
	return n, nil
}

func (n *nzbDoc) password() string {
	for _, m := range n.Meta {
		if strings.EqualFold(m.Type, "password") {
			return strings.TrimSpace(m.Value)
		}
	}
	return ""
}

// newsFile is one posted file: a volume of an archive, or the video itself.
type newsFile struct {
	pool *newsPool
	segs []nzbSegment
	name string
	size int64
	part int64 // decoded length of every article but the last
}

func openNewsFile(p *newsPool, f nzbFile) (*newsFile, error) {
	if len(f.Segments) == 0 {
		return nil, errNoArticle
	}
	a, err := p.get(f.Segments[0].ID)
	if err != nil {
		return nil, err
	}
	n := &newsFile{pool: p, segs: f.Segments, name: a.name, size: a.size, part: int64(len(a.data))}
	if a.begin != 0 || n.part == 0 || (n.size+n.part-1)/n.part != int64(len(n.segs)) {
		return nil, errNoArticle
	}
	return n, nil
}

func (n *newsFile) ReadAt(b []byte, at int64) (int, error) {
	done := 0
	for done < len(b) {
		if at >= n.size {
			return done, io.EOF
		}
		i := at / n.part
		a, err := n.pool.get(n.segs[i].ID)
		if err != nil {
			return done, err
		}
		if a.size != n.size {
			return done, errOdd
		}
		if a.begin != i*n.part || at-a.begin >= int64(len(a.data)) {
			return done, errNoArticle
		}
		c := copy(b[done:], a.data[at-a.begin:])
		done, at = done+c, at+int64(c)
	}
	return done, nil
}

// errOdd is a file that turns out to have another size than the ones around it.
var errOdd = errors.New("a part of this release has an unexpected size")

// newsPiece is a run of bytes of the video inside one posted file.
type newsPiece struct {
	file   *newsFile
	at     int64 // in the posted file
	n      int64
	before int64 // bytes of the video ahead of it
}

// newsVideo is a video that can be read anywhere, straight from Usenet.
type newsVideo struct {
	Name   string
	Size   int64
	pieces []newsPiece
	crypt  *rarCrypt

	mu    sync.Mutex
	copy  string             // the same video on disk, once it was saved
	exact func() []newsPiece // looks into every volume, for when openSet was wrong about one
}

func (v *newsVideo) layout() []newsPiece {
	v.mu.Lock()
	defer v.mu.Unlock()
	return v.pieces
}

// measure replaces what openSet worked out with what is really in every volume. It says whether that is known now.
func (v *newsVideo) measure() bool {
	v.mu.Lock()
	defer v.mu.Unlock()
	if v.exact != nil {
		if l := v.exact(); l != nil {
			v.pieces, v.exact = l, nil
		}
	}
	return v.exact == nil
}

// saved gives the videos of a release the files that were made of them. From then on nothing more comes from Usenet.
func (u *usenet) saved(release string, files []string) {
	j := u.job(release)
	if j == nil || !j.ready() {
		return
	}
	for _, v := range j.videos {
		v.mu.Lock()
		have := v.copy != ""
		v.mu.Unlock()
		for _, p := range files {
			if !have && v.same(p) {
				v.mu.Lock()
				v.copy = p
				v.mu.Unlock()
				log.Printf("%s goes on from the saved copy", j.name)
				break
			}
		}
	}
}

// same says whether a file is this very video.
func (v *newsVideo) same(file string) bool {
	f, err := os.Open(file)
	if err != nil {
		return false
	}
	defer f.Close()
	if i, err := f.Stat(); err != nil || i.Size() != v.Size {
		return false
	}
	a, b := make([]byte, min(64<<10, v.Size)), make([]byte, min(64<<10, v.Size))
	_, errA := v.ReadAt(a, v.Size-int64(len(a)))
	_, errB := f.ReadAt(b, v.Size-int64(len(b)))
	return (errA == nil || errA == io.EOF) && (errB == nil || errB == io.EOF) && bytes.Equal(a, b)
}

// onDisk opens the saved copy, if there is one.
func (v *newsVideo) onDisk() *os.File {
	v.mu.Lock()
	defer v.mu.Unlock()
	if v.copy == "" {
		return nil
	}
	f, err := os.Open(v.copy)
	if err != nil { // renamed or deleted since
		v.copy = ""
		return nil
	}
	return f
}

func findPiece(pieces []newsPiece, at int64) int {
	i, ok := slices.BinarySearchFunc(pieces, at, func(p newsPiece, at int64) int { return cmp.Compare(p.before, at) })
	if !ok {
		i--
	}
	return i
}

// ahead starts fetching what comes after a place.
func (v *newsVideo) ahead(at int64, articles int) {
	pieces := v.layout()
	for i := findPiece(pieces, at); i >= 0 && i < len(pieces) && articles > 0; i++ {
		p := pieces[i]
		from := p.at + max(0, at-p.before)
		for s := from / p.file.part; s <= (p.at+p.n-1)/p.file.part && articles > 0; s++ {
			p.file.pool.article(p.file.segs[s].ID)
			articles--
		}
	}
}

// raw reads the bytes as they were posted, which can still be encrypted.
func (v *newsVideo) raw(b []byte, at int64) (int, error) {
	done, pieces, again := 0, v.layout(), true
	for done < len(b) {
		i := findPiece(pieces, at)
		if i < 0 || at >= pieces[i].before+pieces[i].n {
			return done, io.EOF
		}
		p := pieces[i]
		skip := at - p.before
		c, err := p.file.ReadAt(b[done:done+int(min(int64(len(b)-done), p.n-skip))], p.at+skip)
		done, at = done+c, at+int64(c)
		if again && errors.Is(err, errOdd) && v.measure() {
			pieces, again = v.layout(), false
			continue
		}
		if err != nil {
			if err == io.EOF {
				err = errArchive
			}
			return done, err
		}
	}
	return done, nil
}

func (v *newsVideo) ReadAt(b []byte, at int64) (int, error) {
	if at >= v.Size {
		return 0, io.EOF
	}
	n := int(min(int64(len(b)), v.Size-at))
	if v.crypt == nil {
		n, err := v.raw(b[:n], at)
		if err == nil && n < len(b) {
			err = io.EOF
		}
		return n, err
	}
	from, to := at&^15, align16(at+int64(n))
	buf, iv := make([]byte, to-from), v.crypt.iv
	if from > 0 {
		iv = make([]byte, 16)
		if _, err := v.raw(iv, from-16); err != nil {
			return 0, err
		}
	}
	if _, err := v.raw(buf, from); err != nil {
		return 0, err
	}
	block, err := aes.NewCipher(v.crypt.key)
	if err != nil {
		return 0, err
	}
	cipher.NewCBCDecrypter(block, iv).CryptBlocks(buf, buf)
	copy(b[:n], buf[at-from:])
	if n < len(b) {
		return n, io.EOF
	}
	return n, nil
}

type newsReader struct {
	v    *newsVideo
	at   int64
	disk *os.File
	read int64     // in a row, without the disk
	due  time.Time // when the next part may be fetched
}

// pace holds a long read back once it is well ahead. Whoever copies or converts a film otherwise takes all connections,
// and then a skip in the same film has to wait for them.
func (r *newsReader) pace(n int) {
	if r.read += int64(n); r.read < paceAfter {
		return
	}
	speed := max(paceLeast, r.v.Size/paceWhole)
	if soon := time.Now().Add(-2 * time.Second); r.due.Before(soon) {
		r.due = soon
	}
	r.due = r.due.Add(time.Duration(float64(n) / float64(speed) * float64(time.Second)))
	time.Sleep(time.Until(r.due))
}

func (r *newsReader) Read(b []byte) (int, error) {
	if r.at >= r.v.Size {
		return 0, io.EOF
	}
	if r.disk == nil {
		r.disk = r.v.onDisk()
	}
	if r.disk != nil {
		if n, err := r.disk.ReadAt(b, r.at); n > 0 {
			r.at += int64(n)
			return n, nil
		} else if err != nil {
			r.disk.Close()
			r.disk = nil
		}
	}
	r.v.ahead(r.at, newsAhead)
	n, err := r.v.ReadAt(b, r.at)
	r.at += int64(n)
	if n > 0 {
		r.pace(n)
		return n, nil
	}
	return n, err
}

func (r *newsReader) Seek(to int64, whence int) (int64, error) {
	switch whence {
	case io.SeekCurrent:
		to += r.at
	case io.SeekEnd:
		to += r.v.Size
	}
	if to < 0 {
		return 0, errors.New("there is no such part")
	}
	if to != r.at {
		r.read = 0
	}
	r.at = to
	return to, nil
}

func (v *newsVideo) serve(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Type", videoKind(v.Name))
	x := &newsReader{v: v}
	http.ServeContent(w, r, "", time.Time{}, x)
	if x.disk != nil {
		x.disk.Close()
	}
}

var (
	quoted   = regexp.MustCompile(`"([^"]+)"`)
	notVideo = regexp.MustCompile(`(?i)\.(par2|nfo|sfv|srr|srs|nzb|jpe?g|png|txt|srt|sub|idx)$`)
	partRar  = regexp.MustCompile(`(?i)\.part(\d+)\.rar$`)
	oldRar   = regexp.MustCompile(`(?i)\.([r-z])(\d\d)$`)
	countRar = regexp.MustCompile(`\.(\d{3,4})$`)
)

func postedName(subject string) string {
	if m := quoted.FindStringSubmatch(subject); m != nil {
		return m[1]
	}
	return subject
}

// volumeOf reads the place of a volume in its set from its name.
func volumeOf(name string) int {
	if m := partRar.FindStringSubmatch(name); m != nil {
		n, _ := strconv.Atoi(m[1])
		return n - 1
	}
	if m := oldRar.FindStringSubmatch(name); m != nil {
		n, _ := strconv.Atoi(m[2])
		return int(m[1][0]|0x20-'r')*100 + n + 1
	}
	if m := countRar.FindStringSubmatch(name); m != nil {
		n, _ := strconv.Atoi(m[1])
		return n - 1
	}
	if strings.EqualFold(path.Ext(name), ".rar") {
		return 0
	}
	return -1
}

// openSet reads a few volumes of an archive instead of all of them. The ones in between are taken to be the same size and to
// start the same way, and only then does everything add up to exactly the size of the video. Reading checks their sizes. It
// returns nil when it can't be sure.
func openSet(p *newsPool, doc *nzbDoc, keys *rarKeys) *newsVideo {
	set := map[int]nzbFile{}
	for _, f := range doc.Files {
		name := postedName(f.Subject)
		if notVideo.MatchString(name) {
			continue
		}
		n := volumeOf(name)
		if _, twice := set[n]; n < 0 || twice || len(f.Segments) == 0 {
			return nil
		}
		set[n] = f
	}
	last := len(set) - 1
	if last < 3 {
		return nil
	}
	for i := range last {
		if f, ok := set[i]; !ok || len(f.Segments) != len(set[1].Segments) {
			return nil
		}
	}
	if _, ok := set[last]; !ok {
		return nil
	}
	// From number 128 on, a volume's own number takes a byte more.
	look := []int{0, 1, last}
	if last > 128 {
		look = append(look, 128)
	}
	files, parts, fine := make([]*newsFile, len(look)), make([]rarPart, len(look)), make([]bool, len(look))
	var wg sync.WaitGroup
	for i, n := range look {
		wg.Go(func() {
			f, err := openNewsFile(p, set[n])
			if err != nil {
				return
			}
			own := &rarKeys{password: keys.password}
			list, volume, err := readRar(f, f.size, own)
			if err != nil || len(list) != 1 || volume >= 0 && volume != n {
				return
			}
			files[i], parts[i], fine[i] = f, list[0], list[0].stored && list[0].at+list[0].packed <= f.size
		})
	}
	wg.Wait()
	if slices.Contains(fine, false) {
		return nil
	}
	a, b, c := parts[0], parts[1], parts[2]
	late, lateFile := b, files[1]
	if last > 128 {
		late, lateFile = parts[3], files[3]
		if late.name != a.name || late.size != a.size || !late.before || !late.after {
			return nil
		}
	}
	if !videoFile.MatchString(a.name) || a.name != b.name || a.name != c.name || a.size != c.size ||
		a.before || !a.after || !b.before || !b.after || !c.before || c.after || files[0].size != files[1].size || files[0].part != files[1].part {
		return nil
	}
	early := min(last, 128) - 1 // how many are like the second one
	all := a.packed + b.packed*int64(early) + late.packed*int64(last-1-early) + c.packed
	if all != a.size && (a.crypt == nil || all != align16(a.size)) {
		return nil
	}
	v := &newsVideo{Name: path.Base(strings.ReplaceAll(a.name, `\`, "/")), Size: a.size, crypt: a.crypt}
	at := int64(0)
	for i := range last + 1 {
		f, x := files[1], b
		switch i {
		case 0:
			f, x = files[0], a
		case last:
			f, x = files[2], c
		case 1:
		default:
			if i >= 128 {
				f, x = lateFile, late
			}
			f = &newsFile{pool: p, segs: set[i].Segments, name: f.name, size: f.size, part: f.part}
		}
		v.pieces = append(v.pieces, newsPiece{file: f, at: x.at, n: x.packed, before: at})
		at += x.packed
	}
	return v
}

// openNews finds the videos in a release and works out where every byte of them is.
func openNews(p *newsPool, doc *nzbDoc) ([]*newsVideo, error) {
	keys := &rarKeys{password: doc.password()}
	if v := openSet(p, doc, keys); v != nil {
		v.exact = func() []newsPiece {
			l, err := openAll(p, doc)
			if err != nil || len(l) != 1 || l[0].Size != v.Size {
				return nil
			}
			return l[0].pieces
		}
		return []*newsVideo{v}, nil
	}
	return openAll(p, doc)
}

// openAll looks into every file of the release.
func openAll(p *newsPool, doc *nzbDoc) ([]*newsVideo, error) {
	type opened struct {
		posted string
		f      *newsFile
		parts  []rarPart
		volume int
		err    error
	}
	keys := &rarKeys{password: doc.password()}
	var list []*opened
	var wg sync.WaitGroup
	for _, f := range doc.Files {
		if notVideo.MatchString(postedName(f.Subject)) {
			continue
		}
		o := &opened{posted: postedName(f.Subject), volume: -1}
		list = append(list, o)
		wg.Go(func() { o.f, o.err = openNewsFile(p, f) })
	}
	if len(list) > 2000 {
		return nil, errArchive
	}
	wg.Wait()

	for _, o := range list {
		if errors.Is(o.err, errNewsAway) { // says nothing about the release
			return nil, o.err
		}
	}

	var videos []*newsVideo
	sets := map[string][]*opened{}
	var why error
	for _, o := range list {
		if o.err != nil {
			why = cmp.Or(why, o.err)
			continue
		}
		head, err := readAt(o.f, 0, int(min(8, o.f.size)))
		if err != nil {
			why = cmp.Or(why, err)
			continue
		}
		switch {
		case bytes.HasPrefix(head, []byte("PAR2")):
			continue
		case bytes.HasPrefix(head, []byte("7z\xbc\xaf\x27\x1c")):
			v, err := openSevenZip(o.f)
			if err != nil {
				why = err
				continue
			}
			videos = append(videos, v)
			continue
		case bytes.HasPrefix(head, []byte("Rar!")):
		default:
			name := o.f.name
			if !videoFile.MatchString(name) {
				name = o.posted
			}
			if !videoFile.MatchString(name) { // hidden names still start like a video
				switch {
				case bytes.HasPrefix(head, []byte("\x1a\x45\xdf\xa3")):
					name = "video.mkv"
				case len(head) == 8 && string(head[4:]) == "ftyp":
					name = "video.mp4"
				default:
					continue
				}
			}
			videos = append(videos, &newsVideo{Name: name, Size: o.f.size, pieces: []newsPiece{{file: o.f, n: o.f.size}}})
			continue
		}
		if o.parts, o.volume, err = readRar(o.f, o.f.size, keys); err != nil {
			why = err
			continue
		}
		if o.volume < 0 {
			o.volume = volumeOf(o.f.name)
		}
		for _, x := range o.parts {
			if videoFile.MatchString(x.name) {
				sets[x.name] = append(sets[x.name], o)
			}
		}
	}
	for name, set := range sets {
		slices.SortStableFunc(set, func(a, b *opened) int { return a.volume - b.volume })
		v := &newsVideo{Name: path.Base(strings.ReplaceAll(name, `\`, "/"))}
		var err error
		at := int64(0)
		for i, o := range set {
			x := o.parts[slices.IndexFunc(o.parts, func(x rarPart) bool { return x.name == name })]
			if i == 0 {
				v.Size, v.crypt = x.size, x.crypt
			}
			if !x.stored {
				err = errPacked
			}
			if x.before != (i > 0) || x.after != (i < len(set)-1) || i > 0 && o.volume != set[i-1].volume+1 || x.at+x.packed > o.f.size {
				err = cmp.Or(err, errArchive)
			}
			v.pieces = append(v.pieces, newsPiece{file: o.f, at: x.at, n: x.packed, before: at})
			at += x.packed
		}
		if want := v.Size; at != want && (v.crypt == nil || at != align16(want)) {
			err = cmp.Or(err, errArchive)
		}
		if err != nil {
			why = err
			continue
		}
		videos = append(videos, v)
	}
	if len(videos) == 0 {
		return nil, cmp.Or(why, errArchive)
	}
	// The film itself comes first, so its number is known before anything has been opened.
	slices.SortFunc(videos, func(a, b *newsVideo) int {
		return cmp.Or(cmp.Compare(b.Size, a.Size), strings.Compare(a.Name, b.Name))
	})
	return videos, nil
}

// openSevenZip handles the usual case: one video, not compressed, right after the 32 bytes that start the archive.
// The video itself says how long it is.
func openSevenZip(f *newsFile) (*newsVideo, error) {
	b, err := readAt(f, 32, int(min(4096, max(0, f.size-32))))
	if err != nil {
		return nil, err
	}
	if !bytes.HasPrefix(b, []byte("\x1a\x45\xdf\xa3")) {
		return nil, errPacked
	}
	at := 4
	number := func() int64 { // how EBML writes a length
		if at >= len(b) || b[at] == 0 {
			return -1
		}
		n := bits.LeadingZeros8(b[at]) + 1
		if at+n > len(b) {
			return -1
		}
		v := int64(b[at]) & (1<<(8-n) - 1)
		for _, c := range b[at+1 : at+n] {
			v = v<<8 | int64(c)
		}
		at += n
		return v
	}
	head := number()
	if head < 0 || head > 1024 || at+int(head)+12 > len(b) {
		return nil, errPacked
	}
	if at += int(head); !bytes.HasPrefix(b[at:], []byte("\x18\x53\x80\x67")) {
		return nil, errPacked
	}
	at += 4
	size := number() + int64(at)
	if size < int64(at) || size > f.size-32 || f.size-32-size > 1<<20 {
		return nil, errPacked
	}
	return &newsVideo{Name: "video.mkv", Size: size, pieces: []newsPiece{{file: f, at: 32, n: size}}}, nil
}

// whole looks for a few articles spread over the video. A release that was partly taken down is found out before playing.
func (v *newsVideo) whole() error {
	v.ahead(0, 4)
	v.ahead(max(0, v.Size-1<<20), 3) // many files keep their index at the end
	bad, pieces := make(chan error, newsProbe), v.layout()
	for i := range newsProbe {
		at := v.Size / newsProbe * int64(i)
		at += rand.Int64N(max(1, v.Size/newsProbe))
		go func() {
			p := pieces[max(0, findPiece(pieces, at))]
			bad <- p.file.pool.has(p.file.segs[(p.at+min(p.n-1, max(0, at-p.before)))/p.file.part].ID)
		}()
	}
	var err error
	for range newsProbe {
		err = cmp.Or(err, <-bad)
	}
	if err != nil {
		return err
	}
	b := make([]byte, 16)
	if _, err = v.ReadAt(b, 0); err != nil && err != io.EOF {
		return err
	}
	if ext := strings.ToLower(path.Ext(v.Name)); v.crypt != nil && (ext == ".mkv" && !bytes.HasPrefix(b, []byte("\x1a\x45\xdf\xa3")) || (ext == ".mp4" || ext == ".m4v") && string(b[4:8]) != "ftyp") {
		return errLocked
	} else if ext == ".mp4" || ext == ".m4v" {
		if bad, err := choppy(v, v.Size); bad {
			return errChoppy
		} else if err != nil {
			log.Printf("can't see whether %s has display times: %v", v.Name, err)
		}
	}
	return nil
}

// probe asks for a few articles of a release, wherever they are. It says less than opening it, but much sooner. errNoArticle
// means it may have to be repaired, and errNewsGone that it can't be: most of what is missing altogether was taken down.
func (p *newsPool) probe(doc *nzbDoc) error {
	var ids []string
	for _, f := range doc.Files {
		for _, s := range f.Segments {
			ids = append(ids, s.ID)
		}
	}
	look := func(n int) (missing, known int) {
		got := make(chan error, n)
		for range n {
			go func() { got <- p.has(ids[rand.IntN(len(ids))]) }()
		}
		for range n {
			switch e := <-got; {
			case errors.Is(e, errNoArticle):
				missing++
				known++
			case e == nil:
				known++
			}
		}
		return missing, known
	}
	missing, known := look(newsProbe)
	if missing == 0 {
		return nil
	}
	if 2*missing < known || known < newsProbe/2 {
		m, k := look(newsMore)
		missing, known = missing+m, known+k
	}
	if known >= newsProbe/2 && 100*missing > newsLost*known {
		return errNewsGone
	}
	return errNoArticle
}

// has asks for an article without reading it.
func (p *newsPool) has(id string) error {
	p.slots <- struct{}{}
	defer func() { <-p.slots }()
	var err error
	for s := range p.servers {
		for range 2 {
			var n *newsConn
			if n, _, err = p.take(s); err != nil {
				continue
			}
			if err = n.command("STAT <"+id+">", 223); err == nil {
				p.give(s, n)
				return nil
			}
			if code := newsCode(err); code == 430 || code == 423 {
				p.give(s, n)
				err = errNoArticle
				break
			}
			n.c.Close()
		}
	}
	return err
}

// sabConf is what Plundarr takes from SABnzbd's own settings file.
type sabConf struct {
	incomplete string
	complete   string
	key        string
	servers    []newsServer
}

func iniValue(v string) string {
	v = strings.TrimSpace(v)
	if len(v) > 1 && (v[0] == '"' || v[0] == '\'') && v[len(v)-1] == v[0] {
		v = v[1 : len(v)-1]
	}
	return v
}

func readSab(raw string) sabConf {
	var c sabConf
	type server struct {
		newsServer
		on       bool
		priority int
	}
	var list []*server
	section := ""
	for l := range strings.Lines(raw) {
		l = strings.TrimSpace(l)
		if strings.HasPrefix(l, "[[") {
			if section == "servers" {
				list = append(list, &server{newsServer: newsServer{Port: "119"}})
			}
			continue
		}
		if strings.HasPrefix(l, "[") {
			section = strings.Trim(l, "[]")
			continue
		}
		k, v, ok := strings.Cut(l, "=")
		if k, v = strings.TrimSpace(k), iniValue(v); !ok {
			continue
		}
		if section == "misc" && k == "download_dir" {
			c.incomplete = v
		}
		if section == "misc" && k == "complete_dir" && path.IsAbs(v) {
			c.complete = v
		}
		if section == "misc" && k == "api_key" {
			c.key = v
		}
		if section != "servers" || len(list) == 0 {
			continue
		}
		s := list[len(list)-1]
		switch k {
		case "host":
			s.Host = v
		case "port":
			s.Port = v
		case "username":
			s.User = v
		case "password":
			s.Pass = v
		case "ssl":
			s.TLS = v == "1"
		case "enable":
			s.on = v == "1"
		case "priority":
			s.priority, _ = strconv.Atoi(v)
		}
	}
	slices.SortStableFunc(list, func(a, b *server) int { return a.priority - b.priority })
	for _, s := range list {
		if s.on && s.Host != "" && !strings.ContainsAny(s.User+s.Pass, "\r\n") {
			c.servers = append(c.servers, s.newsServer)
		}
	}
	return c
}

// newsJob is a release SABnzbd is downloading, or was a moment ago.
type newsJob struct {
	name   string
	seen   time.Time
	done   chan struct{}
	videos []*newsVideo
	err    error
}

// over says whether it is known if this one can play early.
func (j *newsJob) over() bool {
	select {
	case <-j.done:
		return true
	default:
		return false
	}
}

func (j *newsJob) ready() bool {
	select {
	case <-j.done:
		return j.err == nil
	default:
		return false
	}
}

type usenet struct {
	file, keep string // SABnzbd's settings, and where the lists of articles are kept

	mu   sync.Mutex
	raw  string
	conf sabConf
	pool *newsPool
	jobs map[string]*newsJob
}

func newUsenet(config string) *usenet {
	return &usenet{file: env("PLUNDARR_SABNZBD_CONFIG", path.Join(env("PLUNDARR_ENGINES", "/engines"), "sabnzbd", "sabnzbd.ini")), keep: path.Join(config, "usenet"), jobs: map[string]*newsJob{}}
}

// on says whether there is a SABnzbd to read along with. Its settings are read again when they change.
func (u *usenet) on() bool {
	raw, err := os.ReadFile(u.file)
	u.mu.Lock()
	defer u.mu.Unlock()
	if err == nil && string(raw) != u.raw {
		u.raw = string(raw)
		c := readSab(u.raw)
		if u.pool == nil || !slices.Equal(c.servers, u.conf.servers) {
			n, _ := strconv.Atoi(env("PLUNDARR_USENET_CONNECTIONS", "30"))
			u.pool = newNewsPool(c.servers, n)
		}
		u.conf = c
	}
	return len(u.conf.servers) > 0 && u.conf.incomplete != ""
}

var plainName = regexp.MustCompile(`[^a-z0-9]+`)

// jobKey makes the name of a release and SABnzbd's name for it the same.
func jobKey(name string) string {
	return plainName.ReplaceAllString(strings.ToLower(strings.TrimSuffix(name, ".nzb")), "")
}

func (u *usenet) job(name string) *newsJob {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.jobs[jobKey(name)]
}

// fresh lists the releases of the last minutes.
func (u *usenet) fresh() []*newsJob {
	u.mu.Lock()
	defer u.mu.Unlock()
	var l []*newsJob
	for _, j := range u.jobs {
		if time.Since(j.seen) < newsFresh {
			l = append(l, j)
		}
	}
	return l
}

// busy says whether SABnzbd has something in hand.
func (u *usenet) busy() bool {
	u.mu.Lock()
	dir := u.conf.incomplete
	u.mu.Unlock()
	list, _ := os.ReadDir(dir)
	return slices.ContainsFunc(list, func(d os.DirEntry) bool { return d.IsDir() && !strings.HasPrefix(d.Name(), "_") })
}

// look finds what SABnzbd has started on since the last look.
func (u *usenet) look() {
	u.mu.Lock()
	dir := u.conf.incomplete
	u.mu.Unlock()
	list, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	for _, d := range list {
		if !d.IsDir() || strings.HasPrefix(d.Name(), "_") {
			continue
		}
		if u.job(d.Name()) != nil {
			continue
		}
		admin := path.Join(dir, d.Name(), "__ADMIN__")
		files, _ := os.ReadDir(admin)
		for _, f := range files {
			if strings.HasSuffix(f.Name(), ".nzb.gz") {
				if raw, err := os.ReadFile(path.Join(admin, f.Name())); err == nil {
					u.start(d.Name(), raw)
				}
				break
			}
		}
	}
}

func zipped(raw []byte) []byte {
	var b bytes.Buffer
	z := gzip.NewWriter(&b)
	z.Write(raw)
	z.Close()
	return b.Bytes()
}

func unpackNzb(raw []byte) (*nzbDoc, error) {
	z, err := gzip.NewReader(bytes.NewReader(raw))
	if err != nil {
		return nil, err
	}
	return parseNzb(z)
}

func (u *usenet) start(name string, raw []byte) *newsJob {
	doc, err := unpackNzb(raw)
	if err != nil { // still being written
		return nil
	}
	j := &newsJob{name: name, seen: time.Now(), done: make(chan struct{})}
	k := jobKey(name)
	u.mu.Lock()
	if old := u.jobs[k]; old != nil {
		u.mu.Unlock()
		return old
	}
	u.jobs[k] = j
	pool := u.pool
	u.mu.Unlock()
	if os.MkdirAll(u.keep, 0o700) == nil { // to go on after a restart, when SABnzbd is long done
		os.WriteFile(path.Join(u.keep, k+".nzb.gz"), raw, 0o600)
	}
	go func() {
		defer close(j.done)
		for try := range 6 { // a hiccup on the way says nothing about the release
			time.Sleep(time.Duration(try) * time.Second)
			at := time.Now()
			if j.videos, j.err = openNews(pool, doc); j.err == nil {
				opened := time.Since(at)
				j.err = j.videos[0].whole()
				if t := time.Since(at); t > 3*time.Second {
					log.Printf("%s was slow to open: %.1f s to find the video, %.1f s to check it", name, opened.Seconds(), (t - opened).Seconds())
				}
			}
			if !errors.Is(j.err, errNewsAway) {
				break
			}
			log.Printf("%s: %v. Trying again", name, j.err)
		}
		if j.err != nil {
			log.Printf("%s can't play before it is complete: %v", name, j.err)
			return
		}
		log.Printf("%s can play after %.1f s", name, time.Since(j.seen).Seconds())
	}()
	return j
}

// again opens a release someone just picked, also when it was downloaded and deleted a while ago.
func (u *usenet) again(name string, raw []byte) *newsJob {
	k := jobKey(name)
	u.mu.Lock()
	if j := u.jobs[k]; j != nil && (time.Since(j.seen) > 20*time.Second || j.over() && j.err != nil) { // another copy may have the same name
		delete(u.jobs, k)
	}
	u.mu.Unlock()
	return u.start(name, raw)
}

// resume opens a release again after a restart.
func (u *usenet) resume(key string) *newsJob {
	if j := u.job(key); j != nil {
		return j
	}
	raw, err := os.ReadFile(path.Join(u.keep, jobKey(key)+".nzb.gz"))
	if err != nil || !u.on() {
		return nil
	}
	return u.start(key, raw)
}

// tidy forgets releases that are neither recent nor in use.
func (u *usenet) tidy(used func(key string) bool) {
	u.mu.Lock()
	pool := u.pool
	for k, j := range u.jobs {
		if time.Since(j.seen) > time.Hour && !used(k) {
			delete(u.jobs, k)
		}
	}
	u.mu.Unlock()
	if pool != nil {
		pool.rest()
	}
	files, _ := os.ReadDir(u.keep)
	for _, f := range files {
		if i, err := f.Info(); err == nil && time.Since(i.ModTime()) > time.Hour && !used(strings.TrimSuffix(f.Name(), ".nzb.gz")) {
			os.Remove(path.Join(u.keep, f.Name()))
		}
	}
}
