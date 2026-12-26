package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestTakeAlone(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	f := &fakeSonarr{h: testShelf()}
	f.h.Titles[3] = raw(`{"id":3,"title":"The Show","path":"/shows/The Show","qualityProfileId":1,"tags":[1],"monitored":true,"monitorNewItems":"all","statistics":{"episodeCount":2,"episodeFileCount":0,"sizeOnDisk":0},"seasons":[{"seasonNumber":1,"monitored":true,"statistics":{"episodeCount":2,"episodeFileCount":0,"sizeOnDisk":0}}]}`)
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
	video := filepath.Join(dir, "a.mkv")
	os.WriteFile(video, []byte("0123456789"), 0o600)
	look := importable{Quality: raw(`{"quality":{"id":3,"name":"WEBDL-1080p"}}`), Languages: raw(`[]`), Group: "GRP", Kind: "multiEpisode", Episodes: []struct{ ID int }{{31}, {32}}}
	x := Sent{Engine: "sonarr", Series: 3, Season: 1, Group: []int{31, 32}, Title: "The.Show.S01E01E02.1080p.WEB-DL-GRP"}

	// While it is there it has the last word, also when it says no.
	var out json.RawMessage
	show := f.h.Titles[3]
	delete(f.h.Titles, 3)
	if err := s.know(t.Context(), e, "series/3", &out); codeOf(err) != 404 {
		t.Error("a title that Sonarr doesn't have:", err, string(out))
	}
	f.Lock()
	f.h.Titles[3], f.away = show, true
	f.Unlock()
	if err := s.know(t.Context(), e, "series/3", &out); err != nil || !strings.Contains(string(out), "The Show") || !s.away.is("sonarr") {
		t.Error("the copy isn't used:", err, string(out))
	}
	if err := s.know(t.Context(), e, "queue?pageSize=9", &out); err != nil || !strings.Contains(string(out), `"records":[]`) {
		t.Error("the queue:", err, string(out))
	}
	if err := s.takeAlone(e, x, []*placing{{to: video, name: x.Title, look: look}}); err != nil {
		t.Fatal(err)
	}
	h := s.library.of("sonarr")
	for _, id := range []string{"0", "1"} {
		ep := string(h.Episodes[3].List[map[string]int{"0": 0, "1": 1}[id]])
		if !strings.Contains(ep, `"hasFile":true`) || !strings.Contains(ep, `"releaseGroup":"GRP"`) {
			t.Error("the episode has no file:", ep)
		}
	}
	if !strings.Contains(string(h.Titles[3]), `"episodeFileCount":2,"percentOfEpisodes":100,"sizeOnDisk":10`) {
		t.Error("the count:", string(h.Titles[3]))
	}
	var ep struct {
		File struct{ ID int } `json:"episodeFile"`
	}
	json.Unmarshal(h.Episodes[3].List[0], &ep)
	if h.fileNamed(ep.File.ID) == nil || h.fileNamed(0) != nil {
		t.Error("the file isn't found again:", ep.File.ID)
	}
	if l := newChanges(dir).of("sonarr"); len(l) != 1 || l[0].Method != takeIn {
		t.Error("it isn't kept for Sonarr:", l)
	}
	if c := (change{Engine: "sonarr", Method: takeIn, What: "files"}); c.known() {
		t.Error("an app can send it")
	}

	// New episodes: in a season that is followed, in a new one, and one that is there already.
	yes := func(k string) foreseen { return foreseen{Name: "N" + k, Date: day(9)} }
	h.Foreseen = map[int]map[string]foreseen{3: {"1x3": yes("1x3"), "2x1": yes("2x1"), "3x1": yes("3x1")}}
	n, added := h.grow()
	if added != 2 || len(n.Episodes[3].List) != 5 || len(h.Episodes[3].List) != 3 || !strings.Contains(string(n.Titles[3]), `{"monitored":true,"seasonNumber":3}`) {
		t.Error(added, string(n.Titles[3]))
	}
	if again, added := n.grow(); added != 0 || len(again.Episodes[3].List) != 5 {
		t.Error("added twice")
	}
	id := aheadID(3, epNumber{1, 3})
	if show, at, ok := aheadOf(id); !ok || show != 3 || at != (epNumber{1, 3}) || !n.Episodes[3].on(at) {
		t.Error(show, at, ok)
	}
	if n.Episodes[3].own()[epNumber{1, 3}].Name != "" {
		t.Error("its own episode counts as Sonarr's")
	}

	// Later Sonarr has it under a number of its own.
	s.store.Change(func(d *data) {
		if d.Sent == nil {
			d.Sent = map[string]Sent{}
		}
		d.Sent["a"] = Sent{ID: "a", Engine: "sonarr", Series: 3, Season: 1, Episode: id}
		d.note(Event{EventType: "grabbed", Date: time.Now(), SeriesID: 3, EpisodeID: id})
	})
	f.Lock()
	f.away = false
	f.h.Episodes[3].List = append(f.h.Episodes[3].List, raw(`{"id":77,"seriesId":3,"seasonNumber":1,"episodeNumber":3,"monitored":true}`))
	f.Unlock()
	if got, err := s.realNumbers(t.Context(), e, raw(`{"episodeIds":[31,`+string(toRaw(id))+`]}`)); err != nil || string(got) != `{"episodeIds":[31,77]}` {
		t.Error(string(got), err)
	}
	s.settle(f.h)
	s.store.Read(func(d *data) {
		if d.Sent["a"].Episode != 77 || d.Events[len(d.Events)-1].EpisodeID != 77 {
			t.Error("the download still has the old number:", d.Sent["a"].Episode)
		}
	})
}

// A file in a quality that isn't wanted isn't replaced by a lesser one.
func TestUnwantedFile(t *testing.T) {
	want := &rules{rank: map[int]int{3: 1}, order: map[int]int{3: 1, 19: 2}, upgrades: true, cutoff: 1}
	for _, had := range []int{19, 3} {
		f := &found{}
		f.Quality.Quality.ID = 3
		weigh(f, &target{files: []hadFile{{had, 0}}}, want)
		if !f.Rejected {
			t.Error("replaces", had)
		}
	}
}

// What is kept of the settings has nothing secret in it.
func TestKeepAlso(t *testing.T) {
	_, s := newArrWorld(t)
	web := httptest.NewServer(jsonAnswer(`[{"id":1,"name":"N","fields":[{"name":"baseUrl","value":"u"},{"name":"apiKey","value":"abc","privacy":"apiKey"},{"name":"odd","value":"abc","privacy":"password"},{"name":"category","value":"tv","privacy":"normal"}]}]`))
	defer web.Close()
	got := s.keepAlso(t.Context(), &Engine{ID: "sonarr", Name: "Sonarr", API: "v3", URL: web.URL, Key: "k"}, nil)
	if x := string(got["indexer"]); strings.Contains(x, "abc") || !strings.Contains(x, "category") || !strings.Contains(x, "baseUrl") {
		t.Error(x)
	}
}

func jsonAnswer(body string) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, body) })
}
