package main

import (
	"bytes"
	"compress/zlib"
	"context"
	"encoding/binary"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func box(id uint32, parts ...[]byte) []byte {
	b := binary.BigEndian.AppendUint32(nil, id)
	b = bytes.TrimLeft(b, "\x00")
	body := bytes.Join(parts, nil)
	return append(binary.BigEndian.AppendUint64(b, 1<<56|uint64(len(body))), body...)
}

func num(n uint64) []byte { return binary.BigEndian.AppendUint64(nil, n) }

type said struct {
	at, long uint64
	text     string
}

// film makes an mkv with a picture track and one track of subtitles.
func film(codec, head string, pack, indexed bool, lines ...said) []byte {
	private, packed := []byte(nil), []byte(nil)
	if head != "" {
		private = box(0x63A2, []byte(head))
	}
	if pack {
		packed = box(0x6D80, box(0x6240, box(0x5034, box(0x4254, num(0)))))
	}
	tracks := box(0x1654AE6B, box(0xAE, box(0xD7, num(1)), box(0x83, num(1))), box(0xAE, box(0xD7, num(2)), box(0x73C5, num(77)), box(0x83, num(0x11)), box(0x86, []byte(codec)), private, packed))
	info := box(0x1549A966, box(0x2AD7B1, num(1e6)))
	tags := box(0x1254C367, box(0x7373, box(0x63C0, box(0x63C5, num(77))), box(0x67C8, box(0x45A3, []byte("NUMBER_OF_FRAMES")), box(0x4487, []byte{byte('0' + len(lines))}))))
	seek := func(cues int) []byte {
		return box(0x114D9B74, box(0x4DBB, box(0x53AB, []byte{0x1C, 0x53, 0xBB, 0x6B}), box(0x53AC, num(uint64(cues)))))
	}
	front := len(seek(0)) + len(info) + len(tracks) + len(tags)
	var groups, cues []byte
	for i, l := range lines {
		text := []byte(l.text)
		if pack {
			var z bytes.Buffer
			w := zlib.NewWriter(&z)
			w.Write(text)
			w.Close()
			text = z.Bytes()
		}
		picture := box(0xA3, []byte{0x81, 0, 0, 0}, make([]byte, 9000))
		at := len(box(0xE7, num(l.at))) + len(picture)
		if indexed || i == 0 {
			cues = append(cues, box(0xBB, box(0xB3, num(l.at)), box(0xB7, box(0xF7, num(2)), box(0xF1, num(uint64(front+len(groups)))), box(0xF0, num(uint64(at)))))...)
		}
		groups = append(groups, box(0x1F43B675, box(0xE7, num(l.at)), picture, box(0xA0, box(0xA1, []byte{0x82, 0, 0, 0}, text), box(0x9B, num(l.long))))...)
	}
	return append(box(0x1A45DFA3, num(1)), box(0x18538067, seek(front+len(groups)), info, tracks, tags, groups, box(0x1C53BB6B, cues))...)
}

const styles = "[Script Info]\nPlayResX: 640\n\n[V4+ Styles]\nFormat: Name, Fontname, Italic, Alignment\nStyle: Default,Arial,0,2\nStyle: Thought,Arial,-1,2\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"

func read(t *testing.T, raw []byte, from, to int64) *lineTrack {
	t.Helper()
	s, err := findLines(bytes.NewReader(raw), int64(len(raw)), 1, []int{1})
	if err != nil {
		t.Fatal(err)
	}
	l, err := s.read(context.Background(), bytes.NewReader(raw), from, to)
	if err != nil {
		t.Fatal(err)
	}
	return l
}

func TestLinesFromTheIndex(t *testing.T) {
	lines := []said{{1000, 2000, "Hello <i>you</i>\r\n\r\n<font color=\"#00ffff\">there</font>"}, {65000, 1500, "{\\an8}I <3 this & that"}, {200000, 900, "Bye"}}
	for _, pack := range []bool{false, true} {
		raw := film("S_TEXT/UTF8", "", pack, true, lines...)
		if got, want := read(t, raw, 0, 0).write("vtt", "", 0, 0, false), "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello <i>you</i>\n<c.cyan>there</c>\n\n00:01:05.000 --> 00:01:06.500 line:5%\nI &lt;3 this & that\n\n00:03:20.000 --> 00:03:20.900\nBye\n\n"; got != want {
			t.Errorf("packed %v:\n%q\nwant\n%q", pack, got, want)
		}
	}
	raw := film("S_TEXT/UTF8", "", false, true, lines...)
	part := read(t, raw, 60000, 120000)
	if len(part.Lines) != 1 {
		t.Fatalf("a part has %d lines", len(part.Lines))
	}
	if got := part.write("vtt", "X-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n", 60000, 120000, false); !strings.HasPrefix(got, "WEBVTT\nX-TIMESTAMP-MAP") || !strings.Contains(got, "00:00:05.000 --> 00:00:06.500") {
		t.Errorf("shifted: %q", got)
	}
	if got := part.write("srt", "", 60000, 0, true); got != "1\n00:01:05,000 --> 00:01:06,500\n{\\an8}I <3 this & that\n\n" {
		t.Errorf("srt: %q", got)
	}
	// An index without all lines, one Jellyfin sees differently, and another kind of track are left to Jellyfin.
	raw = film("S_TEXT/UTF8", "", false, false, lines...)
	if _, err := findLines(bytes.NewReader(raw), int64(len(raw)), 1, []int{1}); err != errLines {
		t.Error("half an index:", err)
	}
	raw = film("S_HDMV/PGS", "", false, true, lines...)
	if _, err := findLines(bytes.NewReader(raw), int64(len(raw)), 1, []int{1}); err != errLines {
		t.Error("pictures:", err)
	}
	raw = film("S_TEXT/UTF8", "", false, true, lines...)
	if _, err := findLines(bytes.NewReader(raw), int64(len(raw)), 1, []int{1, 2}); err != errLines {
		t.Error("other tracks:", err)
	}
	for i := 0; i < len(raw); i += 97 { // a broken file never stops the server
		if s, err := findLines(bytes.NewReader(raw[:i]), int64(i), 1, []int{1}); err == nil {
			s.read(context.Background(), bytes.NewReader(raw[:i]), 0, 0)
		}
	}
}

func TestStyledLines(t *testing.T) {
	raw := film("S_TEXT/ASS", styles, false, true,
		said{1000, 2000, "1,0,Default,,0,0,0,,Second{a note} line\\N- two"},
		said{1000, 2000, "0,0,Thought,,0,0,0,,First{\\i0} one"},
		said{5000, 2000, "2,0,Default,,0,0,0,,{\\p1}m 0 0 l 5 5{\\p0}"},
		said{5000, 2000, "3,0,Default,,0,0,0,,{\\an8\\pos(1,2)}SHOP"},
		said{5000, 2000, "4,1,Default,,0,0,0,,{\\pos(2,3)}SHOP"},
		said{5000, 2000, "5,1,Default,,0,0,0,,{\\pos(2,3)}S"})
	l := read(t, raw, 0, 0)
	if got, want := l.write("vtt", "", 0, 0, false), "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\n<i>First</i> one\n\n00:00:01.000 --> 00:00:03.000\nSecond line\n- two\n\n00:00:05.000 --> 00:00:07.000 line:5%\nSHOP\n\n"; got != want {
		t.Errorf("%q\nwant\n%q", got, want)
	}
	if got := l.write("ass", "", 0, 0, false); !strings.HasPrefix(got, styles) || !strings.Contains(got, "Text\nDialogue: 0,0:00:01.00,0:00:03.00,Thought,,0,0,0,,First{\\i0} one\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,Second{a note} line\\N- two\n") {
		t.Errorf("ass: %q", got)
	}
}

func TestLinesInsteadOfJellyfin(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("PLUNDARR_CONFIG", dir)
	file := filepath.Join(dir, "film.mkv")
	os.WriteFile(file, film("S_TEXT/UTF8", "", false, true, said{1000, 2000, "Hello"}), 0o600)
	const id = "0123456789abcdef0123456789abcdef"
	asked := 0
	jelly := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.Contains(r.URL.Path, "/Subtitles/") {
			asked++
			w.Write([]byte("from Jellyfin"))
			return
		}
		json.NewEncoder(w).Encode(map[string]any{"Items": []any{map[string]any{"MediaSources": []any{map[string]any{"Id": id, "Path": file, "MediaStreams": []any{
			map[string]any{"Type": "Video", "Index": 0}, map[string]any{"Type": "Subtitle", "Index": 1, "Codec": "subrip"}, map[string]any{"Type": "Subtitle", "Index": 2, "Codec": "subrip", "IsExternal": true}}}}}}})
	}))
	defer jelly.Close()
	store, err := OpenStore(filepath.Join(dir, "plundarr.json"))
	if err != nil {
		t.Fatal(err)
	}
	store.Change(func(d *data) { d.JellyfinKey = "key" })
	s, err := NewServer(store, []*Engine{{ID: "jellyfin", Name: "Jellyfin", URL: jelly.URL}})
	if err != nil {
		t.Fatal(err)
	}
	get := func(what string) string {
		w := httptest.NewRecorder()
		s.withLines(proxyFor(s.engines[0])).ServeHTTP(w, httptest.NewRequest("GET", "/jellyfin/Videos/"+id+"/"+id+"/Subtitles/"+what, nil))
		return w.Body.String()
	}
	for range 2 {
		if got := get("1/0/Stream.vtt"); !strings.Contains(got, "Hello") || asked != 0 {
			t.Fatalf("%q, asked Jellyfin %d times", got, asked)
		}
	}
	if l, _ := filepath.Glob(filepath.Join(dir, "subtitles", "*.gz")); len(l) != 1 {
		t.Error("kept", l)
	}
	for i, what := range []string{"2/0/Stream.vtt", "1/0/Stream.sup", "1/0/Stream.ass"} {
		if got := get(what); got != "from Jellyfin" || asked != i+1 {
			t.Errorf("%s: %q", what, got)
		}
	}
}
