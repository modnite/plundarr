package main

import (
	"bytes"
	"crypto/sha1"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
	"time"
)

// shownAt is when each picture is shown, by a file's own tables.
func shownAt(t *testing.T, raw []byte) (out []int64) {
	t.Helper()
	var moov []byte
	boxes(bytes.NewReader(raw), 0, int64(len(raw)), func(kind string, body, end int64) error {
		if kind == "moov" {
			moov = raw[body:end]
		}
		return nil
	})
	all := span{0, 0, len(moov)}
	table := func(name string) [][2]uint32 {
		l, err := inBox(moov, all, "trak", "mdia", "minf", "stbl", name)
		if err != nil || len(l) == 0 {
			t.Fatal(name, err)
		}
		d := l[0].of(moov)
		var out [][2]uint32
		for i := range int(binary.BigEndian.Uint32(d[4:])) {
			out = append(out, [2]uint32{binary.BigEndian.Uint32(d[8+i*8:]), binary.BigEndian.Uint32(d[12+i*8:])})
		}
		return out
	}
	at := int64(0)
	for _, r := range table("stts") {
		for range r[0] {
			out = append(out, at)
			at += int64(r[1])
		}
	}
	i := 0
	for _, r := range table("ctts") {
		for range r[0] {
			out[i] += int64(r[1])
			i++
		}
	}
	return out
}

// testdata/smooth.mp4 is made by ffmpeg, and choppy.mp4 is the same without its table of display times.
func TestMend(t *testing.T) {
	smooth, _ := os.ReadFile("testdata/smooth.mp4")
	bad, _ := os.ReadFile("testdata/choppy.mp4")
	d := t.TempDir()
	shared, file := filepath.Join(d, "torrent.mp4"), filepath.Join(d, "film.mp4")
	os.WriteFile(shared, bad, 0o640)
	then := time.Now().Add(-time.Hour).Truncate(time.Second)
	os.Chtimes(shared, then, then)
	os.Link(shared, file)
	if did, err := mend(file); !did || err != nil {
		t.Fatal(did, err)
	}
	if raw, _ := os.ReadFile(shared); !bytes.Equal(raw, bad) {
		t.Error("the shared file was changed")
	}
	raw, _ := os.ReadFile(file)
	want, got := shownAt(t, smooth), shownAt(t, raw)
	if len(got) != len(want) || len(got) < 90 {
		t.Fatal(len(got), len(want))
	}
	for i := range got {
		if got[i] != want[i] {
			t.Fatal("picture", i, "is shown at", got[i], "not", want[i])
		}
	}
	if i, _ := os.Stat(file); !i.ModTime().Equal(then) || i.Mode().Perm() != 0o640 {
		t.Error(i.ModTime(), i.Mode())
	}
	if did, err := mend(file); did || err != nil {
		t.Error("again:", did, err)
	}
	good := filepath.Join(d, "good.mp4")
	os.WriteFile(good, smooth, 0o600)
	if did, err := mend(good); did || err != nil {
		t.Error("a good file:", did, err)
	}
	// Broken in any way: it stays as it is, and nothing is left behind.
	for n := 1; n < len(bad); n += 97 {
		one := bytes.Clone(bad)
		one[n] ^= 0xff
		os.WriteFile(good, one, 0o600)
		if did, _ := mend(good); !did {
			if raw, _ := os.ReadFile(good); !bytes.Equal(raw, one) {
				t.Error("changed without being mended:", n)
			}
		}
		os.WriteFile(good, bad[:n], 0o600)
		if did, _ := mend(good); did {
			t.Error("mended a part of a file:", n)
		}
	}
	if l, _ := filepath.Glob(d + "/*" + comingTail); len(l) != 0 {
		t.Error("left behind:", l)
	}
}

func TestMendLibrary(t *testing.T) {
	bad, _ := os.ReadFile("testdata/choppy.mp4")
	a, s := newArrWorld(t)
	d := t.TempDir()
	s.library, s.times = newLibrary(d), newTimes(d)
	s.engines = []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: a.URL, Key: "k"}, {ID: "sonarr", Name: "Sonarr", API: "v3", URL: a.URL, Key: "k"}}
	file := filepath.Join(d, "x.mp4")
	os.WriteFile(file, bad, 0o600)
	then := time.Now().Add(-time.Hour)
	os.Chtimes(file, then, then)
	s.library.shelf["radarr"] = &shelf{Titles: map[int]json.RawMessage{1: toRaw(map[string]any{"id": 1, "movieFile": map[string]any{"path": file}})}}
	s.mendLibrary(t.Context())
	if raw, _ := os.ReadFile(file); !bytes.Equal(raw, bad) {
		t.Error("it began before it knew the whole library")
	}
	s.library.shelf["sonarr"] = &shelf{}
	s.mendLibrary(t.Context())
	raw, _ := os.ReadFile(file)
	if len(raw) <= len(bad) {
		t.Error("it wasn't mended")
	}
	if !a.did(`POST command  {"movieId":1,"name":"RescanMovie"}`) {
		t.Error("Radarr wasn't told")
	}
	if n := newTimes(d); len(n.done) != 1 || n.done[file] == "" {
		t.Error("not kept:", n.done)
	}
}

// A torrent that is on its way can't be watched when it would stutter.
func TestGrowingChoppy(t *testing.T) {
	for name, want := range map[string]string{"choppy": "waiting", "smooth": "ready"} {
		raw, _ := os.ReadFile("testdata/" + name + ".mp4")
		p := filepath.Join(t.TempDir(), "a.mp4")
		os.WriteFile(p, raw, 0o600)
		h := sha1.Sum(raw)
		g := &growing{file: qbFile{Name: "a.mp4", Size: int64(len(raw)), Pieces: []int64{0, 0}}, piece: int64(len(raw)), sums: []string{hex.EncodeToString(h[:])}, good: map[int64]bool{}, seen: map[int64]time.Time{}, states: []int{2}, paths: []string{p}}
		it := &arrivingItem{Size: int64(len(raw)), Progress: 0.5, Speed: 1 << 20}
		if got := arrivingState(it, g); got != want {
			t.Error(name, got)
		}
		g.states[0], g.good, g.times = 1, map[int64]bool{}, false
		if bad, sure := g.choppy(); bad || sure {
			t.Error(name, "is known before it is there")
		}
	}
}
