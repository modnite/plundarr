package main

import (
	"cmp"
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"net/url"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Radarr and Sonarr look for a release by asking every indexer again for each name a title has, with a pause after every
// question. For a show with many names that takes half a minute. Plundarr asks every indexer once, all at the same time, and
// lets Radarr or Sonarr judge what comes back. The pick is handed to them, so their rules, history and imports stay in charge.

const (
	findWait  = 4 * time.Second // who hasn't answered by then is left out
	findShort = 4 * time.Second // for a Usenet one that didn't answer a moment ago
	findLong  = 9 * time.Second // while nothing suits
	findKeep  = 30 * time.Minute
	findTry   = 4               // how many releases to offer before leaving it to Radarr or Sonarr
	findGone  = 6 * time.Hour   // how long a release that is gone from Usenet isn't looked at again
	goneMost  = 3               // releases that turn out to be gone before torrents go first
	findMost  = 24              // releases to look at for one title, whatever is wrong with them
	findQuiet = 3 * time.Minute // how long nobody waits for an indexer that gave no answer
)

// target is what to look for: a movie, an episode, or a season when there is no episode.
type target struct {
	Engine  string `json:"engine"`
	Movie   int    `json:"movieId,omitempty"`
	Series  int    `json:"seriesId,omitempty"`
	Season  int    `json:"seasonNumber,omitempty"`
	Episode int    `json:"episodeId,omitempty"`
	Own     bool   `json:"own,omitempty"` // sent and saved by Plundarr although that is switched off

	title           string
	year, number    int
	asSeason, as    int    // what releases call it, when that is something else
	fans            string // what fansubs call an anime
	called          string // the episode
	imdb            string
	tvdb, tmdb      int
	runtime         int // minutes, of everything together
	profile         int
	have            bool
	episodes        map[int]bool
	group           []int // the episodes, when it is neither one nor a whole season
	files           []hadFile
	early           bool // not everything has been on yet
	want            *rules
	waited          bool     // by someone, so that it has to start soon
	picked          bool     // by someone, from the list
	others          []*found // what else can be started when it doesn't
	off, showOff    bool     // not monitored
	daily, anything bool     // daily shows go by date, which only Sonarr knows how to ask for
}

// hadFile is what a title has now.
type hadFile struct{ quality, score int }

func (t *target) about(episode int) bool {
	return t.Episode == episode || t.Episode == 0 && t.episodes[episode]
}

type foundQuality struct {
	Quality struct {
		ID         int    `json:"id"`
		Name       string `json:"name"`
		Resolution int    `json:"resolution"`
	} `json:"quality"`
	Revision json.RawMessage `json:"revision,omitempty"`
}

// found is a release, written the way Radarr and Sonarr write theirs.
type found struct {
	GUID       string          `json:"guid"`
	Title      string          `json:"title"`
	Indexer    string          `json:"indexer"`
	IndexerID  int             `json:"indexerId"`
	Protocol   string          `json:"protocol"`
	Size       int64           `json:"size"`
	Published  time.Time       `json:"publishDate"`
	AgeHours   float64         `json:"ageHours"`
	Age        int             `json:"age"`
	Seeders    *int            `json:"seeders,omitempty"`
	Leechers   *int            `json:"leechers,omitempty"`
	Info       string          `json:"infoUrl,omitempty"`
	Quality    foundQuality    `json:"quality"`
	Languages  json.RawMessage `json:"languages,omitempty"`
	Formats    json.RawMessage `json:"customFormats,omitempty"`
	Score      int             `json:"customFormatScore"`
	Rejected   bool            `json:"rejected"`
	Rejections []string        `json:"rejections"`
	Weight     int             `json:"releaseWeight"`
	Quick      bool            `json:"quick"` // found by Plundarr, so it has to be picked through Plundarr

	byID     bool    // the indexer says it is this title
	as       string  // the name it is handed over with
	eps      []int   // the episodes in it
	whole    bool    // a season
	unknown  bool    // Radarr or Sonarr can't tell from the name that it is this title
	choosy   bool    // when it is packed in an archive, it is better to look at another one first
	link     string  // as Radarr or Sonarr can reach it
	near     string  // as Plundarr can reach it
	from     *source // who found it, when Prowlarr had no part in it
	rank     int
	priority int
	at       time.Time
	engine   string
}

type indexer struct {
	ID          int    `json:"id"`
	Name        string `json:"name"`
	Protocol    string `json:"protocol"`
	Priority    int    `json:"priority"`
	Interactive bool   `json:"enableInteractiveSearch"`
	Watched     bool   `json:"enableRss"`
	Fields      []struct {
		Name  string          `json:"name"`
		Value json.RawMessage `json:"value"`
	} `json:"fields"`
}

func (i *indexer) field(name string, to any) {
	for _, f := range i.Fields {
		if f.Name == name {
			json.Unmarshal(f.Value, to)
		}
	}
}

type profileItem struct {
	ID      int  `json:"id"` // of a group
	Allowed bool `json:"allowed"`
	Quality *struct {
		ID int `json:"id"`
	} `json:"quality"`
	Items []profileItem `json:"items"`
}

// rules is what someone wants, as set in Radarr or Sonarr.
type rules struct {
	rank     map[int]int // place of every wanted quality, the best is highest
	order    map[int]int // and of every quality, as a file can have one that isn't wanted
	minScore int
	size     map[int][2]float64 // smallest and largest MB a minute
	usenet   bool               // preferred over torrents
	waits    bool               // torrents have to wait, to give Usenet a chance
	upgrades bool
	cutoff   int // a file this good doesn't need a better one
	enough   int
	most     int64                    // bytes, whatever the length
	hold     map[string]time.Duration // how long a new release waits for a better one, by protocol
}

type finder struct {
	mu    sync.Mutex
	known map[string]*found // by engine and guid
	caps  map[string]caps
	names map[string]cachedIndexers
	quiet map[string]time.Time // when an indexer last gave no answer
	gone  map[string]time.Time // when too much of a release was missing on Usenet

	look func(ctx context.Context, t *target, quick bool) ([]*found, error) // only for tests
}

type cachedIndexers struct {
	at   time.Time
	list []indexer
}

type caps struct {
	at        time.Time
	movie, tv string // what it can be asked for
}

func newFinder() *finder {
	return &finder{known: map[string]*found{}, caps: map[string]caps{}, names: map[string]cachedIndexers{}, quiet: map[string]time.Time{}, gone: map[string]time.Time{}}
}

func (f *found) key() string { return jobKey(f.as) + " " + strconv.FormatInt(f.Size, 10) }

// markGone remembers that a release can't be downloaded any more, so that nobody waits for that twice.
func (f *finder) markGone(x *found) {
	f.mu.Lock()
	defer f.mu.Unlock()
	for k, at := range f.gone {
		if time.Since(at) > findGone {
			delete(f.gone, k)
		}
	}
	f.gone[x.key()] = time.Now()
}

func (f *finder) isGone(x *found) bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	return x.Protocol == "usenet" && time.Since(f.gone[x.key()]) < findGone
}

// goneLast puts what is left in order once releases of a title turn out to be gone from Usenet. They are mostly taken down
// all together, so torrents that are as sharp go first then.
func goneLast(rest []*found, rank int) {
	place := func(f *found) int {
		switch {
		case f.Rejected:
			return 3
		case f.Protocol == "usenet":
			return 1
		case f.rank >= rank:
			return 0
		}
		return 2
	}
	slices.SortStableFunc(rest, func(a, b *found) int { return place(a) - place(b) })
}

// hush remembers that an indexer doesn't answer. For a few minutes it is still asked, but nobody waits for it.
func (f *finder) hush(name string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.quiet[name] = time.Now()
}

func (f *finder) unhush(name string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	delete(f.quiet, name)
}

func (f *finder) hushed(name string) bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	return time.Since(f.quiet[name]) < findQuiet
}

func (s *Server) indexers(ctx context.Context, e *Engine) ([]indexer, error) {
	s.finder.mu.Lock()
	c := s.finder.names[e.Name]
	s.finder.mu.Unlock()
	if time.Since(c.at) < time.Minute {
		return c.list, nil
	}
	var l []indexer
	if err := s.know(ctx, e, "indexer", &l); err != nil {
		return nil, err
	}
	l = slices.DeleteFunc(l, func(i indexer) bool { return !i.Interactive })
	s.finder.mu.Lock()
	s.finder.names[e.Name] = cachedIndexers{time.Now(), l}
	s.finder.mu.Unlock()
	return l, nil
}

// aim fills in what is known about the title.
func (s *Server) aim(ctx context.Context, e *Engine, t *target) error {
	if t.Engine == "radarr" {
		var m struct {
			Title   string `json:"title"`
			Year    int    `json:"year"`
			IMDb    string `json:"imdbId"`
			TMDb    int    `json:"tmdbId"`
			Runtime int    `json:"runtime"`
			Profile int    `json:"qualityProfileId"`
			HasFile bool   `json:"hasFile"`
			On      bool   `json:"monitored"`
			File    struct {
				Quality foundQuality `json:"quality"`
				Score   int          `json:"customFormatScore"`
			} `json:"movieFile"`
		}
		if err := s.know(ctx, e, "movie/"+strconv.Itoa(t.Movie), &m); err != nil {
			return err
		}
		t.title, t.year, t.imdb, t.tmdb, t.runtime, t.profile = m.Title, m.Year, m.IMDb, m.TMDb, m.Runtime, m.Profile
		if t.have = m.HasFile; t.have {
			t.files = []hadFile{{m.File.Quality.Quality.ID, m.File.Score}}
		}
		t.off = !m.On
		return nil
	}
	type episode struct {
		ID      int    `json:"id"`
		Series  int    `json:"seriesId"`
		Season  int    `json:"seasonNumber"`
		Number  int    `json:"episodeNumber"`
		Title   string `json:"title"`
		HasFile bool   `json:"hasFile"`
		On      bool   `json:"monitored"`
		Runtime int    `json:"runtime"`
		Aired   string `json:"airDateUtc"`
		SceneIn *int   `json:"sceneSeasonNumber"`
		SceneNo int    `json:"sceneEpisodeNumber"`
		File    struct {
			Quality foundQuality `json:"quality"`
			Score   int          `json:"customFormatScore"`
		} `json:"episodeFile"`
	}
	var list []episode
	if t.Episode != 0 {
		var one episode
		if err := s.know(ctx, e, "episode/"+strconv.Itoa(t.Episode), &one); err != nil {
			return err
		}
		t.Series, t.Season, t.number, t.called = one.Series, one.Season, one.Number, one.Title
		t.have = one.HasFile
		t.off = !one.On
		list = []episode{one}
	} else if err := s.know(ctx, e, fmt.Sprintf("episode?seriesId=%d&seasonNumber=%d", t.Series, t.Season), &list); err != nil {
		return err
	}
	if t.group != nil {
		list = slices.DeleteFunc(list, func(x episode) bool { return !slices.Contains(t.group, x.ID) })
	}
	var show struct {
		Title   string   `json:"title"`
		Year    int      `json:"year"`
		TVDb    int      `json:"tvdbId"`
		Type    string   `json:"seriesType"`
		On      bool     `json:"monitored"`
		Runtime int      `json:"runtime"`
		Profile int      `json:"qualityProfileId"`
		Scene   bool     `json:"useSceneNumbering"`
		Genres  []string `json:"genres"`
		Others  []struct {
			Title string `json:"title"`
			Scene int    `json:"sceneSeasonNumber"`
		} `json:"alternateTitles"`
	}
	if err := s.know(ctx, e, "series/"+strconv.Itoa(t.Series), &show); err != nil {
		return err
	}
	t.title, t.year, t.tvdb, t.profile, t.daily = show.Title, show.Year, show.TVDb, show.Profile, show.Type == "daily"
	t.showOff = !show.On
	t.asSeason, t.as = t.Season, t.number
	if show.Scene && len(list) > 0 && list[0].SceneIn != nil {
		in := *list[0].SceneIn
		if !slices.ContainsFunc(list, func(x episode) bool { return x.SceneIn == nil || *x.SceneIn != in }) {
			t.asSeason = in
			if t.Episode != 0 && list[0].SceneNo > 0 {
				t.as = list[0].SceneNo
			}
		}
	}
	if slices.Contains(show.Genres, "Anime") || show.Type == "anime" {
		t.fans = show.Title
		for _, o := range show.Others {
			if o.Scene == -1 {
				t.fans = o.Title
				break
			}
		}
	}
	t.episodes = map[int]bool{}
	for _, x := range list {
		t.episodes[x.ID] = true
		if x.HasFile {
			t.files = append(t.files, hadFile{x.File.Quality.Quality.ID, x.File.Score})
		}
		if at, err := time.Parse(time.RFC3339, x.Aired); err != nil || at.After(time.Now()) {
			t.early = true
		}
		if t.Episode == 0 {
			t.off = t.off || !x.On
		}
		t.runtime += cmp.Or(x.Runtime, show.Runtime)
	}
	return nil
}

func (s *Server) rules(ctx context.Context, e *Engine, profile int) (*rules, error) {
	var p struct {
		Items    []profileItem `json:"items"`
		MinScore int           `json:"minFormatScore"`
		Cutoff   int           `json:"cutoff"`
		Enough   int           `json:"cutoffFormatScore"`
		Upgrades bool          `json:"upgradeAllowed"`
	}
	var sizes []struct {
		Quality struct {
			ID int `json:"id"`
		} `json:"quality"`
		Min float64  `json:"minSize"`
		Max *float64 `json:"maxSize"`
	}
	var delay []struct {
		Preferred string `json:"preferredProtocol"`
		Usenet    int    `json:"usenetDelay"`
		Torrent   int    `json:"torrentDelay"`
		Tags      []int  `json:"tags"`
	}
	var wg sync.WaitGroup
	var errs [2]error
	wg.Go(func() { errs[0] = s.know(ctx, e, "qualityprofile/"+strconv.Itoa(profile), &p) })
	wg.Go(func() { errs[1] = s.know(ctx, e, "qualitydefinition", &sizes) })
	wg.Go(func() { s.know(ctx, e, "delayprofile", &delay) })
	var limits struct {
		Most int64 `json:"maximumSize"` // MB
	}
	wg.Go(func() { s.know(ctx, e, "config/indexer", &limits) })
	wg.Wait()
	if err := errors.Join(errs[:]...); err != nil {
		return nil, err
	}
	r := &rules{rank: map[int]int{}, order: map[int]int{}, minScore: p.MinScore, size: map[int][2]float64{}, usenet: true, upgrades: p.Upgrades, enough: p.Enough, most: limits.Most << 20}
	for n, i := range p.Items { // from worst to best, and a group counts as one
		if i.Quality != nil {
			r.order[i.Quality.ID] = n + 1
		}
		for _, x := range i.Items {
			if x.Quality != nil {
				r.order[x.Quality.ID] = n + 1
			}
		}
		if !i.Allowed {
			continue
		}
		if i.Quality != nil {
			r.rank[i.Quality.ID] = n + 1
		}
		if i.ID != 0 && i.ID == p.Cutoff || i.Quality != nil && i.Quality.ID == p.Cutoff {
			r.cutoff = n + 1
		}
		for _, x := range i.Items {
			if x.Quality != nil {
				r.rank[x.Quality.ID] = n + 1
			}
		}
	}
	for _, x := range sizes {
		m := [2]float64{x.Min, math.Inf(1)}
		if x.Max != nil && *x.Max > 0 {
			m[1] = *x.Max
		}
		r.size[x.Quality.ID] = m
	}
	for _, d := range delay {
		if len(d.Tags) == 0 {
			r.usenet, r.waits = d.Preferred != "torrent", d.Torrent > d.Usenet
			r.hold = map[string]time.Duration{"usenet": time.Duration(d.Usenet) * time.Minute, "torrent": time.Duration(d.Torrent) * time.Minute}
		}
	}
	return r, nil
}

type feedItem struct {
	Title     string `xml:"title"`
	GUID      string `xml:"guid"`
	Comments  string `xml:"comments"`
	Date      string `xml:"pubDate"`
	Link      string `xml:"link"`
	Size      int64  `xml:"size"`
	Enclosure struct {
		URL    string `xml:"url,attr"`
		Length int64  `xml:"length,attr"`
	} `xml:"enclosure"`
	Attrs []feedAttr `xml:"attr"`
}

type feedAttr struct {
	Name  string `xml:"name,attr"`
	Value string `xml:"value,attr"`
}

func (i *feedItem) attr(name string) (int, bool) {
	for _, a := range i.Attrs {
		if strings.EqualFold(a.Name, name) {
			n, err := strconv.Atoi(a.Value)
			return n, err == nil
		}
	}
	return 0, false
}

// feed asks an indexer something through Prowlarr. Only what goes through the linked Prowlarr is asked, because only for that
// one Plundarr knows the key.
func (s *Server) feed(ctx context.Context, address string, q url.Values, out any) error {
	r, err := http.NewRequestWithContext(ctx, "GET", address+"?"+q.Encode(), nil)
	if err != nil {
		return err
	}
	p := s.engine("prowlarr")
	if p == nil || p.Addr() == "" {
		return errors.New("Prowlarr isn't linked")
	}
	r.Header.Set("X-Api-Key", p.APIKey())
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		return errors.New("no answer")
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return fmt.Errorf("answer %d", res.StatusCode)
	}
	return xml.NewDecoder(io.LimitReader(res.Body, 32<<20)).Decode(out)
}

var prowlarrPath = regexp.MustCompile(`^(.*)/(\d+)$`)

// through gives the address of an indexer as Plundarr and as the server reach it, when it goes through Prowlarr.
func (s *Server) through(i *indexer) (near, far string, ok bool) {
	p := s.engine("prowlarr")
	at := "" // of Prowlarr, when it is there
	if p != nil && p.APIKey() != "" {
		at = p.Addr()
	}
	var base string
	i.field("baseUrl", &base)
	base = strings.TrimRight(base, "/")
	m := prowlarrPath.FindStringSubmatch(base)
	if m == nil || !strings.Contains(i.Name, "(Prowlarr)") {
		return "", "", false
	}
	if at == "" && s.source(m[2]) == nil {
		return "", "", false
	}
	return at + "/" + m[2], base, true
}

func (s *Server) ask(ctx context.Context, i *indexer, near string) caps {
	s.finder.mu.Lock()
	c, ok := s.finder.caps[near]
	s.finder.mu.Unlock()
	if x := s.source(near); x != nil {
		return x.caps
	}
	if ok && time.Since(c.at) < 24*time.Hour {
		return c
	}
	var x struct {
		Searching struct {
			Movie struct {
				Params string `xml:"supportedParams,attr"`
			} `xml:"movie-search"`
			TV struct {
				Params string `xml:"supportedParams,attr"`
			} `xml:"tv-search"`
		} `xml:"searching"`
	}
	if s.feed(ctx, near+"/api", url.Values{"t": {"caps"}}, &x) != nil {
		return caps{}
	}
	c = caps{time.Now(), "," + x.Searching.Movie.Params + ",", "," + x.Searching.TV.Params + ","}
	s.finder.mu.Lock()
	s.finder.caps[near] = c
	s.finder.mu.Unlock()
	return c
}

var notWord = regexp.MustCompile(`[^\p{L}\p{N}]+`)

// questions is what to ask an indexer. Usenet indexers know a title's ids, but not for every post, so they also get the name.
// Torrent sites mostly pass over an id without a word.
func questions(t *target, i *indexer, c caps) []url.Values {
	named := question(t, i, caps{})
	if i.Protocol == "usenet" {
		if q := question(t, i, c); !q.Has("q") {
			return []url.Values{q, named}
		}
	}
	if t.fans != "" && t.as > 0 && t.asSeason > 0 { // "Sousou no Frieren S2 - 05"
		words := strings.Join(strings.Fields(notWord.ReplaceAllString(t.fans, " ")), " ")
		q := url.Values{"t": {"search"}, "q": {fmt.Sprintf("%s %02d", words, t.as)}}
		if named.Has("cat") {
			q.Set("cat", named.Get("cat"))
		}
		return []url.Values{named, q}
	}
	return []url.Values{named}
}

func question(t *target, i *indexer, c caps) url.Values {
	var cats []int
	i.field("categories", &cats)
	if t.Engine == "sonarr" {
		var anime []int
		i.field("animeCategories", &anime)
		cats = append(cats, anime...)
	}
	list := make([]string, 0, len(cats))
	for _, n := range cats {
		list = append(list, strconv.Itoa(n))
	}
	name := strings.ReplaceAll(strings.ReplaceAll(t.title, "'", ""), "’", "")
	name = strings.TrimSpace(notWord.ReplaceAllString(name, " "))
	q := url.Values{"extended": {"1"}, "limit": {"100"}}
	if len(list) > 0 {
		q.Set("cat", strings.Join(list, ","))
	}
	ids := i.Protocol == "usenet"
	if t.Engine == "radarr" {
		q.Set("t", "movie")
		if ids && strings.HasPrefix(t.imdb, "tt") && strings.Contains(c.movie, ",imdbid,") {
			q.Set("imdbid", strings.TrimPrefix(t.imdb, "tt"))
		} else if ids && t.tmdb != 0 && strings.Contains(c.movie, ",tmdbid,") {
			q.Set("tmdbid", strconv.Itoa(t.tmdb))
		} else {
			q.Set("q", strings.TrimSpace(name+" "+strconv.Itoa(t.year)))
		}
		return q
	}
	q.Set("t", "tvsearch")
	if ids && t.tvdb != 0 && strings.Contains(c.tv, ",tvdbid,") {
		q.Set("tvdbid", strconv.Itoa(t.tvdb))
	} else {
		// "Archer (2009)" is only Archer to everyone else.
		q.Set("q", strings.TrimSuffix(name, " "+strconv.Itoa(t.year)))
	}
	q.Set("season", strconv.Itoa(t.asSeason))
	if t.as > 0 {
		q.Set("ep", strconv.Itoa(t.as))
	}
	return q
}

// find looks for releases everywhere at once. Quick stops at the first good answer from Usenet.
func (s *Server) find(ctx context.Context, t *target, quick bool) ([]*found, error) {
	e := s.engine(t.Engine)
	if e == nil || e.Addr() == "" {
		return nil, errors.New("that server isn't linked")
	}
	if err := s.aim(ctx, e, t); err != nil {
		return nil, err
	}
	if t.daily || t.title == "" || t.Engine == "sonarr" && len(t.episodes) == 0 {
		return nil, errors.New("only Sonarr can look for this one")
	}
	list, err := s.indexers(ctx, e)
	if err != nil {
		return nil, err
	}
	var want *rules
	var wantErr error
	var ready sync.WaitGroup
	ready.Go(func() { want, wantErr = s.rules(ctx, e, t.profile) })

	soon, cancel := context.WithTimeout(ctx, findLong)
	defer cancel()
	type batch struct {
		list  []*found
		first bool // the main question, not the extra one
		quiet bool // nobody waits for this one
		brief bool // or not for long
	}
	answers := make(chan batch, 2*len(list)+1)
	asked, open, left, brief := 0, 0, 0, 0 // every indexer gives two answers, if need be an empty one
	for _, i := range list {
		near, far, ok := s.through(&i)
		if !ok {
			continue
		}
		asked++
		quiet := s.finder.hushed(i.Name)
		if !quiet {
			open++
			left += 2
		}
		short := quiet && i.Protocol == "usenet" // these are few, and one slow answer says little about the next
		if short {
			brief += 2
		}
		soon, over := soon, soon
		if short { // it goes on when the search is over, as that shows whether it is quick again
			c, cancel := context.WithTimeout(context.WithoutCancel(ctx), findLong)
			soon = c
			time.AfterFunc(findLong+time.Second, cancel)
		}
		put := func(q url.Values, first bool) {
			var x struct {
				Items []feedItem `xml:"channel>item"`
			}
			at := time.Now()
			from, err := s.direct(soon, near, q, &x.Items)
			if from == nil {
				err = s.feed(soon, near+"/api", q, &x)
			}
			if err != nil && errors.Is(soon.Err(), context.Canceled) {
				return // there was enough already
			} else if err != nil {
				log.Printf("%s gave nothing after %.1f s: %v", i.Name, time.Since(at).Seconds(), err)
				if time.Since(at) > 2*time.Second {
					s.finder.hush(i.Name)
				}
				answers <- batch{nil, first, quiet, short}
				return
			}
			var seeds int
			i.field("minimumSeeders", &seeds)
			got := make([]*found, 0, len(x.Items))
			for _, r := range x.Items {
				if f := newFound(&r, &i, near, far, seeds); f != nil {
					f.from = from
					if q.Has("imdbid") || q.Has("tmdbid") || q.Has("tvdbid") {
						f.byID = true
					}
					got = append(got, f)
				}
			}
			if d := time.Since(at); d <= findShort {
				s.finder.unhush(i.Name)
			} else if short {
				log.Printf("%s took %.1f s to answer", i.Name, d.Seconds())
			}
			if over.Err() != nil {
				return
			}
			s.judge(ctx, e, t, got)
			answers <- batch{got, first, quiet, short}
		}
		go func() {
			c := s.ask(soon, &i, near)
			if c.at.IsZero() {
				if !errors.Is(soon.Err(), context.Canceled) {
					s.finder.hush(i.Name)
				}
				answers <- batch{nil, true, quiet, short}
				answers <- batch{nil, false, quiet, short}
				return
			}
			l := questions(t, &i, c)
			if len(l) > 1 {
				go put(l[1], false)
			} else {
				answers <- batch{nil, false, quiet, short}
			}
			put(l[0], true)
		}()
	}
	ready.Wait()
	if wantErr != nil {
		return nil, wantErr
	}
	t.want = want
	all := []*found{}
	seen := map[string]bool{}
	good, late := false, time.After(findWait)
	soonest := time.After(findShort)
	var enough <-chan time.Time
collect:
	for left > 0 && (open > 0 || !good) || brief > 0 {
		select {
		case b := <-answers:
			if !b.quiet {
				left--
			} else if b.brief {
				brief = max(0, brief-1)
			}
			if b.first && !b.quiet {
				open--
			}
			for _, f := range b.list {
				if f.Quality.Quality.Name == "" || seen[f.GUID] {
					continue
				}
				seen[f.GUID] = true
				f.engine, f.at = t.Engine, time.Now()
				weigh(f, t, want)
				all = append(all, f)
				if !f.Rejected {
					good = true
					// Torrents come second anyway, so there is no need to wait long for them.
					if quick && want.waits && f.Protocol == "usenet" && enough == nil {
						enough = time.After(300 * time.Millisecond)
					}
				}
			}
		case <-enough:
			break collect
		case <-soonest:
			brief = 0
		case <-late:
			if good {
				break collect
			}
			late = nil // an indexer that takes its time is still faster than Radarr or Sonarr starting over
		case <-soon.Done():
			break collect
		}
	}
	if asked == 0 {
		return nil, errors.New("no indexer goes through the linked Prowlarr")
	}
	slices.SortStableFunc(all, func(a, b *found) int { return better(a, b, want) })
	if want.waits {
		usenetFirst(all)
	}
	s.finder.mu.Lock()
	for k, f := range s.finder.known {
		if time.Since(f.at) > findKeep {
			delete(s.finder.known, k)
		}
	}
	for n, f := range all {
		f.Weight = n
		s.finder.known[t.Engine+" "+f.GUID] = f
	}
	s.finder.mu.Unlock()
	return all, nil
}

// usenetFirst follows a delay profile that holds torrents back. What comes from Usenet also plays within seconds, while a
// torrent needs a while to get going, so it goes first when it is as sharp.
func usenetFirst(all []*found) {
	if len(all) == 0 || all[0].Rejected || all[0].Protocol == "usenet" {
		return
	}
	for n, f := range all {
		if f.Rejected {
			return
		}
		if f.Protocol == "usenet" && f.Quality.Quality.Resolution >= all[0].Quality.Quality.Resolution {
			copy(all[1:n+1], all[:n])
			all[0] = f
			return
		}
	}
}

func newFound(r *feedItem, i *indexer, near, far string, seeds int) *found {
	link := cmp.Or(r.Enclosure.URL, r.Link)
	u, err := url.Parse(link)
	if err != nil || link == "" || r.Title == "" {
		return nil
	}
	f := &found{GUID: r.GUID, Title: r.Title, Indexer: i.Name, IndexerID: i.ID, Protocol: i.Protocol, Size: cmp.Or(r.Size, r.Enclosure.Length), Info: r.Comments,
		Rejections: []string{}, Quick: true, link: link, near: link, priority: i.Priority}
	// Prowlarr writes links with the address it was asked at.
	if a, err := url.Parse(near); err == nil && u.Host == a.Host {
		if b, err := url.Parse(far); err == nil {
			n := *u
			n.Scheme, n.Host = b.Scheme, b.Host
			n.Path = path.Join("/", path.Dir(b.Path), strings.TrimPrefix(u.Path, path.Dir(a.Path)))
			f.link = n.String()
		}
	}
	for _, layout := range []string{time.RFC1123Z, time.RFC1123} {
		if at, err := time.Parse(layout, r.Date); err == nil {
			f.Published = at
			f.AgeHours = max(0, time.Since(at).Hours())
			f.Age = int(f.AgeHours / 24)
		}
	}
	if i.Protocol == "torrent" {
		if n, ok := r.attr("seeders"); ok {
			f.Seeders = &n
			if p, ok := r.attr("peers"); ok {
				l := max(0, p-n)
				f.Leechers = &l
			}
			if n < seeds {
				f.Rejections = append(f.Rejections, fmt.Sprintf("Not enough seeders: %d. Minimum seeders: %d", n, seeds))
			}
		}
	}
	return f
}

// judge has Radarr or Sonarr read the names. What isn't about this title is left without a quality.
func (s *Server) judge(ctx context.Context, e *Engine, t *target, list []*found) {
	read := func(title string) (p parsed, i *parsedInfo, about bool) {
		p, err := s.parse(ctx, e, title)
		if err != nil {
			return
		}
		if t.Engine == "radarr" {
			return p, p.MovieInfo, p.Movie != nil && p.Movie.ID == t.Movie
		}
		for _, x := range p.Episodes {
			about = about || t.episodes[x.ID]
		}
		return p, p.ShowInfo, about
	}
	// A title that was only just added isn't in the copy yet, and without it no name about it can be read.
	if b := s.engine(t.Engine); b != nil && len(list) > 0 {
		if err := s.copyOne(ctx, b, max(t.Movie, t.Series), false); err != nil && ctx.Err() == nil {
			log.Printf("%s isn't in the copy of %s's list yet: %v", t.title, b.Name, err)
		}
	}
	slots := make(chan struct{}, 6)
	var wg sync.WaitGroup
	for _, f := range list {
		wg.Go(func() {
			slots <- struct{}{}
			defer func() { <-slots }()
			f.as = f.Title
			p, i, about := read(f.Title)
			if i == nil {
				return
			}
			if !about {
				// Posts can have another year or another name of the show. The indexer knows better then, but it is only
				// taken from Plundarr with a name that fits.
				if !f.byID || p.Movie != nil || len(p.Episodes) > 0 || t.Engine == "sonarr" && (i.Season != t.asSeason || t.Episode != 0 && !slices.Contains(i.Episodes, t.as)) {
					return
				}
				if as := rename(f.Title, t, i.Year); as != f.Title {
					if q, _, fits := read(as); fits {
						f.as, p.Formats, p.Score, p.Episodes, about = as, q.Formats, q.Score, q.Episodes, true
					}
				}
				f.unknown = !about
			}
			if t.Engine == "sonarr" && t.Episode == 0 && !i.FullSeason {
				return
			}
			f.Languages, f.Formats, f.Score = p.Languages, p.Formats, p.Score
			if t.Episode != 0 && (len(p.Episodes) > 1 || len(i.Episodes) > 1 || i.FullSeason) {
				f.Rejections = append(f.Rejections, "More than this episode")
			}
			f.Quality = i.Quality
			f.eps, f.whole = nil, i.FullSeason
			for _, x := range p.Episodes {
				f.eps = append(f.eps, x.ID)
			}
			if t.Engine == "sonarr" && t.Episode == 0 && t.group == nil && t.early {
				f.Rejections = append(f.Rejections, "Not every episode of the season has been on")
			}
		})
	}
	wg.Wait()
}

var episodeMark = regexp.MustCompile(`(?i)\bS\d{1,2}[ ._-]?E?\d*`)

// rename gives a release the title and year Radarr or Sonarr know it by.
func rename(title string, t *target, year int) string {
	name := strings.Trim(notWord.ReplaceAllString(strings.ReplaceAll(strings.ReplaceAll(t.title, "'", ""), "’", ""), "."), ".")
	if t.Engine == "radarr" {
		if n := strings.LastIndex(title, strconv.Itoa(year)); year > 0 && n > 0 {
			return name + "." + strconv.Itoa(t.year) + title[n+4:]
		}
		return title
	}
	if m := episodeMark.FindStringIndex(title); m != nil && m[0] > 0 {
		return name + "." + title[m[0]:]
	}
	return title
}

// weigh says what speaks against a release, in the words Radarr and Sonarr use.
func weigh(f *found, t *target, want *rules) {
	no := func(why string, a ...any) { f.Rejections = append(f.Rejections, fmt.Sprintf(why, a...)) }
	q := f.Quality.Quality
	f.rank = want.rank[q.ID]
	if f.rank == 0 {
		no("%s is not wanted in profile", q.Name)
	}
	if f.Score < want.minScore {
		no("Custom Formats have score %d below the minimum of %d", f.Score, want.minScore)
	}
	if m, ok := want.size[q.ID]; ok && t.runtime > 0 && f.Size > 0 {
		switch each := float64(f.Size) / (1 << 20) / float64(t.runtime); {
		case each < m[0]:
			no("%.1f GB is smaller than minimum allowed %.1f GB", float64(f.Size)/(1<<30), m[0]*float64(t.runtime)/1024)
		case each > m[1]:
			no("%.1f GB is larger than maximum allowed %.1f GB", float64(f.Size)/(1<<30), m[1]*float64(t.runtime)/1024)
		}
	}
	if want.most > 0 && f.Size > want.most {
		no("%.1f GB is too big, maximum size is %.1f GB", float64(f.Size)/(1<<30), float64(want.most)/(1<<30))
	}
	for _, h := range t.files { // of a season, one that is good enough speaks against it
		now := max(want.rank[h.quality], want.order[h.quality])
		if !want.upgrades {
			no("Existing file on disk and upgrades are off in the profile")
		} else if want.cutoff > 0 && now >= want.cutoff && h.score >= want.enough {
			no("Existing file meets cutoff")
		} else if f.rank < now || f.rank == now && f.Score <= h.score {
			no("Existing file on disk is equal or better")
		} else {
			continue
		}
		break
	}
	f.Rejected = len(f.Rejections) > 0
}

// better puts releases in the order Radarr and Sonarr pick them.
func better(a, b *found, want *rules) int {
	yes := func(x, y bool) int {
		switch {
		case x && !y:
			return -1
		case y && !x:
			return 1
		}
		return 0
	}
	fresh := func(f *found) int {
		switch {
		case f.Protocol != "usenet":
			return 0
		case f.AgeHours < 1:
			return 3
		case f.AgeHours <= 24:
			return 2
		case f.Age <= 7:
			return 1
		}
		return 0
	}
	peers := func(f *found) int {
		if f.Seeders == nil {
			return 0
		}
		return int(math.Round(math.Log10(float64(max(1, *f.Seeders)))))
	}
	return cmp.Or(
		yes(!a.Rejected, !b.Rejected),
		cmp.Compare(b.rank, a.rank),
		cmp.Compare(b.Score, a.Score),
		yes((a.Protocol == "usenet") == want.usenet, (b.Protocol == "usenet") == want.usenet),
		cmp.Compare(a.priority, b.priority),
		cmp.Compare(peers(b), peers(a)),
		cmp.Compare(fresh(b), fresh(a)),
		cmp.Compare(b.Size/(200<<20), a.Size/(200<<20)),
	)
}

// hand gives a release to Radarr or Sonarr. They still decide, and say why not.
func (s *Server) hand(ctx context.Context, f *found) (bool, []string, error) {
	var got json.RawMessage
	link := f.link
	if f.from != nil {
		var err error
		if link, err = f.from.open(ctx, link); err != nil {
			return false, []string{"The site didn't give the download: " + err.Error()}, nil
		}
	}
	body := map[string]any{
		"title": f.as, "downloadUrl": link, "guid": f.GUID, "infoUrl": f.Info, "protocol": f.Protocol, "publishDate": f.Published.UTC().Format(time.RFC3339),
		"indexer": f.Indexer, "indexerId": f.IndexerID, "size": f.Size, "seeders": f.Seeders, "leechers": f.Leechers,
	}
	err := s.arr(ctx, s.engine(f.engine), "POST", "release/push", body, &got)
	if err != nil {
		return false, nil, err
	}
	type answer struct {
		Approved   bool     `json:"approved"`
		Rejections []string `json:"rejections"`
	}
	var one answer
	if json.Unmarshal(got, &one) != nil {
		var l []answer
		if json.Unmarshal(got, &l) != nil || len(l) == 0 {
			return false, nil, errors.New("an answer Plundarr doesn't understand")
		}
		one = l[0]
	}
	return one.Approved, one.Rejections, nil
}

// grabbed says whether something was really sent to the download client since then. Radarr and Sonarr also approve a release
// that they can't fetch a moment later, and only their history tells.
func (s *Server) grabbed(ctx context.Context, t *target, since time.Time) bool {
	p := fmt.Sprintf("history/movie?movieId=%d&eventType=grabbed", t.Movie)
	if t.Engine == "sonarr" {
		p = fmt.Sprintf("history/series?seriesId=%d&seasonNumber=%d&eventType=grabbed", t.Series, t.Season)
	}
	var l []struct {
		Date    time.Time `json:"date"`
		Episode int       `json:"episodeId"`
	}
	if err := s.arr(ctx, s.engine(t.Engine), "GET", p, nil, &l); err != nil {
		return true // no reason to doubt it
	}
	for _, h := range l {
		if (t.Episode == 0 || h.Episode == t.Episode) && h.Date.After(since) {
			return true
		}
	}
	return false
}

var errNotGrabbed = errors.New("it was accepted, but the download couldn't be fetched from the indexer")

// watch monitors a movie or episode for as long as the hand-over takes: Radarr and Sonarr refuse anything else, also when
// someone asked for it. The returned function puts everything back.
func (s *Server) watch(ctx context.Context, t *target) (undo func()) {
	type flag struct {
		path, key string
		id        int
	}
	var l []flag
	switch {
	case t.Movie != 0 && t.off:
		l = append(l, flag{"movie/editor", "movieIds", t.Movie})
	case t.Episode != 0:
		if t.showOff {
			l = append(l, flag{"series/editor", "seriesIds", t.Series})
		}
		if t.off {
			l = append(l, flag{"episode/monitor", "episodeIds", t.Episode})
		}
	}
	set := func(ctx context.Context, f flag, on bool) error {
		return s.arr(ctx, s.engine(t.Engine), "PUT", f.path, map[string]any{f.key: []int{f.id}, "monitored": on}, nil)
	}
	var done []flag
	for _, f := range l {
		done = append(done, f) // also after an error: it may have worked
		if err := set(ctx, f, true); err != nil {
			log.Printf("Can't monitor %s for a moment: %v", t.title, err)
			break
		}
	}
	return func() {
		for _, f := range done {
			var err error
			for try := range 3 {
				time.Sleep(time.Duration(try) * time.Second)
				c, cancel := context.WithTimeout(context.Background(), 10*time.Second)
				err = set(c, f, false)
				cancel()
				if err == nil {
					break
				}
			}
			if err != nil {
				log.Printf("error: %s is still monitored: %v", t.title, err)
			}
		}
	}
}

// early adds a title to Jellyfin while its release is still being handed over. It returns what takes that back.
func (s *Server) early(t *target, f *found) (undo func()) {
	if f.Protocol != "usenet" || t.have || t.Engine == "sonarr" && t.Episode == 0 || !s.news.on() || !s.canArrive() || s.jellyKey().Token == "" {
		return func() {}
	}
	it := &arrivingItem{Engine: t.Engine, MediaID: cmp.Or(t.Movie, t.Series), Title: t.title, Year: t.year, tmdb: t.tmdb, tvdb: t.tvdb, news: jobKey(f.as), file: qbFile{Name: "video.mkv"}}
	if t.Engine == "sonarr" {
		it.Episode = &arrivingEpisode{ID: t.Episode, Season: t.Season, Episode: t.number, Title: t.called}
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	done := make(chan struct{})
	go func() {
		defer cancel()
		id, err := s.standIn(ctx, it)
		close(done)
		if err != nil {
			return // it is tried again once the download is in the queue
		}
		for ctx.Err() == nil {
			if j := s.news.job(it.news); j != nil {
				select {
				case <-j.done:
				case <-ctx.Done():
				}
				if j.ready() && len(j.videos) == 1 {
					s.inspect(ctx, id)
				}
				return
			}
			time.Sleep(100 * time.Millisecond)
		}
	}()
	return func() {
		cancel()
		<-done
		s.dropEarly(it)
	}
}

// pre opens a Usenet release while it is still being handed over, so that it can play sooner.
func (s *Server) pre(f *found) {
	if f.Protocol != "usenet" || !s.news.on() || !s.canArrive() {
		return
	}
	c, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	r, err := http.NewRequestWithContext(c, "GET", f.near, nil)
	if err != nil {
		return
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		return
	}
	defer res.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(res.Body, 64<<20))
	if err != nil || res.StatusCode != 200 {
		return
	}
	s.news.again(f.as, zipped(raw))
}

func readTarget(q func(string) string) *target {
	n := func(k string) int { v, _ := strconv.Atoi(q(k)); return v }
	t := &target{Engine: q("engine"), Movie: n("movieId"), Series: n("seriesId"), Season: n("seasonNumber"), Episode: n("episodeId")}
	t.anything = t.Engine == "radarr" && t.Movie != 0 || t.Engine == "sonarr" && (t.Episode != 0 || t.Series != 0 && q("seasonNumber") != "")
	return t
}

// getReleases answers with what Plundarr finds in a few seconds. Radarr's and Sonarr's own search can find a little more.
func (s *Server) getReleases(w http.ResponseWriter, r *http.Request) {
	t := readTarget(r.URL.Query().Get)
	if !t.anything {
		fail(w, http.StatusBadRequest, "Say which movie, episode or season.")
		return
	}
	at := time.Now()
	l, err := s.find(r.Context(), t, false)
	if err != nil {
		fail(w, http.StatusConflict, "Can't search quickly: "+err.Error()+".")
		return
	}
	log.Printf("Found %d releases for %s in %.1f s", len(l), t.title, time.Since(at).Seconds())
	shown := slices.Clone(l)
	for i, f := range l {
		if s.finder.isGone(f) {
			x := *f
			x.Rejected, x.Rejections = true, append(slices.Clone(f.Rejections), "Too much of it is missing on your Usenet server")
			shown[i] = &x
		}
	}
	reply(w, http.StatusOK, map[string]any{"items": shown})
}

// postRelease takes one release someone picked from the list.
func (s *Server) postRelease(w http.ResponseWriter, r *http.Request) {
	var b struct {
		target
		GUID string `json:"guid"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&b) != nil {
		fail(w, http.StatusBadRequest, "Say which release.")
		return
	}
	s.finder.mu.Lock()
	f := s.finder.known[b.Engine+" "+b.GUID]
	s.finder.mu.Unlock()
	if f == nil {
		fail(w, http.StatusNotFound, "That list is too old. Search again.")
		return
	}
	ctx, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), 4*time.Minute)
	defer cancel()
	// A pick is a pick: only a download client that is missing leads to Radarr or Sonarr. When it can't be had any more, or
	// fails later, the next best one is taken.
	if s.aim(ctx, s.engine(b.Engine), &b.target) == nil {
		b.picked = true
		err := s.send(ctx, &b.target, f, nil, 1, false, nil)
		if b.picked = false; errors.Is(err, errNewsGone) {
			log.Printf("%s was picked, but %v", f.Title, err)
			b.waited = true
			if got, e := s.get(ctx, &b.target, 1); e == nil && got["result"] == "grabbed" {
				reply(w, http.StatusOK, map[string]any{"title": got["title"], "instead": true})
				return
			}
		}
		if err == nil {
			reply(w, http.StatusOK, map[string]any{"title": f.Title})
			return
		}
		if !errors.Is(err, errLeave) {
			log.Printf("%s wasn't taken: %v", f.Title, err)
			fail(w, http.StatusBadGateway, "It can't be downloaded: "+err.Error()+". Pick another one.")
			return
		}
	}
	go s.pre(f)
	var ok bool
	var why []string
	var err error
	if !f.unknown {
		undo, aimed := func() {}, b.title != ""
		if aimed {
			undo = s.watch(ctx, &b.target)
		}
		start := time.Now().Add(-2 * time.Second)
		ok, why, err = s.hand(ctx, f)
		undo()
		if ok && aimed && !s.grabbed(ctx, &b.target, start) {
			err = errNotGrabbed
		}
		if ok && err == nil {
			s.ledger.left(b.Engine, leftDownload, f.Title, "Plundarr couldn't send it")
		}
	}
	if err != nil {
		fail(w, http.StatusBadGateway, err.Error())
		return
	}
	if !ok {
		// Someone may want it anyway. That only works for what Radarr or Sonarr found itself, so it has to look too.
		if err := s.insist(ctx, &b.target, f); err != nil {
			log.Printf("%s wasn't taken: %s", f.Title, strings.Join(why, ", "))
			fail(w, http.StatusConflict, cmp.Or(strings.Join(why, ". "), err.Error()))
			return
		}
	}
	reply(w, http.StatusOK, map[string]any{"title": f.Title})
}

func (s *Server) insist(ctx context.Context, t *target, f *found) error {
	q, body := url.Values{}, map[string]any{"guid": f.GUID, "indexerId": f.IndexerID}
	switch {
	case t.Movie != 0:
		q.Set("movieId", strconv.Itoa(t.Movie))
		body["movieId"] = t.Movie
	case t.Episode != 0:
		q.Set("episodeId", strconv.Itoa(t.Episode))
		body["episodeId"] = t.Episode
	case t.Series != 0:
		q.Set("seriesId", strconv.Itoa(t.Series))
		q.Set("seasonNumber", strconv.Itoa(t.Season))
		body["seriesId"], body["seasonNumber"] = t.Series, t.Season
	default:
		return errors.New("say what it is for")
	}
	e := s.engine(f.engine)
	var l []struct {
		GUID string `json:"guid"`
	}
	if err := s.arr(ctx, e, "GET", "release?"+q.Encode(), nil, &l); err != nil {
		return err
	}
	return s.arr(ctx, e, "POST", "release", body, nil)
}

// postGet finds the best release and takes it. When nothing suits, Radarr or Sonarr searches in its own way.
func (s *Server) postGet(w http.ResponseWriter, r *http.Request) {
	var b target
	if json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&b) != nil || b.Engine == "radarr" && b.Movie == 0 || b.Engine != "radarr" && (b.Engine != "sonarr" || b.Episode == 0 && b.Series == 0) {
		fail(w, http.StatusBadRequest, "Say which movie, episode or season.")
		return
	}
	ctx, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), time.Minute)
	defer cancel()
	b.waited = true
	got, err := s.get(ctx, &b, 1)
	if err != nil {
		fail(w, http.StatusBadGateway, err.Error())
		return
	}
	reply(w, http.StatusOK, got)
}

// twins are other releases that are as good, in case this one is packed in an archive.
func (f *found) twins(rest []*found) (l []*found) {
	if f.Protocol != "usenet" || f.unknown {
		return nil
	}
	for _, x := range rest {
		if x.Rejected || len(l) == checkAhead {
			break
		}
		if x.Protocol == "usenet" && !x.unknown && x.rank == f.rank && x.Score >= f.Score && x.whole == f.whole && slices.Equal(x.eps, f.eps) {
			l = append(l, x)
		}
	}
	return l
}

const unpackWait = 4 * time.Second // for finding the same release without an archive

func (s *Server) get(ctx context.Context, b *target, try int) (map[string]any, error) {
	at := time.Now()
	look := s.find
	if s.finder.look != nil {
		look = s.finder.look
	}
	l, err := look(ctx, b, true)
	if err != nil {
		log.Printf("Leaving the search to %s: %v", b.Engine, err)
		s.ledger.left(b.Engine, leftSearch, cmp.Or(b.title, "a title"), err.Error())
	}
	if b.waited && (b.Movie != 0 || b.Episode != 0) {
		b.others = l
	}
	why, handed := "", 0
	var weak, packed *found
	var raw []byte // of the packed one
	var twins []*found
	var since time.Time
	ahead := map[*found]chan offer{}
	early, shown := func() {}, ""
	drop := func() { // what Jellyfin was told already
		early()
		early, shown = func() {}, ""
	}
	sent := func(f *found) (map[string]any, error) {
		log.Printf("Sent %s after %.1f s", f.Title, time.Since(at).Seconds())
		return map[string]any{"result": "grabbed", "title": f.Title, "quality": f.Quality.Quality.Name}, nil
	}
	l = slices.Clone(l) // the rest can change places, and there can come more
	lost, gone := 0, 0  // of Usenet: what can't be had, and how many of those are missing there
	var all chan []*found
	// A quick search stops before the torrents are in, so everything is looked for as soon as one from Usenet can't be had.
	lose := func() {
		if lost++; lost == 1 {
			all = make(chan []*found, 1)
			t := *b
			go func() {
				l, _ := look(ctx, &t, false)
				all <- l
			}()
		}
	}
	join := func(n, rank int) {
		if all == nil {
			return
		}
		for _, x := range <-all {
			if !slices.ContainsFunc(l, func(f *found) bool { return f.GUID == x.GUID }) {
				l = append(l, x)
			}
		}
		all = nil
		goneLast(l[n:], rank)
		if b.others != nil {
			b.others = l
		}
	}
	for n := 0; ; n++ {
		if (n == len(l) || l[n].Rejected) && weak == nil && packed == nil {
			join(n, 0)
		}
		if n == len(l) {
			break
		}
		f := l[n]
		if f.Rejected || n-lost >= checkMost || n == findMost || handed == findTry {
			if n == 0 {
				why = strings.Join(f.Rejections, ". ")
				log.Printf("Nothing suits %s. The best one: %s (%s)", b.title, f.Title, strings.Join(f.Rejections, ", "))
			}
			break
		}
		if n > 0 && s.finder.hushed(f.Indexer) {
			continue
		}
		if packed != nil && (len(twins) == 0 || time.Since(since) > unpackWait) {
			break
		}
		if packed != nil && !slices.Contains(twins, f) {
			continue
		}
		looked := time.Since(at)
		if weak != nil && (f.Protocol != "usenet" || f.unknown || f.rank < weak.rank) {
			break // repairing the better one is quicker than that
		}
		if k := jobKey(f.as); (n == 0 || weak != nil || packed != nil) && k != shown {
			drop()
			early, shown = s.early(b, f), k
		}
		if packed == nil {
			twins = f.twins(l[n+1:])
			f.choosy = len(twins) > 0
		} else {
			f.choosy = true
		}
		err := s.send(ctx, b, f, b.want, try, true, ahead[f])
		f.choosy = false
		if err == nil {
			return sent(f)
		}
		if p := (*packedErr)(nil); errors.As(err, &p) {
			if packed == nil { // the same without an archive saves the unpacking
				packed, raw, since = f, p.raw, time.Now()
				for _, x := range twins {
					if ahead[x] == nil {
						ahead[x] = s.offer(ctx, x)
					}
				}
			}
			continue
		}
		if w := (*weakErr)(nil); errors.As(err, &w) {
			log.Printf("%s is passed over: %v", f.Title, err)
			if weak == nil {
				weak = f
			}
			for _, x := range l[n+1 : min(n+1+checkAhead, len(l))] { // these often go in rows
				if ahead[x] == nil && !x.Rejected && !x.unknown && x.Protocol == "usenet" && x.rank >= weak.rank {
					ahead[x] = s.offer(ctx, x)
				}
			}
			continue
		}
		if errors.Is(err, errTaken) {
			drop()
			return map[string]any{"result": "queued"}, nil
		}
		if !errors.Is(err, errLeave) {
			drop()
			log.Printf("%s wasn't taken: %v", f.Title, err)
			if f.Protocol != "usenet" {
				continue
			}
			if lose(); errors.Is(err, errNewsGone) {
				gone++
				for _, x := range l[n+1 : min(n+1+checkAhead, len(l))] {
					if ahead[x] == nil && !x.Rejected && !x.unknown && x.Protocol == "usenet" && gone < goneMost {
						ahead[x] = s.offer(ctx, x)
					}
				}
			}
			if gone >= goneMost && weak == nil && packed == nil {
				join(n+1, f.rank)
			}
			continue
		}
		if weak != nil || packed != nil {
			break
		}
		handed++
		if n == 0 {
			go s.pre(f)
		}
		var ok bool
		var why []string
		if f.unknown {
			if err = s.insist(ctx, b, f); err != nil {
				log.Printf("%s wasn't taken: %v", f.Title, err)
				drop()
				continue
			}
			ok = true
		} else {
			undo := s.watch(ctx, b)
			start := time.Now().Add(-2 * time.Second)
			ok, why, err = s.hand(ctx, f)
			if ok && !s.grabbed(ctx, b, start) {
				ok, why = false, []string{errNotGrabbed.Error()}
			}
			if ok {
				go undo()
			} else {
				undo()
			}
		}
		if !ok {
			drop()
		}
		if err != nil {
			log.Printf("error: can't hand over %s: %v", f.Title, err)
			break
		}
		if ok {
			if n > 0 {
				go s.pre(f)
			}
			s.ledger.left(b.Engine, leftDownload, f.Title, "Plundarr couldn't send it")
			log.Printf("Took %s: %.1f s to find it, %.1f s to hand it over", f.Title, looked.Seconds(), (time.Since(at) - looked).Seconds())
			return map[string]any{"result": "grabbed", "title": f.Title, "quality": f.Quality.Quality.Name}, nil
		}
		log.Printf("%s wasn't taken: %s", f.Title, strings.Join(why, ", "))
		if slices.ContainsFunc(why, func(x string) bool { return strings.Contains(x, "release in queue") }) {
			return map[string]any{"result": "queued"}, nil
		}
	}
	if packed != nil {
		if shown != jobKey(packed.as) {
			drop()
			early = s.early(b, packed)
		}
		again := make(chan offer, 1)
		again <- offer{raw, nil}
		if s.send(ctx, b, packed, b.want, try, false, again) == nil {
			log.Printf("%s has to be unpacked: there is no other one as good without an archive", packed.Title)
			return sent(packed)
		}
	}
	if weak != nil && shown != jobKey(weak.as) {
		drop()
		early = s.early(b, weak)
	}
	if weak != nil && s.send(ctx, b, weak, b.want, try, false, nil) == nil {
		return sent(weak)
	}
	drop()
	if gone > 0 && handed == 0 { // Radarr and Sonarr don't look whether a release is complete, so they would only take these
		log.Printf("What there is of %s is gone from Usenet, and there is no torrent that suits. New releases are watched", b.title)
		return map[string]any{"result": "searching", "found": 0, "why": "Every copy is missing parts on your Usenet server, and there is no torrent that fits"}, nil
	}
	cmd := map[string]any{"name": "MoviesSearch", "movieIds": []int{b.Movie}}
	if b.Engine == "sonarr" {
		cmd = map[string]any{"name": "EpisodeSearch", "episodeIds": []int{b.Episode}}
		if b.Episode == 0 {
			cmd = map[string]any{"name": "SeasonSearch", "seriesId": b.Series, "seasonNumber": b.Season}
		}
	}
	if err := s.arr(ctx, s.engine(b.Engine), "POST", "command", cmd, nil); err != nil && !s.gone(ctx, s.engine(b.Engine), err) {
		return nil, err
	}
	return map[string]any{"result": "searching", "found": len(l), "why": why}, nil
}
