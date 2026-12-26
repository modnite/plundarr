package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func TestShowWhileSonarrIsAway(t *testing.T) {
	const show = `{"id":70,"name":"The New & Show","status":"Running","premiered":"2024-02-03","averageRuntime":40,"genres":["Science-Fiction"],"network":{"name":"N"},"summary":"<p>A &amp; B</p>","externals":{"thetvdb":77,"imdb":"tt7"},"image":{"original":"https://a/b.jpg"}}`
	later := time.Now().AddDate(0, 0, 9).UTC()
	maze := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/search/shows" && r.URL.Query().Get("q") == "new show":
			fmt.Fprintf(w, `[{"show":{"id":1,"name":"Not at TVDB","externals":{"thetvdb":null}}},{"show":{"id":2,"name":"Other","premiered":"1999-01-01","externals":{"thetvdb":5}}},{"show":%s}]`, show)
		case r.URL.Path == "/search/shows":
			io.WriteString(w, `[]`)
		case r.URL.Path == "/lookup/shows" && r.URL.Query().Get("thetvdb") == "77":
			io.WriteString(w, show)
		case r.URL.Path == "/shows/70/episodes":
			fmt.Fprintf(w, `[{"id":1,"season":1,"number":1,"name":"One","airdate":"2024-02-03","airstamp":"2024-02-04T01:00:00+00:00","runtime":40},{"id":2,"season":2,"number":1,"name":"Two","airdate":%q,"airstamp":%q,"runtime":40},{"id":3,"season":2,"number":null,"name":"Special"}]`,
				later.Format(time.DateOnly), later.Format(time.RFC3339))
		default:
			w.WriteHeader(404)
		}
	}))
	defer maze.Close()
	away, series, posted := true, `{"id":1,"title":"Old","tvdbId":7}`, []string{}
	sonarr := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if away {
			c, _, _ := w.(http.Hijacker).Hijack()
			c.Close()
			return
		}
		w.Header().Set("Content-Type", "application/json")
		switch p := strings.TrimPrefix(r.URL.Path, "/api/v3/"); {
		case p == "series" && r.Method == "POST":
			b, _ := io.ReadAll(r.Body)
			posted = append(posted, string(b))
			series += `,{"id":2,"title":"The New & Show","tvdbId":77}`
			w.WriteHeader(201)
			io.WriteString(w, `{"id":2}`)
		case p == "series":
			io.WriteString(w, "["+series+"]")
		case p == "series/lookup" && r.URL.Query().Get("term") == "tvdb:77":
			io.WriteString(w, `[{"title":"The New & Show","tvdbId":77,"titleSlug":"new-show","monitored":false,"seasons":[{"seasonNumber":1,"monitored":true}]}]`)
		case p == "rootfolder":
			io.WriteString(w, `[{"id":1,"path":"/shows"}]`)
		default:
			io.WriteString(w, `[]`)
		}
	}))
	defer sonarr.Close()
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.library, s.soons = newLibrary(dir), newSoons(dir)
	s.library.maze = maze.URL + "/"
	e := &Engine{ID: "sonarr", Name: "Sonarr", API: "v3", URL: sonarr.URL, Key: "k"}
	s.engines = []*Engine{e}
	c := context.Background()
	h := s.withOwn(e, proxyFor(e))
	ask := func(method, what, body string) (int, string) {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest(method, "/sonarr/api/v3/"+what, strings.NewReader(body)))
		return w.Code, w.Body.String()
	}
	away = false
	if err := s.copyLibrary(c, e); err != nil {
		t.Fatal(err)
	}
	away = true
	if code, b := ask("GET", "rootfolder", ""); code != 200 || !strings.Contains(b, `"/shows"`) {
		t.Error("the folders:", code, b)
	}
	// The year behind the title doesn't get in the way, and puts the right one first.
	code, b := ask("GET", "series/lookup?term=new+show+2024", "")
	var l []map[string]any
	if json.Unmarshal([]byte(b), &l); code != 200 || len(l) != 2 || l[0]["tvdbId"] != 77.0 || l[0]["overview"] != "A & B" || l[0]["year"] != 2024.0 || l[0]["remotePoster"] != "https://a/b.jpg" {
		t.Fatal(code, b)
	}
	l[0]["qualityProfileId"], l[0]["rootFolderPath"], l[0]["addOptions"] = 4, "/shows", map[string]any{"monitor": "future", "searchForMissingEpisodes": true}
	body, _ := json.Marshal(l[0])
	code, b = ask("POST", "series", string(body))
	var made struct {
		ID, QualityProfileID int
		Path                 string
		Seasons              []any
	}
	if json.Unmarshal([]byte(b), &made); code != 201 || made.ID != soonTitle+77 || made.QualityProfileID != 4 || made.Path != "/shows/The New & Show" || len(made.Seasons) != 2 {
		t.Fatal(code, b)
	}
	if _, b = ask("GET", "series", ""); !strings.Contains(b, "The New") || !strings.Contains(b, "Old") {
		t.Error("the show isn't with the others:", b)
	}
	_, b = ask("GET", fmt.Sprintf("episode?seriesId=%d", made.ID), "")
	var eps []struct {
		Title     string
		Monitored bool
	}
	if json.Unmarshal([]byte(b), &eps); len(eps) != 2 || eps[0].Monitored || !eps[1].Monitored {
		t.Error("the episodes:", b)
	}
	if len(s.library.of("sonarr").Titles) != 1 {
		t.Error("what Plundarr searches for has a show that Sonarr doesn't have")
	}
	if code, _ = ask("POST", "series", `{"title":"Old","tvdbId":7}`); code != 502 {
		t.Error("a show that is there is added again:", code)
	}
	// It is kept through a restart, and stays until Sonarr is back.
	s.soons = newSoons(dir)
	if err := s.handOver(c, e); err == nil || len(s.soons.of("sonarr")) != 1 {
		t.Error("the show is gone while Sonarr is away:", err)
	}
	away = false
	for range 2 {
		if err := s.handOver(c, e); err != nil {
			t.Fatal(err)
		}
	}
	if len(posted) != 1 || len(s.soons.of("sonarr")) != 0 || !strings.Contains(posted[0], `"titleSlug":"new-show"`) || !strings.Contains(posted[0], `"qualityProfileId":4`) || !strings.Contains(posted[0], `"monitor":"future"`) || strings.Contains(posted[0], fmt.Sprint(soonTitle+77)) {
		t.Error(posted, s.soons.of("sonarr"))
	}
	// With Sonarr there, adding goes to Sonarr itself.
	if code, _ = ask("POST", "series", `{"title":"Third","tvdbId":78}`); code != 201 || len(posted) != 2 || len(s.soons.of("sonarr")) != 0 {
		t.Error(code, posted)
	}
}

// Against the real servers. Adds a show without following it, and takes it away again.
func TestLiveShow(t *testing.T) {
	if os.Getenv("LIVE_SHOW") == "" {
		t.Skip()
	}
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.engines, s.library, s.soons = EnginesFromEnv(), newLibrary(dir), newSoons(dir)
	e, c := s.engine("sonarr"), context.Background()
	h := &shelf{}
	if err := s.arr(c, e, "GET", "qualityprofile", nil, &h.Profiles); err != nil {
		t.Fatal(err)
	}
	var roots []struct{ Path string }
	var profiles []struct{ ID int }
	json.Unmarshal(h.Profiles, &profiles)
	if err := s.arr(c, e, "GET", "rootfolder", nil, &roots); err != nil {
		t.Fatal(err)
	}
	l, err := s.lookupShow(c, os.Getenv("LIVE_SHOW"))
	if err != nil || len(l) == 0 {
		t.Fatal(err, l)
	}
	x := l[0]
	var there []struct{ TVDbID int }
	if err := s.arr(c, e, "GET", "series", nil, &there); err != nil {
		t.Fatal(err)
	}
	for _, y := range there {
		if y.TVDbID == x["tvdbId"] {
			t.Fatal("that show is in the library, so it isn't one to test with")
		}
	}
	x["qualityProfileId"], x["rootFolderPath"], x["monitored"] = profiles[0].ID, roots[0].Path, false
	x["addOptions"] = map[string]any{"monitor": "none", "searchForMissingEpisodes": false}
	body, _ := json.Marshal(x)
	if _, err := s.addSoon(c, e, body); err != nil {
		t.Fatal(err)
	}
	waiting := s.soons.of("sonarr")[0]
	t.Logf("%v: %d episodes from TVmaze", x["title"], len(waiting.Episodes))
	if err := s.handOver(c, e); err != nil || len(s.soons.of("sonarr")) != 0 {
		t.Fatal(err)
	}
	var have []struct {
		ID, TVDbID       int
		Title, Path      string
		Monitored        bool
		QualityProfileID int
	}
	s.arr(c, e, "GET", "series", nil, &have)
	for _, y := range have {
		if y.TVDbID == waiting.TVDb {
			t.Logf("Sonarr has it: %+v", y)
			time.Sleep(6 * time.Second)
			var eps []struct{ Monitored bool }
			s.arr(c, e, "GET", fmt.Sprintf("episode?seriesId=%d", y.ID), nil, &eps)
			t.Logf("%d episodes at Sonarr", len(eps))
			if err := s.arr(c, e, "DELETE", fmt.Sprintf("series/%d?deleteFiles=false", y.ID), nil, nil); err != nil {
				t.Error("it is still there:", err)
			}
			return
		}
	}
	t.Error("Sonarr doesn't have it")
}
