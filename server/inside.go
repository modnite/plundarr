package main

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"os"
	"path"
	"regexp"
	"slices"
	"strings"
)

// What a finished file holds: its picture size, its length and the languages of its sound come from the file itself, the rest from
// its name. Radarr and Sonarr judge it the same way. Whatever isn't certain is left to them.

type inside struct {
	Width, Height int
	Seconds       float64
	Sound         []string // the language codes, "" when a track has none
}

var errInside = errors.New("the file can't be read")

const mostHeader = 16 << 20 // more than this isn't a list of tracks

func readInside(file string) (*inside, error) {
	f, err := os.Open(file)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil {
		return nil, err
	}
	var in *inside
	switch strings.ToLower(path.Ext(file)) {
	case ".mkv":
		in, err = insideMatroska(f, info.Size())
	case ".mp4", ".m4v":
		in, err = insideMP4(f, info.Size())
	case ".avi":
		in, err = insideAVI(f, info.Size())
	default:
		return nil, errInside
	}
	if err != nil {
		return nil, err
	}
	if in.Width <= 0 || in.Height <= 0 || in.Seconds <= 0 || len(in.Sound) == 0 {
		return nil, errInside
	}
	return in, nil
}

// element reads the head of a Matroska element. A size of -1 is one that isn't known yet.
func element(r io.ReaderAt, at int64) (id uint64, size, body int64, err error) {
	var b [12]byte
	n, err := r.ReadAt(b[:], at)
	if n < 2 {
		return 0, 0, 0, cmpErr(err)
	}
	number := func(from int, keep bool) (uint64, int, bool) {
		if from >= n || b[from] == 0 {
			return 0, 0, false
		}
		l := 1
		for m := byte(0x80); b[from]&m == 0; m >>= 1 {
			l++
		}
		if from+l > n {
			return 0, 0, false
		}
		v := uint64(b[from])
		if !keep {
			v &= 1<<(8-l) - 1
		}
		all := v == 1<<(8-l)-1
		for _, c := range b[from+1 : from+l] {
			v, all = v<<8|uint64(c), all && c == 0xff
		}
		return v, l, all && !keep
	}
	id, a, _ := number(0, true)
	v, l, open := number(a, false)
	if a == 0 || a > 4 || l == 0 {
		return 0, 0, 0, errInside
	}
	if size = int64(v); open {
		size = -1
	}
	return id, size, at + int64(a+l), nil
}

func cmpErr(err error) error {
	if err == nil {
		return errInside
	}
	return err
}

// elements walks through what an element holds.
func elements(raw []byte, each func(id uint64, body []byte)) error {
	r := bytes.NewReader(raw)
	for at := int64(0); at < int64(len(raw)); {
		id, size, body, err := element(r, at)
		if err != nil || size < 0 || body+size > int64(len(raw)) {
			return errInside
		}
		each(id, raw[body:body+size])
		at = body + size
	}
	return nil
}

func bigEndian(b []byte) (v uint64) {
	for _, c := range b {
		v = v<<8 | uint64(c)
	}
	return
}

func insideMatroska(f io.ReaderAt, size int64) (*inside, error) {
	id, n, at, err := element(f, 0)
	if err != nil || id != 0x1A45DFA3 || n < 0 {
		return nil, errInside
	}
	id, n, start, err := element(f, at+n)
	if err != nil || id != 0x18538067 {
		return nil, errInside
	}
	end := size
	if n >= 0 {
		end = min(end, start+n)
	}
	in, scale, long := &inside{}, 1e6, 0.0
	var tracks, times bool
	part := func(id uint64, body, n int64) error {
		if n < 0 || n > mostHeader {
			return errInside
		}
		raw := make([]byte, n)
		if _, err := f.ReadAt(raw, body); err != nil {
			return err
		}
		if id == 0x1549A966 {
			times = true
			return elements(raw, func(id uint64, b []byte) {
				switch {
				case id == 0x2AD7B1:
					scale = float64(bigEndian(b))
				case id == 0x4489 && len(b) == 4:
					long = float64(math.Float32frombits(binary.BigEndian.Uint32(b)))
				case id == 0x4489 && len(b) == 8:
					long = math.Float64frombits(binary.BigEndian.Uint64(b))
				}
			})
		}
		tracks = true
		return elements(raw, func(id uint64, b []byte) {
			if id != 0xAE {
				return
			}
			kind, language, w, h := uint64(0), "eng", 0, 0 // English is what the format says when nothing is written
			elements(b, func(id uint64, b []byte) {
				switch id {
				case 0x83:
					kind = bigEndian(b)
				case 0x22B59C:
					language = strings.TrimRight(string(b), "\x00")
				case 0xE0:
					elements(b, func(id uint64, b []byte) {
						switch id {
						case 0xB0:
							w = int(bigEndian(b))
						case 0xBA:
							h = int(bigEndian(b))
						}
					})
				}
			})
			if kind == 1 && in.Width == 0 {
				in.Width, in.Height = w, h
			}
			if kind == 2 {
				in.Sound = append(in.Sound, language)
			}
		})
	}
	// The list of tracks comes before the picture and sound. When it doesn't, an index at the start says where it is.
	later := map[uint64]int64{}
	for at := start; at < end && !(tracks && times); {
		id, n, body, err := element(f, at)
		if err != nil {
			return nil, err
		}
		switch id {
		case 0x1549A966, 0x1654AE6B:
			if err := part(id, body, n); err != nil {
				return nil, err
			}
		case 0x114D9B74:
			if n < 0 || n > mostHeader {
				return nil, errInside
			}
			raw := make([]byte, n)
			if _, err := f.ReadAt(raw, body); err != nil {
				return nil, err
			}
			elements(raw, func(id uint64, b []byte) {
				var what uint64
				var where int64
				elements(b, func(id uint64, b []byte) {
					switch id {
					case 0x53AB:
						what = bigEndian(b)
					case 0x53AC:
						where = int64(bigEndian(b))
					}
				})
				later[what] = start + where
			})
		case 0x1F43B675:
			n = -1
		}
		if n < 0 {
			break
		}
		at = body + n
	}
	for _, want := range []uint64{0x1549A966, 0x1654AE6B} {
		if want == 0x1549A966 && times || want == 0x1654AE6B && tracks {
			continue
		}
		id, n, body, err := element(f, later[want])
		if err != nil || id != want {
			return nil, errInside
		}
		if err := part(id, body, n); err != nil {
			return nil, err
		}
	}
	in.Seconds = long * scale / 1e9
	return in, nil
}

// boxes walks through the boxes of an MP4 between two places.
func boxes(f io.ReaderAt, at, end int64, each func(kind string, body, end int64) error) error {
	for at+8 <= end {
		var b [16]byte
		if n, err := f.ReadAt(b[:], at); n < 8 {
			return cmpErr(err)
		}
		n, head := int64(binary.BigEndian.Uint32(b[:])), int64(8)
		switch n {
		case 0:
			n = end - at
		case 1:
			n, head = int64(binary.BigEndian.Uint64(b[8:])), 16
		}
		if n < head || n > end-at {
			return errInside
		}
		if err := each(string(b[4:8]), at+head, at+n); err != nil {
			return err
		}
		at += n
	}
	return nil
}

func insideMP4(f io.ReaderAt, size int64) (*inside, error) {
	in := &inside{}
	read := func(at, end int64, most int64) []byte {
		b := make([]byte, min(end-at, most))
		n, _ := f.ReadAt(b, at)
		return b[:n]
	}
	err := boxes(f, 0, size, func(kind string, at, end int64) error {
		if kind != "moov" {
			return nil
		}
		return boxes(f, at, end, func(kind string, at, end int64) error {
			if kind == "mvhd" {
				b := read(at, end, 32)
				if len(b) == 32 && b[0] == 1 {
					in.Seconds = float64(binary.BigEndian.Uint64(b[24:])) / float64(max(1, binary.BigEndian.Uint32(b[20:])))
				} else if len(b) >= 20 {
					in.Seconds = float64(binary.BigEndian.Uint32(b[16:])) / float64(max(1, binary.BigEndian.Uint32(b[12:])))
				}
			}
			if kind != "trak" {
				return nil
			}
			var what, language string
			var w, h int
			var into func(kind string, at, end int64) error
			into = func(kind string, at, end int64) error {
				switch kind {
				case "mdia", "minf", "stbl":
					return boxes(f, at, end, into)
				case "hdlr":
					if b := read(at, end, 12); len(b) == 12 {
						what = string(b[8:])
					}
				case "mdhd":
					b := read(at, end, 34)
					n := 20
					if len(b) > 0 && b[0] == 1 {
						n = 32
					}
					if len(b) >= n+2 {
						if v := binary.BigEndian.Uint16(b[n:]); v >= 0x400 && v != 0x7fff {
							language = string([]byte{byte(v>>10&31) + 0x60, byte(v>>5&31) + 0x60, byte(v&31) + 0x60})
						}
					}
				case "stsd":
					if b := read(at, end, 44); len(b) == 44 { // the first description, after its count and two heads
						w, h = int(binary.BigEndian.Uint16(b[40:])), int(binary.BigEndian.Uint16(b[42:]))
					}
				}
				return nil
			}
			if err := boxes(f, at, end, into); err != nil {
				return err
			}
			if what == "vide" && in.Width == 0 {
				in.Width, in.Height = w, h
			}
			if what == "soun" {
				in.Sound = append(in.Sound, language)
			}
			return nil
		})
	})
	return in, err
}

// size is the class a picture falls in.
func (in *inside) size() int {
	switch {
	case in.Width >= 3200 || in.Height >= 2100:
		return 2160
	case in.Width >= 1800 || in.Height >= 1000:
		return 1080
	case in.Width >= 1200 || in.Height >= 700:
		return 720
	case in.Width >= 1000 || in.Height >= 560:
		return 576
	}
	return 480
}

var soundLanguages = func() map[string]string {
	m := map[string]string{}
	for name, codes := range map[string]string{"Arabic": "ara ar", "Bulgarian": "bul bg", "Catalan": "cat ca", "Czech": "ces cze cs", "Chinese": "chi zho zh", "Danish": "dan da", "German": "deu ger de",
		"Dutch": "dut nld nl", "Greek": "ell gre el", "English": "eng en", "Finnish": "fin fi", "French": "fra fre fr", "Hebrew": "heb he", "Hindi": "hin hi", "Hungarian": "hun hu", "Icelandic": "ice isl is",
		"Italian": "ita it", "Japanese": "jpn ja", "Korean": "kor ko", "Latvian": "lav lv", "Lithuanian": "lit lt", "Norwegian": "nor nob no", "Persian": "per fas fa", "Polish": "pol pl", "Portuguese": "por pt",
		"Romanian": "rum ron ro", "Russian": "rus ru", "Slovak": "slk slo sk", "Spanish": "spa es", "Swedish": "swe sv", "Tamil": "tam ta", "Thai": "tha th", "Turkish": "tur tr", "Ukrainian": "ukr uk",
		"Vietnamese": "vie vi", "Malayalam": "mal ml"} {
		for _, c := range strings.Fields(codes) {
			m[c] = name
		}
	}
	return m
}()

// languages are those of the sound. Without any that is known it is what the name says, and a code that Plundarr doesn't know is an error.
func (in *inside) languages(name string, film bool, named json.RawMessage) (json.RawMessage, error) {
	type language struct {
		ID   int    `json:"id"`
		Name string `json:"name"`
	}
	var l []language
	for _, c := range in.Sound {
		if c == "" || c == "und" || c == "zxx" {
			continue
		}
		name := soundLanguages[c]
		id := filmLanguages[name]
		if other, ok := showLanguages[name]; ok && !film {
			id = other
		}
		if id == 0 {
			return nil, errInside
		}
		if one := (language{id, name}); !slices.Contains(l, one) {
			l = append(l, one)
		}
	}
	if len(l) == 0 {
		if oddDL.MatchString(name) {
			return nil, errInside
		}
		return named, nil
	}
	return json.Marshal(l)
}

// quality puts together where a release comes from, by its name, and the size of the picture.
func (in *inside) quality(name string, r *released, film bool) (string, bool) {
	size, kind, was := in.size(), "", r.Quality.Quality.Name
	switch {
	case nameRemux.MatchString(name), was == "BR-DISK", was == "Raw-HD":
		return "", false
	case r.Source == "bluray", r.Source == "bdrip", r.Source == "brrip":
		return fmt.Sprintf("Bluray-%dp", size), true
	case size == 576 && film != (r.Source == "dvd") && (film || r.Source == "dvd"):
		return "", false
	case r.Source == "webdl", r.Source == "webrip":
		kind = r.Source
	case r.Source == "hdtv", r.Source == "tv", r.Source == "dsr":
		kind = "hdtv"
	case r.Source == "" && film: // sometimes it is one, sometimes another
		return "", false
	case r.Source == "":
		kind = "hdtv"
	default:
		return was, r.Source == "dvd" && size < 720
	}
	if size < 720 && kind == "hdtv" {
		return "SDTV", true
	}
	return fmt.Sprintf("%s-%dp", map[string]string{"webdl": "WEBDL", "webrip": "WEBRip", "hdtv": "HDTV"}[kind], max(480, map[bool]int{true: size}[size >= 720])), true
}

var (
	sureGroup   = re(`(?:^|[^-a-z0-9])(?:[a-z0-9]{2,}|\d|web-dl)-([a-z0-9]+)(?:\[[a-z0-9]+\])?$`)
	oddDash     = re(`(?:mpeg-2|vc-1)-[a-z0-9]+$|[ ._]taoe$`)
	plainDash   = re(`(?:web-dl|bd-?rip|br-?rip)\b|dts-(?:hd|x)\b|blu-ray|hd-dvd|vc-1|mpeg-2|x-men|spider-man|h-265|h-264`)
	oddDL       = mark(`dl`)
	episodeHead = regexp.MustCompile(`(?i)^e\d`) // Sonarr takes that for an episode
	noName      = regexp.MustCompile(`(?i)^(?:[a-f0-9]{16,}|[a-z0-9]{20,})$`)
	oddKnown    = re(`[. ](?:bz|gg)$`)
	oddEdition  = re(`edition|\bcut\b|extended|unrated|uncut|uncensored|theatrical|imax|remaster|restor|director|anniversary|criterion|final|ultimate|collector|special|assembly|despeciali|rogue|open[-_. ]matte|fan[-_. ]?edit|\d(?:th|st|nd|rd)\b|[2-4]in1`)
)

// sureOfGroup says whether a name gives its group in a way that Radarr and Sonarr read alike, or clearly has none.
func sureOfGroup(name, group string, film bool) bool {
	if m := nameRunning.FindStringSubmatch(name); m != nil && !film {
		return m[1] == group && !strings.ContainsAny(group, ". _")
	}
	if oddDash.MatchString(name) {
		return false
	}
	if nameKnown.MatchString(name) {
		return film && strings.HasSuffix(name, "-"+group) && !oddKnown.MatchString(group)
	}
	if m := sureGroup.FindStringSubmatch(name); m != nil {
		return m[1] == group
	}
	return group == "" && !strings.HasSuffix(name, ")") && !strings.ContainsAny(plainDash.ReplaceAllString(name, ""), "-[]_")
}

// look judges a finished file. Without a result it says why Radarr or Sonarr have to.
func (b *book) look(x Sent, video string, pack bool) (*importable, string) {
	return b.judge(x, video, pack, true)
}

// judge does the same, and when it needn't be sure of what Radarr and Sonarr would say, it goes by what is most likely.
func (b *book) judge(x Sent, video string, pack, sure bool) (*importable, string) {
	name, must := strings.TrimSuffix(path.Base(video), path.Ext(video)), sure
	release, file := b.readAs(x.Title, sure), b.readAs(name, sure)
	switch {
	case release == nil:
		return nil, "its name isn't clear"
	case file == nil && (pack || sure && !noName.MatchString(name) || sure && episodeHead.MatchString(name)):
		return nil, "the file's name isn't clear"
	}
	edition := ""
	if b.film {
		said, sure := editionOf(x.Title)
		if edition = said; file != nil && sure {
			said, sure = editionOf(name)
		}
		if must && (!sure || !strings.EqualFold(said, edition)) {
			return nil, "it can be a special edition"
		}
	}
	of := name
	if file == nil {
		file, of = release, x.Title
	}
	r, whole := readRelease(of, b.film), readRelease(x.Title, b.film)
	if must && !sureOfGroup(x.Title, whole.Group, b.film) {
		return nil, "its group isn't clear"
	}
	if of != name && (r.Quality.Quality.Name == "Unknown" || r.Quality.Quality.Name == "") {
		return nil, "its quality isn't clear"
	}
	if !pack && whole.Whole {
		return nil, "it is one file for a season"
	}
	if must && (!pack && (r.Source != whole.Source || r.Version != whole.Version || string(file.Languages) != string(release.Languages)) || pack && r.Group != whole.Group) {
		return nil, "the file's name says something else"
	}
	in, err := readInside(video)
	if err != nil {
		return nil, err.Error()
	}
	if in.Seconds < 660 {
		return nil, "it can be a sample"
	}
	if head := "A " + r.Title + " "; must && b.film && slices.ContainsFunc(b.formats, func(f *format) bool { return !f.byLanguage() && f.fits(head, nil, nil) }) {
		return nil, "a format goes by a word in its title"
	}
	out := &importable{Path: video, Group: whole.Group, Kind: "singleEpisode"}
	if out.Languages, err = in.languages(of, b.film, file.Languages); err != nil {
		if must {
			return nil, "its languages aren't clear"
		}
		out.Languages = file.Languages
	}
	quality, ok := in.quality(of, r, b.film)
	q, known := qualityNamed(quality, b.film)
	if !must && (!ok || !known || q.Quality.ID == 0) {
		q, ok, known = r.Quality, true, true
	}
	if !ok || !known || q.Quality.ID == 0 {
		return nil, "its quality isn't clear"
	}
	q.Revision = r.Quality.Revision
	out.Quality, _ = json.Marshal(q)
	var made json.RawMessage
	if b.film && release.Movie != nil {
		made = b.made[release.Movie.ID]
	} else if release.Series != nil {
		made = b.made[release.Series.ID]
	}
	for _, f := range b.formats {
		if (of == name || sceneName(of) && whole.Group != "" || !f.byName()) && f.fits(of, out.Languages, made) {
			out.Formats = append(out.Formats, f.raw)
		}
	}
	if b.film {
		if file.Movie.ID != release.Movie.ID {
			return nil, "the file is another film"
		}
		out.Kind, out.Movie = "", &arrMedia{ID: file.Movie.ID}
		return out, ""
	}
	have := map[int]bool{}
	for _, ep := range release.Episodes {
		have[ep.ID] = true
	}
	for _, ep := range file.Episodes {
		if !have[ep.ID] {
			return nil, "the file is another episode"
		}
		out.Episodes = append(out.Episodes, struct{ ID int }{ep.ID})
	}
	if !pack && len(file.Episodes) != len(release.Episodes) {
		return nil, "the file is another episode"
	}
	if len(out.Episodes) > 1 {
		out.Kind = "multiEpisode"
	}
	if whole.Whole {
		out.Kind = "seasonPack"
	}
	return out, ""
}

func qualityNamed(name string, film bool) (q foundQuality, ok bool) {
	list := showQualities
	if film {
		list = filmQualities
	}
	for _, l := range []map[string]qualityName{bothQualities, list} {
		for _, x := range l {
			if x.name == name {
				q.Quality.ID, q.Quality.Name, q.Quality.Resolution = x.id, x.name, x.size
				return q, true
			}
		}
	}
	return q, false
}
