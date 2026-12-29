package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// What Radarr does by itself is counted, and the history of a film that is gone goes with it.
func TestTheirOwnWork(t *testing.T) {
	now := time.Now().UTC().Truncate(time.Second)
	event := func(id, movie int, kind, title, more string) string {
		return fmt.Sprintf(`{"id":%d,"movieId":%d,"eventType":%q,"sourceTitle":%q,"date":%q,"downloadId":"x","data":{%s}}`,
			id, movie, kind, title, now.Add(time.Duration(id-100)*time.Minute).Format(time.RFC3339), more)
	}
	events := []string{event(1, 1, "grabbed", "Some.Film.2021-OLD", `"releaseSource":"Rss"`)}
	films := `[{"id":1,"title":"Some Film","year":2021},{"id":2,"title":"Another","year":2020}]`
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		all := strings.Join(events, ",")
		switch strings.TrimPrefix(r.URL.Path, "/api/v3/") {
		case "movie":
			fmt.Fprint(w, films)
		case "qualityprofile", "customformat", "rootfolder", "tag":
			fmt.Fprint(w, `[]`)
		case "history":
			fmt.Fprintf(w, `{"totalRecords":%d,"records":[%s]}`, len(events), all)
		case "history/since":
			fmt.Fprint(w, "["+all+"]")
		case "blocklist":
			fmt.Fprint(w, `{"totalRecords":0,"records":[]}`)
		default:
			w.WriteHeader(404)
		}
	}))
	defer web.Close()
	_, s := newArrWorld(t)
	s.library, s.ledger, s.past = newLibrary(t.TempDir()), newLedger(t.TempDir()), newPast(t.TempDir())
	e := &Engine{ID: "radarr", Name: "Radarr", API: "v3", URL: web.URL, Key: "k"}
	s.engines = []*Engine{e}
	round := func() {
		t.Helper()
		if err := s.copyLibrary(t.Context(), e); err != nil {
			t.Fatal(err)
		}
		if err := s.copyPast(t.Context(), e); err != nil {
			t.Fatal(err)
		}
	}
	round()
	if n := len(s.ledger.Last); n != 0 {
		t.Errorf("what was there before counts too: %+v", s.ledger.Last)
	}
	events = append(events, event(2, 2, "grabbed", "Another.2020-GRP", `"releaseSource":"InteractiveSearch"`), event(3, 2, "downloadFolderImported", "Another.2020-GRP", ""),
		event(4, 2, "movieFileDeleted", "/data/x.mkv", `"reason":"Manual"`))
	round()
	round()
	left := s.ledger.day("radarr").Left
	if left[leftDownload] != 1 || left[leftImport] != 1 || len(s.ledger.Last) != 2 || s.ledger.Last[0].Title != "Another.2020-GRP" {
		t.Errorf("%v %+v", left, s.ledger.Last)
	}
	if n := len(s.past.get("radarr").events); n != 4 {
		t.Error(n, "events")
	}
	films, events = `[{"id":1,"title":"Some Film","year":2021}]`, events[:1]
	time.Sleep(10 * time.Millisecond)
	round()
	if l := s.past.get("radarr").events; len(l) != 1 || l[1] == nil {
		t.Errorf("the history of a film that is gone stays: %v", l)
	}
}

// A film is known from the moment it is added.
func TestNamesOfNewTitle(t *testing.T) {
	asked := 0
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch strings.TrimPrefix(r.URL.Path, "/api/v3/") {
		case "movie/5":
			fmt.Fprint(w, `{"id":5,"title":"Brand New","year":2021,"qualityProfileId":1,"originalLanguage":{"id":1,"name":"English"}}`)
		case "parse":
			asked++
			fmt.Fprint(w, `{"movie":{"id":5},"parsedMovieInfo":{"quality":{"quality":{"id":7}}}}`)
		default:
			w.WriteHeader(404)
		}
	}))
	defer web.Close()
	_, s := newArrWorld(t)
	s.library, s.ledger = newLibrary(t.TempDir()), newLedger(t.TempDir())
	s.library.shelf["radarr"] = &shelf{At: time.Now(), Titles: map[int]json.RawMessage{}, Formats: json.RawMessage(`[]`)}
	s.engines = []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: web.URL, Key: "k"}}
	f := &found{}
	f.Title = "Brand.New.2021.1080p.BluRay.x264-GRP"
	s.judge(t.Context(), s.engines[0], &target{Engine: "radarr", Movie: 5, title: "Brand New"}, []*found{f})
	if asked != 0 || s.ledger.day("radarr").Own["names read"] != 1 {
		t.Errorf("Radarr was asked %d times: %+v", asked, s.ledger.Last)
	}
}

func TestSeasonThenNumber(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	l := []json.RawMessage{}
	for n := range 24 {
		l = append(l, raw(fmt.Sprintf(`{"id":%d,"seasonNumber":2,"episodeNumber":%d,"sceneSeasonNumber":2,"sceneEpisodeNumber":%d}`, 201+n, n+1, n+1)))
	}
	b := newBook(&shelf{At: time.Now(), Formats: raw(`[]`), Titles: map[int]json.RawMessage{
		4: raw(`{"id":4,"title":"Some Anime: Long Name","seriesType":"standard","useSceneNumbering":true,"originalLanguage":{"id":8},"alternateTitles":[{"title":"Some Anime"},{"title":"Some Anime S2","sceneSeasonNumber":2}]}`)},
		Episodes: map[int]*shelfShow{4: {List: l}}}, false)
	for name, want := range map[string]int{"Some Anime S2  09 (720p) [D59CD16E]": 209, "Some Anime S2 - 24 (1080p) [D59CD16E]": 224, "[Sub] Some Anime S2 - 09 (720p) [D59CD16E]": 209} {
		if p := b.guess(name); p == nil || len(p.Episodes) != 1 || p.Episodes[0].ID != want {
			t.Errorf("%s: %+v", name, p)
		}
		if p := b.read(name); p != nil && len(p.Episodes) != 1 {
			t.Errorf("%s is read as %d episodes", name, len(p.Episodes))
		}
	}
	for _, name := range []string{"Some.Anime.S02.1080p.BluRay.x264-GRP", "Some Anime S2 (1080p) [D59CD16E]"} {
		if p := b.guess(name); p == nil || len(p.Episodes) != 24 {
			t.Errorf("%s isn't all of the season: %+v", name, p)
		}
	}
}

// Radarr passes over small words, and so does Plundarr when the year is right.
func TestSmallWords(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	b := newBook(&shelf{At: time.Now(), Formats: raw(`[]`), Titles: map[int]json.RawMessage{
		1: raw(`{"id":1,"title":"Baker & the Bread Factory","year":1971,"originalLanguage":{"id":1}}`),
		2: raw(`{"id":2,"title":"King of Town","year":2001,"originalLanguage":{"id":1}}`),
		3: raw(`{"id":3,"title":"King and Town","year":2001,"originalLanguage":{"id":1}}`)}}, true)
	for name, want := range map[string]int{"Baker.the.Bread.Factory.1971.1080p.BluRay.x264-GRP": 1, "Baker.and.the.Bread.Factory.1971.1080p.BluRay.x264-GRP": 1, "Baker.Bread.Factory.1971.1080p.BluRay.x264-GRP": 1,
		"Baker.the.Bread.Factory.2005.1080p.BluRay.x264-GRP": 0, "Baker.the.Bread.1971.1080p.BluRay.x264-GRP": 0, "King.of.Town.2001.1080p.BluRay.x264-GRP": 2, "King.Town.2001.1080p.BluRay.x264-GRP": 0} {
		got := 0
		if p := b.read(name); p != nil {
			got = p.Movie.ID
		}
		if got != want {
			t.Errorf("%s: %d, not %d", name, got, want)
		}
	}
}
