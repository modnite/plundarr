package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestNames(t *testing.T) {
	n := naming{Replace: true, Colon: json.RawMessage(`"smart"`)}
	movie := func(title string) map[string]string {
		return map[string]string{"movie title": title, "release year": "1968", "quality full": "Bluray-1080p"}
	}
	for title, want := range map[string]string{
		"Night of the Living Dead": "Night of the Living Dead (1968) Bluray-1080p",
		"2001: A Space Odyssey":    "2001 - A Space Odyssey (1968) Bluray-1080p",
		"Face/Off?":                "Face+Off! (1968) Bluray-1080p",
		"Wait... What":             "Wait. What (1968) Bluray-1080p",
		"24:00":                    "24-00 (1968) Bluray-1080p",
	} {
		if got, ok := n.fill("{Movie Title} ({Release Year}) {Quality Full}", movie(title)); !ok || got != want {
			t.Errorf("%s: %q %v", title, got, ok)
		}
	}
	ep := map[string]string{"series title": "Dragnet", "season": "1", "episode": "12", "episode title": "The Big One", "quality full": "DVD"}
	if got, ok := n.fill("{Series Title} - S{season:00}E{episode:00} - {Episode Title} {Quality Full}", ep); !ok || got != "Dragnet - S01E12 - The Big One DVD" {
		t.Errorf("%q %v", got, ok)
	}
	if got, ok := n.fill("Season {season}", ep); !ok || got != "Season 1" {
		t.Errorf("%q %v", got, ok)
	}
	if _, ok := n.fill("{Movie Title} {MediaInfo VideoCodec}", movie("X")); ok {
		t.Error("filled in something unknown")
	}
	n.Colon = json.RawMessage(`"delete"`)
	if _, ok := n.fill("{Movie Title}", movie("A: B")); ok {
		t.Error("guessed what to do with a colon")
	}
}

const testNzb = `<?xml version="1.0"?><nzb xmlns="http://www.newzbin.com/DTD/2003/nzb"><file subject="&quot;a.mkv&quot; yEnc (1/1)"><groups><group>a</group></groups><segments><segment bytes="100" number="1">x@y</segment></segments></file></nzb>`

// arrWorld is a Radarr, a SABnzbd and an indexer in one.
type arrWorld struct {
	*httptest.Server
	root   string
	calls  []string
	slot   string // SABnzbd's answer about the download
	have   bool
	reject string
	video  string
	nzb    string
	group  string
	old    string // the file the film has now
	bin    string
	quick  bool          // Radarr saves it too, at the same moment
	seen   string        // what Jellyfin plays
	qb     string        // what qBittorrent says about its torrents
	queue  string        // what Radarr says about its queue
	many   *manyTorrents // or a qBittorrent that knows more than one
}

func (a *arrWorld) did(what string) bool {
	for _, c := range a.calls {
		if strings.HasPrefix(c, what) {
			return true
		}
	}
	return false
}

func newArrWorld(t *testing.T) (*arrWorld, *Server) {
	a := &arrWorld{root: t.TempDir(), nzb: testNzb, group: "GRP"}
	a.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		p := strings.TrimPrefix(r.URL.Path, "/api/v3/")
		if p != "queue" && r.URL.Query().Get("mode") != "queue" {
			a.calls = append(a.calls, r.Method+" "+p+" "+r.URL.Query().Get("mode")+" "+string(body))
		}
		movie := fmt.Sprintf(`{"id":4,"title":"Plan 9","year":1957,"path":%q,"hasFile":%v,"movieFile":{"id":9},"qualityProfileId":1,"monitored":false}`, a.root+"/movies/Plan 9 (1957)", a.have)
		to := a.root + "/movies/Plan 9 (1957)/Plan 9 (1957) Bluray-1080p.mkv"
		switch {
		case a.many != nil && strings.HasPrefix(p, "/api/v2/torrents/"):
			a.many.answer(w, r, body)
		case p == "torrent":
			io.WriteString(w, testTorrent)
		case p == "magnet":
			w.Header().Set("Location", testMagnet)
			w.WriteHeader(302)
		case p == "/api/v2/torrents/info":
			io.WriteString(w, "["+a.qb+"]")
		case p == "/api/v2/torrents/add":
			a.qb = `{"hash":"` + testHash + `","progress":0.1,"state":"downloading","category":"movies","auto_tmm":true}`
		case p == "/api/v2/app/preferences":
			io.WriteString(w, `{"max_ratio_enabled":true,"max_ratio":2,"max_seeding_time":-1}`)
		case strings.HasPrefix(p, "/api/v2/"):
		case p == "nzb":
			io.WriteString(w, a.nzb)
		case p == "/api" && r.URL.Query().Get("mode") == "addfile":
			io.WriteString(w, `{"status":true,"nzo_ids":["nzo1"]}`)
		case p == "/api" && r.URL.Query().Get("name") == "delete":
			io.WriteString(w, `{"status":true}`)
		case p == "/api" && r.URL.Query().Get("mode") == "history":
			fmt.Fprintf(w, `{"history":{"slots":[%s]}}`, a.slot)
		case p == "/api":
			io.WriteString(w, `{"queue":{"slots":[]}}`)
		case p == "downloadclient":
			u, _ := url.Parse("http://" + r.Host)
			fmt.Fprintf(w, `[{"implementation":"Sabnzbd","enable":true,"removeCompletedDownloads":true,"priority":1,"fields":[{"name":"host","value":"127.0.0.1"},{"name":"port","value":%s},{"name":"movieCategory","value":"movies"}]},{"implementation":"QBittorrent","enable":true,"removeCompletedDownloads":true,"priority":1,"fields":[{"name":"movieCategory","value":"movies"},{"name":"initialState","value":0}]}]`, u.Port())
		case p == "queue" && a.queue != "":
			fmt.Fprintf(w, `{"records":[%s]}`, a.queue)
		case p == "queue", p == "blocklist":
			io.WriteString(w, `{"records":[]}`)
		case p == "movie/4":
			io.WriteString(w, movie)
		case p == "config/naming":
			io.WriteString(w, `{"renameMovies":true,"replaceIllegalCharacters":true,"colonReplacementFormat":"smart","standardMovieFormat":"{Movie Title} ({Release Year}) {Quality Full}"}`)
		case p == "config/mediamanagement":
			fmt.Fprintf(w, `{"fileDate":"none","importExtraFiles":true,"copyUsingHardlinks":true,"extraFileExtensions":"srt,sub,xyz","recycleBin":%q}`, a.bin)
		case p == "config/downloadclient":
			io.WriteString(w, `{"enableCompletedDownloadHandling":true,"autoRedownloadFailed":false}`)
		case p == "parse":
			fmt.Fprintf(w, `{"parsedMovieInfo":{"releaseGroup":%q,"edition":"Uncut"},"customFormats":%s}`, a.group, map[bool]string{true: "[]", false: `[{"id":1}]`}[strings.Contains(r.URL.Query().Get("title"), " ")])
		case p == "manualimport":
			no := "[]"
			if a.reject != "" {
				no = `[{"reason":"` + a.reject + `"}]`
			}
			fmt.Fprintf(w, `[{"path":%q,"quality":{"quality":{"id":7,"name":"Bluray-1080p"},"revision":{"version":1}},"languages":[{"id":1}],"releaseGroup":"GRP","movie":{"id":4},"rejections":%s}]`, a.video, no)
		case p == "moviefile/9" && r.Method == "DELETE":
			if _, err := os.Stat(to + comingTail); err != nil {
				t.Error("the old file goes before the new one is there")
			}
			os.Remove(a.old)
			a.have = false
			if a.quick {
				os.Rename(a.video, to)
			}
		case p == "moviefile/9":
			fmt.Fprintf(w, `{"id":9,"path":%q}`, a.old)
		case p == "/Sessions":
			fmt.Fprintf(w, `[{"NowPlayingItem":{"Id":"a","Path":%q}}]`, a.seen)
		case p == "moviefile" && r.Method == "GET":
			if _, err := os.Stat(to); err == nil {
				fmt.Fprintf(w, `[{"id":70,"path":%q}]`, to)
				return
			}
			io.WriteString(w, `[]`)
		default:
			io.WriteString(w, `[]`)
		}
	}))
	t.Cleanup(a.Close)
	os.Mkdir(a.root+"/movies", 0o755)
	ini := filepath.Join(a.root, "sabnzbd.ini")
	os.WriteFile(ini, []byte("[misc]\napi_key = sabkey\ndownload_dir = "+a.root+"/incomplete\ncomplete_dir = "+a.root+"/complete\n[servers]\n[[one]]\nhost = 127.0.0.1\nport = 1\nenable = 1\n"), 0o600)
	t.Setenv("PLUNDARR_SABNZBD_CONFIG", ini)
	t.Setenv("PLUNDARR_CONFIG", filepath.Join(a.root, "config"))
	store, err := OpenStore(filepath.Join(a.root, "p.json"))
	if err != nil {
		t.Fatal(err)
	}
	s, err := NewServer(store, []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: a.URL, Key: realKey}, {ID: "jellyfin", Name: "Jellyfin", URL: a.URL}})
	if err != nil {
		t.Fatal(err)
	}
	return a, s
}

func (a *arrWorld) finish(t *testing.T, more ...string) string {
	dir := a.root + "/complete/Plan.9.1957.1080p.BluRay.x264-GRP"
	os.MkdirAll(dir, 0o755)
	a.video = dir + "/abc.mkv"
	for _, f := range append(more, "abc.mkv", "info.nfo") {
		if err := os.WriteFile(filepath.Join(dir, f), []byte("film"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	a.slot = fmt.Sprintf(`{"nzo_id":"nzo1","status":"Completed","storage":%q}`, a.video)
	return dir
}

func kinds(s *Server) (l []string) {
	s.store.Read(func(d *data) {
		for _, e := range d.Events {
			l = append(l, e.EventType)
		}
	})
	return
}

func sendOne(t *testing.T, a *arrWorld, s *Server) error {
	f := &found{Title: "Plan.9.1957.1080p.BluRay.x264-GRP", as: "Plan.9.1957.1080p.BluRay.x264-GRP", Protocol: "usenet", Indexer: "I", near: a.URL + "/api/v3/nzb", rank: 5, engine: "radarr"}
	return s.send(context.Background(), &target{Engine: "radarr", Movie: 4}, f, &rules{rank: map[int]int{}}, 1, false, nil)
}

func follow(s *Server) {
	var l []Sent
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			l = append(l, x)
		}
	})
	s.follow(context.Background(), "radarr", l, map[string]int{})
}

func TestSendAndSave(t *testing.T) {
	a, s := newArrWorld(t)
	if err := sendOne(t, a, s); err != nil {
		t.Fatal(err)
	}
	if err := sendOne(t, a, s); err != errTaken {
		t.Errorf("sent twice: %v", err)
	}
	dir := a.finish(t, "abc.en.srt")
	follow(s)
	if _, err := os.Stat(a.root + "/movies/Plan 9 (1957)/Plan 9 (1957) Bluray-1080p.en.srt"); err != nil {
		t.Error("the subtitle didn't come along:", err)
	}
	if raw, err := os.ReadFile(a.root + "/movies/Plan 9 (1957)/Plan 9 (1957) Bluray-1080p.mkv"); err != nil || string(raw) != "film" {
		t.Error("not in the library:", err)
	}
	if _, err := os.Stat(dir); err == nil {
		t.Error("the download's folder is still there")
	}
	if got := fmt.Sprint(kinds(s)); got != "[grabbed downloadFolderImported]" {
		t.Error(got)
	}
	if !a.did(`PUT moviefile/70  {"edition":"Uncut","id":70,"languages":[{"id":1}]`) || !a.did(`POST command  {"movieId":4,"name":"RescanMovie"}`) {
		t.Error("Radarr wasn't told: ", a.calls)
	}
	s.store.Read(func(d *data) {
		if len(d.Sent) != 0 {
			t.Error("still following it")
		}
	})
	if l := s.events(context.Background(), "radarr", time.Time{}); len(l) != 2 || !strings.Contains(string(l[0].Movie), "Plan 9") || l[0].Data["importedPath"] == "" {
		t.Errorf("%+v", l)
	}
}

func TestOwnInHistory(t *testing.T) {
	a, s := newArrWorld(t)
	if err := sendOne(t, a, s); err != nil {
		t.Fatal(err)
	}
	a.slot = `{"nzo_id":"nzo1","status":"Failed","fail_message":"gone"}`
	follow(s)
	theirs := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, "since") {
			io.WriteString(w, `[{"id":5,"date":"2020-01-01T00:00:00Z"}]`)
			return
		}
		io.WriteString(w, `{"page":1,"pageSize":10,"totalRecords":1,"records":[{"id":5,"date":"2020-01-01T00:00:00Z"}]}`)
	})
	h := s.withOwn(s.engine("radarr"), theirs)
	ask := func(method, p string) string {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest(method, "/radarr/api/v3/"+p, strings.NewReader("{}")))
		return w.Body.String()
	}
	if got := ask("GET", "history/since?date=2019-01-01T00:00:00Z"); strings.Count(got, `"eventType"`) != 2 || !strings.HasSuffix(got, `{"id":5,"date":"2020-01-01T00:00:00Z"}]`) {
		t.Error(got)
	}
	if got := ask("GET", "history?page=1&pageSize=10&eventType=1"); strings.Count(got, `"eventType"`) != 1 || !strings.Contains(got, `"totalRecords":2`) {
		t.Error(got)
	}
	if got := ask("GET", "history?page=1&eventType=9"); strings.Contains(got, "eventType") {
		t.Error(got)
	}
	if got := ask("GET", "blocklist?page=1"); strings.Count(got, `"message":"gone"`) != 2 || !strings.Contains(got, `"protocol":"usenet"`) {
		t.Error(got)
	}
	var id int
	s.store.Read(func(d *data) { id = d.Events[1].ID })
	ask("DELETE", fmt.Sprintf("blocklist/%d", id))
	if got := ask("GET", "blocklist?page=1"); strings.Contains(got, "gone") {
		t.Error("still blocked: ", got)
	}
	if err := sendOne(t, a, s); err != nil {
		t.Error("can't be sent again: ", err)
	}
}

func TestAddAndGet(t *testing.T) {
	a, s := newArrWorld(t)
	var got string
	for available, want := range map[bool]string{false: `POST command  {"movieIds":[4],"name":"MoviesSearch"}`, true: "GET movie/4"} {
		a.calls = nil
		h := s.withOwn(s.engine("radarr"), http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			raw, _ := io.ReadAll(r.Body)
			got = string(raw)
			w.WriteHeader(201)
			fmt.Fprintf(w, `{"id":4,"isAvailable":%v}`, available)
		}))
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest("POST", "/radarr/api/v3/movie", strings.NewReader(`{"tmdbId":9,"addOptions":{"searchForMovie":true,"monitor":"movieOnly"}}`)))
		if w.Code != 201 || !strings.Contains(w.Body.String(), `"id":4`) || got != `{"addOptions":{"monitor":"movieOnly","searchForMovie":false},"tmdbId":9}` {
			t.Error(w.Code, w.Body.String(), got)
		}
		time.Sleep(300 * time.Millisecond)
		if !a.did(want) {
			t.Errorf("available %v: %v", available, a.calls)
		}
	}
}

func TestAskAgainWhenLocked(t *testing.T) {
	n := 0
	h := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if n++; n < 3 {
			w.WriteHeader(500)
			io.WriteString(w, `{"message":"database is locked"}`)
			return
		}
		io.WriteString(w, `{"id":3}`)
	}))
	defer h.Close()
	_, s := newArrWorld(t)
	var got struct{ ID int }
	if err := s.arr(context.Background(), &Engine{ID: "radarr", Name: "Radarr", API: "v3", URL: h.URL, Key: realKey}, "GET", "movie/3", nil, &got); err != nil || got.ID != 3 || n != 3 {
		t.Error(err, got, n)
	}
}

func TestLeaveToRadarr(t *testing.T) {
	for name, change := range map[string]func(a *arrWorld){
		"a file already": func(a *arrWorld) { a.have = true },
		"no group":       func(a *arrWorld) { a.group = "" },
		"an objection":   func(a *arrWorld) { a.reject = "Sample" },
		"other files":    func(a *arrWorld) { a.finish(t, "abc.xyz") },
		"two videos":     func(a *arrWorld) { a.finish(t, "other.mkv") },
		"a file with that name": func(a *arrWorld) {
			os.MkdirAll(a.root+"/movies/Plan 9 (1957)", 0o755)
			os.WriteFile(a.root+"/movies/Plan 9 (1957)/Plan 9 (1957) Bluray-1080p.mkv", []byte("old"), 0o644)
		},
		"no library":       func(a *arrWorld) { os.Remove(a.root + "/movies") },
		"a folder outside": func(a *arrWorld) { a.slot = strings.ReplaceAll(a.slot, "/complete/", "/complete/../movies/") },
	} {
		t.Run(name, func(t *testing.T) {
			a, s := newArrWorld(t)
			if err := sendOne(t, a, s); err != nil {
				t.Fatal(err)
			}
			a.finish(t)
			change(a)
			follow(s)
			if _, err := os.Stat(a.video); err != nil {
				t.Error("the download was touched")
			}
			if got := fmt.Sprint(kinds(s)); got != "[grabbed]" {
				t.Error(got)
			}
			s.store.Read(func(d *data) {
				if !d.Sent["nzo1"].Left {
					t.Error("not left to Radarr")
				}
			})
		})
	}
}

func TestSendFails(t *testing.T) {
	a, s := newArrWorld(t)
	a.nzb = ""
	if err := sendOne(t, a, s); err == nil || err == errLeave || a.did("POST /api addfile") {
		t.Error("an empty download was sent: ", err)
	}
	a.nzb = testNzb
	if err := sendOne(t, a, s); err != nil {
		t.Fatal(err)
	}
	a.slot = `{"nzo_id":"nzo1","status":"Failed","fail_message":"gone"}`
	follow(s)
	if got := fmt.Sprint(kinds(s)); got != "[grabbed downloadFailed]" {
		t.Error(got)
	}
	if err := sendOne(t, a, s); err == nil || !strings.Contains(err.Error(), "failed") {
		t.Error("sent again after it failed: ", err)
	}
	s.store.Change(func(d *data) { d.LeaveDownloads = true })
	if err := sendOne(t, a, s); err != errLeave {
		t.Error("switched off, but: ", err)
	}
}
