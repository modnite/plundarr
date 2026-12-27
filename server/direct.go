package main

import (
	"cmp"
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"os"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Plundarr asks the indexers in Prowlarr's list itself. Prowlarr leaves two seconds between two questions to the same indexer,
// and a start needs two or three. What Plundarr can't do, and every question that goes wrong, still goes through Prowlarr.

const (
	directWait  = 8 * time.Second
	directAgain = 2500 * time.Millisecond
	directFresh = time.Minute      // how long its settings are used without looking again
	directRest  = 10 * time.Minute // how long an indexer is left to Prowlarr after it failed
)

// source is one indexer that Plundarr asks itself.
type source struct {
	id   int
	name string
	caps caps
	feed string // for Usenet indexers
	key  string
	site *site
	subs string // SubsPlease has a way of its own
}

type sources struct {
	mu     sync.Mutex
	at     time.Time
	list   map[int]*source
	rests  map[int]time.Time
	quiet  map[int]int     // how often in a row there was no answer at all
	said   map[string]bool // what was logged, once is enough
	why    map[int]string  // Prowlarr has to be asked
	counts map[int]*sourceCount
}

func prowlarrFile(name string) string {
	return path.Join(env("PLUNDARR_ENGINES", "/engines"), "prowlarr", name)
}

// source gives the indexer behind an address of Prowlarr, if Plundarr can ask it itself.
func (s *Server) source(near string) *source {
	off := false
	s.store.Read(func(d *data) { off = d.LeaveIndexers })
	id, err := strconv.Atoi(path.Base(near))
	if off || env("PLUNDARR_INDEXERS", "") == "prowlarr" || err != nil {
		return nil
	}
	d := s.sources
	d.mu.Lock()
	defer d.mu.Unlock()
	if time.Since(d.at) > directFresh {
		if l, err := d.read(s.catalog); err == nil {
			d.list = l
		} else if !d.said[err.Error()] {
			d.said[err.Error()] = true
			log.Printf("Searches go through Prowlarr: its list of indexers can't be read: %v", err)
		}
		d.at = time.Now()
	}
	if time.Since(d.rests[id]) < directRest && !s.away.is("prowlarr") {
		return nil
	}
	return d.list[id]
}

func (d *sources) read(c *catalog) (map[int]*source, error) {
	rows, err := sqliteTable(prowlarrFile("prowlarr.db"), "Indexers")
	if err != nil || c.leads() {
		if own := c.rows(); len(own) > 0 {
			rows, err = own, nil
		}
	}
	if err != nil {
		return nil, err
	}
	out := map[int]*source{}
	d.why = map[int]string{}
	for _, r := range rows {
		id, _ := r["Id"].(int64)
		name, _ := r["Name"].(string)
		kind, _ := r["Implementation"].(string)
		text, _ := r["Settings"].(string)
		if on, _ := r["Enable"].(int64); on == 0 {
			continue
		}
		x, err := newSource(int(id), name, kind, text, c)
		if err != nil {
			d.why[int(id)] = err.Error()
			if t := name + ": " + err.Error(); !d.said[t] {
				d.said[t] = true
				log.Printf("%s stays with Prowlarr: %v", name, err)
			}
			continue
		}
		out[int(id)] = x
	}
	return out, nil
}

var siteName = regexp.MustCompile(`^[\w\-]+$`)

func newSource(id int, name, kind, text string, c *catalog) (*source, error) {
	var set struct {
		Base  string         `json:"baseUrl"`
		Path  string         `json:"apiPath"`
		Key   string         `json:"apiKey"`
		More  string         `json:"additionalParameters"`
		File  string         `json:"definitionFile"`
		Extra map[string]any `json:"extraFieldData"`
		Caps  struct {
			Movie []string `json:"movieSearchParams"`
			TV    []string `json:"tvSearchParams"`
		} `json:"capabilities"`
	}
	if err := json.Unmarshal([]byte(text), &set); err != nil {
		return nil, errors.New("its settings can't be read")
	}
	x := &source{id: id, name: name, caps: caps{at: time.Now()}}
	switch kind {
	case "Newznab":
		if set.Base == "" || set.More != "" {
			return nil, errors.New("it has extra settings")
		}
		x.feed, x.key = strings.TrimRight(set.Base, "/")+"/"+strings.TrimLeft(set.Path, "/"), set.Key
		x.caps.movie = "," + strings.ToLower(strings.Join(set.Caps.Movie, ",")) + ","
		x.caps.tv = "," + strings.ToLower(strings.Join(set.Caps.TV, ",")) + ","
	case "SubsPlease":
		x.subs = strings.TrimRight(set.Base, "/") + "/"
		if set.Base == "" {
			x.subs = "https://subsplease.org/"
		}
	case "Cardigann":
		if !siteName.MatchString(set.File) {
			return nil, errors.New("it has no description")
		}
		raw, err := os.ReadFile(prowlarrFile("Definitions/Custom/" + set.File + ".yml"))
		if err != nil {
			raw, err = os.ReadFile(prowlarrFile("Definitions/" + set.File + ".yml"))
		}
		if err != nil && c != nil {
			if raw = c.site(set.File); raw != nil {
				err = nil
			}
		}
		if err != nil {
			return nil, errors.New("its description isn't there")
		}
		if x.site, err = newSite(raw, set.Base, set.Extra); err != nil {
			return nil, err
		}
	default:
		return nil, errors.New("Plundarr doesn't know its kind yet")
	}
	return x, nil
}

// direct asks an indexer without Prowlarr. Without a source in the answer, Prowlarr has to be asked.
func (s *Server) direct(ctx context.Context, near string, q url.Values, to *[]feedItem) (*source, error) {
	x := s.source(near)
	if x == nil {
		s.leftToProwlarr(near)
		return nil, nil
	}
	c, cancel := context.WithTimeout(ctx, directWait)
	defer cancel()
	at := time.Now()
	l, err := x.askTwice(c, q)
	if ctx.Err() == nil {
		s.sources.note(x.id, time.Since(at), err)
	}
	if err != nil {
		if ctx.Err() != nil {
			return x, ctx.Err() // nobody waits for it any more
		}
		s.sources.mu.Lock()
		s.sources.quiet[x.id]++
		again := errors.Is(err, errSilent) && s.sources.quiet[x.id] < 3
		s.sources.mu.Unlock()
		if again || s.away.is("prowlarr") { // the connection failed, and it would for Prowlarr, which then leaves the indexer alone for a long time
			return x, err
		}
		log.Printf("%s goes through Prowlarr for now: %v", x.name, err)
		s.sources.mu.Lock()
		s.sources.rests[x.id] = time.Now()
		s.sources.mu.Unlock()
		return nil, err
	}
	s.sources.mu.Lock()
	delete(s.sources.quiet, x.id)
	s.sources.mu.Unlock()
	*to = l
	s.ledger.own("prowlarr", "questions to indexers")
	return x, nil
}

func (s *Server) leftToProwlarr(near string) {
	id, err := strconv.Atoi(path.Base(near))
	if err != nil {
		return
	}
	s.sources.mu.Lock()
	why := cmp.Or(s.sources.why[id], "it didn't answer Plundarr just before")
	s.sources.mu.Unlock()
	s.ledger.left("prowlarr", leftAsking, s.catalog.named(id), why)
}

var errSilent = errors.New("no answer")

// askTwice asks again when a connection fails or hangs, as the next one mostly gets through at once.
func (x *source) askTwice(ctx context.Context, q url.Values) ([]feedItem, error) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	type answer struct {
		list []feedItem
		err  error
	}
	got := make(chan answer, 2)
	ask := func() {
		l, err := x.ask(ctx, q)
		got <- answer{l, err}
	}
	go ask()
	next, open, tried := time.NewTimer(directAgain), 1, false
	defer next.Stop()
	for {
		select {
		case <-next.C:
			if !tried {
				tried = true
				open++
				go ask()
			}
		case a := <-got:
			open--
			if a.err == nil || !errors.Is(a.err, errSilent) || ctx.Err() != nil {
				return a.list, a.err
			}
			if !tried {
				next.Reset(200 * time.Millisecond)
			} else if open == 0 {
				return nil, a.err
			}
		}
	}
}

// askLong is for when nobody waits: a site that can't be reached is tried again until the time is up.
func (x *source) askLong(ctx context.Context, q url.Values) ([]feedItem, error) {
	for pause := 2 * time.Second; ; pause *= 2 {
		l, err := x.askTwice(ctx, q)
		if !errors.Is(err, errSilent) {
			return l, err
		}
		select {
		case <-ctx.Done():
			return nil, err
		case <-time.After(pause):
		}
	}
}

func (x *source) ask(ctx context.Context, q url.Values) ([]feedItem, error) {
	switch {
	case x.site != nil:
		return x.site.ask(ctx, q)
	case x.subs != "":
		return x.askSubs(ctx, q)
	}
	mine := url.Values{"apikey": {x.key}}
	for k, v := range q {
		mine[k] = v
	}
	if q.Get("t") == "movie" && q.Has("q") { // by name, only the plain search is sure to work
		mine.Set("t", "search")
	}
	u, err := url.Parse(x.feed)
	if err != nil {
		return nil, errors.New("its address isn't right")
	}
	u.RawQuery = mine.Encode()
	raw, _, err := siteGet(ctx, u, false, nil, nil)
	if err != nil {
		return nil, err
	}
	return readFeed(raw)
}

// readFeed reads an indexer's list, or its complaint.
func readFeed(raw []byte) ([]feedItem, error) {
	var x struct {
		XMLName xml.Name
		Code    string     `xml:"code,attr"`
		Items   []feedItem `xml:"channel>item"`
	}
	if err := xml.Unmarshal(raw, &x); err != nil {
		return nil, errors.New("its answer can't be read")
	}
	if x.XMLName.Local != "rss" {
		return nil, fmt.Errorf("it says no (%s %s)", x.XMLName.Local, x.Code)
	}
	for n := range x.Items { // the size can be in two places
		if size, ok := x.Items[n].attr("size"); ok && x.Items[n].Size == 0 {
			x.Items[n].Size = int64(size)
		}
	}
	return x.Items, nil
}

func (x *source) open(ctx context.Context, link string) (string, error) {
	if x.site == nil {
		return link, nil
	}
	return x.site.open(ctx, link)
}

// askSubs asks SubsPlease, which only has new anime, in three sizes.
func (x *source) askSubs(ctx context.Context, q url.Values) ([]feedItem, error) {
	words := q.Get("q")
	if n, err := strconv.Atoi(q.Get("ep")); err == nil {
		words += fmt.Sprintf(" %02d", n) // it doesn't count seasons
	}
	ask := url.Values{"f": {"search"}, "tz": {"UTC"}, "s": {words}}
	if words == "" {
		ask = url.Values{"f": {"latest"}, "tz": {"UTC"}}
	}
	u, err := url.Parse(x.subs + "api/?" + ask.Encode())
	if err != nil {
		return nil, errors.New("its address isn't right")
	}
	raw, _, err := siteGet(ctx, u, false, nil, nil)
	if err != nil {
		return nil, err
	}
	if t := strings.TrimSpace(string(raw)); t == "[]" || t == "" {
		return nil, nil
	}
	var l map[string]struct {
		Date      string `json:"release_date"`
		Show      string `json:"show"`
		Episode   string `json:"episode"`
		Page      string `json:"page"`
		Downloads []struct {
			Res    string `json:"res"`
			Magnet string `json:"magnet"`
		} `json:"downloads"`
	}
	if json.Unmarshal(raw, &l) != nil {
		return nil, errors.New("its answer can't be read")
	}
	var out []feedItem
	for _, r := range l {
		film := strings.EqualFold(r.Episode, "movie")
		if film != (q.Get("t") == "movie") {
			continue
		}
		for _, d := range r.Downloads {
			m, err := url.Parse(d.Magnet)
			if err != nil || m.Scheme != "magnet" {
				continue
			}
			name := "[SubsPlease] " + r.Show + " - " + r.Episode + " (" + d.Res + "p)"
			if film {
				name = "[SubsPlease] " + r.Show + " (" + d.Res + "p)"
			}
			i := feedItem{Title: name, GUID: d.Magnet, Link: d.Magnet, Comments: x.subs + "shows/" + r.Page + "/"}
			i.Size, _ = strconv.ParseInt(m.Query().Get("xl"), 10, 64)
			if i.Size == 0 {
				i.Size = map[string]int64{"1080": 1331 << 20, "720": 700 << 20, "480": 350 << 20}[d.Res]
			}
			if at, ok := siteDate(r.Date, time.Now()); ok {
				i.Date = at.Format(time.RFC1123Z)
			}
			i.Attrs = []feedAttr{{"seeders", "1"}, {"peers", "2"}} // it doesn't say
			out = append(out, i)
		}
	}
	return out, nil
}

func newSources() *sources {
	return &sources{list: map[int]*source{}, rests: map[int]time.Time{}, quiet: map[int]int{}, said: map[string]bool{}}
}

// getSources says whether Plundarr asks the indexers itself, and which ones.
func (s *Server) getSources(w http.ResponseWriter, r *http.Request, _ *Session) {
	off, names := false, []string{}
	s.store.Read(func(d *data) { off = d.LeaveIndexers })
	s.source("0") // reads the list when it is old
	s.sources.mu.Lock()
	for _, x := range s.sources.list {
		names = append(names, x.name)
	}
	s.sources.mu.Unlock()
	slices.Sort(names)
	s.catalog.mu.Lock()
	feeds, waiting := s.catalog.Feeds, len(s.catalog.Changes)
	s.catalog.mu.Unlock()
	reply(w, http.StatusOK, map[string]any{"own": !off, "direct": names, "feeds": feeds, "waiting": waiting})
}

func (s *Server) saveSources(w http.ResponseWriter, r *http.Request, _ *Session) {
	var in struct{ Own, Feeds *bool }
	if !readJSON(w, r, &in) {
		return
	}
	if in.Own != nil {
		if err := s.store.Change(func(d *data) { d.LeaveIndexers = !*in.Own }); err != nil {
			failErr(w, err)
			return
		}
	}
	if in.Feeds != nil {
		c, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), 3*time.Minute)
		defer cancel()
		if err := s.feedArrs(c, *in.Feeds); err != nil {
			failErr(w, err)
			return
		}
	}
	ok(w)
}
