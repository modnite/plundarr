package main

import (
	"bytes"
	"cmp"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
)

// Some H.265 mp4 files lack the table that says when each picture is shown (ctts). The pictures are stored in the order they
// are decoded in, and without the table players show them in that order: it stutters on every device. The order is also in the
// pictures themselves, so the table can be made again. Only a new index is written behind the film; picture and sound stay.

var (
	errChoppy  = errors.New("its pictures are in the wrong order until it is saved")
	errNoTimes = errors.New("its display times can't be worked out")
)

const (
	timesLook  = 250      // pictures that tell whether the order is wrong
	mostIndex  = 64 << 20 // a larger one isn't an index
	timesSpare = 20 << 30 // what has to stay free on the disk when a file can't be shared with its copy
)

type span struct{ at, body, end int } // of a box

func (s span) of(b []byte) []byte { return b[s.body:s.end] }

// inBox finds a box in another one.
func inBox(b []byte, s span, names ...string) (l []span, err error) {
	for at := s.body; at+8 <= s.end; {
		n, head := int64(binary.BigEndian.Uint32(b[at:])), 8
		switch {
		case n == 0:
			n = int64(s.end - at)
		case n == 1 && at+16 <= s.end:
			n, head = int64(binary.BigEndian.Uint64(b[at+8:])), 16
		}
		if n < int64(head) || n > int64(s.end-at) {
			return nil, errInside
		}
		if x := (span{at, at + head, at + int(n)}); string(b[at+4:at+8]) == names[0] {
			if len(names) == 1 {
				l = append(l, x)
			} else if more, err := inBox(b, x, names[1:]...); err != nil {
				return nil, err
			} else {
				l = append(l, more...)
			}
		}
		at += int(n)
	}
	return l, nil
}

// headerBits reads the head of a picture. After too much every answer is 0 and bad is set.
type headerBits struct {
	b   []byte
	at  int
	bad bool
}

func newBits(b []byte) *headerBits {
	return &headerBits{b: bytes.ReplaceAll(b, []byte{0, 0, 3}, []byte{0, 0})}
}

func (r *headerBits) u(n int) (v int) {
	for range n {
		if r.at >= len(r.b)*8 {
			r.bad = true
			return 0
		}
		v = v<<1 | int(r.b[r.at/8]>>(7-r.at%8)&1)
		r.at++
	}
	return v
}

func (r *headerBits) ue() int {
	z := 0
	for r.u(1) == 0 {
		if z++; r.bad || z > 31 {
			r.bad = true
			return 0
		}
	}
	return 1<<z - 1 + r.u(z)
}

type (
	seqSet struct {
		bits  int // of a picture's number
		plane bool
	}
	picSet struct {
		seq    int
		output bool
		extra  int
	}
)

// hevcIndex is the index of an H.265 track without display times.
type hevcIndex struct {
	at     int64  // of the moov box in the file
	moov   []byte // all of it
	parts  []span // trak, mdia, minf and stbl: they grow
	stts   span
	when   []int64 // each sample is decoded
	pos    []int64
	size   []uint32
	length int // bytes of the length before each unit
	seqs   map[int]seqSet
	pics   map[int]picSet
	starts int64 // where the edit list begins in the film, or -1
	last   bool  // nothing comes after the last box
}

// readIndex gives nil when a file isn't an mp4 with such a track.
func readIndex(r io.ReaderAt, size int64) (*hevcIndex, error) {
	var x hevcIndex
	found, pieces := 0, false
	end := int64(0)
	err := boxes(r, 0, size, func(kind string, body, to int64) error {
		at := end
		end = to
		switch kind {
		case "moof":
			pieces = true
		case "moov":
			if found++; to-at > mostIndex {
				return errInside
			}
			x.at, x.moov = at, make([]byte, to-at)
			if n, err := r.ReadAt(x.moov, at); n < len(x.moov) {
				return cmp.Or(err, errInside)
			}
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	if found != 1 || pieces {
		return nil, nil
	}
	x.last = end == size
	b := x.moov
	tracks, err := inBox(b, span{0, 0, len(b)}, "moov", "trak")
	if err != nil {
		return nil, err
	}
	for _, trak := range tracks {
		one := func(names ...string) (span, bool) {
			l, err := inBox(b, trak, names...)
			if err != nil || len(l) == 0 {
				return span{}, false
			}
			return l[0], true
		}
		desc, ok := one("mdia", "minf", "stbl", "stsd")
		if !ok || desc.end-desc.body < 16 || !slices.Contains([]string{"hvc1", "hev1"}, string(b[desc.body+12:desc.body+16])) {
			continue
		}
		if _, has := one("mdia", "minf", "stbl", "ctts"); has {
			return nil, nil
		}
		mdia, _ := one("mdia")
		minf, _ := one("mdia", "minf")
		stbl, _ := one("mdia", "minf", "stbl")
		x.parts = []span{trak, mdia, minf, stbl}
		x.starts = -1
		if l, ok := one("edts", "elst"); ok {
			if e := l.of(b); len(e) >= 20 && binary.BigEndian.Uint32(e[4:]) == 1 {
				if e[0] == 0 {
					x.starts = int64(int32(binary.BigEndian.Uint32(e[12:])))
				} else if len(e) >= 28 {
					x.starts = int64(binary.BigEndian.Uint64(e[16:]))
				}
			}
		}
		if err := x.tables(one); err != nil {
			return nil, err
		}
		return &x, x.settings(desc.of(b))
	}
	return nil, nil
}

// tables works out where each sample is, and when it is decoded.
func (x *hevcIndex) tables(one func(...string) (span, bool)) error {
	table := func(name string, width int) (l [][]byte) {
		s, ok := one("mdia", "minf", "stbl", name)
		if !ok || s.end-s.body < 8 {
			return nil
		}
		d := s.of(x.moov)
		n := int(binary.BigEndian.Uint32(d[4:]))
		if n > (len(d)-8)/width {
			return nil
		}
		for i := range n {
			l = append(l, d[8+i*width:8+(i+1)*width])
		}
		return l
	}
	u32 := binary.BigEndian.Uint32
	sizes, ok := one("mdia", "minf", "stbl", "stsz")
	var good bool
	if x.stts, good = one("mdia", "minf", "stbl", "stts"); !ok || !good || sizes.end-sizes.body < 12 {
		return errInside
	}
	d := sizes.of(x.moov)
	fixed, n := u32(d[4:]), int(u32(d[8:]))
	if n == 0 || n > 10_000_000 || fixed == 0 && n > (len(d)-12)/4 {
		return errInside
	}
	x.size = make([]uint32, n)
	for i := range x.size {
		if x.size[i] = fixed; fixed == 0 {
			x.size[i] = u32(d[12+i*4:])
		}
	}
	t := int64(0)
	for _, r := range table("stts", 8) {
		for range u32(r) {
			if len(x.when) == n {
				return errInside
			}
			x.when = append(x.when, t)
			t += int64(u32(r[4:]))
		}
	}
	var chunks []int64
	for _, r := range table("stco", 4) {
		chunks = append(chunks, int64(u32(r)))
	}
	for _, r := range table("co64", 8) {
		chunks = append(chunks, int64(binary.BigEndian.Uint64(r)))
	}
	runs, k := table("stsc", 12), 0
	for i, at := range chunks {
		for k+1 < len(runs) && int(u32(runs[k+1])) <= i+1 {
			k++
		}
		if len(runs) == 0 {
			break
		}
		for range u32(runs[k][4:]) {
			if len(x.pos) == n {
				break
			}
			x.pos = append(x.pos, at)
			at += int64(x.size[len(x.pos)-1])
		}
	}
	if len(x.when) != n || len(x.pos) != n {
		return errInside
	}
	return nil
}

// settings reads what the pictures' heads look like.
func (x *hevcIndex) settings(desc []byte) error {
	x.seqs, x.pics = map[int]seqSet{}, map[int]picSet{}
	at := bytes.Index(desc, []byte("hvcC"))
	if at < 0 || at+27 > len(desc) {
		return errInside
	}
	d := desc[at+4:]
	x.length = int(d[21]&3) + 1
	arrays, d := int(d[22]), d[23:]
	for range arrays {
		if len(d) < 3 {
			return errInside
		}
		n := int(binary.BigEndian.Uint16(d[1:]))
		d = d[3:]
		for range n {
			if len(d) < 2 || len(d) < 2+int(binary.BigEndian.Uint16(d)) {
				return errInside
			}
			l := int(binary.BigEndian.Uint16(d))
			x.learn(d[2 : 2+l])
			d = d[2+l:]
		}
	}
	return nil
}

func (x *hevcIndex) learn(unit []byte) {
	if len(unit) < 3 {
		return
	}
	r := newBits(unit[2:])
	switch unit[0] >> 1 & 63 {
	case 33:
		r.u(4)
		layers := r.u(3)
		r.u(1 + 88 + 8)
		var has [8][2]int
		for i := range layers {
			has[i] = [2]int{r.u(1), r.u(1)}
		}
		if layers > 0 {
			r.u(2 * (8 - layers))
		}
		for i := range layers {
			r.u(88*has[i][0] + 8*has[i][1])
		}
		id, colour := r.ue(), r.ue()
		plane := colour == 3 && r.u(1) == 1
		r.ue()
		r.ue()
		if r.u(1) == 1 {
			for range 4 {
				r.ue()
			}
		}
		r.ue()
		r.ue()
		if n := r.ue() + 4; !r.bad && n <= 16 {
			x.seqs[id] = seqSet{n, plane}
		}
	case 34:
		id, seq := r.ue(), r.ue()
		r.u(1)
		if p := (picSet{seq, r.u(1) == 1, r.u(3)}); !r.bad {
			x.pics[id] = p
		}
	}
}

type picture struct{ group, number int }

func (a picture) compare(b picture) int {
	return cmp.Or(cmp.Compare(a.group, b.group), cmp.Compare(a.number, b.number))
}

// pictures reads the place of the first pictures in the order they are shown in.
func (x *hevcIndex) pictures(r io.ReaderAt, most int) ([]picture, error) {
	n := min(most, len(x.pos))
	out := make([]picture, 0, n)
	group, before := 0, 0
	for i := range n {
		at, end := x.pos[i], x.pos[i]+int64(x.size[i])
		got := false
		for at < end && !got {
			head := make([]byte, min(int64(x.length+2+40), end-at))
			if n, err := r.ReadAt(head, at); n < len(head) {
				return nil, cmp.Or(err, errInside)
			}
			if len(head) < x.length+3 {
				return nil, errInside
			}
			long := int64(0)
			for _, c := range head[:x.length] {
				long = long<<8 | int64(c)
			}
			if at += int64(x.length); long < 3 || long > end-at {
				return nil, errInside
			}
			unit := head[x.length:]
			unit = unit[:min(int64(len(unit)), long)]
			kind, layer := int(unit[0]>>1&63), int(unit[1]&7)-1
			switch {
			case kind == 33 || kind == 34:
				if long > 4096 {
					return nil, errInside
				}
				all := make([]byte, long)
				if n, err := r.ReadAt(all, at); n < len(all) {
					return nil, cmp.Or(err, errInside)
				}
				x.learn(all)
			case kind < 32:
				b := newBits(unit[2:])
				if b.u(1) != 1 {
					return nil, errInside // it starts in the middle of a picture
				}
				if kind >= 16 && kind <= 23 {
					b.u(1)
				}
				pic, ok := x.pics[b.ue()]
				seq, known := x.seqs[pic.seq]
				if !ok || !known {
					return nil, errInside
				}
				b.u(pic.extra)
				b.ue()
				if pic.output {
					b.u(1)
				}
				if seq.plane {
					b.u(2)
				}
				number := 0
				if kind == 19 || kind == 20 {
					group++
				} else {
					low, round, high := b.u(seq.bits), 1<<seq.bits, 0
					if kind >= 16 && kind <= 18 || i == 0 {
						group++
					} else {
						was := before & (round - 1)
						high = before - was
						if low < was && was-low >= round/2 {
							high += round
						} else if low > was && low-was > round/2 {
							high -= round
						}
					}
					number = high + low
				}
				if b.bad {
					return nil, errInside
				}
				if layer == 0 && !(kind <= 14 && kind%2 == 0) && !(kind >= 6 && kind <= 9) {
					before = number
				}
				out, got = append(out, picture{group, number}), true
			}
			at += long
		}
		if !got {
			return nil, errInside
		}
	}
	return out, nil
}

// choppy says whether the pictures of a file would be shown in the wrong order.
func choppy(r io.ReaderAt, size int64) (bool, error) {
	x, err := readIndex(r, size)
	if x == nil || err != nil {
		return false, err
	}
	l, err := x.pictures(r, timesLook)
	return err == nil && !slices.IsSortedFunc(l, picture.compare), err
}

// mended is the index with display times.
func (x *hevcIndex) mended(r io.ReaderAt) ([]byte, error) {
	l, err := x.pictures(r, math.MaxInt)
	if err != nil {
		return nil, err
	}
	order := make([]int, len(l))
	for i := range order {
		order[i] = i
	}
	slices.SortFunc(order, func(a, b int) int { return l[a].compare(l[b]) })
	later, least := make([]int64, len(l)), int64(0)
	for place, i := range order {
		if place > 0 && l[order[place-1]] == l[i] {
			return nil, errNoTimes // two in the same place
		}
		later[i] = x.when[place] - x.when[i]
		least = min(least, later[i])
	}
	// The film starts that much later, and its edit list has to say so already. It does in the files this is about.
	if d := x.starts + least; x.starts < 0 || len(l) < 2 || max(d, -d) > (x.when[1]-x.when[0])/50+2 {
		return nil, errNoTimes
	}
	table, runs := []byte{}, uint32(0)
	for i := 0; i < len(later); {
		n := i
		for n < len(later) && later[n] == later[i] {
			n++
		}
		table = binary.BigEndian.AppendUint32(table, uint32(n-i))
		table = binary.BigEndian.AppendUint32(table, uint32(later[i]-least))
		runs++
		i = n
	}
	head := binary.BigEndian.AppendUint32(nil, uint32(len(table)+16))
	head = binary.BigEndian.AppendUint32(append(head, "ctts\x00\x00\x00\x00"...), runs)
	table = append(head, table...)
	out := slices.Clone(x.moov)
	for _, s := range append([]span{{at: 0}}, x.parts...) {
		n := binary.BigEndian.Uint32(out[s.at:])
		if n < 8 || uint64(n)+uint64(len(table)) > math.MaxUint32 {
			return nil, errNoTimes
		}
		binary.BigEndian.PutUint32(out[s.at:], n+uint32(len(table)))
	}
	return slices.Insert(out, x.stts.end, table...), nil
}

// blocks reads a file in large pieces, as the pictures are read from front to back.
type blocks struct {
	f    io.ReaderAt
	at   int64
	have []byte
}

func (r *blocks) ReadAt(b []byte, at int64) (int, error) {
	if at < r.at || at+int64(len(b)) > r.at+int64(len(r.have)) {
		if len(b) > 1<<20 {
			return r.f.ReadAt(b, at)
		}
		buf := r.have[:cap(r.have)]
		if len(buf) == 0 {
			buf = make([]byte, 4<<20)
		}
		n, err := r.f.ReadAt(buf, at)
		if r.at, r.have = at, buf[:n]; n < len(b) {
			return copy(b, r.have), cmp.Or(err, io.ErrUnexpectedEOF)
		}
	}
	return copy(b, r.have[at-r.at:]), nil
}

const cloneFile = 0x40049409 // FICLONE: the copy shares the disk space until one of the two changes

// copyFor gives a copy of a file to change. On a disk that can't share space it takes as much again.
func copyFor(f *os.File, to string, size int64) (*os.File, error) {
	out, err := os.OpenFile(to, os.O_CREATE|os.O_EXCL|os.O_RDWR, 0o600)
	if err != nil {
		return nil, errors.New("Plundarr can't write in the library's folder")
	}
	if _, _, no := syscall.Syscall(syscall.SYS_IOCTL, out.Fd(), cloneFile, f.Fd()); no == 0 {
		return out, nil
	}
	var disk syscall.Statfs_t
	if syscall.Fstatfs(int(out.Fd()), &disk) != nil || int64(disk.Bavail)*int64(disk.Bsize) < size+timesSpare {
		err = errors.New("there is too little space for a copy")
	} else if _, err = io.Copy(out, io.NewSectionReader(f, 0, size)); err == nil {
		return out, nil
	}
	out.Close()
	os.Remove(to)
	return nil, err
}

// mend gives a video its display times when it lacks them, and says whether it did. The file is replaced by a changed copy, so
// a torrent that shares it keeps its own as it was.
func mend(file string) (bool, error) {
	if !mp4File(file) {
		return false, nil
	}
	f, err := os.Open(file)
	if err != nil {
		return false, err
	}
	defer f.Close()
	was, err := f.Stat()
	if err != nil {
		return false, err
	}
	size := was.Size()
	if bad, err := choppy(f, size); !bad || err != nil {
		return false, err
	}
	read := &blocks{f: f}
	x, err := readIndex(read, size)
	if err != nil {
		return false, err
	}
	if !x.last {
		return false, errNoTimes
	}
	index, err := x.mended(read)
	if err != nil {
		return false, err
	}
	coming := file + comingTail
	os.Remove(coming) // of an attempt that was cut off
	out, err := copyFor(f, coming, size)
	if err != nil {
		return false, err
	}
	defer os.Remove(coming)
	defer out.Close()
	_, err = out.WriteAt(index, size)
	if err == nil {
		_, err = out.WriteAt([]byte("free"), x.at+4) // the old index
	}
	if err = cmp.Or(err, out.Sync()); err != nil {
		return false, err
	}
	if err := checkMended(out, size+int64(len(index)), len(x.pos)); err != nil {
		return false, err
	}
	if own, ok := was.Sys().(*syscall.Stat_t); ok {
		out.Chown(int(own.Uid), int(own.Gid))
	}
	out.Chmod(was.Mode().Perm())
	os.Chtimes(coming, was.ModTime(), was.ModTime())
	if now, err := os.Stat(file); err != nil || !os.SameFile(now, was) || now.Size() != size || !now.ModTime().Equal(was.ModTime()) {
		return false, errors.New("it was changed meanwhile")
	}
	return true, os.Rename(coming, file)
}

// checkMended reads the new index back.
func checkMended(f *os.File, size int64, pictures int) error {
	if now, err := f.Stat(); err != nil || now.Size() != size {
		return errNoTimes
	}
	if x, err := readIndex(f, size); err != nil || x != nil { // it isn't one without display times any more
		return cmp.Or(err, errNoTimes)
	}
	in, err := readMovie(f, size)
	if err != nil {
		return err
	}
	n := 0
	for _, s := range in {
		n += s
	}
	if n != pictures {
		return errNoTimes
	}
	return nil
}

// readMovie counts the pictures that have a display time, by track.
func readMovie(f io.ReaderAt, size int64) (l []int, err error) {
	err = boxes(f, 0, size, func(kind string, body, end int64) error {
		if kind != "moov" || end-body > mostIndex {
			return nil
		}
		b := make([]byte, end-body)
		if n, err := f.ReadAt(b, body); n < len(b) {
			return cmp.Or(err, errInside)
		}
		tables, err := inBox(b, span{0, 0, len(b)}, "trak", "mdia", "minf", "stbl", "ctts")
		for _, s := range tables {
			n, d := 0, s.of(b)
			for at := 8; at+8 <= len(d); at += 8 {
				n += int(binary.BigEndian.Uint32(d[at:]))
			}
			l = append(l, n)
		}
		return err
	})
	return l, err
}

// mendSaved does so for a file that was just put in the library.
func (s *Server) mendSaved(file string) {
	start := time.Now()
	s.times.busy.Lock()
	defer s.times.busy.Unlock()
	did, err := mend(file)
	if did {
		log.Printf("%s had no display times, so it would stutter. Plundarr added them in %.0f s", path.Base(file), time.Since(start).Seconds())
	} else if err != nil {
		log.Printf("error: can't see whether %s has display times: %v", path.Base(file), err)
	}
	s.times.seen(file)
}

// ---- files that others put in the library

const (
	timesEvery = 15 * time.Second // for what was just taken in
	timesAll   = 4                // rounds until the whole library is gone through
)

func mp4File(name string) bool {
	return slices.Contains([]string{".mp4", ".m4v"}, strings.ToLower(path.Ext(name)))
}

type times struct {
	busy sync.Mutex // one at a time, as it reads the whole file
	mu   sync.Mutex
	path string
	done map[string]string // by file: its size and date when it was looked at
}

func newTimes(dir string) *times {
	t := &times{path: filepath.Join(dir, "times.json"), done: map[string]string{}}
	if raw, err := os.ReadFile(t.path); err == nil {
		json.Unmarshal(raw, &t.done)
	}
	return t
}

func stampOf(i os.FileInfo) string { return fmt.Sprint(i.Size(), " ", i.ModTime().Unix()) }

func (t *times) seen(file string) {
	i, err := os.Stat(file)
	if err != nil {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.done == nil {
		t.done = map[string]string{}
	}
	t.done[file] = stampOf(i)
}

func (t *times) save(keep map[string]bool) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	for f := range t.done {
		if !keep[f] {
			delete(t.done, f)
		}
	}
	raw, err := json.Marshal(t.done)
	if err == nil {
		err = os.WriteFile(t.path+".tmp", raw, 0o600)
	}
	if err == nil {
		err = os.Rename(t.path+".tmp", t.path)
	}
	return err
}

// mp4s are the files in a list that can have this, with the title each belongs to.
func (h *shelf) mp4s() map[string]int {
	out := map[string]int{}
	add := func(raw json.RawMessage, title int) {
		var f struct{ Path string }
		if raw != nil && json.Unmarshal(raw, &f) == nil && mp4File(f.Path) {
			out[f.Path] = title
		}
	}
	for id, raw := range h.Titles {
		add(fieldsOf(raw)["movieFile"], id)
	}
	for id, show := range h.Episodes {
		for _, raw := range show.List {
			add(fieldsOf(raw)["episodeFile"], id)
		}
	}
	return out
}

// imported are the files that Radarr or Sonarr put in the library last, with the title each belongs to. Their lists are only
// copied every few minutes, and someone may start watching before that.
func (s *Server) imported(ctx context.Context, e *Engine) map[string]int {
	var past struct {
		Records []struct {
			EventType         string
			MovieID, SeriesID int
			Data              struct{ ImportedPath string }
		}
	}
	out := map[string]int{}
	if s.arr(ctx, e, "GET", "history?page=1&pageSize=30&sortKey=date&sortDirection=descending", nil, &past) != nil {
		return out
	}
	for _, r := range past.Records {
		if p := r.Data.ImportedPath; r.EventType == "downloadFolderImported" && mp4File(p) {
			out[p] = max(r.MovieID, r.SeriesID)
		}
	}
	return out
}

// timesLoop looks at files that Radarr or Sonarr took in themselves, and at those that were there already.
func (s *Server) timesLoop(ctx context.Context) {
	for n := 1; ; n++ {
		select {
		case <-ctx.Done():
			return
		case <-time.After(timesEvery):
		}
		for _, id := range []string{"radarr", "sonarr"} {
			if e := s.engine(id); e != nil && e.Addr() != "" {
				s.mendFiles(ctx, e, s.imported(ctx, e), true)
			}
		}
		if n%timesAll == 0 {
			s.mendLibrary(ctx)
		}
	}
}

func (s *Server) mendLibrary(ctx context.Context) {
	keep, news := map[string]bool{}, false
	lists := map[*Engine]map[string]int{}
	for _, id := range []string{"radarr", "sonarr"} {
		e := s.engine(id)
		if e == nil || e.Addr() == "" {
			continue
		}
		h := s.library.of(id)
		if h == nil {
			return // it isn't known yet what is in the library
		}
		lists[e] = h.mp4s()
	}
	for e, files := range lists {
		news = s.mendFiles(ctx, e, files, false) || news
		for file := range files {
			keep[file] = true
		}
	}
	if news {
		if err := s.times.save(keep); err != nil {
			log.Print("error: can't keep which files have display times: ", err)
		}
	}
}

// mendFiles looks at the files that it didn't see before. It says whether there were any.
func (s *Server) mendFiles(ctx context.Context, e *Engine, files map[string]int, complete bool) (news bool) {
	again := map[int]bool{} // titles with a file that has another size now
	for file, title := range files {
		i, err := os.Stat(file)
		if err != nil || ctx.Err() != nil {
			continue
		}
		s.times.mu.Lock()
		old := s.times.done[file] == stampOf(i)
		s.times.mu.Unlock()
		if age := time.Since(i.ModTime()); old || !complete && age < time.Minute && age > 0 { // it may still be written
			continue
		}
		f, err := os.Open(file)
		if err != nil {
			continue
		}
		bad, err := choppy(f, i.Size())
		f.Close()
		if bad && s.watched(ctx, file) {
			continue // the next round
		}
		if news = true; bad {
			s.mendSaved(file)
			s.toldJellyfin(ctx, s.jellyKey(), file, "Modified")
			if now, err := os.Stat(file); err == nil && now.Size() != i.Size() {
				again[title] = true
			}
			continue
		}
		if err != nil {
			log.Printf("can't see whether %s has display times: %v", path.Base(file), err)
		}
		s.times.seen(file)
	}
	for title := range again {
		what := map[string]any{"name": "RescanMovie", "movieId": title}
		if e.ID == "sonarr" {
			what = map[string]any{"name": "RescanSeries", "seriesId": title}
		}
		if err := s.arr(ctx, e, "POST", "command", what, nil); err != nil {
			log.Printf("%s doesn't know the new size of a file yet: %v", e.Name, err) // it looks by itself later
		}
	}
	return news
}
