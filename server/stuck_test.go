package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// stuckWorld is a Radarr or Sonarr with one download that waits for someone, and a qBittorrent.
type stuckWorld struct {
	*httptest.Server
	mu      sync.Mutex
	queue   []map[string]any
	grabbed []map[string]any
	files   string // what manualimport says
	torrent string // what qBittorrent holds
	info    string
	movie   string // "" when it is gone
	eps     string
	works   bool // its import does what it says
	calls   []string
}

func (w *stuckWorld) did(what string) (n int) {
	w.mu.Lock()
	defer w.mu.Unlock()
	for _, c := range w.calls {
		if strings.HasPrefix(c, what) {
			n++
		}
	}
	return n
}

func newStuckWorld(t *testing.T, engine string) (*stuckWorld, *Server, *Engine) {
	w := &stuckWorld{works: true, files: `[]`, movie: `{"id":4,"title":"Plan 9","year":1957,"runtime":80,"hasFile":false}`, torrent: `[{"name":"a.mkv","size":9}]`,
		info: `[{"hash":"aa","category":"arr","progress":1,"state":"stalledUP"}]`, eps: `[{"id":1,"seasonNumber":1,"hasFile":false,"monitored":true,"runtime":40},{"id":2,"seasonNumber":1,"hasFile":false,"monitored":true,"runtime":40}]`}
	w.Server = httptest.NewServer(http.HandlerFunc(func(o http.ResponseWriter, r *http.Request) {
		w.mu.Lock()
		defer w.mu.Unlock()
		body, _ := io.ReadAll(r.Body)
		p := strings.TrimPrefix(r.URL.Path, "/api/v3/")
		if r.Method != "GET" {
			w.calls = append(w.calls, r.Method+" "+p+"?"+r.URL.RawQuery+" "+string(body))
		}
		page := func(l []map[string]any) { json.NewEncoder(o).Encode(map[string]any{"records": l}) }
		switch {
		case p == "queue":
			page(w.queue)
		case p == "history":
			page(w.grabbed)
		case p == "manualimport":
			io.WriteString(o, w.files)
		case p == "movie/4" && w.movie != "":
			io.WriteString(o, w.movie)
		case p == "movie/4":
			o.WriteHeader(404)
		case p == "series/3":
			io.WriteString(o, `{"id":3,"runtime":40}`)
		case p == "episode":
			io.WriteString(o, w.eps)
		case p == "command":
			if strings.Contains(string(body), "ManualImport") && w.works {
				w.movie = strings.Replace(w.movie, `"hasFile":false`, `"hasFile":true`, 1)
				var c struct {
					Files []struct {
						IDs []int `json:"episodeIds"`
					} `json:"files"`
				}
				json.Unmarshal(body, &c)
				for _, f := range c.Files {
					for _, id := range f.IDs {
						w.eps = strings.Replace(w.eps, fmt.Sprintf(`"id":%d,"seasonNumber":1,"hasFile":false`, id), fmt.Sprintf(`"id":%d,"seasonNumber":1,"hasFile":true`, id), 1)
					}
				}
			}
			io.WriteString(o, `{"id":7,"status":"completed"}`)
		case p == "/api/v2/torrents/files":
			io.WriteString(o, w.torrent)
		case p == "/api/v2/torrents/info":
			io.WriteString(o, w.info)
		case strings.HasPrefix(p, "queue/"):
			io.WriteString(o, `{}`)
		default:
			io.WriteString(o, `[]`)
		}
	}))
	t.Cleanup(w.Close)
	t.Setenv("PLUNDARR_CONFIG", filepath.Join(t.TempDir(), "config"))
	store, err := OpenStore(filepath.Join(t.TempDir(), "p.json"))
	if err != nil {
		t.Fatal(err)
	}
	e := &Engine{ID: engine, Name: strings.ToUpper(engine[:1]) + engine[1:], API: "v3", URL: w.URL, Key: realKey}
	s, err := NewServer(store, []*Engine{e})
	if err != nil {
		t.Fatal(err)
	}
	s.ledger = newLedger(t.TempDir())
	store.Change(func(d *data) { d.Torrents = &TorrentClient{URL: w.URL, Key: "k"} })
	stuckPoll = time.Millisecond
	return w, s, e
}

// wait puts a finished download in the queue that has been waiting for a while.
func (w *stuckWorld) wait(s *Server, e *Engine, kind, name string, eps []int, how string, reasons ...string) {
	w.queue, w.grabbed = nil, nil
	for n := range max(1, len(eps)) {
		q := map[string]any{"id": 10 + n, "downloadId": "AA", "title": name, "protocol": kind, "status": "completed", "trackedDownloadState": "importBlocked", "trackedDownloadStatus": "warning",
			"statusMessages": []any{map[string]any{"title": name, "messages": reasons}}}
		h := map[string]any{"eventType": "grabbed", "quality": map[string]any{"quality": map[string]any{"id": 7, "name": "Bluray-1080p"}}, "languages": []any{map[string]any{"id": 1}}, "data": map[string]any{"releaseSource": how}}
		if eps != nil {
			q["seriesId"], q["episodeId"], q["seasonNumber"] = 3, eps[n], 1
			h["seriesId"], h["episodeId"] = 3, eps[n]
		} else {
			q["movieId"], h["movieId"] = 4, 4
		}
		w.queue = append(w.queue, q)
		if how != "" {
			w.grabbed = append(w.grabbed, h)
		}
	}
	s.stuck.since[e.ID+" AA"] = time.Now().Add(-10 * time.Minute)
}

func video(t *testing.T, name string, minutes float64) string {
	f := filepath.Join(t.TempDir(), name)
	os.WriteFile(f, []byte(testMatroska(1920, 1080, minutes*60, false, "eng")), 0o644)
	return f
}

func settle(t *testing.T, s *Server, e *Engine) {
	t.Helper()
	if err := s.unstick(context.Background(), e); err != nil {
		t.Fatal(err)
	}
}

const refusedCall = "DELETE queue/10?removeFromClient=true&blocklist=true&skipRedownload="

func TestStuckFilm(t *testing.T) {
	for _, c := range []struct {
		what, name, file string
		minutes          float64
		how, kind        string
		rejected, movie  string
		reason           string
		want             string
	}{
		{"matched by its number", "Plan.Nine.1957.1080p.BluRay-GRP", "a.mkv", 79, "Search", "usenet", `[]`, "", "Found matching movie via grab history, but release was matched to movie by ID. Manual Import required.", "POST command? {"},
		{"a sample of its own", "Plan.Nine.1957.1080p.BluRay-GRP", "a.mkv", 2, "Search", "usenet", `[]`, "", "matched to movie by ID", refusedCall + "false"},
		{"another film", "Plan.Nine.1957.1080p.BluRay-GRP", "a.mkv", 80, "Search", "usenet", `[]`, `"movie":{"id":5},`, "matched to movie by ID", refusedCall + "false"},
		{"a remake", "Plan.Nine.2015.1080p.BluRay-GRP", "a.mkv", 80, "Search", "usenet", `[]`, "", "matched to movie by ID", refusedCall + "false"},
		{"not better", "Plan.9.1957.1080p.BluRay-GRP", "a.mkv", 80, "Search", "usenet", `[{"reason":"Not an upgrade for existing movie file"}]`, "", "Not an upgrade for existing movie file", refusedCall + "true"},
		{"not better, but picked", "Plan.9.1957.1080p.BluRay-GRP", "a.mkv", 80, "InteractiveSearch", "usenet", `[{"reason":"Not an upgrade for existing movie file"}]`, "", "Not an upgrade for existing movie file", "POST command? {"},
		{"not better, a torrent", "Plan.9.1957.1080p.BluRay-GRP", "a.mkv", 80, "Search", "torrent", `[{"reason":"Not an upgrade for existing movie file"}]`, "", "Not an upgrade for existing movie file", "POST /api/v2/torrents/setCategory? category=arr-imported"},
		{"no sound", "Plan.9.1957.1080p.BluRay-GRP", "a.mkv", 80, "Search", "usenet", `[{"reason":"No audio tracks detected"}]`, "", "No audio tracks detected", refusedCall + "false"},
		{"busy", "Plan.9.1957.1080p.BluRay-GRP", "a.mkv", 80, "Search", "usenet", `[{"reason":"File is still being unpacked"}]`, "", "File is still being unpacked", ""},
	} {
		t.Run(c.what, func(t *testing.T) {
			w, s, e := newStuckWorld(t, "radarr")
			w.wait(s, e, c.kind, c.name, nil, c.how, c.reason)
			w.files = fmt.Sprintf(`[{"path":%q,"size":9,%s"quality":{"quality":{"id":0,"name":"Unknown"}},"languages":[{"id":0}],"rejections":%s}]`, video(t, c.file, c.minutes), c.movie, c.rejected)
			settle(t, s, e)
			if c.want == "" && len(w.calls) > 0 || c.want != "" && w.did(c.want) != 1 {
				t.Errorf("%q", w.calls)
			}
			if strings.HasPrefix(c.want, "POST command") && !strings.Contains(w.calls[0], `"movieId":4`) || strings.Contains(strings.Join(w.calls, ""), `"name":"Unknown"`) {
				t.Errorf("%q", w.calls)
			}
		})
	}
}

func TestStuckLeavesOthersAlone(t *testing.T) {
	w, s, e := newStuckWorld(t, "radarr")
	w.torrent = `[{"name":"song.flac","size":9}]`
	w.wait(s, e, "torrent", "Music", nil, "", "Movie title mismatch, automatic import is not possible. Manual Import required.")
	delete(w.queue[0], "movieId")
	settle(t, s, e)
	if w.did("DELETE") != 0 || w.did("POST /api/v2/torrents/setCategory? category=arr-imported") != 1 {
		t.Errorf("%q", w.calls)
	}

	w, s, e = newStuckWorld(t, "radarr") // its film was removed from the library
	w.movie = ""
	w.wait(s, e, "torrent", "Plan.9.1957.1080p.BluRay-GRP", nil, "Search", "Movie title mismatch")
	settle(t, s, e)
	if w.did("DELETE") != 0 || w.did("POST /api/v2/torrents/setCategory") != 1 {
		t.Errorf("%q", w.calls)
	}

	w, s, e = newStuckWorld(t, "radarr") // Plundarr is still at it itself
	w.wait(s, e, "usenet", "Plan.9.1957.1080p.BluRay-GRP", nil, "Search", "whatever")
	s.store.Change(func(d *data) { d.Sent = map[string]Sent{"AA": {ID: "AA", Engine: "radarr", Movie: 4}} })
	settle(t, s, e)
	if len(w.calls) != 0 {
		t.Errorf("%q", w.calls)
	}

	w, s, e = newStuckWorld(t, "radarr") // a full disk isn't the download's fault
	w.wait(s, e, "usenet", "Plan.9.1957.1080p.BluRay-GRP", nil, "Search", "Not enough free space")
	s.stuck.since["radarr AA"] = time.Now().Add(-2 * time.Hour)
	settle(t, s, e)
	if n := s.stuck.notices(); len(w.calls) != 0 || len(n) != 1 || !strings.Contains(n[0].Message, "free space") {
		t.Errorf("%q %v", w.calls, n)
	}
	w.queue = nil
	settle(t, s, e)
	if len(s.stuck.notices()) != 0 {
		t.Error("still says so")
	}
}

func TestStuckEpisodes(t *testing.T) {
	file := func(name string, minutes float64, eps, rejected string) string {
		return fmt.Sprintf(`{"path":%q,"size":9,"series":{"id":3},"episodes":[%s],"quality":{"quality":{"id":7}},"languages":[{"id":1}],"rejections":[%s]}`, video(t, name, minutes), eps, rejected)
	}
	w, s, e := newStuckWorld(t, "sonarr") // one of two is fine, and the other one is looked for
	w.wait(s, e, "usenet", "Show.S01.1080p.WEB-GRP", []int{1, 2}, "Search", "One or more episodes expected in this release were not imported or missing from the release")
	w.files = "[" + file("a.mkv", 41, `{"id":1}`, `{"reason":"Episode has a TBA title and recently aired"}`) + "," + file("b.mkv", 1, `{"id":2}`, "") + "]"
	settle(t, s, e)
	if w.did("POST command? {") != 1 || !strings.Contains(w.calls[0], `"episodeIds":[1]`) || w.did("DELETE") != 0 {
		t.Fatalf("%q", w.calls)
	}
	w.files = "[" + file("b.mkv", 1, `{"id":2}`, "") + "]"
	settle(t, s, e)
	if w.did(refusedCall+"true") != 1 {
		t.Errorf("%q", w.calls)
	}

	w, s, e = newStuckWorld(t, "sonarr")
	w.wait(s, e, "usenet", "Show.S01E01.1080p.WEB-GRP", []int{1}, "Search", "Episode 1x02 was not found in the grabbed release: Show.S01E01")
	w.files = "[" + file("a.mkv", 41, `{"id":2}`, `{"reason":"Episode 1x02 was not found in the grabbed release"}`) + "]"
	settle(t, s, e)
	if w.did(refusedCall+"false") != 1 {
		t.Errorf("%q", w.calls)
	}

	w, s, e = newStuckWorld(t, "sonarr") // it never gets there
	w.works = false
	w.wait(s, e, "usenet", "x", []int{1}, "Search", "matched to series by ID")
	w.files = "[" + file("a.mkv", 41, "", "") + "]"
	for range 3 {
		settle(t, s, e)
	}
	if w.did(`POST command? {"files"`) != 2 || w.did(refusedCall+"false") != 1 {
		t.Errorf("%q", w.calls)
	}
}

func TestStuckTorrents(t *testing.T) {
	air := func(w *stuckWorld, in time.Duration) {
		w.info = `[{"hash":"aa","category":"arr","progress":0.1,"state":"downloading"}]`
		w.queue[0]["status"], w.queue[0]["trackedDownloadState"] = "downloading", "downloading"
		w.queue[0]["episode"] = map[string]any{"airDateUtc": time.Now().Add(in).UTC().Format(time.RFC3339)}
	}
	for _, c := range []struct {
		what, files, how string
		in               time.Duration
		show             string
		want             string
	}{
		{"real", `[{"name":"a.mkv","size":9}]`, "Rss", -time.Hour, "", ""},
		{"a program", `[{"name":"a/a.exe","size":9}]`, "Rss", -time.Hour, "", refusedCall + "false"},
		{"packed", `[{"name":"a/a.rar","size":9},{"name":"a/a.r00","size":9},{"name":"a/sample.mkv","size":1}]`, "InteractiveSearch", -time.Hour, "", refusedCall + "false"},
		{"too early", `[{"name":"a.mkv","size":9}]`, "Rss", 90 * time.Hour, "", refusedCall + "true"},
		{"too early, picked", `[{"name":"a.mkv","size":9}]`, "InteractiveSearch", 90 * time.Hour, "", ""},
		{"a bit early", `[{"name":"a.mkv","size":9}]`, "Rss", 5 * time.Hour, "", ""},
		{"anime", `[{"name":"a.mkv","size":9}]`, "Rss", 90 * time.Hour, "Japanese", ""},
		{"not known yet", `[]`, "Rss", -time.Hour, "", ""},
	} {
		w, s, e := newStuckWorld(t, "sonarr")
		w.torrent = c.files
		w.wait(s, e, "torrent", "Show S01E01", []int{1}, c.how)
		air(w, c.in)
		w.queue[0]["series"] = map[string]any{"originalLanguage": map[string]any{"name": c.show}}
		settle(t, s, e)
		if c.want == "" && len(w.calls) > 0 || c.want != "" && w.did(c.want) != 1 {
			t.Errorf("%s: %q", c.what, w.calls)
		}
	}

	w, s, e := newStuckWorld(t, "sonarr") // nothing comes in
	w.wait(s, e, "torrent", "Show S01E01", []int{1}, "Rss")
	air(w, -time.Hour)
	settle(t, s, e)
	s.stuck.moved["aa"] = progress{0.1, time.Now().Add(-7 * time.Hour)}
	settle(t, s, e)
	if w.did(refusedCall+"false") != 1 {
		t.Errorf("%q", w.calls)
	}
}

func TestRefusedOften(t *testing.T) {
	w, s, e := newStuckWorld(t, "sonarr")
	w.torrent = `[{"name":"a.exe","size":9}]`
	w.wait(s, e, "torrent", "Show S01E01", []int{1}, "Rss")
	for range stuckTries + 1 {
		settle(t, s, e)
	}
	if w.did(refusedCall+"false") != stuckTries || w.did(refusedCall+"true") != 1 {
		t.Errorf("%q", w.calls)
	}
}

func TestTorrentFiles(t *testing.T) {
	x, err := readTorrent([]byte(testTorrent))
	if err != nil || len(x.files) != 1 || x.files[0].Name != "a.mkv" || x.files[0].Size != 4 {
		t.Fatalf("%+v %v", x, err)
	}
	l := torrentFiles([]byte("d5:filesld6:lengthi7e4:pathl3:sub5:a.rareed6:lengthi1e4:pathl5:a.nfoeee4:name1:x12:piece lengthi1e6:pieces0:e"))
	if len(l) != 2 || l[0].Name != "sub/a.rar" || l[0].Size != 7 || wrongFiles(l) != "it is packed in an archive" {
		t.Errorf("%+v", l)
	}
	for _, bad := range []string{"", "d", "l", "d5:files", "i5", "de", "le"} {
		torrentFiles([]byte(bad))
	}
}

func TestOtherYear(t *testing.T) {
	for _, c := range []struct {
		name, title string
		year        int
		bad         bool
	}{
		{"Plan.9.1957.1080p", "Plan 9", 1957, false}, {"Plan.9.1958.1080p", "Plan 9", 1957, false}, {"Plan.9.2015.1080p", "Plan 9", 1957, true},
		{"Plan.9.1080p", "Plan 9", 1957, false}, {"Blade.Runner.2049.2017.2160p", "Blade Runner 2049", 2017, false}, {"2012.2009.1080p", "2012", 2009, false},
	} {
		if got := otherYear(c.name, c.title, c.year); (got != "") != c.bad {
			t.Error(c.name, got)
		}
	}
}

func TestNameLate(t *testing.T) {
	var sent string
	srv := httptest.NewServer(http.HandlerFunc(func(o http.ResponseWriter, r *http.Request) {
		switch p := strings.TrimPrefix(r.URL.Path, "/api/v3/"); p {
		case "series":
			fmt.Fprintf(o, `[{"id":3,"previousAiring":%q},{"id":4,"previousAiring":"2001-01-01T00:00:00Z"}]`, time.Now().UTC().Format(time.RFC3339))
		case "rename":
			io.WriteString(o, map[string]string{"3": `[{"episodeFileId":1,"existingPath":"S/A - S01E01 - TBA HDTV.mkv","newPath":"S/A - S01E01 - Pilot HDTV.mkv"},{"episodeFileId":2,"existingPath":"S/odd.mkv","newPath":"S/A.mkv"}]`}[r.URL.Query().Get("seriesId")])
		case "command":
			b, _ := io.ReadAll(r.Body)
			sent += string(b)
		}
	}))
	defer srv.Close()
	_, s, _ := newStuckWorld(t, "sonarr")
	u, _ := url.Parse(srv.URL)
	if err := s.nameLate(context.Background(), &Engine{ID: "sonarr", Name: "Sonarr", API: "v3", URL: u.String(), Key: realKey}); err != nil || sent != `{"files":[1],"name":"RenameFiles","seriesId":3}` {
		t.Error(sent, err)
	}
}

func TestPackedNzb(t *testing.T) {
	nzb := func(names ...string) []byte {
		var b strings.Builder
		b.WriteString(`<nzb>`)
		for _, n := range names {
			name, size, _ := strings.Cut(n, " ")
			fmt.Fprintf(&b, `<file subject="[1/9] - &quot;%s&quot; yEnc (1/2)"><segments><segment bytes="%s" number="1">a@b</segment></segments></file>`, name, size)
		}
		b.WriteString(`</nzb>`)
		return []byte(b.String())
	}
	for _, c := range []struct {
		files  []string
		packed bool
	}{
		{[]string{"a.mkv 100", "a.nfo 1", "a.mkv.vol0+1.par2 200"}, false}, {[]string{"a.part01.rar 50", "a.part02.rar 50", "a.par2 1", "a.nfo 1"}, true},
		{[]string{"a.rar 50", "a.r00 50", "sample.mkv 9"}, true}, {[]string{"a.7z.001 50"}, true}, {[]string{"abcdef 50"}, false}, {[]string{"a.mkv 100", "subs.rar 1"}, false},
	} {
		if got := packedNzb(nzb(c.files...)); got != c.packed {
			t.Error(c.files, got)
		}
	}
	a, b, d, e := &found{Protocol: "usenet", rank: 5, Score: 25}, &found{Protocol: "usenet", rank: 5, Score: 25}, &found{Protocol: "usenet", rank: 5}, &found{Protocol: "torrent", rank: 5, Score: 25}
	if l := a.twins([]*found{d, e, b, {Rejected: true}, b}); len(l) != 1 || l[0] != b {
		t.Error(l)
	}
}

func TestChoosy(t *testing.T) {
	a, s := newArrWorld(t)
	a.nzb = strings.ReplaceAll(testNzb, "a.mkv", "a.rar")
	f := &found{Title: "Plan.9.1957.1080p.BluRay.x264-GRP", as: "Plan.9.1957.1080p.BluRay.x264-GRP", Protocol: "usenet", near: a.URL + "/api/v3/nzb", rank: 5, engine: "radarr", choosy: true}
	send := func() error {
		return s.send(context.Background(), &target{Engine: "radarr", Movie: 4}, f, &rules{rank: map[int]int{}}, 1, true, nil)
	}
	var p *packedErr
	if err := send(); !errors.As(err, &p) || len(p.raw) == 0 || a.did("POST /api addfile") {
		t.Fatal(err, a.calls)
	}
	if f.choosy = false; send() != nil || !a.did("POST /api addfile") {
		t.Error(a.calls)
	}
}
