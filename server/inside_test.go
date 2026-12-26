package main

import (
	"encoding/binary"
	"encoding/json"
	"math"
	"os"
	"slices"
	"strings"
	"testing"
	"time"
)

// ebml writes a Matroska element.
func ebml(id string, body ...string) string {
	b := strings.Join(body, "")
	return id + string([]byte{0x10 | byte(len(b)>>24), byte(len(b) >> 16), byte(len(b) >> 8), byte(len(b))}) + b
}

func testMatroska(w, h int, seconds float64, late bool, sound ...string) string {
	two := func(n int) string { return string([]byte{byte(n >> 8), byte(n)}) }
	long := string(binary.BigEndian.AppendUint64(nil, math.Float64bits(seconds*1000)))
	info := ebml("\x15\x49\xA9\x66", ebml("\x2A\xD7\xB1", "\x0F\x42\x40"), ebml("\x44\x89", long))
	list := []string{ebml("\xAE", ebml("\x83", "\x01"), ebml("\xE0", ebml("\xB0", two(w)), ebml("\xBA", two(h))))}
	for _, l := range sound {
		track := []string{ebml("\x83", "\x02")}
		if l != "" {
			track = append(track, ebml("\x22\xB5\x9C", l))
		}
		list = append(list, ebml("\xAE", track...))
	}
	tracks := ebml("\x16\x54\xAE\x6B", list...)
	picture := ebml("\x1F\x43\xB6\x75", strings.Repeat("x", 100))
	all := info + tracks + picture
	if late { // the tracks come last, and an index says where
		seek := func(at int) string {
			return ebml("\x11\x4D\x9B\x74", ebml("\x4D\xBB", ebml("\x53\xAB", "\x16\x54\xAE\x6B"), ebml("\x53\xAC", string(binary.BigEndian.AppendUint32(nil, uint32(at))))))
		}
		all = seek(len(seek(0))+len(info)+len(picture)) + info + picture + tracks
	}
	return ebml("\x1A\x45\xDF\xA3", "") + "\x18\x53\x80\x67\x01\xFF\xFF\xFF\xFF\xFF\xFF\xFF" + all
}

func testMP4(w, h int, seconds uint32, sound string) string {
	n := func(v uint32) string { return string(binary.BigEndian.AppendUint32(nil, v)) }
	box := func(kind string, body ...string) string {
		b := strings.Join(body, "")
		return n(uint32(len(b)+8)) + kind + b
	}
	track := func(kind string, language uint16, about string) string {
		return box("trak", box("mdia", box("mdhd", strings.Repeat("\x00", 20), string(binary.BigEndian.AppendUint16(nil, language)), "\x00\x00"), box("hdlr", n(0), n(0), kind, n(0)), box("minf", box("stbl", box("stsd", about)))))
	}
	size := string(binary.BigEndian.AppendUint16(binary.BigEndian.AppendUint16(nil, uint16(w)), uint16(h)))
	code := uint16(sound[0]-0x60)<<10 | uint16(sound[1]-0x60)<<5 | uint16(sound[2]-0x60)
	return box("ftyp", "isom") + box("mdat", "xxxx") + box("moov", box("mvhd", n(0), n(0), n(0), n(1000), n(seconds*1000), n(0), n(0), n(0)),
		track("vide", 0x55c4, strings.Repeat("\x00", 40)+size+strings.Repeat("\x00", 40)), track("soun", code, strings.Repeat("\x00", 60)))
}

func testAVI(w, h int, seconds uint32) string {
	n := func(v ...uint32) (s string) {
		for _, x := range v {
			s += string(binary.LittleEndian.AppendUint32(nil, x))
		}
		return s
	}
	box := func(kind, body string) string { return kind + n(uint32(len(body))) + body }
	track := func(kind, about string, scale, rate, length uint32) string {
		return box("LIST", "strl"+box("strh", kind+n(0, 0, 0, 0, scale, rate, 0, length, 0, 0))+box("strf", about))
	}
	head := box("avih", strings.Repeat("\x00", 56)) + track("vids", n(40, uint32(w), uint32(h), 0), 1001, 24000, seconds*24000/1001+1) + track("auds", strings.Repeat("\x00", 18), 1, 1, seconds)
	all := "AVI " + box("LIST", "hdrl"+head) + box("LIST", "movi"+strings.Repeat("x", 50))
	return "RIFF" + n(uint32(len(all))) + all
}

func TestReadInside(t *testing.T) {
	d := t.TempDir()
	for name, want := range map[string]struct {
		raw   string
		w, h  int
		sound []string
	}{
		"a.mkv": {testMatroska(1920, 800, 1500, false, "jpn", "eng"), 1920, 800, []string{"jpn", "eng"}},
		"b.mkv": {testMatroska(1280, 720, 1500, true, ""), 1280, 720, []string{"eng"}},
		"c.mp4": {testMP4(720, 480, 1500, "fra"), 720, 480, []string{"fra"}},
		"d.avi": {testAVI(640, 352, 1500), 640, 352, []string{""}},
	} {
		os.WriteFile(d+"/"+name, []byte(want.raw), 0o644)
		in, err := readInside(d + "/" + name)
		if err != nil || in.Width != want.w || in.Height != want.h || int(in.Seconds) != 1500 || !slices.Equal(in.Sound, want.sound) {
			t.Errorf("%s: %+v %v", name, in, err)
		}
		for n := range len(want.raw) - 1 { // a file that isn't whole, or is broken, is no reason to fall over
			os.WriteFile(d+"/cut-"+name, []byte(want.raw[:n]), 0o644)
			readInside(d + "/cut-" + name)
			os.WriteFile(d+"/cut-"+name, []byte(want.raw[:n]+"\xff"+want.raw[n+1:]), 0o644)
			readInside(d + "/cut-" + name)
		}
	}
}

func TestLook(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	film := newBook(&shelf{At: time.Now(), Formats: raw(`[]`), Titles: map[int]json.RawMessage{1: raw(`{"id":1,"title":"Some Film","year":2021,"originalLanguage":{"id":1,"name":"English"}}`)}}, true)
	show := newBook(&shelf{At: time.Now(), Formats: raw(`[]`), Titles: map[int]json.RawMessage{7: raw(`{"id":7,"title":"The Show","year":2020,"seriesType":"standard","originalLanguage":{"id":1,"name":"English"}}`)},
		Episodes: map[int]*shelfShow{7: {List: []json.RawMessage{raw(`{"id":71,"seasonNumber":1,"episodeNumber":1}`), raw(`{"id":72,"seasonNumber":1,"episodeNumber":2}`)}}}}, false)
	long, short := testMatroska(1280, 720, 1500, false, "ger", "eng"), testMatroska(1280, 720, 60, false, "eng")
	for _, c := range []struct {
		b                    *book
		title, file, in, why string
		pack                 bool
		quality, languages   string
	}{
		// The name says 1080p, but the picture is smaller.
		{film, "Some.Film.2021.1080p.WEB-DL.x264-GRP", "Some.Film.2021.1080p.WEB-DL.x264-GRP.mkv", long, "", false, "WEBDL-720p", "German,English"},
		{film, "Some.Film.2021.1080p.BluRay.x264-GRP", "0123456789abcdef0123456789abcdef.mkv", long, "", false, "Bluray-720p", "German,English"},
		{film, "Some.Film.2021.1080p.BluRay.x264-GRP", "Some.Film.2021.1080p.BluRay.x264-GRP.mkv", short, "it can be a sample", false, "", ""},
		{film, "Some.Film.2021.EXTENDED.1080p.BluRay.x264-GRP", "Some.Film.2021.EXTENDED.1080p.BluRay.x264-GRP.mkv", long, "it can be a special edition", false, "", ""},
		{film, "Some.Film.2021.1080p.BluRay.x264-GRP", "Some.Film.2021.1080p.WEB-DL.x264-GRP.mkv", long, "the file's name says something else", false, "", ""},
		{film, "Some.Film.2021.1080p.BluRay.x264-GRP", "film.mkv", long, "the file's name isn't clear", false, "", ""},
		{film, "Some.Film.2021.1080p.BluRay.x264-GRP", "Some.Film.2021.1080p.BluRay.x264-GRP.mkv", "nothing", "the file can't be read", false, "", ""},
		{show, "The.Show.S01E02.1080p.WEB.h264-GRP", "The.Show.S01E02.1080p.WEB.h264-GRP.mkv", long, "", false, "WEBDL-720p", "German,English"},
		{show, "The.Show.S01E02.1080p.WEB.h264-GRP", "The.Show.S01E01.1080p.WEB.h264-GRP.mkv", long, "the file is another episode", false, "", ""},
		{show, "The.Show.S01E02.1080p.WEB.h264-GRP", "e5a23e5be1bc429cecd86fd2688637be.mkv", long, "the file's name isn't clear", false, "", ""},
		{show, "The.Show.S01.1080p.WEB.h264-GRP", "The.Show.S01E01.1080p.WEB.h264-GRP.mkv", long, "", true, "WEBDL-720p", "German,English"},
		{show, "The.Show.S01.1080p.WEB.h264-GRP", "0123456789abcdef0123456789abcdef.mkv", long, "the file's name isn't clear", true, "", ""},
	} {
		at := t.TempDir() + "/" + c.file
		os.WriteFile(at, []byte(c.in), 0o644)
		i, why := c.b.look(Sent{Title: c.title}, at, c.pack)
		if why != c.why || (i == nil) != (c.why != "") {
			t.Errorf("%s as %s: %q, not %q", c.title, c.file, why, c.why)
			continue
		}
		if i == nil {
			continue
		}
		var q foundQuality
		var l []struct{ Name string }
		json.Unmarshal(i.Quality, &q)
		json.Unmarshal(i.Languages, &l)
		var names []string
		for _, x := range l {
			names = append(names, x.Name)
		}
		if q.Quality.Name != c.quality || strings.Join(names, ",") != c.languages || i.Group != "GRP" {
			t.Errorf("%s: %s %s", c.title, i.Quality, i.Languages)
		}
		if c.pack && (i.Kind != "seasonPack" || len(i.Episodes) != 1 || i.Episodes[0].ID != 71) {
			t.Errorf("%+v", i)
		}
	}
}
