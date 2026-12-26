package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func TestLibrary(t *testing.T) {
	now := time.Now().UTC().Truncate(time.Second)
	day := func(n int) string { return now.AddDate(0, 0, n).Format(time.RFC3339) }
	ep := func(id, n, days int, have, on bool, quality int) string {
		f := ""
		if have {
			f = fmt.Sprintf(`,"episodeFile":{"quality":{"quality":{"id":%d}}}`, quality)
		}
		return fmt.Sprintf(`{"id":%d,"seriesId":1,"seasonNumber":1,"episodeNumber":%d,"title":"E%d","hasFile":%v,"monitored":%v,"airDateUtc":%q,"runtime":30%s}`, id, n, n, have, on, day(days), f)
	}
	episodes := []string{ep(11, 1, -20, true, true, 1), ep(12, 2, -10, false, true, 0), ep(13, 3, 5, false, true, 0), ep(14, 4, -5, false, false, 0), ep(15, 5, -4, true, true, 3)}
	pick := func(which ...int) string {
		l := []string{}
		for _, n := range which {
			l = append(l, episodes[n])
		}
		return strings.Join(l, ",")
	}
	asked, wrong, down := map[string]int{}, false, false
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if down {
			panic(http.ErrAbortHandler)
		}
		q := r.URL.Query()
		p := strings.TrimPrefix(r.URL.Path, "/api/v3/")
		asked[p]++
		switch p {
		case "series":
			fmt.Fprint(w, `[{"id":1,"title":"The Show","monitored":true,"qualityProfileId":1,"tvdbId":7,"images":[{"url":"/MediaCover/1/poster.jpg"}]}]`)
		case "series/2":
			fmt.Fprint(w, `{"id":2,"title":"New Show"}`)
		case "qualityprofile":
			fmt.Fprint(w, `[{"id":1,"upgradeAllowed":true,"cutoff":3,"items":[{"quality":{"id":1},"allowed":true},{"quality":{"id":3},"allowed":true}]}]`)
		case "customformat":
			fmt.Fprint(w, `[]`)
		case "episode":
			fmt.Fprint(w, "["+strings.Join(episodes, ",")+"]")
		case "wanted/missing":
			l := pick(1)
			if q.Get("monitored") == "false" {
				l = pick(3)
			} else if wrong {
				l = pick(1, 2)
			}
			fmt.Fprint(w, `{"records":[`+l+`]}`)
		case "wanted/cutoff":
			fmt.Fprint(w, `{"records":[`+pick(0)+`]}`)
		case "calendar":
			l := pick(0, 1, 2, 4)
			if q.Get("unmonitored") == "true" {
				l = pick(0, 1, 2, 3, 4)
			}
			fmt.Fprint(w, "["+l+"]")
		case "/lookup/shows":
			fmt.Fprint(w, `{"id":70,"name":"The Show","premiered":"2020-01-02","averageRuntime":30,"image":{"original":"http://a/b.jpg"}}`)
		case "/shows/70/episodes":
			fmt.Fprintf(w, `[{"season":1,"number":1,"airstamp":%q},{"season":1,"number":2,"airstamp":%q}]`, day(-20), day(-14))
		default:
			w.WriteHeader(404)
		}
	}))
	defer web.Close()
	_, s := newArrWorld(t)
	s.library, s.changes = newLibrary(t.TempDir()), newChanges(t.TempDir())
	s.library.maze = web.URL + "/"
	e := &Engine{ID: "sonarr", Name: "Sonarr", API: "v3", URL: web.URL, Key: "k"}
	s.engines = []*Engine{e}
	c := context.Background()
	for range 2 {
		if err := s.copyLibrary(c, e); err != nil {
			t.Fatal(err)
		}
	}
	if asked["episode"] != 1 {
		t.Error("episodes of a show that didn't change are read again:", asked["episode"])
	}
	s.mazeDates(c)
	if err := s.compare(c, e); err != nil {
		t.Fatal(err)
	}
	got := s.library.report["sonarr"]
	if !got.Same || got.Counts["wanted"] != 1 || got.Dates["same"] != 1 || got.Dates["other"] != 1 || got.Dates["unknown"] != 3 {
		t.Errorf("%+v", got)
	}
	wrong = true
	s.compare(c, e)
	if got = s.library.report["sonarr"]; got.Same || len(got.Differences) != 1 {
		t.Errorf("a difference isn't seen: %+v", got)
	}
	if m := s.library.of("sonarr").Dates[7]; m.About == nil || m.About.Name != "The Show" || m.About.Image.Original == "" || got.Shows["other"] != 1 || len(got.OtherShows) != 1 {
		t.Errorf("the show isn't compared with TVmaze: %+v %+v", m, got)
	}
	// A show that was only just added comes along when it's needed, and the copy that others hold stays as it was.
	held, before := s.library.of("sonarr"), asked["episode"]
	for range 2 {
		if err := s.copyOne(c, e, 2, false); err != nil {
			t.Fatal(err)
		}
	}
	s.copyOne(c, e, 1, false)
	if h := s.library.of("sonarr"); h.Titles[2] == nil || h.Titles[1] == nil || len(h.Episodes[2].List) != 5 || held.Titles[2] != nil || asked["episode"] != before+1 {
		t.Error("a new show isn't added to the copy:", asked["episode"]-before)
	}
	// It is still there after a restart.
	if l := newLibrary(s.library.dir); len(l.of("sonarr").Episodes[1].List) != 5 || l.of("sonarr").Dates[7].ID != 70 {
		t.Error("the copy wasn't kept")
	}
	// A file that was only just put in place is there before Sonarr knows.
	g := httptest.NewRecorder()
	fresh := &placing{to: "/shows/The Show/Season 1/x.mkv", look: importable{Quality: json.RawMessage(`{}`), Languages: json.RawMessage(`[]`)}}
	fresh.look.Episodes = []struct{ ID int }{{12}}
	s.register.add("sonarr", 1, 1, fresh, 5)
	s.withOwn(e, proxyFor(e)).ServeHTTP(g, httptest.NewRequest("GET", "/sonarr/api/v3/episode?seriesId=1", nil))
	if got := g.Body.String(); strings.Count(got, `"hasFile":true`) != 3 || !strings.Contains(got, `"episodeFileId":1000000001`) {
		t.Error(g.Code, got)
	}
	s.register.known("sonarr", fresh.to, 5)
	// Sonarr is down: its lists come from the copy, and changes don't seem to work.
	down = true
	h := s.withOwn(e, proxyFor(e))
	ask := func(method, p string) (int, string) {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest(method, "/sonarr/api/v3/"+p, nil))
		return w.Code, w.Body.String()
	}
	for p, want := range map[string]int{"series": 2, "episode?seriesId=1": 5, "calendar?start=" + day(-30) + "&end=" + day(30): 4, "episode?seriesId=1&seasonNumber=2": 0} {
		code, body := ask("GET", p)
		var l []json.RawMessage
		if json.Unmarshal([]byte(body), &l); code != 200 || len(l) != want {
			t.Error(p, code, body)
		}
	}
	if _, b := ask("GET", "series/1"); !strings.Contains(b, `"/sonarr/MediaCover/1/poster.jpg"`) {
		t.Error(b)
	}
	if _, b := ask("GET", "wanted/missing?pageSize=5&includeSeries=true"); !strings.Contains(b, `"totalRecords":1`) || !strings.Contains(b, `"series":{`) {
		t.Error(b)
	}
	if code, _ := ask("GET", "queue"); code != 502 {
		t.Error("queue", code)
	}
	if code, _ := ask("DELETE", "series/1"); code != 200 || len(s.changes.of("sonarr")) != 1 { // it hears of it later
		t.Error("delete", code)
	}
	if code, _ := ask("DELETE", "queue/1"); code != 502 {
		t.Error("delete from the queue", code)
	}
}

// Radarr took another release by itself just after Plundarr. Older ones and ones someone picked stay.
func TestTwins(t *testing.T) {
	at := time.Now().UTC()
	gone := ""
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch p := strings.TrimPrefix(r.URL.Path, "/api/v3/"); {
		case p == "queue":
			fmt.Fprint(w, `{"records":[{"id":1,"movieId":4,"downloadId":"mine"},{"id":2,"movieId":4,"downloadId":"rss"},{"id":3,"movieId":4,"downloadId":"old"},{"id":4,"movieId":4,"downloadId":"picked"},{"id":5,"movieId":9,"downloadId":"other"}]}`)
		case p == "history/movie":
			row := func(id, how string, d time.Duration) string {
				return fmt.Sprintf(`{"downloadId":%q,"date":%q,"data":{"releaseSource":%q}}`, id, at.Add(d).Format(time.RFC3339Nano), how)
			}
			fmt.Fprint(w, "["+row("RSS", "Rss", time.Second)+","+row("old", "Rss", -time.Hour)+","+row("picked", "InteractiveSearch", time.Second)+"]")
		case r.Method == "DELETE":
			gone += p + "?" + r.URL.RawQuery + " "
		}
	}))
	defer web.Close()
	_, s := newArrWorld(t)
	s.engines = []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: web.URL, Key: "k"}}
	s.dropTwins(context.Background(), Sent{ID: "mine", Engine: "radarr", Movie: 4, At: at})
	if gone != "queue/2?removeFromClient=true&blocklist=false&skipRedownload=true " {
		t.Error(gone)
	}
}

// Against the real servers. Only reads.
func TestLiveLibrary(t *testing.T) {
	if os.Getenv("LIVE") == "" {
		t.Skip()
	}
	_, s := newArrWorld(t)
	s.engines, s.library = EnginesFromEnv(), newLibrary(t.TempDir())
	for _, id := range []string{"radarr", "sonarr"} {
		e, at := s.engine(id), time.Now()
		if err := s.copyLibrary(context.Background(), e); err != nil {
			t.Fatal(err)
		}
		took := time.Since(at)
		if err := s.compare(context.Background(), e); err != nil {
			t.Fatal(err)
		}
		r := s.library.report[id]
		t.Logf("%s copied in %.1f s: same %v %v", id, took.Seconds(), r.Same, r.Counts)
		for _, d := range r.Differences[:min(25, len(r.Differences))] {
			t.Log("   ", d)
		}
	}
}

func TestBelow(t *testing.T) {
	const items = `"cutoff":3,"items":[{"quality":{"id":1},"allowed":false},{"quality":{"id":2},"allowed":true},{"quality":{"id":3},"allowed":true}]`
	low := (&shelf{Profiles: []byte(`[{"id":1,"upgradeAllowed":true,` + items + `},{"id":2,"upgradeAllowed":false,` + items + `}]`)}).below()
	if !low[1][1] || !low[1][2] || low[1][3] || !low[2][1] || low[2][2] || low[2][3] {
		t.Error(low)
	}
}
