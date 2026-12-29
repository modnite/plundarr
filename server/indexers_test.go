package main

import (
	"encoding/json"
	"encoding/xml"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

// catalogWorld is a Prowlarr with one Usenet indexer, that can go away.
type catalogWorld struct {
	mu      sync.Mutex
	gone    bool
	calls   []string
	items   []fields
	seen    []url.Values
	levels  string
	arr     []fields // Radarr's indexers
	answers string   // of the indexer, when it is asked through Prowlarr
}

const catalogFeed = `<rss><channel><item><title>Plan 9 1957 1080p</title><guid>g1</guid><link>SITE/nzb?apikey=secret1</link><attr name="size" value="77"/></item></channel></rss>`

func newCatalogWorld(t *testing.T) (*catalogWorld, *Server, string) {
	c := &catalogWorld{levels: "fullSync"}
	var site *httptest.Server
	site = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("apikey") != "secret1" {
			w.WriteHeader(401)
			return
		}
		if r.URL.Path == "/nzb" {
			io.WriteString(w, testNzb)
			return
		}
		c.mu.Lock()
		c.seen = append(c.seen, r.URL.Query())
		c.mu.Unlock()
		io.WriteString(w, strings.ReplaceAll(catalogFeed, "SITE", site.URL))
	}))
	t.Cleanup(site.Close)
	c.answers = strings.ReplaceAll(catalogFeed, "SITE", site.URL)
	c.items = []fields{fieldsOf(json.RawMessage(`{"id":11,"name":"Geek","implementation":"Newznab","enable":true,"appProfileId":1,"priority":1,"capabilities":{"movieSearchParams":["q","imdbId"],"categories":[{"id":2000,"name":"Movies","subCategories":[{"id":2040,"name":"HD"}]}]},
		"fields":[{"name":"baseUrl","value":"` + site.URL + `","privacy":"normal"},{"name":"apiPath","value":"/api","privacy":"normal"},{"name":"apiKey","value":"********","privacy":"apiKey"}]}`))}
	p := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c.mu.Lock()
		defer c.mu.Unlock()
		if c.gone { // the way a program that was stopped does
			panic(http.ErrAbortHandler)
		}
		body, _ := io.ReadAll(r.Body)
		what := strings.TrimPrefix(r.URL.Path, "/api/v1/")
		if r.Method != "GET" {
			c.calls = append(c.calls, r.Method+" "+what+" "+string(body))
		}
		switch {
		case r.URL.Path == "/11/api":
			io.WriteString(w, c.answers)
		case what == "indexer" && r.Method == "POST":
			io.WriteString(w, `{"id":12}`)
		case what == "indexer":
			w.Write(toRaw(c.items))
		case what == "applications":
			io.WriteString(w, `[{"id":1,"name":"Radarr","syncLevel":"`+c.levels+`"}]`)
		case what == "applications/1":
			c.levels = textOf(fieldsOf(body), "syncLevel")
			io.WriteString(w, `{}`)
		case what == "appprofile":
			io.WriteString(w, `[{"id":1,"name":"Standard","minimumSeeders":20}]`)
		default:
			io.WriteString(w, `[]`)
		}
	}))
	t.Cleanup(p.Close)
	radarr := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c.mu.Lock()
		defer c.mu.Unlock()
		body, _ := io.ReadAll(r.Body)
		what := strings.TrimPrefix(r.URL.Path, "/api/v3/")
		switch {
		case what == "indexer/schema":
			io.WriteString(w, `[{"implementation":"Newznab","name":"","presets":[],"fields":[{"name":"baseUrl","value":""},{"name":"apiPath","value":"/api"},{"name":"apiKey","value":""},{"name":"categories","value":[2000]}]}]`)
		case what == "indexer" && r.Method == "POST":
			x := fieldsOf(body)
			x["id"] = toRaw(len(c.arr) + 50)
			c.arr = append(c.arr, x)
			w.Write(toRaw(x))
		case what == "indexer":
			w.Write(toRaw(c.arr))
		case r.Method == "PUT":
			for n, x := range c.arr {
				if numberOf(x, "id") == numberOf(fieldsOf(body), "id") {
					c.arr[n] = fieldsOf(body)
				}
			}
			io.WriteString(w, `{}`)
		case r.Method == "DELETE":
			c.arr = nil
			io.WriteString(w, `{}`)
		default:
			io.WriteString(w, `{}`)
		}
	}))
	t.Cleanup(radarr.Close)
	t.Setenv("PLUNDARR_ENGINES", t.TempDir())
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.catalog, s.ledger, s.library, s.sources, s.away = newCatalog(dir), newLedger(dir), newLibrary(dir), newSources(), awayList{}
	s.engines = []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: radarr.URL, Key: "rk"}, {ID: "prowlarr", Name: "Prowlarr", API: "v1", URL: p.URL, Key: "pk"}}
	// What Prowlarr's database would have said.
	s.catalog.Items = []fields{withFields(c.items[0], func(name, _ string, v json.RawMessage) json.RawMessage {
		if name == "apiKey" {
			return toRaw("secret1")
		}
		return v
	})}
	if err := s.copyCatalog(t.Context(), s.engine("prowlarr")); err != nil {
		t.Fatal(err)
	}
	return c, s, dir
}

func (c *catalogWorld) leave(s *Server, gone bool) {
	c.mu.Lock()
	c.gone = gone
	c.mu.Unlock()
	s.away = awayList{}
}

func askCatalog(s *Server, method, what, body string) *httptest.ResponseRecorder {
	w := httptest.NewRecorder()
	e := s.engine("prowlarr")
	s.withCatalog(e, proxyFor(e)).ServeHTTP(w, httptest.NewRequest(method, "/prowlarr/api/v1/"+what, strings.NewReader(body)))
	return w
}

func TestCatalogKeepsKeys(t *testing.T) {
	_, s, dir := newCatalogWorld(t)
	if k := fieldText(s.catalog.Items[0], "apiKey"); k != "secret1" {
		t.Error("the key is", k)
	}
	if k := fieldText(newCatalog(dir).Items[0], "apiKey"); k != "secret1" {
		t.Error("after a restart the key is", k)
	}
	x := s.source("http://p/11")
	if x == nil || x.key != "secret1" || x.caps.movie != ",q,imdbid," {
		t.Fatal(x)
	}
	if v := settingsOf(fieldsOf(json.RawMessage(`{"fields":[{"name":"definitionFile","value":"a"},{"name":"baseSettings.limitsUnit","value":0},{"name":"sort","value":2},{"name":"empty"}]}`))); v != `{"baseSettings":{"limitsUnit":0},"definitionFile":"a","extraFieldData":{"sort":2}}` {
		t.Error(v)
	}
}

func TestCatalogAway(t *testing.T) {
	c, s, dir := newCatalogWorld(t)
	c.leave(s, true)
	w := askCatalog(s, "GET", "indexer", "")
	if w.Code != 200 || strings.Contains(w.Body.String(), "secret1") || !strings.Contains(w.Body.String(), "Geek") {
		t.Fatal(w.Code, w.Body)
	}
	one := strings.Trim(strings.TrimSpace(w.Body.String()), "[]")

	// A change keeps the key, and is tried out first.
	w = askCatalog(s, "PUT", "indexer/11", strings.Replace(one, `"Geek"`, `"Geek 2"`, 1))
	if w.Code != 202 || strings.Contains(w.Body.String(), "secret1") {
		t.Fatal(w.Code, w.Body)
	}
	if x := s.source("11"); x == nil || x.name != "Geek 2" || x.key != "secret1" {
		t.Error(x)
	}
	// A wrong key is said.
	w = askCatalog(s, "POST", "indexer", strings.Replace(strings.Replace(one, `"id":11`, `"id":0`, 1), "********", "wrong", 1))
	if w.Code != 400 || !strings.Contains(w.Body.String(), "errorMessage") {
		t.Error(w.Code, w.Body)
	}
	w = askCatalog(s, "POST", "indexer", strings.Replace(strings.Replace(one, `"id":11`, `"id":0`, 1), "********", "secret1", 1))
	if w.Code != 201 {
		t.Fatal(w.Code, w.Body)
	}
	n := numberOf(fieldsOf(w.Body.Bytes()), "id")
	if n < newNumber {
		t.Error("number", n)
	}
	if w = askCatalog(s, "DELETE", "indexer/"+string(toRaw(n)), ""); w.Code != 200 {
		t.Error(w.Code, w.Body)
	}
	if w = askCatalog(s, "POST", "indexer/testall", ""); w.Code != 200 || !strings.Contains(w.Body.String(), `"isValid":true`) {
		t.Error(w.Code, w.Body)
	}
	if w = askCatalog(s, "PUT", "applications/1", `{}`); w.Code != 400 {
		t.Error("something it can't keep:", w.Code)
	}
	if w = askCatalog(s, "GET", "search?query=plan", ""); !strings.Contains(w.Body.String(), "Plan 9") {
		t.Error(w.Body)
	}

	// It is told everything when it is back, also after a restart, with the number it gave out itself.
	s.catalog = newCatalog(dir)
	c.leave(s, false)
	if err := s.copyCatalog(t.Context(), s.engine("prowlarr")); err != nil {
		t.Fatal(err)
	}
	if len(c.calls) != 3 || !strings.HasPrefix(c.calls[0], "PUT indexer/11 ") || !strings.HasPrefix(c.calls[1], "POST indexer ") || !strings.HasPrefix(c.calls[2], "DELETE indexer/12 ") {
		t.Error(c.calls)
	}
	if strings.Contains(c.calls[0], "secret1") {
		t.Error("a hidden key was written out")
	}
	if s.catalog.leads() {
		t.Error("the changes are still there")
	}
}

func TestCompareAnswers(t *testing.T) {
	c, s, _ := newCatalogWorld(t)
	s.library.shelf["radarr"] = &shelf{Titles: map[int]json.RawMessage{4: json.RawMessage(`{"title":"Plan 9","year":1957}`)}}
	s.library.shelf["sonarr"] = &shelf{Titles: map[int]json.RawMessage{4: json.RawMessage(`{"title":"It's On"}`)}}
	s.compareAnswers(t.Context(), s.engine("prowlarr"))
	if v := s.ledger.today("prowlarr"); v != "did itself: searches, checked 1; left: nothing" {
		t.Error(v)
	}
	if q := c.seen[len(c.seen)-1]; q.Get("q") != "Its On" || q.Get("season") != "1" {
		t.Error(q)
	}
	s.compareAnswers(t.Context(), s.engine("prowlarr")) // not again so soon
	c.answers = `<rss><channel><item><title>A</title></item><item><title>B</title></item><item><title>C</title></item></channel></rss>`
	clear(s.catalog.checked)
	s.compareAnswers(t.Context(), s.engine("prowlarr"))
	if l := s.ledger.Last; len(l) != 1 || l[0].Why != "of 1 results 1 are only Plundarr's, and of 3 results 3 are only Prowlarr's" {
		t.Error(l)
	}
}

func TestFeeds(t *testing.T) {
	c, s, _ := newCatalogWorld(t)
	old := `{"id":50,"name":"Geek (Prowlarr)","fields":[{"name":"baseUrl","value":"http://prowlarr:9696/11/"},{"name":"apiPath","value":"/api"},{"name":"apiKey","value":"********"}]}`
	c.arr = []fields{fieldsOf(json.RawMessage(old)), fieldsOf(json.RawMessage(`{"id":51,"name":"Else","fields":[{"name":"baseUrl","value":"http://x/9/"}]}`))}
	if did, err := s.settleFeeds(t.Context(), false); did || err != nil {
		t.Fatal(did, err)
	}
	if did, err := s.settleFeeds(t.Context(), true); !did || err != nil {
		t.Fatal(did, err)
	}
	if c.levels != "disabled" || fieldText(c.arr[0], "baseUrl") != "http://plundarr:7575/plundarr/v1/indexers/11/" || fieldText(c.arr[0], "apiKey") != s.catalog.Key || fieldText(c.arr[1], "baseUrl") != "http://x/9/" {
		t.Fatal(c.levels, string(toRaw(c.arr)))
	}

	get := func(p string) *httptest.ResponseRecorder {
		w := httptest.NewRecorder()
		r := httptest.NewRequest("GET", p, nil)
		r.RemoteAddr = "192.168.1.5:1"
		s.ServeHTTP(w, r)
		return w
	}
	if w := get("/plundarr/v1/indexers/11/api?t=caps"); w.Code != 401 {
		t.Error("without a key:", w.Code)
	}
	k := "&apikey=" + s.catalog.Key
	if w := get("/plundarr/v1/indexers/11/api?t=caps" + k); !strings.Contains(w.Body.String(), `supportedParams="q,imdbid"`) || !strings.Contains(w.Body.String(), `<subcat id="2040" name="HD"/>`) {
		t.Error(w.Body)
	}
	w := get("/plundarr/v1/indexers/11/api?t=movie&cat=2000,2040&imdbid=0052077" + k)
	if !strings.Contains(w.Body.String(), `name="category" value="2000"`) {
		t.Error("no category:", w.Body)
	}
	if strings.Contains(w.Body.String(), "secret1") {
		t.Error("the indexer's key is in the answer")
	}
	var x struct {
		Items []feedItem `xml:"channel>item"`
	}
	if err := xml.Unmarshal(w.Body.Bytes(), &x); err != nil || len(x.Items) != 1 || x.Items[0].Size != 77 || x.Items[0].Title != "Plan 9 1957 1080p" {
		t.Fatal(err, w.Body)
	}
	u, _ := url.Parse(x.Items[0].Enclosure.URL)
	if w = get(u.RequestURI()); w.Code != 200 || w.Body.String() != testNzb {
		t.Error(w.Code, w.Body)
	}
	if w = get("/plundarr/v1/indexers/11/get?link=aHR0cDovL2V4YW1wbGUuY29t" + k); w.Code != 404 {
		t.Error("a link that Plundarr didn't give out:", w.Code)
	}

	// An indexer that is added while Prowlarr is away goes to Radarr too, and one that is removed goes away there.
	s.catalog.Items = append(s.catalog.Items, withFields(s.catalog.Items[0], func(_, _ string, v json.RawMessage) json.RawMessage { return v }))
	s.catalog.Items[1]["id"], s.catalog.Items[1]["name"] = toRaw(12), toRaw("New")
	if err := s.handOut(t.Context()); err != nil || len(c.arr) != 3 || textOf(c.arr[2], "name") != "New (Prowlarr)" || !strings.HasSuffix(fieldText(c.arr[2], "baseUrl"), "/12/") || !strings.Contains(string(c.arr[2]["fields"]), "[2000,2040]") {
		t.Fatal(err, string(toRaw(c.arr)))
	}
	c.arr = c.arr[2:]
	s.catalog.Items = s.catalog.Items[:1]
	s.catalog.Items[0]["enable"] = toRaw(false)
	if err := s.handOut(t.Context()); err != nil || len(c.arr) != 0 {
		t.Error(err, len(c.arr))
	}

	// And back.
	s.catalog.Items[0]["enable"] = toRaw(true)
	c.arr = []fields{fieldsOf(json.RawMessage(strings.Replace(old, "http://prowlarr:9696/11/", innerURL()+"11/", 1)))}
	if did, err := s.settleFeeds(t.Context(), true); did || err != nil {
		t.Fatal(did, err)
	}
	if err := s.feedArrs(t.Context(), false); err != nil {
		t.Fatal(err)
	}
	if c.levels != "fullSync" || fieldText(c.arr[0], "baseUrl") != s.engine("prowlarr").Addr()+"/11/" || fieldText(c.arr[0], "apiKey") != "pk" {
		t.Error(c.levels, string(toRaw(c.arr)))
	}
}

func TestSitesKept(t *testing.T) {
	_, s, dir := newCatalogWorld(t)
	s.catalog.sites = map[string]string{"mine": "id: mine"}
	writeZipped(filepath.Join(dir, "indexer-sites.gz"), s.catalog.sites)
	if v := newCatalog(dir).site("mine"); string(v) != "id: mine" {
		t.Error(string(v))
	}
	if newCatalog(dir).site("other") != nil {
		t.Error("a site that isn't there")
	}
}
