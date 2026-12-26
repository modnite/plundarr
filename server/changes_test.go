package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

func testShelf() *shelf {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	return &shelf{
		At:       time.Now(),
		Titles:   map[int]json.RawMessage{3: raw(`{"id":3,"title":"The Show","tvdbId":9,"monitored":true,"qualityProfileId":1,"path":"/shows/The Show","tags":[1],"seasonFolder":true,"seriesType":"standard","seasons":[{"seasonNumber":1,"monitored":true,"statistics":{"episodeCount":2}},{"seasonNumber":2,"monitored":false}]}`)},
		Episodes: map[int]*shelfShow{3: {List: []json.RawMessage{raw(`{"id":31,"seriesId":3,"seasonNumber":1,"episodeNumber":1,"monitored":true}`), raw(`{"id":32,"seriesId":3,"seasonNumber":1,"episodeNumber":2,"monitored":false}`), raw(`{"id":33,"seriesId":3,"seasonNumber":2,"episodeNumber":1,"monitored":false}`)}}},
		Profiles: raw(`[{"id":1,"name":"HD"},{"id":2,"name":"4K"}]`), Tags: raw(`[{"id":1,"label":"a"},{"id":2,"label":"b"}]`), Formats: raw(`[{"id":5,"name":"x265"}]`),
	}
}

func followed(h *shelf) string {
	out := ""
	for _, raw := range h.Episodes[3].List {
		var e shelfItem
		json.Unmarshal(raw, &e)
		out += map[bool]string{true: "+", false: "-"}[e.On]
	}
	return out
}

func TestApply(t *testing.T) {
	for _, c := range []struct{ method, what, body, field, want, episodes string }{
		{"PUT", "series/3", `{"monitored":false,"title":"Old name"}`, "monitored", `false`, "+--"},
		{"PUT", "series/3", `{"monitored":false,"title":"Old name"}`, "title", `"The Show"`, "+--"},
		{"PUT", "series/3", `{"seasons":[{"seasonNumber":1,"monitored":true},{"seasonNumber":2,"monitored":true}]}`, "monitored", `true`, "+-+"},
		{"PUT", "series/3", `{"seasons":[{"seasonNumber":1,"monitored":false},{"seasonNumber":2,"monitored":false}]}`, "qualityProfileId", `1`, "---"},
		{"PUT", "series/3", `{"path":"/shows/Other"}`, "path", `"/shows/Other"`, "+--"},
		{"PUT", "series/editor", `{"seriesIds":[3],"qualityProfileId":2}`, "qualityProfileId", `2`, "+--"},
		{"PUT", "series/editor", `{"seriesIds":[3],"rootFolderPath":"/more/"}`, "path", `"/more/The Show"`, "+--"},
		{"PUT", "series/editor", `{"seriesIds":[3],"rootFolderPath":"/shows"}`, "path", `"/shows/The Show"`, "+--"},
		{"PUT", "series/editor", `{"seriesIds":[3],"tags":[2],"applyTags":"add"}`, "tags", `[1,2]`, "+--"},
		{"PUT", "series/editor", `{"seriesIds":[3],"tags":[1],"applyTags":"remove"}`, "tags", `[]`, "+--"},
		{"PUT", "series/editor", `{"seriesIds":[3],"tags":[2],"applyTags":"replace"}`, "tags", `[2]`, "+--"},
		{"PUT", "episode/monitor", `{"episodeIds":[32,33],"monitored":true}`, "monitored", `true`, "+++"},
		{"PUT", "episode/31", `{"id":31,"monitored":false}`, "monitored", `true`, "---"},
	} {
		h := testShelf()
		n, _, err := h.apply(change{Engine: "sonarr", Method: c.method, What: c.what, Body: json.RawMessage(c.body)})
		if err != nil {
			t.Error(c, err)
			continue
		}
		if got := string(fieldsOf(n.Titles[3])[c.field]); got != c.want || followed(n) != c.episodes {
			t.Errorf("%s %s: %s %s", c.what, c.body, got, followed(n))
		}
		if len(unlike(h, testShelf(), 3)) != 0 {
			t.Error("the copy others are reading was changed:", c)
		}
		if !strings.Contains(string(n.Titles[3]), `"episodeCount":2`) {
			t.Error("the counts of a season are lost:", c)
		}
	}
	h := testShelf()
	del := func(what string) (*shelf, error) {
		n, _, err := h.apply(change{Engine: "sonarr", Method: "DELETE", What: what})
		return n, err
	}
	if n, err := del("series/3"); err != nil || len(n.Titles)+len(n.Episodes) != 0 || len(h.Titles) != 1 {
		t.Error("removing a title:", err)
	}
	if _, err := del("qualityprofile/1"); err == nil {
		t.Error("a profile in use can be removed")
	}
	if n, err := del("qualityprofile/2"); err != nil || strings.Contains(string(n.Profiles), "4K") {
		t.Error("removing a profile:", err)
	}
	if _, err := del("tag/1"); err == nil {
		t.Error("a tag in use can be removed")
	}
	if n, _, err := h.apply(change{Engine: "sonarr", Method: "PUT", What: "qualityprofile/2", Body: json.RawMessage(`{"name":"UHD"}`)}); err != nil || !strings.Contains(string(n.Profiles), "UHD") || !strings.Contains(string(n.Profiles), "HD") {
		t.Error("changing a profile:", err)
	}
	for _, what := range []string{"series/8", "tag/9"} {
		if _, err := del(what); codeOf(err) != 404 {
			t.Error(what, err)
		}
	}
	for _, c := range []change{{Engine: "sonarr", Method: "PUT", What: "movie/3"}, {Engine: "sonarr", Method: "POST", What: "series"}, {Engine: "radarr", Method: "PUT", What: "episode/monitor"}, {Engine: "sonarr", Method: "DELETE", What: "series/lookup"}} {
		if c.known() {
			t.Error("taken for a change it knows:", c)
		}
	}
}

// A Sonarr that is there or not, and does what a change says, or something else.
type fakeSonarr struct {
	sync.Mutex
	h          *shelf
	away, odd  bool
	busy       bool
	heard      []string
	refuseNext bool
	last       int
}

func (f *fakeSonarr) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.Lock()
	defer f.Unlock()
	if f.away {
		panic(http.ErrAbortHandler)
	}
	what := strings.TrimPrefix(r.URL.Path, "/api/v3/")
	if r.Method != "GET" {
		body, _ := io.ReadAll(r.Body)
		f.heard = append(f.heard, r.Method+" "+what+"?"+r.URL.RawQuery)
		if f.refuseNext {
			f.refuseNext = false
			w.WriteHeader(400)
			return
		}
		if f.busy {
			w.WriteHeader(503)
			return
		}
		c := change{Engine: "sonarr", Method: r.Method, What: what, Body: body}
		if r.Method == "POST" {
			f.last++
			c.New = 50 + f.last
		}
		n, answer, err := f.h.apply(c)
		if err != nil {
			w.WriteHeader(max(codeOf(err), 400))
			return
		}
		if f.h = n; f.odd {
			f.h.follow(func(*shelfItem) bool { return true }, true)
		}
		json.NewEncoder(w).Encode(answer)
		return
	}
	switch {
	case what == "series":
		out := []json.RawMessage{}
		for _, raw := range f.h.Titles {
			out = append(out, raw)
		}
		json.NewEncoder(w).Encode(out)
	case what == "series/3" && f.h.Titles[3] != nil:
		w.Write(f.h.Titles[3])
	case what == "series/3":
		w.WriteHeader(404)
	case what == "episode" && f.h.Episodes[3] != nil:
		json.NewEncoder(w).Encode(f.h.Episodes[3].List)
	case what == "qualityprofile":
		w.Write(f.h.Profiles)
	case what == "tag":
		w.Write(f.h.Tags)
	case what == "customformat":
		w.Write(f.h.Formats)
	case what == "rootfolder":
		w.Write(f.h.Roots)
	default:
		io.WriteString(w, "[]")
	}
}

func TestChanges(t *testing.T) {
	defer func(d time.Duration) { changeSettles = d }(changeSettles)
	changeSettles = 0
	f := &fakeSonarr{h: testShelf()}
	web := httptest.NewServer(f)
	defer web.Close()
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.library, s.soons, s.ledger, s.changes = newLibrary(dir), newSoons(dir), newLedger(dir), newChanges(dir)
	e := &Engine{ID: "sonarr", Name: "Sonarr", API: "v3", URL: web.URL, Key: "k"}
	s.engines = []*Engine{e}
	c := context.Background()
	h := s.withOwn(e, proxyFor(e))
	ask := func(method, what, body string) (int, string) {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest(method, "/sonarr/api/v3/"+what, strings.NewReader(body)))
		return w.Code, w.Body.String()
	}
	set := func(change func()) { f.Lock(); change(); f.Unlock() }
	if err := s.copyLibrary(c, e); err != nil {
		t.Fatal(err)
	}
	count := func() string {
		s.ledger.mu.Lock()
		defer s.ledger.mu.Unlock()
		d := s.ledger.day("sonarr")
		return fmt.Sprint(d.Own["changes checked"], d.Left[leftSetting])
	}
	until := func(want string) {
		t.Helper()
		for range 200 {
			if count() == want {
				return
			}
			time.Sleep(10 * time.Millisecond)
		}
		t.Errorf("counted %s, not %s", count(), want)
	}
	// While Sonarr is there it makes the change, and Plundarr checks.
	if code, _ := ask("PUT", "episode/monitor", `{"episodeIds":[33],"monitored":true}`); code != 200 {
		t.Error(code)
	}
	until("1 0")
	if followed(s.library.of("sonarr")) != "+-+" {
		t.Error("the copy doesn't have the change:", followed(s.library.of("sonarr")))
	}
	set(func() { f.odd = true })
	ask("PUT", "series/3", `{"monitored":true}`)
	until("1 1")
	// A difference that another change can have made isn't held against Plundarr.
	s.checkChange(e, change{Engine: "sonarr", Method: "PUT", What: "episode/monitor", Body: json.RawMessage(`{"episodeIds":[33],"monitored":false}`)}, s.library.of("sonarr"), s.changes.another("sonarr")-1)
	if count() != "1 1" || !strings.Contains(s.ledger.today("sonarr"), uncheckable) {
		t.Error(count(), s.ledger.today("sonarr"))
	}
	set(func() { f.odd = false })

	// While it is away, Plundarr makes the change, and has it made there afterwards, in the same order.
	set(func() { f.away, f.heard = true, nil })
	if code, b := ask("PUT", "series/editor", `{"seriesIds":[3],"qualityProfileId":2}`); code != 202 || !strings.Contains(b, `"qualityProfileId":2`) {
		t.Error(code, b)
	}
	if code, _ := ask("PUT", "series/3", `{"title":"x","qualityProfileId":2,"monitored":false}`); code != 202 {
		t.Error(code)
	}
	if _, b := ask("GET", "series", ""); !strings.Contains(b, `"qualityProfileId":2`) || !strings.Contains(b, `"monitored":false`) {
		t.Error("the change isn't shown:", b)
	}
	if code, _ := ask("PUT", "series/8", `{"monitored":false}`); code < 400 {
		t.Error("a title nobody has was changed:", code)
	}
	if l := newChanges(dir); len(l.list) != 2 {
		t.Error("a restart loses changes:", l.list)
	}
	// It is back, but not ready: nothing is lost, and a new change doesn't overtake.
	set(func() { f.away, f.busy, f.heard = false, true, nil })
	if code, _ := ask("DELETE", "series/3?deleteFiles=true&apikey=secret", ""); code != 200 || len(s.changes.of("sonarr")) != 3 {
		t.Error(code, len(s.changes.of("sonarr")))
	}
	set(func() { f.busy, f.heard = false, nil })
	if err := s.tellChanges(c, e); err != nil {
		t.Fatal(err)
	}
	if want := []string{"PUT series/editor?", "PUT series/3?", "DELETE series/3?deleteFiles=true"}; !slices.Equal(f.heard, want) {
		t.Error(f.heard)
	}
	if len(f.h.Titles) != 0 || len(s.changes.of("sonarr")) != 0 {
		t.Error("not all changes were made:", len(f.h.Titles), s.changes.list)
	}
	// One it refuses doesn't keep the others waiting.
	set(func() { f.h, f.refuseNext, f.heard = testShelf(), true, nil })
	s.changes.add(change{Engine: "sonarr", Method: "PUT", What: "tag/1", Body: json.RawMessage(`{"label":"c"}`)})
	s.changes.add(change{Engine: "sonarr", Method: "PUT", What: "tag/2", Body: json.RawMessage(`{"label":"d"}`)})
	if err := s.tellChanges(c, e); err != nil || len(s.changes.list) != 0 || !strings.Contains(string(f.h.Tags), `"d"`) || strings.Contains(string(f.h.Tags), `"c"`) {
		t.Error(err, string(f.h.Tags))
	}
}

func TestNewSettingsAndFiles(t *testing.T) {
	defer func(d time.Duration) { changeSettles = d }(changeSettles)
	changeSettles = 0
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	h := testShelf()
	h.Roots = raw(`[{"id":1,"path":"/shows"}]`)
	h.Profiles = raw(`[{"id":1,"name":"HD","formatItems":[{"format":5,"name":"x265","score":7}]}]`)
	h.Titles[3] = raw(`{"id":3,"title":"The Show","qualityProfileId":1,"tags":[1],"monitored":true,"statistics":{"episodeCount":2,"episodeFileCount":2,"sizeOnDisk":30,"percentOfEpisodes":100},"seasons":[{"seasonNumber":1,"monitored":true,"statistics":{"episodeCount":2,"episodeFileCount":2,"sizeOnDisk":30}}]}`)
	h.Episodes[3] = &shelfShow{List: []json.RawMessage{raw(`{"id":31,"seriesId":3,"seasonNumber":1,"episodeNumber":1,"monitored":true,"hasFile":true,"episodeFileId":8,"episodeFile":{"id":8,"size":10}}`), raw(`{"id":32,"seriesId":3,"seasonNumber":1,"episodeNumber":2,"monitored":true,"hasFile":true,"episodeFileId":9,"episodeFile":{"id":9,"size":20}}`)}}
	for body, want := range map[string]string{`{"episodeFileIds":[8]}`: `"episodeFileCount":1,"percentOfEpisodes":50,"sizeOnDisk":20`, `{"episodeFileIds":[8,9]}`: `"episodeFileCount":0,"percentOfEpisodes":0,"sizeOnDisk":0`} {
		n, _, err := h.apply(change{Engine: "sonarr", Method: "DELETE", What: "episodefile/bulk", Body: raw(body)})
		if err != nil || !strings.Contains(string(n.Titles[3]), want) || strings.Contains(string(n.Episodes[3].List[0]), `"episodeFile":`) || !strings.Contains(string(h.Episodes[3].List[0]), `"episodeFile":`) {
			t.Error(body, err, string(n.Titles[3]))
		}
	}
	films := &shelf{Titles: map[int]json.RawMessage{4: raw(`{"id":4,"hasFile":true,"movieFileId":6,"movieFile":{"id":6},"sizeOnDisk":5}`)}}
	if n, _, err := films.apply(change{Engine: "radarr", Method: "DELETE", What: "moviefile/6"}); err != nil || string(n.Titles[4]) != `{"hasFile":false,"id":4,"movieFileId":0,"sizeOnDisk":0}` {
		t.Error(err, string(n.Titles[4]))
	}
	if _, _, err := films.apply(change{Engine: "radarr", Method: "DELETE", What: "moviefile/7"}); codeOf(err) != 404 {
		t.Error("a file nobody has:", err)
	}

	f := &fakeSonarr{h: h}
	web := httptest.NewServer(f)
	defer web.Close()
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.library, s.soons, s.ledger, s.changes = newLibrary(dir), newSoons(dir), newLedger(dir), newChanges(dir)
	e := &Engine{ID: "sonarr", Name: "Sonarr", API: "v3", URL: web.URL, Key: "k"}
	s.engines = []*Engine{e}
	if err := s.copyLibrary(t.Context(), e); err != nil {
		t.Fatal(err)
	}
	g := s.withOwn(e, proxyFor(e))
	ask := func(method, what, body string) (int, map[string]any) {
		w := httptest.NewRecorder()
		g.ServeHTTP(w, httptest.NewRequest(method, "/sonarr/api/v3/"+what, strings.NewReader(body)))
		var out map[string]any
		json.Unmarshal(w.Body.Bytes(), &out)
		return w.Code, out
	}
	checked := func(n int) {
		t.Helper()
		for range 200 {
			if strings.HasPrefix(s.ledger.today("sonarr"), fmt.Sprintf("did itself: changes checked %d; left: nothing", n)) {
				return
			}
			time.Sleep(10 * time.Millisecond)
		}
		t.Error(n, s.ledger.today("sonarr"), s.ledger.Last)
	}
	ask("POST", "tag", `{"label":"c"}`)
	checked(1)
	ask("POST", "customformat", `{"name":"HDR"}`)
	checked(2)
	ask("DELETE", "customformat/5", "")
	checked(3)
	if p := string(s.library.of("sonarr").Profiles); !strings.Contains(p, "HDR") || strings.Contains(p, "x265") {
		t.Error("the profiles in the copy:", p)
	}
	ask("DELETE", "episodefile/9", "")
	checked(4)

	// New things made while it is away get another number later, also where they were used.
	f.Lock()
	f.away = true
	f.Unlock()
	code, tag := ask("POST", "tag", `{"label":"new"}`)
	if code != 201 || tag["id"].(float64) < newNumber {
		t.Fatal(code, tag)
	}
	time.Sleep(2 * time.Millisecond)
	code, profile := ask("POST", "qualityprofile", `{"name":"Mine","formatItems":[]}`)
	if code != 201 || profile["id"] == tag["id"] {
		t.Fatal(code, profile)
	}
	if code, _ := ask("PUT", "series/editor", fmt.Sprintf(`{"seriesIds":[3],"qualityProfileId":%.0f,"tags":[%.0f],"applyTags":"add"}`, profile["id"], tag["id"])); code != 202 {
		t.Error(code)
	}
	f.Lock()
	f.away = false
	f.Unlock()
	if err := s.tellChanges(t.Context(), e); err != nil || len(s.changes.of("sonarr")) != 0 {
		t.Fatal(err, s.changes.list)
	}
	x := fieldsOf(f.h.Titles[3])
	if string(x["tags"]) != "[1,53]" || string(x["qualityProfileId"]) != "54" {
		t.Error(string(x["tags"]), string(x["qualityProfileId"]))
	}
}
