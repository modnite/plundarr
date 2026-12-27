package main

import (
	"archive/zip"
	"bytes"
	"cmp"
	"compress/gzip"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"log"
	"maps"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Prowlarr keeps the list of indexers. Plundarr has a copy of all it needs: the list with the keys, the description of every
// site and the forms to add one. While Prowlarr is there it decides, and Plundarr checks whether it finds the same. While it
// is away, Plundarr answers the apps from its copy, makes their changes in it and passes them on when Prowlarr is back. It
// can also be what Radarr and Sonarr search through.

const (
	catalogEvery = 5 * time.Minute
	sitesEvery   = 24 * time.Hour
	sitesNews    = "https://indexers.prowlarr.com/master/11/package.zip" // the descriptions, as Prowlarr gets them
	checkAnswers = 3 * time.Hour
	hiddenValue  = "********" // how Prowlarr shows a key
	leftAsking   = "asking an indexer"
)

// prowlarrLists are kept next to the indexers.
var prowlarrLists = []string{"appprofile", "tag", "applications", "indexerproxy", "downloadclient"}

type catalog struct {
	mu  sync.Mutex
	dir string

	At      time.Time                  `json:"at"`
	Items   []fields                   `json:"items"` // as Prowlarr says them, but with the keys
	Lists   map[string]json.RawMessage `json:"lists"`
	Changes []change                   `json:"changes,omitempty"` // Prowlarr has still to hear of
	Key     string                     `json:"key"`               // for Radarr and Sonarr
	Levels  map[string]json.RawMessage `json:"levels,omitempty"`  // how Prowlarr handed out the list before Plundarr did
	Feeds   bool                       `json:"feeds"`

	sites   map[string]string // descriptions by name
	sitesAt time.Time
	checked map[int]time.Time
	turn    int
}

func newCatalog(dir string) *catalog {
	c := &catalog{dir: dir, checked: map[int]time.Time{}}
	if raw, err := os.ReadFile(filepath.Join(dir, "indexers.json")); err == nil && json.Unmarshal(raw, c) != nil {
		log.Print("error: Plundarr's copy of the indexers can't be read, so it is made again")
	}
	if c.Key == "" {
		c.Key = strings.ToLower(rand.Text())
	}
	if i, err := os.Stat(filepath.Join(dir, "indexer-sites.gz")); err == nil && readZipped(filepath.Join(dir, "indexer-sites.gz"), &c.sites) == nil {
		c.sitesAt = i.ModTime()
	}
	return c
}

func readZipped(name string, out any) error {
	f, err := os.Open(name)
	if err != nil {
		return err
	}
	defer f.Close()
	z, err := gzip.NewReader(f)
	if err != nil {
		return err
	}
	return json.NewDecoder(z).Decode(out)
}

func writeZipped(name string, v any) error {
	var b bytes.Buffer
	z := gzip.NewWriter(&b)
	if err := errors.Join(json.NewEncoder(z).Encode(v), z.Close()); err != nil {
		return err
	}
	return writeWhole(name, b.Bytes())
}

func writeWhole(name string, raw []byte) error {
	if err := os.WriteFile(name+".tmp", raw, 0o600); err != nil {
		return err
	}
	return os.Rename(name+".tmp", name)
}

// save is called with the lock held.
func (c *catalog) save() error {
	raw, err := json.Marshal(c)
	if err != nil {
		return err
	}
	return writeWhole(filepath.Join(c.dir, "indexers.json"), raw)
}

func numberOf(x fields, name string) (n int) {
	json.Unmarshal(x[name], &n)
	return n
}

func textOf(x fields, name string) (v string) {
	json.Unmarshal(x[name], &v)
	return v
}

type itemField struct {
	Name    string          `json:"name"`
	Value   json.RawMessage `json:"value"`
	Privacy string          `json:"privacy"`
}

func fieldList(x fields) (l []itemField) {
	json.Unmarshal(x["fields"], &l)
	return l
}

// withFields gives an indexer other values, and leaves the rest of its form as it is.
func withFields(x fields, change func(name, privacy string, v json.RawMessage) json.RawMessage) fields {
	var l []fields
	json.Unmarshal(x["fields"], &l)
	for i, f := range l {
		if v := change(textOf(f, "name"), textOf(f, "privacy"), f["value"]); v != nil {
			f["value"] = v
		} else {
			delete(f, "value")
		}
		l[i] = f
	}
	out := maps.Clone(x)
	out["fields"] = toRaw(l)
	return out
}

func hidden(v json.RawMessage) bool { return string(v) == `"`+hiddenValue+`"` }

// masked is an indexer as others may see it.
func masked(x fields) fields {
	return withFields(x, func(_, privacy string, v json.RawMessage) json.RawMessage {
		if privacy != "" && privacy != "normal" && len(v) > 0 && string(v) != `""` && string(v) != "null" {
			return toRaw(hiddenValue)
		}
		return v
	})
}

// unmasked puts the keys back that an app only saw as stars.
func unmasked(x, old fields) fields {
	have := map[string]json.RawMessage{}
	for _, f := range fieldList(old) {
		have[f.Name] = f.Value
	}
	return withFields(x, func(name, _ string, v json.RawMessage) json.RawMessage {
		if hidden(v) {
			return have[name]
		}
		return v
	})
}

var ownSettings = []string{"definitionFile", "baseUrl", "apiPath", "apiKey", "additionalParameters", "vipExpiration"}

// settingsOf writes the settings of an indexer the way Prowlarr keeps them.
func settingsOf(x fields) string {
	out, more := map[string]any{}, map[string]json.RawMessage{}
	for _, f := range fieldList(x) {
		if len(f.Value) == 0 || string(f.Value) == "null" {
			continue
		}
		if group, name, ok := strings.Cut(f.Name, "."); ok {
			g, _ := out[group].(map[string]json.RawMessage)
			if g == nil {
				g = map[string]json.RawMessage{}
				out[group] = g
			}
			g[name] = f.Value
		} else if slices.Contains(ownSettings, f.Name) {
			out[f.Name] = f.Value
		} else {
			more[f.Name] = f.Value
		}
	}
	if len(more) > 0 {
		out["extraFieldData"] = more
	}
	if x["capabilities"] != nil {
		out["capabilities"] = x["capabilities"]
	}
	return string(toRaw(out))
}

// rows are the indexers as they would be in Prowlarr's own database.
func (c *catalog) rows() []map[string]any {
	c.mu.Lock()
	defer c.mu.Unlock()
	var out []map[string]any
	for _, x := range c.Items {
		on := int64(0)
		if string(x["enable"]) == "true" {
			on = 1
		}
		out = append(out, map[string]any{"Id": int64(numberOf(x, "id")), "Name": textOf(x, "name"), "Implementation": textOf(x, "implementation"), "Settings": settingsOf(x), "Enable": on})
	}
	return out
}

// leads says whether the copy is ahead of Prowlarr's database.
func (c *catalog) leads() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return len(c.Changes) > 0
}

func (c *catalog) site(name string) []byte {
	c.mu.Lock()
	defer c.mu.Unlock()
	if v, ok := c.sites[name]; ok {
		return []byte(v)
	}
	return nil
}

func (c *catalog) named(id int) string {
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, x := range c.Items {
		if numberOf(x, "id") == id {
			return textOf(x, "name")
		}
	}
	return "indexer " + strconv.Itoa(id)
}

// ---- copying

func (s *Server) catalogLoop(ctx context.Context) {
	wait, said := 15*time.Second, ""
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		wait = catalogEvery
		e := s.engine("prowlarr")
		if e == nil || e.Addr() == "" && len(s.catalog.rows()) == 0 {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 4*time.Minute)
		err := s.copyCatalog(c, e)
		if err == nil {
			s.compareAnswers(c, e)
		} else if s.catalog.leads() {
			wait = time.Minute
		}
		s.renewSites(c, e, err != nil)
		cancel()
		if ctx.Err() != nil {
			return
		}
		now := ""
		if err != nil {
			now = err.Error()
		}
		if now != said && now != "" {
			log.Printf("Prowlarr's list of indexers can't be copied, so Plundarr goes by its own: %v", err)
		}
		said = now
		s.ledger.save()
	}
}

// copyCatalog passes on what changed while Prowlarr was away, and then takes over its list.
func (s *Server) copyCatalog(ctx context.Context, e *Engine) error {
	if e.Addr() == "" {
		return errors.New("Prowlarr isn't linked")
	}
	if err := s.tellProwlarr(ctx, e); err != nil {
		return err
	}
	var items []fields
	if err := s.arr(ctx, e, "GET", "indexer", nil, &items); err != nil {
		return err
	}
	lists := map[string]json.RawMessage{}
	for _, k := range prowlarrLists {
		var raw json.RawMessage
		if err := s.arr(ctx, e, "GET", k, nil, &raw); err != nil {
			return err
		}
		lists[k] = raw
	}
	// Its answers hide the keys, and its database has them.
	stored := map[int]fields{}
	if rows, err := sqliteTable(prowlarrFile("prowlarr.db"), "Indexers"); err == nil {
		for _, r := range rows {
			id, _ := r["Id"].(int64)
			text, _ := r["Settings"].(string)
			stored[int(id)] = fieldsOf(json.RawMessage(text))
		}
	}
	c := s.catalog
	c.mu.Lock()
	defer c.mu.Unlock()
	if len(c.Changes) > 0 {
		return nil // one came in just now
	}
	old := map[int]fields{}
	for _, x := range c.Items {
		old[numberOf(x, "id")] = x
	}
	for n, x := range items {
		id := numberOf(x, "id")
		more := fieldsOf(stored[id]["extraFieldData"])
		x = withFields(x, func(name, _ string, v json.RawMessage) json.RawMessage {
			if !hidden(v) {
				return v
			} else if k := stored[id][name]; k != nil {
				return k
			} else if k := more[name]; k != nil {
				return k
			}
			return v
		})
		items[n] = unmasked(x, old[id])
	}
	before, _ := json.Marshal([]any{c.Items, c.Lists})
	c.Items, c.Lists, c.At = items, lists, time.Now().UTC()
	after, _ := json.Marshal([]any{c.Items, c.Lists})
	if bytes.Equal(before, after) {
		return nil
	}
	log.Printf("Plundarr's copy of the indexers is up to date: %d", len(items))
	return c.save()
}

// renewSites keeps the descriptions of sites and the forms for new ones.
func (s *Server) renewSites(ctx context.Context, e *Engine, away bool) {
	c := s.catalog
	c.mu.Lock()
	age := time.Since(c.sitesAt)
	c.mu.Unlock()
	if age < sitesEvery {
		return
	}
	sites := map[string]string{}
	keep := func(name string, raw []byte) {
		if n, ok := strings.CutSuffix(path.Base(name), ".yml"); ok && siteName.MatchString(n) {
			sites[n] = string(raw)
		}
	}
	if !away {
		var kinds json.RawMessage
		if err := s.arr(ctx, e, "GET", "indexer/schema", nil, &kinds); err != nil {
			return
		}
		if err := writeZipped(filepath.Join(c.dir, "indexer-kinds.gz"), kinds); err != nil {
			log.Print("error: can't keep the forms for new indexers: ", err)
			return
		}
		for _, d := range []string{"Definitions", "Definitions/Custom"} { // someone's own go before the others
			l, _ := filepath.Glob(filepath.Join(prowlarrFile(d), "*.yml"))
			for _, f := range l {
				if raw, err := os.ReadFile(f); err == nil {
					keep(f, raw)
				}
			}
		}
	} else {
		var err error
		if sites, err = fetchSites(ctx, sitesNews); err != nil {
			log.Print("The descriptions of sites can't be renewed: ", err)
		}
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.sitesAt = time.Now()
	if len(sites) < 50 { // not the whole set
		return
	}
	if away { // someone's own descriptions aren't in there
		for k, v := range c.sites {
			if _, ok := sites[k]; !ok {
				sites[k] = v
			}
		}
	}
	c.sites = sites
	if err := writeZipped(filepath.Join(c.dir, "indexer-sites.gz"), sites); err != nil {
		log.Print("error: can't keep the descriptions of sites: ", err)
		return
	}
	log.Printf("Plundarr has the descriptions of %d sites", len(sites))
}

func fetchSites(ctx context.Context, from string) (map[string]string, error) {
	u, err := url.Parse(from)
	if err != nil {
		return nil, err
	}
	raw, _, err := siteGet(ctx, u, false, nil, nil)
	if err != nil {
		return nil, err
	}
	z, err := zip.NewReader(bytes.NewReader(raw), int64(len(raw)))
	if err != nil {
		return nil, err
	}
	out := map[string]string{}
	for _, f := range z.File {
		n, ok := strings.CutSuffix(path.Base(f.Name), ".yml")
		if !ok || !siteName.MatchString(n) || f.UncompressedSize64 > 1<<20 {
			continue
		}
		r, err := f.Open()
		if err != nil {
			return nil, err
		}
		b, err := io.ReadAll(io.LimitReader(r, 1<<20))
		r.Close()
		if err != nil {
			return nil, err
		}
		out[n] = string(b)
	}
	return out, nil
}

// ---- comparing

// compareAnswers asks one indexer the same through Prowlarr and directly.
func (s *Server) compareAnswers(ctx context.Context, e *Engine) {
	c := s.catalog
	var x *source
	c.mu.Lock()
	for _, i := range c.Items {
		id := numberOf(i, "id")
		if string(i["enable"]) == "true" && time.Since(c.checked[id]) > checkAnswers {
			c.checked[id] = time.Now()
			c.turn++
			c.mu.Unlock()
			x = s.source(strconv.Itoa(id))
			c.mu.Lock()
			if x != nil {
				break
			}
		}
	}
	turn := c.turn
	c.mu.Unlock()
	if x == nil {
		return
	}
	q, about := s.sampleQuestion(turn)
	if q == nil {
		return
	}
	var theirs struct {
		Items []feedItem `xml:"channel>item"`
	}
	if err := s.feed(ctx, e.Addr()+"/"+strconv.Itoa(x.id)+"/api", q, &theirs); err != nil {
		return // it says nothing about Plundarr
	}
	long, cancel := context.WithTimeout(ctx, time.Minute)
	defer cancel()
	ours, err := x.askLong(long, q)
	if err != nil {
		s.ledger.left("prowlarr", leftSearch, x.name+": "+about, err.Error())
		return
	}
	if why := unlikeAnswers(ours, theirs.Items); why != "" {
		s.ledger.left("prowlarr", leftSearch, x.name+": "+about, why)
	} else if len(ours) == 0 {
		s.ledger.own("prowlarr", "searches without results, checked")
	} else {
		s.ledger.own("prowlarr", "searches, checked")
	}
}

// sampleQuestion takes a title from the library, a film and an episode in turn.
func (s *Server) sampleQuestion(turn int) (url.Values, string) {
	id := []string{"radarr", "sonarr"}[turn%2]
	h := s.library.of(id)
	if h == nil || len(h.Titles) == 0 {
		return nil, ""
	}
	l := slices.Sorted(maps.Keys(h.Titles))
	t := fieldsOf(h.Titles[l[turn*7%len(l)]])
	name := strings.Join(strings.Fields(notWord.ReplaceAllString(strings.NewReplacer("'", "", "’", "").Replace(textOf(t, "title")), " ")), " ")
	if id == "radarr" {
		q := name + " " + strconv.Itoa(numberOf(t, "year"))
		return url.Values{"t": {"search"}, "cat": {"2000"}, "q": {q}, "extended": {"1"}, "limit": {"100"}}, q
	}
	return url.Values{"t": {"tvsearch"}, "cat": {"5000"}, "q": {name}, "season": {"1"}, "ep": {"1"}, "extended": {"1"}, "limit": {"100"}}, name + " S01E01"
}

// unlikeAnswers says how two answers differ. A site changes all the time, so one in ten may.
func unlikeAnswers(ours, theirs []feedItem) string {
	count := func(l []feedItem) map[string]bool {
		m := map[string]bool{}
		for _, r := range l {
			m[jobKey(r.Title)] = true
		}
		return m
	}
	a, b := count(ours), count(theirs)
	onlyA, onlyB := 0, 0
	for k := range a {
		if !b[k] {
			onlyA++
		}
	}
	for k := range b {
		if !a[k] {
			onlyB++
		}
	}
	if spare := max(1, max(len(a), len(b))/10); onlyA <= spare && onlyB <= spare && (len(a) > 0) == (len(b) > 0) {
		return ""
	}
	return fmt.Sprintf("of %d results %d are only Plundarr's, and of %d results %d are only Prowlarr's", len(a), onlyA, len(b), onlyB)
}

// ---- what the apps ask

// withCatalog answers for Prowlarr while it is away.
func (s *Server) withCatalog(e *Engine, next http.Handler) http.Handler {
	if e.ID != "prowlarr" {
		return next
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		what := strings.Trim(strings.TrimPrefix(strings.ToLower(r.URL.Path), "/prowlarr/api/"+e.API+"/"), "/")
		ch := change{At: time.Now().UTC(), Engine: e.ID, Method: r.Method, What: what, Query: queryOf(r.URL)}
		if r.Method != http.MethodGet {
			body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 8<<20))
			if err != nil || len(body) > 0 && !json.Valid(body) {
				fail(w, http.StatusBadRequest, "Plundarr can't read that.")
				return
			}
			r.Body, r.ContentLength, ch.Body = io.NopCloser(bytes.NewReader(body)), int64(len(body)), body
		}
		asked := r.Context()
		q := r.URL.Query()
		next.ServeHTTP(w, r.WithContext(context.WithValue(asked, spareKey{}, func(w http.ResponseWriter) bool {
			if asked.Err() != nil || !s.gone(asked, e, &statusError{http.StatusBadGateway, "no answer"}) {
				return false
			}
			if ch.Method == http.MethodGet {
				return s.fromCatalog(asked, what, q, w)
			}
			return s.changeCatalog(asked, ch, w)
		})))
	})
}

func (s *Server) fromCatalog(ctx context.Context, what string, q url.Values, w http.ResponseWriter) bool {
	c := s.catalog
	base, id, _ := strings.Cut(what, "/")
	nr, _ := strconv.Atoi(id)
	if what == "indexer/schema" {
		var kinds json.RawMessage
		if readZipped(filepath.Join(c.dir, "indexer-kinds.gz"), &kinds) != nil {
			return false
		}
		reply(w, http.StatusOK, kinds)
		return true
	}
	if what == "search" {
		reply(w, http.StatusOK, s.searchAll(ctx, q))
		return true
	}
	switch what { // these lock the sources, which may be waiting for the list
	case "indexerstatus":
		reply(w, http.StatusOK, s.sources.failing())
		return true
	case "indexerstats":
		reply(w, http.StatusOK, map[string]any{"indexers": s.sources.numbers(), "userAgents": []any{}, "hosts": []any{}})
		return true
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if len(c.Items) == 0 && c.At.IsZero() {
		return false
	}
	switch {
	case what == "indexer":
		out := []fields{}
		for _, x := range c.Items {
			out = append(out, masked(x))
		}
		reply(w, http.StatusOK, out)
	case what == "health":
		reply(w, http.StatusOK, []any{})
	case what == "history":
		reply(w, http.StatusOK, map[string]any{"page": 1, "pageSize": 10, "totalRecords": 0, "records": []any{}})
	case what == "system/status":
		reply(w, http.StatusOK, map[string]any{"appName": "Prowlarr", "instanceName": "Prowlarr", "version": version})
	case base == "indexer" && nr != 0:
		for _, x := range c.Items {
			if numberOf(x, "id") == nr {
				reply(w, http.StatusOK, masked(x))
				return true
			}
		}
		fail(w, http.StatusNotFound, "That indexer isn't there any more.")
	case slices.Contains(prowlarrLists, base) && c.Lists[base] != nil:
		if id == "" {
			reply(w, http.StatusOK, c.Lists[base])
			return true
		}
		for _, x := range itemsIn(c.Lists[base]) {
			if numberOf(x, "id") == nr {
				reply(w, http.StatusOK, x)
				return true
			}
		}
		return false
	default:
		return false
	}
	return true
}

func itemsIn(raw json.RawMessage) (l []fields) {
	json.Unmarshal(raw, &l)
	return l
}

// refuse says what is wrong the way Prowlarr does.
func refuse(w http.ResponseWriter, why string) {
	reply(w, http.StatusBadRequest, []map[string]any{{"propertyName": "", "errorMessage": why, "severity": "error"}})
}

func (s *Server) changeCatalog(ctx context.Context, ch change, w http.ResponseWriter) bool {
	c := s.catalog
	base, id, _ := strings.Cut(ch.What, "/")
	body := fieldsOf(ch.Body)
	switch ch.What {
	case "indexer/test":
		if err := s.testItem(ctx, s.whole(body)); err != nil {
			refuse(w, err.Error())
		} else {
			reply(w, http.StatusOK, map[string]any{})
		}
		return true
	case "indexer/testall":
		s.testAll(ctx, w)
		return true
	case "command":
		reply(w, http.StatusCreated, map[string]any{"id": 1, "name": textOf(body, "name"), "status": "completed", "result": "successful"})
		return true
	}
	nr, err := strconv.Atoi(id)
	one := err == nil
	post, put, del := ch.Method == http.MethodPost && id == "", ch.Method == http.MethodPut && one, ch.Method == http.MethodDelete && one
	if !slices.Contains([]string{"indexer", "appprofile", "tag"}, base) || !post && !put && !del || !del && body == nil {
		if ch.Method != http.MethodGet {
			refuse(w, "This can only be changed while Prowlarr is there.")
			return true
		}
		return false
	}
	if base == "indexer" && !del {
		body = s.whole(body)
		if _, err := newSourceOf(s.catalog, body); err != nil {
			refuse(w, "Plundarr can't ask this one itself: "+err.Error()+".")
			return true
		}
		if string(body["enable"]) == "true" && !strings.Contains(ch.Query, "forceSave=true") {
			if err := s.testItem(ctx, body); err != nil {
				refuse(w, err.Error())
				return true
			}
		}
	}
	c.mu.Lock()
	list := c.Items
	if base != "indexer" {
		list = itemsIn(c.Lists[base])
	}
	at := slices.IndexFunc(list, func(x fields) bool { return numberOf(x, "id") == nr })
	list = slices.Clone(list)
	switch {
	case post:
		nr = newNumber
		for _, x := range list {
			nr = max(nr, numberOf(x, "id")+1)
		}
		body = maps.Clone(body)
		body["id"], ch.New = toRaw(nr), nr
		list = append(list, body)
	case at < 0:
		c.mu.Unlock()
		fail(w, http.StatusNotFound, "That isn't there any more.")
		return true
	case put:
		body = maps.Clone(body)
		body["id"] = toRaw(nr)
		list[at] = body
	case del:
		list = slices.Delete(list, at, at+1)
	}
	oldItems, oldLists, oldChanges := c.Items, c.Lists, c.Changes
	if base == "indexer" {
		c.Items = list
	} else {
		c.Lists = maps.Clone(c.Lists)
		c.Lists[base] = toRaw(list)
	}
	c.Changes = append(slices.Clone(c.Changes), ch)
	err = c.save()
	if err != nil {
		c.Items, c.Lists, c.Changes = oldItems, oldLists, oldChanges
	}
	feeds := c.Feeds
	c.mu.Unlock()
	if err != nil {
		log.Print("error: can't keep a change to the indexers: ", err)
		return false
	}
	log.Printf("%s %s: kept until Prowlarr is back", ch.Method, ch.What)
	s.sources.old()
	if feeds && base == "indexer" {
		go s.handOut(context.WithoutCancel(ctx))
	}
	if del {
		reply(w, http.StatusOK, map[string]any{})
		return true
	}
	if base == "indexer" {
		body = masked(body)
	}
	reply(w, map[bool]int{true: http.StatusCreated, false: http.StatusAccepted}[post], body)
	return true
}

// whole gives an indexer from an app its hidden keys back.
func (s *Server) whole(x fields) fields {
	c := s.catalog
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, old := range c.Items {
		if numberOf(old, "id") == numberOf(x, "id") {
			return unmasked(x, old)
		}
	}
	return x
}

func newSourceOf(c *catalog, x fields) (*source, error) {
	return newSource(numberOf(x, "id"), textOf(x, "name"), textOf(x, "implementation"), settingsOf(x), c)
}

func (s *Server) testItem(ctx context.Context, x fields) error {
	src, err := newSourceOf(s.catalog, x)
	if err != nil {
		return fmt.Errorf("Plundarr can't ask it itself: %w", err)
	}
	c, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	l, err := src.askLong(c, url.Values{"t": {"search"}, "extended": {"1"}, "limit": {"100"}})
	if err != nil {
		return fmt.Errorf("It gives no results: %w", err)
	}
	if len(l) == 0 {
		return errors.New("It answers, but without any results.")
	}
	return nil
}

func (s *Server) testAll(ctx context.Context, w http.ResponseWriter) {
	c := s.catalog
	c.mu.Lock()
	items := slices.Clone(c.Items)
	c.mu.Unlock()
	items = slices.DeleteFunc(items, func(x fields) bool { return string(x["enable"]) != "true" })
	out := make([]map[string]any, len(items))
	var wg sync.WaitGroup
	bad := false
	var mu sync.Mutex
	for n, x := range items {
		wg.Go(func() {
			why := []map[string]any{}
			if err := s.testItem(ctx, x); err != nil {
				why = append(why, map[string]any{"propertyName": "", "errorMessage": err.Error(), "severity": "error"})
				mu.Lock()
				bad = true
				mu.Unlock()
			}
			out[n] = map[string]any{"id": numberOf(x, "id"), "isValid": len(why) == 0, "validationFailures": why}
		})
	}
	wg.Wait()
	reply(w, map[bool]int{true: http.StatusBadRequest, false: http.StatusOK}[bad], out)
}

// searchAll is Prowlarr's own search page.
func (s *Server) searchAll(ctx context.Context, q url.Values) []map[string]any {
	ctx, cancel := context.WithTimeout(ctx, findLong)
	defer cancel()
	ask := url.Values{"t": {cmp.Or(q.Get("type"), "search")}, "q": {q.Get("query")}, "extended": {"1"}, "limit": {cmp.Or(q.Get("limit"), "100")}}
	if l := q["categories"]; len(l) > 0 {
		ask.Set("cat", strings.Join(l, ","))
	}
	s.source("0")
	s.sources.mu.Lock()
	all := slices.Collect(maps.Values(s.sources.list))
	s.sources.mu.Unlock()
	out, mu, wg := []map[string]any{}, sync.Mutex{}, sync.WaitGroup{}
	for _, x := range all {
		if l := q["indexerIds"]; len(l) > 0 && !slices.Contains(l, strconv.Itoa(x.id)) && !(x.feed != "" && slices.Contains(l, "-1")) && !(x.feed == "" && slices.Contains(l, "-2")) {
			continue
		}
		wg.Go(func() {
			l, err := x.askTwice(ctx, ask)
			s.sources.note(x.id, 0, err)
			mu.Lock()
			defer mu.Unlock()
			for _, r := range l {
				i := indexer{ID: x.id, Name: x.name, Protocol: x.protocol()}
				f := newFound(&r, &i, "", "", 0)
				if f == nil {
					continue
				}
				one := map[string]any{"guid": f.GUID, "indexerId": x.id, "indexer": x.name, "title": f.Title, "size": f.Size, "age": f.Age, "ageHours": f.AgeHours,
					"publishDate": f.Published, "protocol": f.Protocol, "infoUrl": f.Info, "categories": []any{}}
				if f.Seeders != nil {
					one["seeders"] = *f.Seeders
				}
				if f.Leechers != nil {
					one["leechers"] = *f.Leechers
				}
				out = append(out, one)
			}
		})
	}
	wg.Wait()
	return out
}

// tellProwlarr passes on what the apps changed while it was away.
func (s *Server) tellProwlarr(ctx context.Context, e *Engine) error {
	c := s.catalog
	for {
		c.mu.Lock()
		if len(c.Changes) == 0 {
			c.mu.Unlock()
			return nil
		}
		ch := c.Changes[0]
		c.mu.Unlock()
		p, body := ch.What, any(ch.Body)
		if ch.Method == http.MethodDelete {
			body = nil
		} else if strings.HasPrefix(p, "indexer") { // it was tested already, and the site may just be slow now
			p += "?forceSave=true"
		}
		var made struct{ ID int }
		var out any
		if ch.New != 0 {
			out = &made
		}
		err := s.arr(ctx, e, ch.Method, p, body, out)
		if n := codeOf(err); err != nil && (n == 0 || n >= 500) {
			return fmt.Errorf("can't pass on a change yet: %w", err)
		} else if err != nil && !(ch.Method == http.MethodDelete && n == http.StatusNotFound) {
			log.Printf("error: Prowlarr doesn't take %s %s: %v", ch.Method, ch.What, err)
			s.ledger.left("prowlarr", leftSetting, ch.Method+" "+ch.What, err.Error())
		} else {
			log.Printf("Prowlarr knows of %s %s now", ch.Method, ch.What)
		}
		c.mu.Lock()
		c.Changes = slices.Clone(c.Changes[1:])
		if made.ID != 0 {
			kind, _, _ := strings.Cut(ch.What, "/")
			for n, x := range c.Changes {
				if x.What == kind+"/"+strconv.Itoa(ch.New) {
					c.Changes[n].What = kind + "/" + strconv.Itoa(made.ID)
					if b := fieldsOf(x.Body); b != nil {
						b["id"] = toRaw(made.ID)
						c.Changes[n].Body = toRaw(b)
					}
				}
			}
		}
		err = c.save()
		c.mu.Unlock()
		if err != nil {
			return err
		}
	}
}

// ---- how the indexers do

type sourceCount struct {
	asked, failed, taken int
	took                 time.Duration
	since, last          time.Time // of the failures in a row
	why                  string
}

func (d *sources) of(id int) *sourceCount {
	if d.counts == nil {
		d.counts = map[int]*sourceCount{}
	}
	if d.counts[id] == nil {
		d.counts[id] = &sourceCount{}
	}
	return d.counts[id]
}

func (d *sources) note(id int, took time.Duration, err error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	n := d.of(id)
	n.asked++
	if err == nil {
		n.took += took
		n.since, n.last, n.why = time.Time{}, time.Time{}, ""
		return
	}
	n.failed++
	n.last, n.why = time.Now(), err.Error()
	if n.since.IsZero() {
		n.since = n.last
	}
}

// old has the list read again at the next question.
func (d *sources) old() {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.at = time.Time{}
}

func (d *sources) failing() []map[string]any {
	d.mu.Lock()
	defer d.mu.Unlock()
	out := []map[string]any{}
	for _, id := range slices.Sorted(maps.Keys(d.counts)) {
		if n := d.counts[id]; !n.last.IsZero() {
			out = append(out, map[string]any{"id": id, "indexerId": id, "disabledTill": n.last.Add(directRest).UTC(), "initialFailure": n.since.UTC(), "mostRecentFailure": n.last.UTC(), "reason": n.why})
		}
	}
	return out
}

func (d *sources) numbers() []map[string]any {
	d.mu.Lock()
	defer d.mu.Unlock()
	out := []map[string]any{}
	for _, id := range slices.Sorted(maps.Keys(d.counts)) {
		n, name := d.counts[id], ""
		if x := d.list[id]; x != nil {
			name = x.name
		}
		out = append(out, map[string]any{"indexerId": id, "indexerName": name, "numberOfQueries": n.asked, "numberOfFailedQueries": n.failed, "numberOfGrabs": n.taken,
			"averageResponseTime": int(n.took.Milliseconds()) / max(1, n.asked-n.failed)})
	}
	return out
}

func (x *source) protocol() string {
	if x.feed != "" {
		return "usenet"
	}
	return "torrent"
}

// ---- for Radarr and Sonarr

// feedKey says whether a question comes from Radarr or Sonarr. They keep the key they were given.
func (s *Server) feedKey(r *http.Request) bool {
	key := cmp.Or(r.URL.Query().Get("apikey"), r.Header.Get("X-Api-Key"))
	c := s.catalog
	c.mu.Lock()
	own := c.Key
	c.mu.Unlock()
	return own != "" && subtle.ConstantTimeCompare([]byte(own), []byte(key)) == 1 || s.hasKey(r)
}

func newznabError(w http.ResponseWriter, code int, why string) {
	w.Header().Set("Content-Type", "application/xml; charset=utf-8")
	w.WriteHeader(code)
	fmt.Fprintf(w, `<?xml version="1.0" encoding="UTF-8"?><error code="%d" description="%s"/>`, code, forXML(why))
}

func forXML(v string) string {
	var b strings.Builder
	xml.EscapeText(&b, []byte(v))
	return b.String()
}

// getFeed is an indexer the way Prowlarr offers it to Radarr and Sonarr.
func (s *Server) getFeed(w http.ResponseWriter, r *http.Request) {
	if !s.feedKey(r) {
		newznabError(w, http.StatusUnauthorized, "Wrong API key")
		return
	}
	x, why := s.sourceFor(r.PathValue("id"))
	if x == nil {
		newznabError(w, http.StatusServiceUnavailable, why)
		return
	}
	q := r.URL.Query()
	q.Del("apikey")
	if q.Get("t") == "caps" {
		s.writeCaps(w, x)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	at := time.Now()
	l, err := []feedItem(nil), error(nil)
	if n, _ := strconv.Atoi(q.Get("offset")); n == 0 || x.feed != "" { // sites have one page
		l, err = x.askLong(ctx, q)
		s.sources.note(x.id, time.Since(at), err)
	}
	if err != nil {
		newznabError(w, http.StatusBadGateway, x.name+": "+err.Error())
		return
	}
	s.writeFeed(w, r, x, l)
}

func (s *Server) sourceFor(id string) (*source, string) {
	nr, _ := strconv.Atoi(id)
	s.source("0") // reads the list when it is old
	s.sources.mu.Lock()
	defer s.sources.mu.Unlock()
	if x := s.sources.list[nr]; x != nil {
		return x, ""
	}
	return nil, cmp.Or(s.sources.why[nr], "it isn't in the list")
}

func (s *Server) writeCaps(w http.ResponseWriter, x *source) {
	movie, tv := "q", "q,season,ep"
	if x.feed != "" {
		movie, tv = cmp.Or(strings.Trim(x.caps.movie, ","), movie), cmp.Or(strings.Trim(x.caps.tv, ","), tv)
	}
	var cats strings.Builder
	c := s.catalog
	c.mu.Lock()
	for _, i := range c.Items {
		if numberOf(i, "id") != x.id {
			continue
		}
		for _, k := range categoriesOf(i) {
			fmt.Fprintf(&cats, `<category id="%d" name="%s">`, k.ID, forXML(k.Name))
			for _, sub := range k.Sub {
				fmt.Fprintf(&cats, `<subcat id="%d" name="%s"/>`, sub.ID, forXML(sub.Name))
			}
			cats.WriteString("</category>")
		}
	}
	c.mu.Unlock()
	w.Header().Set("Content-Type", "application/xml; charset=utf-8")
	fmt.Fprintf(w, `<?xml version="1.0" encoding="UTF-8"?><caps><server title="Plundarr"/><limits default="100" max="100"/><searching><search available="yes" supportedParams="q"/>`+
		`<tv-search available="yes" supportedParams="%s"/><movie-search available="yes" supportedParams="%s"/></searching><categories>%s</categories></caps>`, forXML(tv), forXML(movie), cats.String())
}

type category struct {
	ID   int        `json:"id"`
	Name string     `json:"name"`
	Sub  []category `json:"subCategories"`
}

func categoriesOf(i fields) []category {
	var c struct {
		Categories []category `json:"categories"`
	}
	json.Unmarshal(i["capabilities"], &c)
	return c.Categories
}

func (s *Server) writeFeed(w http.ResponseWriter, r *http.Request, x *source, l []feedItem) {
	base := "http://" + r.Host + strings.TrimSuffix(r.URL.Path, "/api")
	kind, space := "application/x-bittorrent", "torznab"
	if x.feed != "" {
		kind, space = "application/x-nzb", "newznab"
	}
	var b strings.Builder
	fmt.Fprintf(&b, `<?xml version="1.0" encoding="UTF-8"?><rss version="2.0" xmlns:atom="http://www.w3.org/2005/Atom" xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/" xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel><title>%s</title>`, forXML(x.name))
	for _, i := range l {
		link := cmp.Or(i.Enclosure.URL, i.Link)
		if link == "" || i.Title == "" {
			continue
		}
		sealed, err := s.catalog.seal(link)
		if err != nil {
			newznabError(w, http.StatusInternalServerError, err.Error())
			return
		}
		size := cmp.Or(i.Size, i.Enclosure.Length)
		to := base + "/get?apikey=" + url.QueryEscape(r.URL.Query().Get("apikey")) + "&link=" + sealed
		fmt.Fprintf(&b, `<item><title>%s</title><guid>%s</guid><comments>%s</comments><pubDate>%s</pubDate><size>%d</size><link>%s</link><enclosure url="%s" length="%d" type="%s"/>`,
			forXML(i.Title), forXML(cmp.Or(i.GUID, i.Comments, link)), forXML(i.Comments), forXML(i.Date), size, forXML(to), forXML(to), size, kind)
		if _, ok := i.attr("category"); !ok { // Radarr and Sonarr leave out what has none
			kind, _, _ := strings.Cut(r.URL.Query().Get("cat"), ",")
			if x.subs != "" {
				kind = "5070"
			}
			if kind != "" {
				i.Attrs = append(i.Attrs, feedAttr{"category", kind})
			}
		}
		for _, a := range i.Attrs {
			if strings.EqualFold(a.Name, "size") {
				continue
			}
			fmt.Fprintf(&b, `<%s:attr name="%s" value="%s"/>`, space, forXML(a.Name), forXML(a.Value))
		}
		fmt.Fprintf(&b, `<%s:attr name="size" value="%d"/></item>`, space, size)
	}
	b.WriteString("</channel></rss>")
	w.Header().Set("Content-Type", "application/rss+xml; charset=utf-8")
	io.WriteString(w, b.String())
}

// seal hides a link. It may hold the owner's key for the indexer, and nobody else should be able to have Plundarr fetch things.
func (c *catalog) seal(link string) (string, error) {
	g, err := c.lock()
	if err != nil {
		return "", err
	}
	n := make([]byte, g.NonceSize())
	rand.Read(n)
	return base64.RawURLEncoding.EncodeToString(g.Seal(n, n, []byte(link), nil)), nil
}

func (c *catalog) unseal(v string) (string, error) {
	g, err := c.lock()
	if err != nil {
		return "", err
	}
	raw, err := base64.RawURLEncoding.DecodeString(v)
	if err != nil || len(raw) < g.NonceSize() {
		return "", errors.New("the link isn't right")
	}
	out, err := g.Open(nil, raw[:g.NonceSize()], raw[g.NonceSize():], nil)
	if err != nil {
		return "", errors.New("the link isn't right")
	}
	return string(out), nil
}

func (c *catalog) lock() (cipher.AEAD, error) {
	c.mu.Lock()
	k := sha256.Sum256([]byte("links " + c.Key))
	c.mu.Unlock()
	b, err := aes.NewCipher(k[:])
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(b)
}

// getLink fetches what Radarr or Sonarr chose.
func (s *Server) getLink(w http.ResponseWriter, r *http.Request) {
	if !s.feedKey(r) {
		fail(w, http.StatusUnauthorized, "Wrong API key.")
		return
	}
	x, why := s.sourceFor(r.PathValue("id"))
	link, err := s.catalog.unseal(r.URL.Query().Get("link"))
	if x == nil || err != nil {
		fail(w, http.StatusNotFound, cmp.Or(why, "That link isn't right."))
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	if link, err = x.open(ctx, link); err != nil {
		fail(w, http.StatusBadGateway, x.name+": "+err.Error())
		return
	}
	s.sources.mu.Lock()
	s.sources.of(x.id).taken++
	s.sources.mu.Unlock()
	if strings.HasPrefix(link, "magnet:") {
		w.Header().Set("Location", link)
		w.WriteHeader(http.StatusFound)
		return
	}
	u, err := url.Parse(link)
	if err != nil {
		fail(w, http.StatusBadGateway, "That link isn't right.")
		return
	}
	raw, magnet, err := fetchLink(ctx, u)
	switch {
	case err != nil:
		fail(w, http.StatusBadGateway, x.name+": "+err.Error())
	case magnet != "":
		w.Header().Set("Location", magnet)
		w.WriteHeader(http.StatusFound)
	default:
		w.Header().Set("Content-Type", map[bool]string{true: "application/x-nzb", false: "application/x-bittorrent"}[x.feed != ""])
		w.Header().Set("Content-Length", strconv.Itoa(len(raw)))
		w.Write(raw)
	}
}

// fetchLink gets a file, or the magnet link that it leads to.
func fetchLink(ctx context.Context, u *url.URL) (raw []byte, magnet string, err error) {
	r, err := http.NewRequestWithContext(ctx, "GET", u.String(), nil)
	if err != nil {
		return nil, "", errors.New("its link isn't right")
	}
	r.Header.Set("User-Agent", "Plundarr/"+version)
	c := http.Client{CheckRedirect: func(r *http.Request, via []*http.Request) error {
		if r.URL.Scheme == "magnet" {
			magnet = r.URL.String()
			return http.ErrUseLastResponse
		}
		if len(via) > 9 {
			return errors.New("too many redirects")
		}
		return nil
	}}
	res, err := c.Do(r)
	if err != nil {
		return nil, "", errSilent
	}
	defer res.Body.Close()
	if magnet != "" {
		return nil, magnet, nil
	}
	if res.StatusCode != 200 {
		return nil, "", fmt.Errorf("answer %d", res.StatusCode)
	}
	raw, err = io.ReadAll(io.LimitReader(res.Body, 64<<20))
	if err != nil {
		return nil, "", errors.New("half an answer")
	}
	return raw, "", nil
}

// ---- handing out the list instead of Prowlarr

func innerURL() string {
	return strings.TrimRight(env("PLUNDARR_INNER_URL", "http://plundarr:7575"), "/") + "/plundarr/v1/indexers/"
}

// feedsLoop follows PLUNDARR_FEEDS: "on" or "off". Anything else leaves it to the website.
func (s *Server) feedsLoop(ctx context.Context, want string) {
	if want != "on" && want != "off" {
		return
	}
	for wait := 30 * time.Second; ; wait = 10 * time.Minute {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		done, err := s.settleFeeds(ctx, want == "on")
		if err != nil {
			log.Printf("error: can't turn the feeds for Radarr and Sonarr %s yet: %v", want, err)
			continue
		}
		if done {
			log.Printf("Radarr and Sonarr now search through %s", map[bool]string{true: "Plundarr", false: "Prowlarr"}[want == "on"])
		}
		return
	}
}

// settleFeeds changes the feeds when they aren't as wanted, and says whether it had to.
func (s *Server) settleFeeds(ctx context.Context, on bool) (bool, error) {
	s.catalog.mu.Lock()
	is := s.catalog.Feeds
	s.catalog.mu.Unlock()
	if is == on {
		return false, nil
	}
	ctx, cancel := context.WithTimeout(ctx, 3*time.Minute)
	defer cancel()
	return true, s.feedArrs(ctx, on)
}

var throughAnyone = regexp.MustCompile(`/(\d+)/?$`)

// feedArrs has Radarr and Sonarr search through Plundarr, or through Prowlarr again. Prowlarr would undo it, so it stops
// handing out its list meanwhile.
func (s *Server) feedArrs(ctx context.Context, on bool) error {
	c, p := s.catalog, s.engine("prowlarr")
	there := p != nil && p.Addr() != "" && s.arr(ctx, p, "GET", "system/status", nil, nil) == nil
	if !on && !there {
		return errors.New("Prowlarr isn't there")
	}
	c.mu.Lock()
	was := maps.Clone(c.Levels)
	c.mu.Unlock()
	if was == nil {
		was = map[string]json.RawMessage{}
	}
	if there {
		var apps []fields
		if err := s.arr(ctx, p, "GET", "applications", nil, &apps); err != nil {
			return err
		}
		for _, a := range apps {
			id := strconv.Itoa(numberOf(a, "id"))
			level := toRaw("disabled")
			if on {
				if was[id] == nil {
					was[id] = a["syncLevel"]
				}
			} else if level = was[id]; level == nil {
				continue
			}
			a["syncLevel"] = level
			if err := s.arr(ctx, p, "PUT", "applications/"+id+"?forceSave=true", a, nil); err != nil {
				return err
			}
		}
	}
	if !on {
		was = nil
	}
	c.mu.Lock()
	c.Feeds, c.Levels = on, was
	err := c.save()
	c.mu.Unlock()
	if err != nil {
		return err
	}
	if on {
		return s.handOut(ctx)
	}
	for _, id := range []string{"radarr", "sonarr"} {
		e := s.engine(id)
		if e == nil || e.Addr() == "" {
			continue
		}
		var l []fields
		if err := s.arr(ctx, e, "GET", "indexer", nil, &l); err != nil {
			return err
		}
		for _, x := range l {
			if m := throughAnyone.FindStringSubmatch(fieldText(x, "baseUrl")); m != nil && strings.HasPrefix(fieldText(x, "baseUrl"), innerURL()) {
				x = setFields(x, map[string]any{"baseUrl": p.Addr() + "/" + m[1] + "/", "apiKey": p.APIKey()})
				if err := s.arr(ctx, e, "PUT", "indexer/"+strconv.Itoa(numberOf(x, "id"))+"?forceSave=true", x, nil); err != nil {
					return err
				}
			}
		}
	}
	return s.arr(ctx, p, "POST", "command", map[string]any{"name": "ApplicationIndexerSync"}, nil)
}

func fieldText(x fields, name string) (v string) {
	for _, f := range fieldList(x) {
		if f.Name == name {
			json.Unmarshal(f.Value, &v)
		}
	}
	return v
}

func setFields(x fields, to map[string]any) fields {
	return withFields(x, func(name, _ string, v json.RawMessage) json.RawMessage {
		if n, ok := to[name]; ok {
			return toRaw(n)
		}
		return v
	})
}

// handOut makes the indexers in Radarr and Sonarr those of the list, answered by Plundarr. What Plundarr can't ask itself
// stays as it is.
func (s *Server) handOut(ctx context.Context) error {
	c := s.catalog
	c.mu.Lock()
	items, key, seeds := slices.Clone(c.Items), c.Key, map[int]json.RawMessage{}
	for _, p := range itemsIn(c.Lists["appprofile"]) {
		seeds[numberOf(p, "id")] = p["minimumSeeders"]
	}
	c.mu.Unlock()
	s.sources.old()
	var all error
	for _, id := range []string{"radarr", "sonarr"} {
		e := s.engine(id)
		if e == nil || e.Addr() == "" {
			continue
		}
		var have, kinds []fields
		if err := errors.Join(s.arr(ctx, e, "GET", "indexer", nil, &have), s.arr(ctx, e, "GET", "indexer/schema", nil, &kinds)); err != nil {
			all = errors.Join(all, err)
			continue
		}
		by := map[int]fields{}
		for _, x := range have {
			if m := throughAnyone.FindStringSubmatch(fieldText(x, "baseUrl")); m != nil && strings.HasSuffix(textOf(x, "name"), " (Prowlarr)") {
				n, _ := strconv.Atoi(m[1])
				by[n] = x
			}
		}
		send := func(method string, x fields) {
			p := "indexer"
			if n := numberOf(x, "id"); n != 0 {
				p += "/" + strconv.Itoa(n)
			}
			body := any(x)
			if method == "DELETE" {
				body = nil
			} else {
				p += "?forceSave=true"
			}
			if err := s.arr(ctx, e, method, p, body, nil); err != nil {
				log.Printf("error: %s doesn't take %s: %v", e.Name, textOf(x, "name"), err)
				all = errors.Join(all, err)
			}
		}
		listed := map[int]bool{}
		for _, i := range items {
			n := numberOf(i, "id")
			src, _ := s.sourceFor(strconv.Itoa(n))
			on := string(i["enable"]) == "true"
			listed[n] = true
			to := map[string]any{"baseUrl": innerURL() + strconv.Itoa(n) + "/", "apiPath": "/api", "apiKey": key}
			if x := by[n]; x != nil && src != nil {
				if fieldText(x, "baseUrl") != to["baseUrl"] {
					send("PUT", setFields(x, to))
				}
				continue
			} else if x != nil && !on {
				send("DELETE", x)
				continue
			} else if x != nil || src == nil || !on {
				continue
			}
			kind := map[string]string{"usenet": "Newznab", "torrent": "Torznab"}[src.protocol()]
			for _, k := range kinds {
				if textOf(k, "implementation") != kind {
					continue
				}
				if !suits(i, k) {
					break
				}
				var usual, anime []int
				for _, c := range categoriesOf(i) {
					for _, k := range append([]category{c}, c.Sub...) {
						if k.ID == 5070 {
							anime = append(anime, k.ID)
						} else if k.ID/1000 == map[string]int{"radarr": 2, "sonarr": 5}[id] {
							usual = append(usual, k.ID)
						}
					}
				}
				to["categories"], to["animeCategories"] = append([]int{}, usual...), append([]int{}, anime...)
				if src.feed == "" && seeds[numberOf(i, "appProfileId")] != nil {
					to["minimumSeeders"] = seeds[numberOf(i, "appProfileId")]
				}
				x := setFields(k, to)
				delete(x, "presets")
				x["name"], x["enableRss"], x["enableAutomaticSearch"], x["enableInteractiveSearch"] = toRaw(textOf(i, "name")+" (Prowlarr)"), toRaw(true), toRaw(true), toRaw(true)
				x["priority"] = i["priority"]
				send("POST", x)
				break
			}
		}
		for n, x := range by {
			if !listed[n] && strings.HasPrefix(fieldText(x, "baseUrl"), innerURL()) {
				send("DELETE", x)
			}
		}
		s.finder.mu.Lock()
		delete(s.finder.names, e.Name)
		s.finder.mu.Unlock()
	}
	return all
}

// suits says whether an indexer has anything of the kind that Radarr or Sonarr looks for.
func suits(i, kind fields) bool {
	var want []int
	for _, f := range fieldList(kind) {
		if f.Name == "categories" {
			json.Unmarshal(f.Value, &want)
		}
	}
	return slices.ContainsFunc(categoriesOf(i), func(c category) bool {
		return slices.ContainsFunc(want, func(n int) bool { return n/1000 == c.ID/1000 })
	})
}
