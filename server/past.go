package main

import (
	"cmp"
	"compress/gzip"
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Plundarr keeps a copy of what happened at Radarr and Sonarr and of the releases they block, so that both can still be seen, and
// still count, when one of them isn't there.

const (
	pastWhole = 24 * time.Hour // how often everything is read again, as titles that are removed take their history along
	pastPage  = 1000
)

type pastEvent struct {
	raw json.RawMessage

	ID       int       `json:"id"`
	Kind     string    `json:"eventType"`
	At       time.Time `json:"date"`
	Movie    int       `json:"movieId"`
	Series   int       `json:"seriesId"`
	Episode  int       `json:"episodeId"`
	Download string    `json:"downloadId"`
	Title    string    `json:"sourceTitle"`
	Data     struct {
		Source string `json:"releaseSource"`
	} `json:"data"`
}

type pastLists struct {
	whole   time.Time // when everything was last read
	events  map[int]*pastEvent
	blocked map[int]*pastEvent
}

type past struct {
	mu  sync.Mutex
	dir string
	of  map[string]*pastLists
}

type pastFile struct {
	Whole   time.Time         `json:"whole"`
	Events  []json.RawMessage `json:"events"`
	Blocked []json.RawMessage `json:"blocked"`
}

func readPast(l []json.RawMessage) map[int]*pastEvent {
	out := map[int]*pastEvent{}
	for _, raw := range l {
		x := &pastEvent{raw: raw}
		if json.Unmarshal(raw, x) == nil && x.ID != 0 {
			out[x.ID] = x
		}
	}
	return out
}

func newPast(dir string) *past {
	p := &past{dir: dir, of: map[string]*pastLists{}}
	for _, id := range []string{"radarr", "sonarr"} {
		f, err := os.Open(p.path(id))
		if err != nil {
			continue
		}
		var in pastFile
		z, err := gzip.NewReader(f)
		if err == nil {
			err = json.NewDecoder(z).Decode(&in)
		}
		f.Close()
		if err != nil {
			log.Printf("The copy of %s's history can't be read, so it is made again", id)
			continue
		}
		p.of[id] = &pastLists{whole: in.Whole, events: readPast(in.Events), blocked: readPast(in.Blocked)}
	}
	return p
}

func (p *past) path(id string) string { return filepath.Join(p.dir, "past-"+id+".json.gz") }

func (p *past) get(id string) *pastLists {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.of[id]
}

func (p *past) set(id string, l *pastLists) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.of[id] = l
	raws := func(m map[int]*pastEvent) (out []json.RawMessage) {
		for _, x := range m {
			out = append(out, x.raw)
		}
		return out
	}
	f, err := os.OpenFile(p.path(id)+".tmp", os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	z := gzip.NewWriter(f)
	err = json.NewEncoder(z).Encode(pastFile{l.whole, raws(l.events), raws(l.blocked)})
	err = cmp.Or(err, z.Close())
	if err = cmp.Or(err, f.Close()); err != nil {
		return err
	}
	return os.Rename(p.path(id)+".tmp", p.path(id))
}

var keyInLink = regexp.MustCompile(`(?i)key|token|[?&]r=|secret`)

// plainEvent leaves out what is kept elsewhere, and links that can hold a key.
func plainEvent(raw json.RawMessage) json.RawMessage {
	f := fieldsOf(raw)
	if f == nil {
		return raw
	}
	delete(f, "movie")
	delete(f, "series")
	delete(f, "episode")
	var about map[string]any
	if json.Unmarshal(f["data"], &about) == nil && about != nil {
		delete(about, "downloadUrl")
		for k, v := range about {
			if t, ok := v.(string); ok && strings.Contains(t, "://") && keyInLink.MatchString(t) {
				delete(about, k)
			}
		}
		f["data"] = toRaw(about)
	}
	return toRaw(f)
}

type pastPageOf struct {
	Total   int               `json:"totalRecords"`
	Records []json.RawMessage `json:"records"`
}

func (s *Server) pastAll(ctx context.Context, e *Engine, what string) (map[int]*pastEvent, error) {
	var all []json.RawMessage
	for page := 1; ; page++ {
		var got pastPageOf
		if err := s.arr(ctx, e, "GET", fmt.Sprintf("%s?page=%d&pageSize=%d&sortKey=date&sortDirection=ascending", what, page, pastPage), nil, &got); err != nil {
			return nil, err
		}
		for _, raw := range got.Records {
			all = append(all, plainEvent(raw))
		}
		if len(got.Records) < pastPage || len(all) >= got.Total {
			return readPast(all), nil
		}
	}
}

// copyPast brings the copy of the history up to date.
func (s *Server) copyPast(ctx context.Context, e *Engine) error {
	old := s.past.get(e.ID)
	if old == nil || time.Since(old.whole) > pastWhole {
		n := &pastLists{whole: time.Now().UTC()}
		var err error
		if n.events, err = s.pastAll(ctx, e, "history"); err == nil {
			n.blocked, err = s.pastAll(ctx, e, "blocklist")
		}
		if err != nil {
			return err
		}
		if old != nil {
			s.countTheirs(e, old, n)
		}
		return s.past.set(e.ID, n)
	}
	n := &pastLists{whole: old.whole, events: old.events, blocked: old.blocked}
	var last time.Time
	for _, x := range old.events {
		if x.At.After(last) {
			last = x.At
		}
	}
	var got []json.RawMessage
	if err := s.arr(ctx, e, "GET", "history/since?date="+url.QueryEscape(last.Add(-2*time.Minute).UTC().Format(time.RFC3339)), nil, &got); err != nil {
		return err
	}
	changed := false
	for i, raw := range got {
		got[i] = plainEvent(raw)
	}
	for id, x := range readPast(got) {
		if n.events[id] == nil {
			if !changed {
				n.events = map[int]*pastEvent{}
				for k, v := range old.events {
					n.events[k] = v
				}
			}
			n.events[id], changed = x, true
		}
	}
	var newest pastPageOf
	if err := s.arr(ctx, e, "GET", "blocklist?page=1&pageSize=1&sortKey=date&sortDirection=descending", nil, &newest); err != nil {
		return err
	}
	same := newest.Total == len(old.blocked)
	for id := range readPast(newest.Records) {
		same = same && old.blocked[id] != nil
	}
	if !same {
		var err error
		if n.blocked, err = s.pastAll(ctx, e, "blocklist"); err != nil {
			return err
		}
	}
	if h := s.library.of(e.ID); h != nil {
		if l := h.stillThere(n.events); len(l) < len(n.events) {
			n.events, changed = l, true
		}
	}
	if !changed && same {
		return nil
	}
	s.countTheirs(e, old, n)
	return s.past.set(e.ID, n)
}

// stillThere leaves out what happened to titles that are gone. Radarr and Sonarr drop the history of a title with it.
func (h *shelf) stillThere(events map[int]*pastEvent) map[int]*pastEvent {
	out := map[int]*pastEvent{}
	for id, x := range events {
		if title := max(x.Movie, x.Series); title == 0 || h.Titles[title] != nil || !x.At.Before(h.At) {
			out[id] = x
		}
	}
	return out
}

// countTheirs writes down what Radarr or Sonarr downloaded and saved since the last time. Plundarr's own files don't show up
// in their history, as they only find those on the disk.
func (s *Server) countTheirs(e *Engine, old, now *pastLists) {
	for id, x := range now.events {
		if old.events[id] != nil {
			continue
		}
		switch x.Kind {
		case "grabbed":
			why := e.Name + " started it"
			if x.Data.Source != "" {
				why += " (" + x.Data.Source + ")"
			}
			s.ledger.left(e.ID, leftDownload, x.Title, why)
		case "downloadFolderImported":
			s.ledger.left(e.ID, leftImport, x.Title, e.Name+" saved it")
		}
	}
}

// unblocked takes releases off the copied list of blocked ones.
func (p *past) unblocked(id string, which func(int) bool) error {
	old := p.get(id)
	if old == nil {
		return nil
	}
	n := *old
	n.blocked = map[int]*pastEvent{}
	for k, x := range old.blocked {
		if !which(k) {
			n.blocked[k] = x
		}
	}
	return p.set(id, &n)
}

// Kinds of events as Radarr and Sonarr number them.
var kindNumbers = map[string]map[string]string{
	"radarr": {"1": "grabbed", "3": "downloadFolderImported", "4": "downloadFailed", "6": "movieFileDeleted", "8": "movieFileRenamed", "9": "downloadIgnored"},
	"sonarr": {"1": "grabbed", "3": "downloadFolderImported", "4": "downloadFailed", "5": "episodeFileDeleted", "6": "episodeFileRenamed", "7": "downloadIgnored"},
}

// ask reads what was asked for, whatever case the names have.
type asked url.Values

func (q asked) all(name string) (l []string) {
	for k, v := range q {
		if strings.EqualFold(strings.TrimSuffix(k, "[]"), name) {
			for _, x := range v {
				l = append(l, strings.Split(x, ",")...)
			}
		}
	}
	return l
}

func (q asked) one(name string) string {
	if l := q.all(name); len(l) > 0 {
		return l[0]
	}
	return ""
}

func (q asked) yes(name string, otherwise bool) bool {
	if v, err := strconv.ParseBool(q.one(name)); err == nil {
		return v
	}
	return otherwise
}

// numbers are those asked for under any of the names.
func (q asked) numbers(names ...string) (l []int) {
	for _, name := range names {
		for _, x := range q.all(name) {
			if n, err := strconv.Atoi(strings.TrimSpace(x)); err == nil {
				l = append(l, n)
			}
		}
	}
	return l
}

// paged gives the part of a list that was asked for, in the shape Radarr and Sonarr use.
func (q asked) paged(l []json.RawMessage, key string, down bool, records func([]json.RawMessage) []json.RawMessage) map[string]any {
	key, way := cmp.Or(q.one("sortKey"), key), "ascending"
	if d := strings.ToLower(q.one("sortDirection")); d != "" && d != "default" {
		down = strings.HasPrefix(d, "desc")
	}
	if down {
		way = "descending"
	}
	short := key[strings.LastIndex(key, ".")+1:]
	type keyed struct {
		raw  json.RawMessage
		text string
		num  float64
	}
	all := make([]keyed, 0, len(l))
	for _, raw := range l {
		x := keyed{raw: raw}
		v := fieldsOf(raw)[short]
		if json.Unmarshal(v, &x.text) != nil {
			json.Unmarshal(v, &x.num)
		}
		all = append(all, x)
	}
	slices.SortStableFunc(all, func(a, b keyed) int {
		c := cmp.Or(cmp.Compare(a.num, b.num), strings.Compare(strings.ToLower(a.text), strings.ToLower(b.text)))
		if down {
			return -c
		}
		return c
	})
	page, _ := strconv.Atoi(q.one("page"))
	size, _ := strconv.Atoi(q.one("pageSize"))
	page, size = max(1, page), cmp.Or(max(0, size), 10)
	from := min(len(all), (page-1)*size)
	part := []json.RawMessage{}
	for _, x := range all[from:min(len(all), from+size)] {
		part = append(part, x.raw)
	}
	if records != nil {
		part = records(part)
	}
	return map[string]any{"page": page, "pageSize": size, "sortKey": key, "sortDirection": way, "totalRecords": len(all), "records": part}
}

// withTitles puts the film, the show or the episode into each thing that is about one.
func (h *shelf) withTitles(l []json.RawMessage, movie, series, episode bool) []json.RawMessage {
	if !movie && !series && !episode {
		return l
	}
	eps := map[int]json.RawMessage{}
	if episode {
		wanted := map[int]map[int]bool{}
		for _, raw := range l {
			var x pastEvent
			if json.Unmarshal(raw, &x) == nil && x.Episode != 0 {
				if wanted[x.Series] == nil {
					wanted[x.Series] = map[int]bool{}
				}
				wanted[x.Series][x.Episode] = true
			}
		}
		for show, ids := range wanted {
			if h.Episodes[show] == nil {
				continue
			}
			for _, raw := range h.Episodes[show].List {
				var x struct{ ID int }
				if json.Unmarshal(raw, &x) == nil && ids[x.ID] {
					f := fieldsOf(raw)
					delete(f, "episodeFile")
					eps[x.ID] = toRaw(f)
				}
			}
		}
	}
	out := make([]json.RawMessage, 0, len(l))
	for _, raw := range l {
		var x pastEvent
		f := fieldsOf(raw)
		json.Unmarshal(raw, &x)
		if t := h.Titles[x.Movie]; movie && x.Movie != 0 && t != nil {
			f["movie"] = t
		}
		if t := h.Titles[x.Series]; series && x.Series != 0 && t != nil {
			f["series"] = t
		}
		if t := eps[x.Episode]; episode && t != nil {
			f["episode"] = t
		}
		out = append(out, toRaw(f))
	}
	return out
}

// pastAnswer says what happened, or what is blocked, from the copy.
func (s *Server) pastAnswer(e *Engine, h *shelf, what string, q asked) (any, bool) {
	p := s.past.get(e.ID)
	if p == nil {
		return nil, false
	}
	titles := q.numbers("movieId", "movieIds", "seriesId", "seriesIds")
	about := func(x *pastEvent) bool { return len(titles) == 0 || slices.Contains(titles, max(x.Movie, x.Series)) }
	if what == "blocklist" || what == "blocklist/movie" {
		var l []json.RawMessage
		for _, x := range p.blocked {
			if about(x) {
				l = append(l, x.raw)
			}
		}
		whole := func(l []json.RawMessage) []json.RawMessage { return h.withTitles(l, true, true, false) }
		if what == "blocklist/movie" {
			return whole(l), true
		}
		return q.paged(l, "date", true, whole), true
	}
	kind := q.one("eventType")
	kind = cmp.Or(kindNumbers[e.ID][kind], kind)
	if kind == "0" {
		kind = ""
	}
	since, _ := time.Parse(time.RFC3339, q.one("date"))
	download, episodes := q.one("downloadId"), q.numbers("episodeId")
	season := map[int]bool{}
	if v := q.one("seasonNumber"); v != "" && what == "history/series" {
		for _, id := range titles {
			if h.Episodes[id] == nil {
				continue
			}
			for _, raw := range h.Episodes[id].List {
				var x shelfEpisode
				if json.Unmarshal(raw, &x) == nil && strconv.Itoa(x.Season) == v {
					season[x.ID] = true
				}
			}
		}
	} else {
		season = nil
	}
	var l []*pastEvent
	for _, x := range p.events {
		if about(x) && (kind == "" || strings.EqualFold(kind, x.Kind)) && (download == "" || strings.EqualFold(download, x.Download)) &&
			(len(episodes) == 0 || slices.Contains(episodes, x.Episode)) && (season == nil || season[x.Episode]) && (what != "history/since" || !x.At.Before(since)) {
			l = append(l, x)
		}
	}
	slices.SortFunc(l, func(a, b *pastEvent) int { return cmp.Or(b.At.Compare(a.At), cmp.Compare(b.ID, a.ID)) })
	raws := []json.RawMessage{}
	for _, x := range l {
		raws = append(raws, x.raw)
	}
	with := func(l []json.RawMessage) []json.RawMessage {
		return h.withTitles(l, q.yes("includeMovie", false), q.yes("includeSeries", false), q.yes("includeEpisode", false))
	}
	if what != "history" {
		return with(raws), true
	}
	return q.paged(raws, "date", true, with), true
}

// grabOf is what is known about a download from the history: what it was started for, and whether it has come to an end.
func (s *Server) grabOf(engine, download string) (grabs []*pastEvent, over bool) {
	p := s.past.get(engine)
	var last, end time.Time
	see := func(x *pastEvent) {
		if !strings.EqualFold(x.Download, download) {
			return
		}
		switch x.Kind {
		case "grabbed":
			if x.At.After(last) {
				last = x.At
			}
			grabs = append(grabs, x)
		case "downloadFolderImported", "downloadFailed", "downloadIgnored":
			if x.At.After(end) {
				end = x.At
			}
		}
	}
	if p != nil {
		for _, x := range p.events {
			see(x)
		}
	}
	s.store.Read(func(d *data) {
		for _, x := range d.Events {
			if (x.MovieID != 0) == (engine == "radarr") {
				see(&pastEvent{raw: toRaw(x), ID: x.ID, Kind: x.EventType, At: x.Date, Movie: x.MovieID, Series: x.SeriesID, Episode: x.EpisodeID, Download: x.DownloadID})
			}
		}
	})
	return grabs, !end.IsZero() && !end.Before(last)
}
