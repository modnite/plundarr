package main

import (
	"cmp"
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

const heatID = "0123456789abcdef0123456789abcdef"

// smallWorld is a Radarr with one film in the old format, a Jellyfin and a compressor.
type smallWorld struct {
	*httptest.Server
	mu       sync.Mutex
	root     string
	film     string
	watching string // Jellyfin's sessions
	st       []squeezeState
	goes     []int
	jobs     []squeezeJob
	dropped  []string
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
			var in squeezeTick
			json.Unmarshal(raw, &in)
			x.goes = append(x.goes, in.Files)
			x.dropped = append(x.dropped, in.Drop...)
			x.st = slices.DeleteFunc(x.st, func(st squeezeState) bool { return slices.Contains(in.Drop, st.File) })
			json.NewEncoder(w).Encode(x.st)
		case "/job":
			var j squeezeJob
			json.Unmarshal(raw, &j)
			x.jobs = append(x.jobs, j)
			i, _ := os.Stat(j.File)
			x.st = append(x.st, squeezeState{File: j.File, Stamp: stampOf(i), Stage: "trying"})
		case "/Sessions":
			io.WriteString(w, cmp.Or(x.watching, `[{}]`))
		case "/Items":
			json.NewEncoder(w).Encode(map[string]any{"Items": []map[string]string{{"Id": "other", "Path": "/other"}, {"Id": heatID, "Path": x.film}}})
		case "/Items/" + heatID + "/Refresh":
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
	for i := range x.st {
		if x.st[i].File == x.film {
			x.st[i].Result = &r
		}
	}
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

// converted is a film that Jellyfin converts, in percent of an hour.
func converted(at, ready float64, more string) string {
	return fmt.Sprintf(`[{"NowPlayingItem":{"Id":"a","Path":"/other","RunTimeTicks":36000000000},"PlayState":{"PositionTicks":%.0f%s},"TranscodingInfo":{"CompletionPercentage":%.2f}}]`, at*36e7, more, ready)
}

func TestGoesOnWhileSomeoneWatches(t *testing.T) {
	x, s := newSmallWorld(t)
	ctx, set := context.Background(), s.compressSettings()
	c := s.smaller
	x.watching = `[{"NowPlayingItem":{"Id":"a","Path":"/other","RunTimeTicks":36000000000},"PlayState":{}}]`
	if s.compressStep(ctx, set); len(x.jobs) != 1 || x.goes[0] != compressFiles {
		t.Fatal("a film that is played as it is holds it up", x.goes)
	}
	// An hour in percent: one is 36 seconds.
	for _, w := range []struct {
		watching string
		files    int
	}{
		{converted(50, 50.1, ""), 0}, {converted(50, 51, ""), 1}, {converted(50, 60, ""), compressFiles}, {converted(99, 100, ""), compressFiles},
		{converted(50, 50.1, `,"IsPaused":true`), 0},
		{strings.Replace(converted(50, 50.1, `,"IsPaused":true`), `[{`, `[{"LastPausedDate":"2026-01-01T00:00:00Z",`, 1), compressFiles},
		{strings.Replace(converted(50, 50.1, ""), `"TranscodingInfo":{`, `"TranscodingInfo":{"IsVideoDirect":true,`, 1), compressFiles},
		{`[{"NowPlayingItem":{"RunTimeTicks":36000000000},"TranscodingInfo":{}}]`, 1}, {"nonsense", 1},
	} {
		x.watching = w.watching
		if n, _ := s.compressRoomFor(ctx); n != w.files {
			t.Errorf("%s: %d files", w.watching, n)
		}
	}
	x.watching = ""
	// A start and a skip of a converted film make room at once, going on with it doesn't.
	open := func(p string) bool {
		c.opened = time.Time{}
		s.withCompress(s.engine("jellyfin"), http.NotFoundHandler()).ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("GET", "/jellyfin"+p, nil))
		n, _ := s.compressRoomFor(ctx)
		return n == 0
	}
	hls := "/videos/01234567-89ab-cdef-0123-456789abcdef/hls1/main/%d.mp4?PlaySessionId=p"
	for _, w := range []struct {
		p    string
		room bool
	}{
		{fmt.Sprintf(hls, 0), true}, {fmt.Sprintf(hls, 1), false}, {fmt.Sprintf(hls, 2), false}, {fmt.Sprintf(hls, 90), true}, {fmt.Sprintf(hls, 91), false}, {fmt.Sprintf(hls, 10), true},
		{"/Videos/" + heatID + "/stream.mkv?static=true", false}, {"/Videos/" + heatID + "/stream?container=ts", true}, {"/Items/" + heatID + "/Images/Primary", false},
	} {
		if open(w.p) != w.room {
			t.Error("room or not:", w.p)
		}
	}
	// Another job on the server gets some room, until it is forgotten.
	c.opened = time.Time{}
	hold := filepath.Join(c.dir, "hold")
	os.MkdirAll(c.dir, 0o700)
	os.WriteFile(hold, nil, 0o600)
	if n, _ := s.compressRoomFor(ctx); n != 1 {
		t.Error("another job gets no room")
	}
	old := time.Now().Add(-2 * compressHold)
	os.Chtimes(hold, old, old)
	if n, _ := s.compressRoomFor(ctx); n != compressFiles {
		t.Error("it makes room for a job that is long gone")
	}
}

func TestNotReplacedWhileInUse(t *testing.T) {
	x, s := newSmallWorld(t)
	ctx, set := context.Background(), s.compressSettings()
	s.compressStep(ctx, set)
	x.finish(shrunk{OK: true, Was: 17, Now: 5, Score: 96}, "small")
	x.watching = fmt.Sprintf(`[{"NowPlayingItem":{"Id":"a","Path":%q}}]`, x.film)
	if s.compressStep(ctx, set); content(t, x.film) != "the original film" || len(x.dropped) != 0 {
		t.Fatal("a film changes while it is played")
	}
	x.watching = ""
	// A download isn't in Jellyfin's list.
	s.withCompress(s.engine("jellyfin"), http.HandlerFunc(func(http.ResponseWriter, *http.Request) {
		if s.compressStep(ctx, set); content(t, x.film) != "the original film" {
			t.Error("a film changes while it is downloaded")
		}
	})).ServeHTTP(httptest.NewRecorder(), httptest.NewRequest("GET", "/jellyfin/Items/"+heatID+"/Download", nil))
	if s.compressStep(ctx, set); content(t, x.film) != "the original film" {
		t.Error("a film changes right after someone read from it")
	}
	s.smaller.used[heatID].at = time.Now().Add(-2 * compressUsed)
	if s.compressStep(ctx, set); content(t, x.film) != "small" || len(x.dropped) != 1 {
		t.Error("it never gets its place", x.dropped)
	}
}

func TestSeveralAtOnce(t *testing.T) {
	x, s := newSmallWorld(t)
	ctx, set := context.Background(), s.compressSettings()
	h := x.shelf("x264", 17e9/8, "1:00:00")
	for i := range 5 {
		f := filepath.Join(x.root, fmt.Sprintf("film %d.mkv", i))
		os.WriteFile(f, []byte("another film"), 0o644)
		h.Titles[10+i] = json.RawMessage(strings.Replace(string(h.Titles[4]), x.film, f, 1))
	}
	s.library.shelf["radarr"] = h
	s.smaller.left = s.due()
	s.compressStep(ctx, set)
	s.compressStep(ctx, set)
	if len(x.jobs) != compressFiles || len(s.smaller.jobs) != compressFiles || len(s.smaller.left) != 6-compressFiles {
		t.Fatal(len(x.jobs), "files at once")
	}
	// Plundarr is started again: the work isn't lost.
	s.smaller.jobs = nil
	s.smaller.left = s.due()
	if s.compressStep(ctx, set); len(x.dropped) != 0 || len(x.jobs) != compressFiles || len(s.smaller.jobs) != compressFiles {
		t.Error("work is thrown away", x.dropped, len(x.jobs))
	}
	x.finish(shrunk{OK: true, Was: 17, Now: 5, Score: 96}, "small")
	if !s.compressStep(ctx, set) || content(t, x.film) != "small" || len(x.dropped) != 1 || len(x.st) != compressFiles-1 {
		t.Error("one that is done isn't taken in", x.dropped)
	}
	if s.smaller.left = s.due(); len(s.smaller.left) != 6-compressFiles {
		t.Error("files that are being worked on are due again", len(s.smaller.left))
	}
	if s.compressStep(ctx, set); len(x.jobs) != compressFiles+1 {
		t.Error("the next one doesn't start", len(x.jobs))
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
	if s.compressStep(ctx, Compress{}); len(x.jobs) != 0 || x.goes[0] != 0 {
		t.Fatal("it works while it is off")
	}
	s.compressStep(ctx, s.compressSettings())
	if s.compressStep(ctx, Compress{}); len(x.dropped) != 1 {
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
	c := &squeezing{compressor: &compressor{}}
	c.jobs = []*squeezing{c}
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
	tick := func(yes int) {
		c.mu.Lock()
		c.files, c.heard = yes, time.Now()
		c.holdAll()
		c.mu.Unlock()
	}
	ctx, stop := context.WithCancel(context.Background())
	over := make(chan error, 1)
	go func() { over <- c.run(ctx, nil, "sleep", "30") }()
	time.Sleep(50 * time.Millisecond)
	if state() != "" {
		t.Fatal("it starts without leave")
	}
	tick(1)
	want("S")
	tick(0)
	want("T")
	tick(1)
	want("S")
	c.mu.Lock() // Plundarr isn't heard from any more
	c.heard = time.Now().Add(-2 * leash)
	c.holdAll()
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

func TestNextQuality(t *testing.T) {
	for _, x := range []struct {
		q          int
		score, low float64
		next       int
	}{{22, 93.3, 90, 19}, {22, 95.1, 90, 22}, {20, 94.9, 91, 19}, {22, 97, 93, 24}, {22, 97, 88.1, 22}, {22, 96, 86, 19}} {
		if n := nextQuality(x.q, x.score, x.low); n != x.next {
			t.Errorf("%v: %d", x, n)
		}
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
	if ask("wrong", "POST", "/tick", `{}`) != 401 || ask("right", "POST", "/tick", `{"files":1}`) != 200 {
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
