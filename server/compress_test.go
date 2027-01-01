package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

// smallWorld is a Radarr with one film in the old format, a Jellyfin and a compressor.
type smallWorld struct {
	*httptest.Server
	mu       sync.Mutex
	root     string
	film     string
	watching bool
	paused   time.Duration // for how long the film stands still
	st       squeezeState
	goes     []bool
	jobs     []squeezeJob
	stopped  int
	told     []string
}

func newSmallWorld(t *testing.T) (*smallWorld, *Server) {
	was := roomAt
	roomAt = func(string) int64 { return 1 << 40 }
	t.Cleanup(func() { roomAt = was })
	x := &smallWorld{root: t.TempDir()}
	x.film = filepath.Join(x.root, "Heat (1995)", "Heat (1995).mkv")
	os.MkdirAll(filepath.Dir(x.film), 0o755)
	os.WriteFile(x.film, []byte("the original film"), 0o644)
	x.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		x.mu.Lock()
		defer x.mu.Unlock()
		raw, _ := io.ReadAll(r.Body)
		switch r.URL.Path {
		case "/tick":
			if r.Header.Get("X-Api-Key") == "" {
				t.Error("the compressor is asked without a key")
			}
			var in struct{ Go bool }
			json.Unmarshal(raw, &in)
			x.goes = append(x.goes, in.Go)
			json.NewEncoder(w).Encode(x.st)
		case "/job":
			if r.Method == "DELETE" {
				x.stopped++
				x.st = squeezeState{}
				return
			}
			var j squeezeJob
			json.Unmarshal(raw, &j)
			x.jobs = append(x.jobs, j)
			x.st = squeezeState{Busy: true, File: j.File, Stage: "trying"}
		case "/Sessions":
			if x.watching && x.paused > 0 {
				fmt.Fprintf(w, `[{"NowPlayingItem":{"Id":"a"},"PlayState":{"IsPaused":true},"LastPausedDate":%q}]`, time.Now().Add(-x.paused).UTC().Format("2006-01-02T15:04:05.0000000Z"))
				return
			}
			if x.watching {
				io.WriteString(w, `[{"NowPlayingItem":{"Id":"a","Path":"/other"}}]`)
				return
			}
			io.WriteString(w, `[{}]`)
		case "/Items":
			json.NewEncoder(w).Encode(map[string]any{"Items": []map[string]string{{"Id": "other", "Path": "/other"}, {"Id": "heat", "Path": x.film}}})
		case "/Items/heat/Refresh":
			x.told = append(x.told, r.URL.RawQuery)
			w.WriteHeader(http.StatusNoContent)
		case "/api/v3/command":
			x.told = append(x.told, string(raw))
			io.WriteString(w, `{}`)
		default:
			io.WriteString(w, `[]`)
		}
	}))
	t.Cleanup(x.Close)
	t.Setenv("PLUNDARR_COMPRESSOR_URL", x.URL)
	store, err := OpenStore(filepath.Join(x.root, "p.json"))
	if err != nil {
		t.Fatal(err)
	}
	store.Change(func(d *data) { d.JellyfinKey = "k"; d.Compress = &Compress{On: true, Keep: 7} })
	s, err := NewServer(store, []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: x.URL, Key: realKey}, {ID: "jellyfin", Name: "Jellyfin", URL: x.URL}})
	if err != nil {
		t.Fatal(err)
	}
	s.library.shelf["radarr"] = x.shelf("x264", 17e9/8, "1:00:00")
	s.smaller.left = s.due()
	return x, s
}

func (x *smallWorld) shelf(codec string, size float64, long string) *shelf {
	f := fmt.Sprintf(`{"title":"Heat","movieFile":{"path":%q,"size":%.0f,"dateAdded":"2026-01-01T00:00:00Z","mediaInfo":{"videoCodec":%q,"runTime":%q}}}`, x.film, size, codec, long)
	return &shelf{Titles: map[int]json.RawMessage{4: json.RawMessage(f)}}
}

// finish is the compressor being done.
func (x *smallWorld) finish(r shrunk, small string) {
	x.mu.Lock()
	defer x.mu.Unlock()
	if small != "" {
		os.WriteFile(x.film+smallTail, []byte(small), 0o600)
	}
	x.st = squeezeState{File: x.film, Result: &r}
}

func content(t *testing.T, file string) string {
	t.Helper()
	raw, err := os.ReadFile(file)
	if err != nil {
		return "nothing"
	}
	return string(raw)
}

func TestWhichFilesGetSmaller(t *testing.T) {
	x, s := newSmallWorld(t)
	for _, c := range []struct {
		codec, long string
		size        float64
		n           int
	}{{"x264", "2:00:00", 4e9, 1}, {"h264", "42:10", 2e9, 1}, {"AVC", "2:00:00", 4e9, 1}, {"x265", "2:00:00", 9e9, 0}, {"AV1", "2:00:00", 9e9, 0}, {"x264", "2:00:00", 0.9e9, 0}, {"x264", "", 4e9, 0}} {
		s.library.shelf["radarr"] = x.shelf(c.codec, c.size, c.long)
		if n := len(s.due()); n != c.n {
			t.Errorf("%v: %d files", c, n)
		}
	}
	s.store.Change(func(d *data) { d.Compress.Also = true })
	if s.library.shelf["radarr"] = x.shelf("x265", 5e9, "2:00:00"); len(s.due()) != 1 {
		t.Error("a big HEVC file is left out")
	}
	if s.library.shelf["radarr"] = x.shelf("x265", 3e9, "2:00:00"); len(s.due()) != 0 {
		t.Error("a small HEVC file is taken")
	}
	young := x.shelf("x264", 4e9, "2:00:00")
	young.Titles[4] = json.RawMessage(strings.Replace(string(young.Titles[4]), "2026-01-01T00:00:00Z", time.Now().UTC().Format(time.RFC3339), 1))
	if s.library.shelf["radarr"] = young; len(s.due()) != 0 {
		t.Error("a new download isn't left alone")
	}
}

func TestSmallerFileTakesThePlace(t *testing.T) {
	x, s := newSmallWorld(t)
	ctx, set := context.Background(), s.compressSettings()
	before, _ := os.Stat(x.film)
	s.compressStep(ctx, set)
	if len(x.jobs) != 1 || x.jobs[0].File != x.film || x.jobs[0].Out != x.film+smallTail {
		t.Fatal(x.jobs)
	}
	s.compressStep(ctx, set) // still busy
	if len(x.jobs) != 1 || content(t, x.film) != "the original film" {
		t.Fatal("it doesn't wait")
	}
	x.finish(shrunk{OK: true, Was: 17, Now: 5, Score: 96}, "small")
	s.compressStep(ctx, set)
	after, _ := os.Stat(x.film)
	if content(t, x.film) != "small" || after.Mode() != before.Mode() || !after.ModTime().Equal(before.ModTime()) {
		t.Error("the smaller file isn't in its place", after.Mode())
	}
	kept := filepath.Join(filepath.Dir(x.film), originals, filepath.Base(x.film))
	if content(t, kept) != "the original film" {
		t.Error("the original isn't kept")
	}
	if len(x.told) != 2 || !strings.Contains(x.told[0], "metadataRefreshMode=FullRefresh") || !strings.Contains(x.told[1], "RescanMovie") {
		t.Error(x.told)
	}
	if n := len(s.due()); n != 0 {
		t.Error("it is done again")
	}
	// It is remembered after a restart, and the original goes in time.
	c := newCompress(x.root)
	if c.files[x.film] == nil || !c.files[x.film].OK {
		t.Fatal("it isn't remembered")
	}
	s.dropOriginals(time.Now().Add(6 * 24 * time.Hour))
	if content(t, kept) != "the original film" {
		t.Error("the original went too early")
	}
	s.dropOriginals(time.Now().Add(8 * 24 * time.Hour))
	if _, err := os.Stat(filepath.Dir(kept)); err == nil {
		t.Error("the original is still there")
	}
	if content(t, x.film) != "small" {
		t.Error("the film went with it")
	}
}

func TestOriginalPutBack(t *testing.T) {
	x, s := newSmallWorld(t)
	ctx, set := context.Background(), s.compressSettings()
	s.compressStep(ctx, set)
	x.finish(shrunk{OK: true, Was: 17, Now: 5}, "small")
	s.compressStep(ctx, set)
	if err := s.putBack(ctx, x.film); err != nil || content(t, x.film) != "the original film" {
		t.Fatal(err)
	}
	if len(s.due()) != 0 {
		t.Error("what was put back is made smaller again")
	}
	if s.putBack(ctx, x.film) == nil {
		t.Error("it can be put back twice")
	}
}

func TestStandsStillWhileSomeoneWatches(t *testing.T) {
	x, s := newSmallWorld(t)
	ctx, set := context.Background(), s.compressSettings()
	x.watching = true
	s.compressStep(ctx, set)
	if len(x.jobs) != 0 || x.goes[0] {
		t.Fatal("it starts while someone watches")
	}
	x.watching = false
	s.compressStep(ctx, set)
	if x.goes[1] {
		t.Error("it goes on right after someone watched")
	}
	s.smaller.seen = time.Now().Add(-2 * compressCalm)
	s.compressStep(ctx, set)
	if len(x.jobs) != 1 || !x.goes[2] {
		t.Fatal("it doesn't go on")
	}
	// Opening a film through Plundarr counts at once.
	s.withCompress(s.engine("jellyfin"), http.NotFoundHandler()).ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("POST", "/jellyfin/Items/abc/PlaybackInfo?userId=1", nil))
	select {
	case <-s.smaller.wake:
	default:
		t.Error("nobody is told")
	}
	if s.compressStep(ctx, set); x.goes[3] {
		t.Error("it goes on while a film is opened")
	}
	s.smaller.seen = time.Time{}
	s.withCompress(s.engine("jellyfin"), http.NotFoundHandler()).ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("GET", "/jellyfin/Items/abc/Images/Primary", nil))
	if !s.smaller.seen.IsZero() {
		t.Error("a poster counts as watching")
	}
	// A film that was paused a moment ago counts, one that has stood still for long doesn't.
	x.watching, x.paused = true, time.Minute
	if s.compressWaits(ctx) == "" {
		t.Error("it doesn't wait for a paused film")
	}
	x.paused, s.smaller.seen = 2*compressStill, time.Time{}
	if why := s.compressWaits(ctx); why != "" {
		t.Error("it waits for a film nobody watches any more: ", why)
	}
	x.watching = false
	// Unpacking a download too.
	s.steps.Store("A", "unpacking")
	if s.compressWaits(ctx) == "" {
		t.Error("it doesn't wait for a download")
	}
	s.steps.Delete("A")
	// And another job on the server, until that is forgotten.
	hold := filepath.Join(s.smaller.dir, "hold")
	os.MkdirAll(s.smaller.dir, 0o700)
	os.WriteFile(hold, nil, 0o600)
	s.smaller.seen = time.Time{}
	if s.compressWaits(ctx) == "" {
		t.Error("it doesn't wait for another job")
	}
	old := time.Now().Add(-2 * compressHold)
	os.Chtimes(hold, old, old)
	if why := s.compressWaits(ctx); why != "" {
		t.Error("it waits for a job that is long gone: ", why)
	}
}

func TestCompressLeavesAlone(t *testing.T) {
	x, s := newSmallWorld(t)
	ctx, set := context.Background(), s.compressSettings()
	os.Link(x.film, x.film+".torrent")
	if s.compressStep(ctx, set); len(x.jobs) != 0 {
		t.Fatal("a file that is still shared is made smaller")
	}
	if s.smaller.left = s.due(); len(s.smaller.left) != 0 || s.smaller.shared != 1 {
		t.Error("it isn't counted as shared")
	}
	os.Remove(x.film + ".torrent")
	s.smaller.left = s.due()
	s.compressStep(ctx, set)
	// Changed while it was busy.
	os.WriteFile(x.film, []byte("a better original film"), 0o644)
	x.finish(shrunk{OK: true, Was: 17, Now: 5}, "small")
	s.compressStep(ctx, set)
	if content(t, x.film) != "a better original film" {
		t.Error("a newer file was lost")
	}
	if _, err := os.Stat(x.film + smallTail); err == nil {
		t.Error("the smaller copy is still there")
	}
	// Not worth it: remembered, and not tried again.
	x.st = squeezeState{}
	s.smaller.left = s.due()
	s.compressStep(ctx, set)
	x.finish(shrunk{Skip: true, Why: "It wouldn't get much smaller."}, "")
	s.compressStep(ctx, set)
	if m := s.smaller.files[x.film]; m == nil || m.OK || m.Failed != 0 || len(s.due()) != 0 {
		t.Error(m)
	}
}

func TestCompressSkips(t *testing.T) {
	_, s := newSmallWorld(t)
	l := s.due()
	if len(l) == 0 {
		t.Fatal("nothing to do")
	}
	id := fmt.Sprintf("%s/%d", l[0].engine.ID, l[0].title)
	w := httptest.NewRecorder()
	s.saveCompress(w, httptest.NewRequest("PUT", "/plundarr/v1/compress", strings.NewReader(`{"skip":["`+id+`"]}`)), nil)
	for _, c := range s.due() {
		if c.engine.ID == l[0].engine.ID && c.title == l[0].title {
			t.Error("a skipped title is still due", w.Code, w.Body)
		}
	}
	if set := s.compressSettings(); !set.On || set.Keep != compressKeep || len(set.Skip) != 1 {
		t.Error("the rest of the settings changed", set)
	}
}

func TestCompressTurnedOff(t *testing.T) {
	x, s := newSmallWorld(t)
	ctx := context.Background()
	if s.compressStep(ctx, Compress{}); len(x.jobs) != 0 || x.goes[0] {
		t.Fatal("it works while it is off")
	}
	s.compressStep(ctx, s.compressSettings())
	if s.compressStep(ctx, Compress{}); x.stopped != 1 {
		t.Error("it isn't stopped")
	}
	fresh, _ := OpenStore(filepath.Join(t.TempDir(), "p.json"))
	s.store = fresh
	if c := s.compressSettings(); c.On || c.Keep != compressKeep {
		t.Error("it is on by itself", c)
	}
}

// ---- the compressor itself

func TestCompressorStandsStill(t *testing.T) {
	c := &compressor{key: func() string { return "k" }}
	state := func() string {
		c.mu.Lock()
		defer c.mu.Unlock()
		if c.cmd == nil {
			return ""
		}
		raw, _ := os.ReadFile(fmt.Sprintf("/proc/%d/stat", c.cmd.Process.Pid))
		f := strings.Fields(string(raw))
		if len(f) < 3 {
			return ""
		}
		return f[2]
	}
	want := func(s string) {
		t.Helper()
		for range 100 {
			if state() == s {
				return
			}
			time.Sleep(10 * time.Millisecond)
		}
		t.Fatalf("the program is %q instead of %q", state(), s)
	}
	tick := func(yes bool) {
		c.mu.Lock()
		c.may, c.heard = yes, time.Now()
		c.hold()
		c.mu.Unlock()
	}
	ctx, stop := context.WithCancel(context.Background())
	over := make(chan error, 1)
	go func() { over <- c.run(ctx, nil, "sleep", "30") }()
	time.Sleep(50 * time.Millisecond)
	if state() != "" {
		t.Fatal("it starts without leave")
	}
	tick(true)
	want("S")
	tick(false)
	want("T")
	tick(true)
	want("S")
	c.mu.Lock() // Plundarr isn't heard from any more
	c.heard = time.Now().Add(-2 * leash)
	c.hold()
	c.mu.Unlock()
	want("T")
	stop()
	select {
	case err := <-over:
		if err == nil {
			t.Error("it says that it finished")
		}
	case <-time.After(5 * time.Second):
		t.Fatal("it can't be stopped while it stands still")
	}
}

func TestCompressorAsksForItsKey(t *testing.T) {
	c := &compressor{key: func() string { return "right" }}
	ask := func(key, method, p, body string) int {
		r, w := httptest.NewRequest(method, p, strings.NewReader(body)), httptest.NewRecorder()
		r.Header.Set("X-Api-Key", key)
		c.ServeHTTP(w, r)
		return w.Code
	}
	if ask("wrong", "POST", "/tick", `{}`) != 401 || ask("right", "POST", "/tick", `{"go":true}`) != 200 {
		t.Error("the key doesn't matter")
	}
	if ask("right", "POST", "/job", `{"file":"/data/a.mkv","out":"/data/b.mkv"}`) != 400 {
		t.Error("it writes over any file")
	}
	c.key = func() string { return "" }
	if ask("", "POST", "/tick", `{}`) != 401 {
		t.Error("no key opens it")
	}
}

func TestCompressorChecks(t *testing.T) {
	film := func() map[int]*packets {
		return map[int]*packets{0: {N: 100, Bytes: 900, Sum: 5000, First: 0, Last: 100}, 1: {N: 50, Bytes: 80, Sum: 2500, First: 0, Last: 99}}
	}
	for name, change := range map[string]func(m map[int]*packets){
		"a picture less":  func(m map[int]*packets) { m[0].N-- },
		"sound changed":   func(m map[int]*packets) { m[1].Bytes++ },
		"sound is late":   func(m map[int]*packets) { m[1].First, m[1].Last, m[1].Sum = 0.1, 99.1, 2505 },
		"pictures moved":  func(m map[int]*packets) { m[0].Sum += 2 },
		"no sound at all": func(m map[int]*packets) { delete(m, 1) },
	} {
		m := film()
		if change(m); samePackets(film(), m, 0) == nil {
			t.Error("not noticed:", name)
		}
	}
	m := film()
	m[0].Bytes = 300
	if err := samePackets(film(), m, 0); err != nil {
		t.Error(err)
	}
	h := `{"streams":[{"index":0,"codec_name":%q,"codec_type":"video","pix_fmt":"yuv420p","width":1920,"height":800,"avg_frame_rate":"24000/1001","color_transfer":%q},{"index":1,"codec_name":"ac3","codec_type":"audio","channels":6,"tags":{"language":"eng","title":%q}}],"chapters":[{"start_time":"0"}],"format":{"duration":"5400.0","format_name":"matroska,webm"}}`
	read := func(codec, transfer, title string) *contents {
		var v contents
		if err := json.Unmarshal([]byte(fmt.Sprintf(h, codec, transfer, title)), &v); err != nil {
			t.Fatal(err)
		}
		return &v
	}
	was := read("h264", "bt709", "Surround")
	if why := was.leave(false); why != "" {
		t.Error(why)
	}
	if read("hevc", "bt709", "").leave(false) == "" || read("h264", "smpte2084", "").leave(true) == "" || read("av1", "bt709", "").leave(true) == "" {
		t.Error("it takes what it should leave")
	}
	if err := sameContents(was, read("hevc", "bt709", "Surround")); err != nil {
		t.Error(err)
	}
	if sameContents(was, read("hevc", "bt709", "")) == nil || sameContents(was, read("hevc", "bt2020", "Surround")) == nil || sameContents(was, read("h264", "bt709", "Surround")) == nil {
		t.Error("a difference isn't noticed")
	}
	// mp4 keeps the chapters in a track as well, and makes that anew.
	names := track{Index: 2, Kind: "data", Codec: "bin_data", Tag: "text"}
	small := read("hevc", "bt709", "Surround")
	small.Streams = append(small.Streams, names)
	if err := sameContents(was, small); err != nil {
		t.Error(err)
	}
	if strings.Contains(strings.Join(wholeArgs(was, "a", "b", 22), " "), "-map -0:") {
		t.Error("it leaves out a track")
	}
	was.Streams = append(was.Streams, names)
	// And a cover comes last in the copy.
	cover := track{Index: 2, Kind: "video", Codec: "mjpeg", Disposition: map[string]int{"attached_pic": 1}}
	old, anew := *was, *small
	old.Streams = append(slices.Clone(old.Streams[:2]), cover, names)
	anew.Streams = append(slices.Clone(anew.Streams), cover)
	if err := sameContents(&old, &anew); err != nil {
		t.Error(err)
	}
	if !strings.Contains(strings.Join(wholeArgs(was, "a", "b", 22), " "), "-map -0:2 ") {
		t.Error("the chapters come twice")
	}
	if s, l := sumUp([]float64{100, 90, 80, 90}); s != 90 || l != 80 {
		t.Error(s, l)
	}
}
