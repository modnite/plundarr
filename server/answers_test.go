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
	"path"
	"slices"
	"strings"
	"testing"
	"time"
)

// aloneWorld has download clients and copies, but no Radarr or Sonarr.
type aloneWorld struct {
	*httptest.Server
	s     *Server
	root  string
	calls []string
	slots [2]string // what SABnzbd has in its queue and its history
	qb    string
}

func newAloneWorld(t *testing.T) *aloneWorld {
	a, s := newArrWorld(t)
	x := &aloneWorld{s: s, root: a.root}
	x.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.ParseForm()
		q := r.URL.Query()
		if q.Get("name") == "delete" || r.Method == "POST" && !strings.Contains(r.URL.Path, "login") {
			x.calls = append(x.calls, r.URL.Path+" "+q.Get("mode")+" "+q.Get("value")+" "+r.Form.Get("hashes")+" "+r.Form.Get("category"))
		}
		switch {
		case r.URL.Path == "/api" && q.Get("name") == "delete":
			io.WriteString(w, `{"status":true}`)
		case r.URL.Path == "/api" && q.Get("mode") == "history":
			fmt.Fprintf(w, `{"history":{"slots":[%s]}}`, x.slots[1])
		case r.URL.Path == "/api":
			fmt.Fprintf(w, `{"queue":{"slots":[%s]}}`, x.slots[0])
		case strings.HasSuffix(r.URL.Path, "/torrents/info"):
			fmt.Fprintf(w, "[%s]", x.qb)
		case r.URL.Path == "/Sessions":
			io.WriteString(w, "[]")
		}
	}))
	t.Cleanup(x.Close)
	u, _ := url.Parse(x.URL)
	for _, d := range []string{"films/Plan 9 (1957)", "shows/The Show/Season 1", "complete/Plan.9.1957.2160p.WEB-GRP"} {
		os.MkdirAll(path.Join(x.root, d), 0o755)
	}
	os.WriteFile(x.root+"/films/Plan 9 (1957)/plan9.mkv", []byte("old"), 0o644)
	os.WriteFile(x.root+"/films/Plan 9 (1957)/plan9.en.srt", []byte("text"), 0o644)
	os.WriteFile(x.root+"/shows/The Show/Season 1/two.mkv", []byte("two"), 0o644)
	dir := t.TempDir()
	s.library, s.changes, s.past, s.seen, s.soons = newLibrary(dir), newChanges(dir), newPast(dir), newSeen(dir), newSoons(dir)
	raw := func(s string, v ...any) json.RawMessage { return json.RawMessage(fmt.Sprintf(s, v...)) }
	client := func(cat string) json.RawMessage {
		return raw(`[{"id":1,"name":"SAB","implementation":"Sabnzbd","enable":true,"removeCompletedDownloads":true,"priority":1,"fields":[{"name":"host","value":"127.0.0.1"},{"name":"port","value":%s},{"name":"%s","value":"%s"}]},
			{"id":2,"name":"QB","implementation":"QBittorrent","enable":true,"removeCompletedDownloads":true,"priority":1,"fields":[{"name":"host","value":"127.0.0.1"},{"name":"%s","value":"%s"}]}]`, u.Port(), cat, cat, cat, cat)
	}
	quality := `{"quality":{"id":3,"name":"WEBDL-1080p","source":"webdl","resolution":1080},"revision":{"version":1,"real":0,"isRepack":false}}`
	set := func(kind string, more map[string]json.RawMessage) map[string]json.RawMessage {
		more["downloadclient"] = client(kind)
		more["config/downloadclient"] = raw(`{"enableCompletedDownloadHandling":true}`)
		more["indexer"] = raw(`[{"id":7,"name":"Some","fields":[{"name":"apiKey","value":"********","privacy":"apiKey"}]}]`)
		more["notification"] = raw(`[]`)
		return more
	}
	s.library.shelf["radarr"] = &shelf{At: time.Now(),
		Titles: map[int]json.RawMessage{4: raw(`{"id":4,"title":"Plan 9","year":1957,"tmdbId":9,"originalLanguage":{"id":1,"name":"English"},"monitored":true,"hasFile":true,"qualityProfileId":1,"path":%q,"movieFileId":9,"movieFile":{"id":9,"movieId":4,"relativePath":"plan9.mkv","path":%q,"quality":%s,"languages":[{"id":1,"name":"English"}],"sceneName":"Plan.9.1957.1080p.WEB-DL.x265-GRP"}}`,
			x.root+"/films/Plan 9 (1957)", x.root+"/films/Plan 9 (1957)/plan9.mkv", quality)},
		Profiles: raw(`[{"id":1,"name":"HD","upgradeAllowed":true,"cutoff":3,"items":[{"quality":{"id":3,"name":"WEBDL-1080p"},"allowed":true}],"formatItems":[{"format":5,"score":-10}]}]`),
		Formats:  raw(`[{"id":5,"name":"x265","specifications":[{"name":"x","implementation":"ReleaseTitleSpecification","negate":false,"required":true,"fields":[{"name":"value","value":"x265"}]}]}]`),
		Roots:    raw(`[{"id":1,"path":%q}]`, x.root+"/films"),
		Also: set("movieCategory", map[string]json.RawMessage{
			"config/naming":          raw(`{"renameMovies":true,"replaceIllegalCharacters":true,"colonReplacementFormat":"smart","standardMovieFormat":"{Movie Title} ({Release Year}) {Quality Full}"}`),
			"config/mediamanagement": raw(`{"fileDate":"none","copyUsingHardlinks":true}`)}),
	}
	s.library.shelf["sonarr"] = &shelf{At: time.Now(),
		Titles: map[int]json.RawMessage{3: raw(`{"id":3,"title":"The Show","tvdbId":9,"originalLanguage":{"id":1,"name":"English"},"monitored":true,"qualityProfileId":1,"seriesType":"standard","seasonFolder":true,"path":%q}`, x.root+"/shows/The Show")},
		Episodes: map[int]*shelfShow{3: {List: []json.RawMessage{raw(`{"id":31,"seriesId":3,"seasonNumber":1,"episodeNumber":1,"title":"One","monitored":true,"airDate":"2020-01-01","airDateUtc":"2020-01-01T00:00:00Z","hasFile":false,"episodeFileId":0}`),
			raw(`{"id":32,"seriesId":3,"seasonNumber":1,"episodeNumber":2,"title":"Two","monitored":true,"airDate":"2020-01-08","airDateUtc":"2020-01-08T00:00:00Z","hasFile":true,"episodeFileId":70,"episodeFile":{"id":70,"seriesId":3,"seasonNumber":1,"relativePath":"Season 1/two.mkv","path":%q,"quality":%s,"languages":[{"id":1,"name":"English"}],"customFormats":[],"customFormatScore":0}}`, x.root+"/shows/The Show/Season 1/two.mkv", quality)}}},
		Profiles: raw(`[{"id":1,"name":"HD","items":[],"formatItems":[]}]`), Formats: raw(`[]`), Roots: raw(`[{"id":1,"path":%q}]`, x.root+"/shows"),
		Also: set("tvCategory", map[string]json.RawMessage{
			"config/naming":          raw(`{"renameEpisodes":true,"replaceIllegalCharacters":true,"colonReplacementFormat":4,"multiEpisodeStyle":5,"standardEpisodeFormat":"{Series Title} - S{season:00}E{episode:00} - {Episode Title} {Quality Full}","seasonFolderFormat":"Season {season}","specialsFolderFormat":"Specials"}`),
			"config/mediamanagement": raw(`{"fileDate":"none","copyUsingHardlinks":true}`)}),
	}
	s.past.set("radarr", &pastLists{whole: time.Now(), events: readPast([]json.RawMessage{
		raw(`{"id":1,"movieId":4,"eventType":"grabbed","date":"2026-01-01T00:00:00Z","sourceTitle":"Plan.9.1957.1080p.WEB-DL.x265-GRP","downloadId":"OLD","quality":%s,"data":{"indexer":"Some"}}`, quality),
		raw(`{"id":2,"movieId":4,"eventType":"downloadFolderImported","date":"2026-01-02T00:00:00Z","sourceTitle":"Plan.9.1957.1080p.WEB-DL.x265-GRP","downloadId":"OLD","data":{}}`),
		raw(`{"id":3,"movieId":4,"eventType":"grabbed","date":"2026-01-03T00:00:00Z","sourceTitle":"Plan.9.1957.2160p.WEB-GRP","downloadId":"nzo5","quality":%s,"data":{"indexer":"Some"}}`, quality)}),
		blocked: readPast([]json.RawMessage{raw(`{"id":8,"movieId":4,"date":"2026-01-01T00:00:00Z","sourceTitle":"Plan.9.1957.CAM","protocol":"usenet"}`), raw(`{"id":9,"movieId":4,"date":"2026-01-02T00:00:00Z","sourceTitle":"Plan.9.1957.TS","protocol":"usenet"}`)})})
	s.past.set("sonarr", &pastLists{whole: time.Now(), events: map[int]*pastEvent{}, blocked: map[int]*pastEvent{}})
	gone := httptest.NewServer(http.NotFoundHandler())
	gone.Close()
	s.engines = []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: gone.URL, Key: realKey}, {ID: "sonarr", Name: "Sonarr", API: "v3", URL: gone.URL, Key: realKey}}
	t.Setenv("PLUNDARR_QBITTORRENT_URL", x.URL)
	s.away.set("radarr", true)
	s.away.set("sonarr", true)
	return x
}

func (x *aloneWorld) ask(engine, method, p, body string) (int, string) {
	e := x.s.engine(engine)
	r := httptest.NewRequest(method, "/"+engine+"/api/v3/"+p, strings.NewReader(body))
	w := httptest.NewRecorder()
	x.s.withOwn(e, proxyFor(e)).ServeHTTP(w, r)
	return w.Code, w.Body.String()
}

// wait gives how a command ended.
func (x *aloneWorld) wait(t *testing.T, engine, body string) order {
	t.Helper()
	code, got := x.ask(engine, "POST", "command", body)
	var o order
	if json.Unmarshal([]byte(got), &o); code != 201 || o.ID < ownEvents {
		t.Fatal(body, code, got)
	}
	for range 200 {
		if _, got = x.ask(engine, "GET", fmt.Sprint("command/", o.ID), ""); json.Unmarshal([]byte(got), &o) == nil && o.Status != "started" {
			return o
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatal("it never ended")
	return o
}

func TestAloneQueue(t *testing.T) {
	x := newAloneWorld(t)
	x.slots[0] = `{"nzo_id":"nzo5","filename":"Plan.9.1957.2160p.WEB-GRP","cat":"movieCategory","status":"Downloading","mb":"100","mbleft":"25","timeleft":"0:01:30"},{"nzo_id":"nzo6","filename":"other","cat":"music","status":"Downloading"}`
	x.slots[1] = `{"nzo_id":"OLD","name":"Plan.9.1957.1080p","category":"movieCategory","status":"Completed","bytes":5},{"nzo_id":"ep","name":"The.Show.S01E01.1080p.WEB-GRP","category":"tvCategory","status":"Completed","bytes":5}`
	x.qb = `{"hash":"abcd","name":"Something.Unknown","state":"stalledDL","size":10,"amount_left":5,"eta":8640000}`
	code, got := x.ask("radarr", "GET", "queue?pageSize=50&includeUnknownMovieItems=true&includeMovie=true", "")
	var q struct {
		Total   int `json:"totalRecords"`
		Records []struct {
			queued
			Left  float64 `json:"sizeleft"`
			Time  string  `json:"timeleft"`
			Movie struct{ Title string }
			Error string `json:"errorMessage"`
		}
	}
	if json.Unmarshal([]byte(got), &q); code != 200 || q.Total != 2 {
		t.Fatal(code, got)
	}
	for _, r := range q.Records {
		switch r.Download {
		case "nzo5":
			if r.queued.Movie != 4 || r.Movie.Title != "Plan 9" || r.Left != 25<<20 || r.Time != "00:01:30" {
				t.Error(got)
			}
		case "ABCD":
			if r.queued.Movie != 0 || !strings.Contains(r.Error, "stalled") {
				t.Error(got)
			}
		default:
			t.Error(r.Download)
		}
	}
	if _, got = x.ask("radarr", "GET", "queue?pageSize=50", ""); !strings.Contains(got, `"totalRecords":1`) {
		t.Error("something unknown is shown unasked", got)
	}
	if _, got = x.ask("radarr", "GET", "queue/status", ""); !strings.Contains(got, `"unknownCount":1`) || !strings.Contains(got, `"unknownWarnings":true`) || !strings.Contains(got, `"totalCount":2`) {
		t.Error(got)
	}
	if _, got = x.ask("sonarr", "GET", "queue/details?includeEpisode=true", ""); !strings.Contains(got, `"episodeId":31`) || !strings.Contains(got, "importBlocked") || !strings.Contains(got, `"title":"One"`) {
		t.Error(got)
	}
	// Taking something out of it, without another search.
	id := 0
	for _, r := range q.Records {
		if r.Download == "nzo5" {
			id = r.ID
		}
	}
	if code, got = x.ask("radarr", "DELETE", "queue/12345", ""); code != 404 {
		t.Error(code, got)
	}
	if code, got = x.ask("radarr", "DELETE", fmt.Sprintf("queue/%d?removeFromClient=true&blocklist=true&skipRedownload=true", id), ""); code != 200 {
		t.Fatal(code, got)
	}
	if !slices.ContainsFunc(x.calls, func(c string) bool { return strings.HasPrefix(c, "/api queue nzo5") }) {
		t.Error("it is still in SABnzbd", x.calls)
	}
	if _, got = x.ask("radarr", "GET", "blocklist?page=1&pageSize=10", ""); strings.Count(got, `Plan.9.1957.2160p.WEB-GRP`) != 1 {
		t.Error("it isn't blocked once", got)
	}
}

func TestAloneHistory(t *testing.T) {
	x := newAloneWorld(t)
	if code, got := x.ask("radarr", "GET", "history?page=1&pageSize=2&includeMovie=true", ""); code != 200 || !strings.Contains(got, `"totalRecords":3`) || !strings.Contains(got, `"id":3`) || strings.Contains(got, `"date":"2026-01-01`) || !strings.Contains(got, `"title":"Plan 9"`) {
		t.Error(code, got)
	}
	if _, got := x.ask("radarr", "GET", "history/movie?movieId=4&eventType=grabbed", ""); strings.Count(got, `"sourceTitle"`) != 2 {
		t.Error(got)
	}
	if code, got := x.ask("radarr", "DELETE", "blocklist/8", ""); code != 200 {
		t.Error(code, got)
	}
	if _, got := x.ask("radarr", "GET", "blocklist?page=1&pageSize=10", ""); strings.Contains(got, "CAM") || !strings.Contains(got, "1957.TS") {
		t.Error(got)
	}
	if l := x.s.changes.of("radarr"); len(l) != 1 || l[0].What != "blocklist/bulk" || string(l[0].Body) != `{"ids":[8]}` {
		t.Error("Radarr doesn't hear of it", l)
	}
	if p := newPast(x.s.past.dir).get("radarr"); p == nil || len(p.events) != 3 || len(p.blocked) != 1 {
		t.Error("the copy isn't kept")
	}
}

func TestAloneNames(t *testing.T) {
	x := newAloneWorld(t)
	code, got := x.ask("radarr", "GET", "moviefile?movieId=4", "")
	if code != 200 || !strings.Contains(got, `"customFormatScore":-10`) || !strings.Contains(got, `"name":"x265"`) {
		t.Error(code, got)
	}
	if _, got = x.ask("sonarr", "GET", "episodefile/70", ""); !strings.HasPrefix(got, "{") || !strings.Contains(got, "two.mkv") {
		t.Error(got)
	}
	if _, got = x.ask("sonarr", "GET", "episodefile?episodeFileIds=70&episodeFileIds=71", ""); strings.Count(got, `"relativePath"`) != 1 {
		t.Error(got)
	}
	if _, got = x.ask("sonarr", "GET", "rename?seriesId=3&seasonNumber=1", ""); !strings.Contains(got, `"newPath":"Season 1/The Show - S01E02 - Two WEBDL-1080p.mkv"`) || !strings.Contains(got, `"episodeNumbers":[2]`) || !strings.Contains(got, `"episodeFileId":70`) {
		t.Error(got)
	}
	if _, got = x.ask("sonarr", "GET", "rename?seriesId=3&seasonNumber=2", ""); strings.TrimSpace(got) != "[]" {
		t.Error(got)
	}
	if o := x.wait(t, "radarr", `{"name":"RenameFiles","movieId":4,"files":[]}`); o.Result != "successful" {
		t.Error(o)
	} else if _, err := os.Stat(x.root + "/films/Plan 9 (1957)/plan9.mkv"); err != nil {
		t.Error("it renames what nobody picked")
	}
	if o := x.wait(t, "radarr", `{"name":"RenameFiles","movieId":4,"files":[9]}`); o.Result != "successful" {
		t.Fatal(o)
	}
	for _, f := range []string{"Plan 9 (1957) WEBDL-1080p.mkv", "Plan 9 (1957) WEBDL-1080p.en.srt"} {
		if _, err := os.Stat(x.root + "/films/Plan 9 (1957)/" + f); err != nil {
			t.Error(err)
		}
	}
	if _, got = x.ask("radarr", "GET", "rename?movieId=4", ""); strings.TrimSpace(got) != "[]" {
		t.Error("it wants another name still", got)
	}
	os.Remove(x.root + "/shows/The Show/Season 1/two.mkv")
	if o := x.wait(t, "sonarr", `{"name":"RescanSeries","seriesId":3}`); o.Result != "successful" || !strings.HasPrefix(o.Message, "1 ") {
		t.Error(o)
	}
	if _, got = x.ask("sonarr", "GET", "episodefile?seriesId=3", ""); strings.Contains(got, "two.mkv") {
		t.Error("the file is still there", got)
	}
}

func TestAloneByHand(t *testing.T) {
	x := newAloneWorld(t)
	dir := x.root + "/complete/The.Show.S01E01.1080p.WEB-DL-GRP"
	os.MkdirAll(dir, 0o755)
	video := dir + "/The.Show.S01E01.1080p.WEB-DL-GRP.mkv"
	os.WriteFile(video, make([]byte, 1000), 0o644)
	os.WriteFile(dir+"/readme.nfo", nil, 0o644)
	x.slots[1] = fmt.Sprintf(`{"nzo_id":"ep","name":"The.Show.S01E01.1080p.WEB-DL-GRP","category":"tvCategory","status":"Completed","bytes":5,"storage":%q}`, dir)
	code, got := x.ask("sonarr", "GET", "manualimport?filterExistingFiles=true&folder="+url.QueryEscape(dir), "")
	if code != 200 || strings.Count(got, `"relativePath"`) != 1 || !strings.Contains(got, "The.Show.S01E01") {
		t.Fatal(code, got)
	}
	code, got = x.ask("sonarr", "POST", "manualimport", fmt.Sprintf(`[{"path":%q,"seriesId":3,"episodeIds":[31]}]`, video))
	if code != 202 || !strings.Contains(got, `"title":"One"`) || !strings.Contains(got, `"title":"The Show"`) {
		t.Error(code, got)
	}
	o := x.wait(t, "sonarr", fmt.Sprintf(`{"name":"ManualImport","importMode":"auto","files":[{"path":%q,"seriesId":3,"episodeIds":[31],"quality":{"quality":{"id":3,"name":"WEBDL-1080p"},"revision":{"version":1}},"languages":[{"id":1,"name":"English"}],"releaseGroup":"GRP","downloadId":"ep"}]}`, video))
	if o.Result != "successful" {
		t.Fatal(o)
	}
	if _, err := os.Stat(x.root + "/shows/The Show/Season 1/The Show - S01E01 - One WEBDL-1080p.mkv"); err != nil {
		t.Error(err)
	}
	if _, got = x.ask("sonarr", "GET", "episode/31", ""); !strings.Contains(got, `"hasFile":true`) {
		t.Error("the episode has no file", got)
	}
	if !slices.ContainsFunc(x.calls, func(c string) bool { return strings.HasPrefix(c, "/api history ep") }) {
		t.Error("it is still in SABnzbd", x.calls)
	}
	if o = x.wait(t, "sonarr", `{"name":"ManualImport","files":[{"path":"/nowhere.mkv","seriesId":3,"episodeIds":[31]}]}`); o.Result == "successful" {
		t.Error("it brought nothing in")
	}
}

func TestAloneSettings(t *testing.T) {
	x := newAloneWorld(t)
	if code, got := x.ask("radarr", "PUT", "indexer/7", `{"id":7,"name":"Some","priority":5,"fields":[{"name":"apiKey","value":"a-real-key","privacy":"apiKey"}]}`); code >= 300 || strings.Contains(got, "a-real-key") {
		t.Error(code, got)
	}
	if _, got := x.ask("radarr", "GET", "indexer", ""); strings.Contains(got, "a-real-key") || !strings.Contains(got, `"priority":5`) {
		t.Error(got)
	}
	if raw, _ := os.ReadFile(x.s.library.path("radarr")); strings.Contains(string(raw), "a-real-key") {
		t.Error("the key is in the copy")
	}
	if code, _ := x.ask("radarr", "PUT", "indexer/bulk", `{"ids":[7],"priority":9,"tags":[]}`); code >= 300 {
		t.Error(code)
	}
	if _, got := x.ask("radarr", "GET", "indexer/7", ""); !strings.Contains(got, `"priority":9`) {
		t.Error(got)
	}
	if code, got := x.ask("radarr", "POST", "downloadclient/testall", ""); code != 200 || strings.Count(got, `"isValid":true`) != 2 {
		t.Error(code, got)
	}
	if code, got := x.ask("radarr", "GET", "health", ""); code != 200 || !strings.Contains(got, "Radarr doesn't answer") || strings.Contains(got, "RootFolderCheck") {
		t.Error(code, got)
	}
	os.RemoveAll(x.root + "/films")
	if _, got := x.ask("radarr", "GET", "health", ""); !strings.Contains(got, "RootFolderCheck") {
		t.Error(got)
	}
	if code, _ := x.ask("radarr", "GET", "system/status", ""); code != 502 {
		t.Error("it makes something up", code)
	}
	if code, _ := x.ask("radarr", "POST", "command", `{"name":"DeleteEverything"}`); code != 502 {
		t.Error("it says it did something it doesn't know", code)
	}
}

func TestCompareAsks(t *testing.T) {
	x := newAloneWorld(t)
	e := x.s.engine("radarr")
	q := checkedAsk{"moviefile?movieId=4", "id", nil}
	mine := x.s.mine(e, q.ask)
	if why := q.differs(mine, mine); mine == nil || why != "" {
		t.Error(string(mine), why)
	}
	if why := q.differs(mine, json.RawMessage(strings.Replace(string(mine), "plan9.mkv", "other.mkv", 1))); !strings.Contains(why, "ath of 9") {
		t.Error(why)
	}
	if why := q.differs(mine, json.RawMessage(`[]`)); !strings.Contains(why, "only Plundarr") {
		t.Error(why)
	}
	x.s.compareScreens(context.Background(), e) // it isn't there, so there is nothing to compare
	if x.s.ledger.reason("radarr", leftAnswer, q.ask) != "" {
		t.Error("a server that isn't there counts")
	}
}

func TestQualityText(t *testing.T) {
	for raw, want := range map[string][3]string{
		`{"quality":{"name":"WEBDL-1080p"},"revision":{"version":1}}`:          {"WEBDL-1080p", "WEBDL-1080p", "WEBDL-1080p"},
		`{"quality":{"name":"WEBDL-1080p"},"revision":{"version":2}}`:          {"WEBDL-1080p Proper", "WEBDL-1080p v2", "WEBDL-1080p"},
		`{"quality":{"name":"WEBDL-1080p"},"revision":{"version":2,"real":1}}`: {"WEBDL-1080p Proper REAL", "WEBDL-1080p v2 REAL", "WEBDL-1080p"},
		`{"quality":{"name":"WEBDL-1080p"},"revision":{"version":1,"real":1}}`: {"WEBDL-1080p REAL", "WEBDL-1080p REAL", "WEBDL-1080p"},
	} {
		p := &placing{quality: qualityText(json.RawMessage(raw))}
		if got := [3]string{p.proper(false), p.proper(true), versionTail.ReplaceAllString(p.quality, "")}; got != want {
			t.Error(raw, got)
		}
	}
	if got := episodeTitles([]shelfEpisode{{Title: ".380"}}); got != "380" {
		t.Error(got)
	}
}

// A film Radarr had asked for comes in while Radarr is away.
func TestAloneUnstick(t *testing.T) {
	x := newAloneWorld(t)
	dir := x.root + "/complete/Plan.9.1957.2160p.WEB-GRP"
	film, err := os.ReadFile(video(t, "a.mkv", 80))
	if err != nil {
		t.Fatal(err)
	}
	os.WriteFile(dir+"/Plan.9.1957.2160p.WEB-GRP.mkv", film, 0o644)
	x.slots[1] = fmt.Sprintf(`{"nzo_id":"nzo5","name":"Plan.9.1957.2160p.WEB-GRP","category":"movieCategory","status":"Completed","bytes":2000,"storage":%q}`, dir)
	h := x.s.library.shelf["radarr"]
	h.Profiles = json.RawMessage(`[{"id":1,"name":"HD","upgradeAllowed":true,"cutoff":18,"items":[{"quality":{"id":3,"name":"WEBDL-1080p"},"allowed":true},{"quality":{"id":18,"name":"WEBDL-2160p"},"allowed":true}],"formatItems":[]}]`)
	e := x.s.engine("radarr")
	if err := x.s.unstick(context.Background(), e); err != nil {
		t.Fatal(err)
	}
	x.s.stuck.since["radarr nzo5"] = time.Now().Add(-10 * time.Minute)
	if err := x.s.unstick(context.Background(), e); err != nil {
		t.Fatal(err)
	}
	if l, _ := os.ReadDir(x.root + "/films/Plan 9 (1957)"); !slices.ContainsFunc(l, func(d os.DirEntry) bool { return d.Name() == "Plan 9 (1957) WEBDL-1080p.mkv" }) {
		t.Error("it isn't in the library", l, x.s.stuck.notices())
	}
	if _, err := os.Stat(x.root + "/films/Plan 9 (1957)/Plan 9 (1957) WEBDL-1080p.en.srt"); err != nil {
		t.Error("the subtitles are left behind", err)
	}
	if _, err := os.Stat(x.root + "/films/Plan 9 (1957)/plan9.mkv"); err == nil {
		t.Error("the old one is still there")
	}
	if _, got := x.ask("radarr", "GET", "movie/4", ""); !strings.Contains(got, `"sceneName":"Plan.9.1957.2160p.WEB-GRP"`) {
		t.Error("the copy doesn't have it", got)
	}
}
