package main

import (
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

func TestSets(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	now := time.Now()
	h := &shelf{At: now.Add(-time.Hour), Titles: map[int]json.RawMessage{1: raw(`{"id":1,"tmdbId":11}`)}, Also: map[string]json.RawMessage{
		"collection": raw(`[{"id":1,"tmdbId":100,"title":"C","monitored":true,"rootFolderPath":"/m","qualityProfileId":2,"searchOnAdd":true,"minimumAvailability":"released","movies":[{"tmdbId":11},{"tmdbId":12}]},
			{"id":2,"tmdbId":200,"title":"D","monitored":false,"movies":[{"tmdbId":21}]}]`),
		"exclusions": raw(`[{"id":1,"tmdbId":14}]`)}}
	h.Sets = map[int]*setFacts{100: {At: now, Films: map[int]string{11: "a", 12: "removed by someone", 13: "new", 14: "excluded"}}, 200: {At: now, Films: map[int]string{21: "x", 22: "not followed"}}}
	if l := h.news(); len(l) != 1 || l[0]["tmdbId"] != 13 || l[0]["qualityProfileId"] != 2 || l[0]["rootFolderPath"] != "/m" {
		t.Error(l)
	}
	if same, others := h.againstSets(); same != 0 || len(others) != 2 || !strings.Contains(others[0], "only TMDB has new") {
		t.Error(same, others)
	}
	h.At = now.Add(time.Second)
	if l := h.news(); len(l) != 0 {
		t.Error("Radarr has looked since:", l)
	}
}

func TestOtherSettings(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	h := &shelf{Also: map[string]json.RawMessage{
		"collection": raw(`[{"id":1,"tmdbId":100,"title":"C","monitored":false,"movies":[{"tmdbId":11}]}]`), "exclusions": raw(`[]`), "indexer": raw(`[{"id":1}]`),
		"qualitydefinition": raw(`[{"id":1,"title":"A","maxSize":5},{"id":2,"title":"B","maxSize":6}]`), "config/naming": raw(`{"id":1,"renameMovies":true,"standardMovieFormat":"x"}`)}}
	for n, c := range []struct{ method, what, body, kind, want string }{
		{"PUT", "collection/1", `{"id":1,"monitored":true}`, "collection", `[{"id":1,"monitored":true,"movies":[{"tmdbId":11}],"title":"C","tmdbId":100}]`},
		{"PUT", "qualitydefinition/update", `[{"id":2,"maxSize":9}]`, "qualitydefinition", `[{"id":1,"maxSize":5,"title":"A"},{"id":2,"maxSize":9,"title":"B"}]`},
		{"PUT", "qualitydefinition/1", `{"id":1,"maxSize":7}`, "qualitydefinition", `[{"id":1,"maxSize":7,"title":"A"},{"id":2,"title":"B","maxSize":6}]`},
		{"PUT", "config/naming/1", `{"id":1,"renameMovies":false}`, "config/naming", `{"id":1,"renameMovies":false,"standardMovieFormat":"x"}`},
		{"PUT", "config/naming", `{"renameMovies":false}`, "config/naming", `{"id":1,"renameMovies":false,"standardMovieFormat":"x"}`},
		{"POST", "exclusions", `{"tmdbId":5}`, "exclusions", `[{"id":77,"tmdbId":5}]`},
	} {
		x := change{Engine: "radarr", Method: c.method, What: c.what, Body: raw(c.body), New: 77}
		if !x.known() {
			t.Error(n, "isn't known")
		}
		was := fmt.Sprint(string(h.Also[c.kind]))
		got, _, err := h.apply(x)
		if err != nil || !sameJSON(got.Also[c.kind], raw(c.want)) {
			t.Error(n, err, string(got.Also[c.kind]))
		}
		if string(h.Also[c.kind]) != was {
			t.Error(n, "changed the shelf in use")
		}
	}
	for _, what := range []string{"indexer/schema", "config/host", "collection"} {
		if c := (change{Engine: "radarr", Method: "PUT", What: what}); c.known() {
			t.Error(what, "is known")
		}
	}
	if !alike(raw(`{"id":1,"a":1}`), raw(`{"a":1}`)) || alike(raw(`{"a":2}`), raw(`{"a":1}`)) {
		t.Error("settings without a list aren't compared")
	}

	_, s := newArrWorld(t)
	s.library, s.soons = newLibrary(t.TempDir()), newSoons(t.TempDir())
	s.library.shelf["radarr"] = h
	for what, want := range map[string]string{"config/naming": "renameMovies", "collection": `"title":"C"`, "qualitydefinition": "maxSize", "collection?tmdbId=100": "movies", "indexer": `[{"id":1}]`, "wanted/other": ""} {
		w := httptest.NewRecorder()
		p, query, _ := strings.Cut(what, "?")
		q, _ := url.ParseQuery(query)
		if ok := s.fromCopy(&Engine{ID: "radarr", Name: "Radarr"}, p, q, w); ok != (want != "") || !strings.Contains(w.Body.String(), want) {
			t.Error(what, ok, w.Body.String())
		}
	}
}
