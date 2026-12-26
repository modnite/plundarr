package main

import (
	"cmp"
	"context"
	"errors"
	"fmt"
	"log"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"

	"golang.org/x/text/unicode/norm"
)

// Radarr and Sonarr read the newest releases of every indexer now and then, and take what is wanted. Plundarr does the same,
// more often. It only spots that something wanted is out: the release is then looked for everywhere, as when someone presses
// Search, so the best one is taken. Several episodes in one release are left to Sonarr's judgement.
// Both can keep watching next to it, because they see what Plundarr sent in their own queue.

const (
	watchEvery = 10 * time.Minute
	watchPages = 5                // how far to read back after a break
	watchAgain = 30 * time.Minute // before the same title is looked for again
	watchSame  = 12 * time.Hour   // before the same release is a reason to look again
	watchKeep  = 48 * time.Hour   // how long a name that was read is remembered
)

type watcher struct {
	mu    sync.Mutex
	read  map[string]*readName // by engine and name
	tried map[string]time.Time // by engine and title, and by guid
	at    map[string]time.Time // last round that worked, by engine
}

// readName is what Radarr or Sonarr made of a name.
type readName struct {
	at       time.Time
	movie    int
	series   int
	season   int
	episodes []int
	pack     bool // more than one episode
	whole    bool // a season
	quality  foundQuality
	score    int
}

// spotted is a new release of something in the library.
type spotted struct {
	f    *found
	t    *target
	pack bool
}

func newWatcher() *watcher {
	return &watcher{read: map[string]*readName{}, tried: map[string]time.Time{}, at: map[string]time.Time{}}
}

func (s *Server) watchLoop(ctx context.Context) {
	wait := time.Minute // the other servers may be starting too
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		wait = watchEvery
		off := false
		s.store.Read(func(d *data) { off = d.LeaveWatching })
		if off {
			continue
		}
		for _, id := range []string{"radarr", "sonarr"} {
			if e := s.engine(id); e != nil && e.Addr() != "" {
				c, cancel := context.WithTimeout(ctx, 8*time.Minute)
				if err := s.watchOnce(c, e); err != nil && ctx.Err() == nil {
					log.Printf("error: can't watch for new releases for %s: %v", id, err)
				}
				cancel()
			}
		}
	}
}

func (s *Server) watchOnce(ctx context.Context, e *Engine) error {
	l, err := s.spot(ctx, e)
	if err != nil {
		return err
	}
	w := s.watcher
	for _, x := range l {
		title := e.ID + " " + strconv.Itoa(cmp.Or(x.t.Movie, x.t.Episode))
		if x.pack {
			title = fmt.Sprintf("%s pack %d %d", e.ID, x.t.Series, x.t.Season)
		}
		w.mu.Lock()
		again := time.Since(w.tried[title]) < watchAgain || time.Since(w.tried[x.f.GUID]) < watchSame
		if !again && !x.f.Rejected {
			w.tried[title], w.tried[x.f.GUID] = time.Now(), time.Now()
		}
		w.mu.Unlock()
		if again || x.f.Rejected {
			continue
		}
		c, cancel := context.WithTimeout(ctx, time.Minute)
		if x.pack {
			err := s.send(c, x.t, x.f, x.t.want, 1, true, nil)
			if err != nil && !errors.Is(err, errTaken) {
				if !errors.Is(err, errLeave) {
					log.Printf("%s wasn't taken: %v", x.f.Title, err)
				}
				var ok bool
				var why []string
				ok, why, err = s.hand(c, x.f)
				log.Printf("New: %s, offered to Sonarr: %v %s %v", x.f.Title, ok, strings.Join(why, ", "), err)
				if ok {
					s.ledger.left(e.ID, leftDownload, x.f.Title, "Plundarr couldn't send it")
				}
			} else {
				log.Printf("New: %s, sent: %v", x.f.Title, cmp.Or(err, errors.New("yes")))
			}
		} else if got, err := s.get(c, x.t, 1); err != nil {
			log.Printf("error: new: %s, but it can't be looked for: %v", x.f.Title, err)
		} else {
			log.Printf("New: %s, %v %v", x.f.Title, got["result"], got["title"])
		}
		cancel()
	}
	return nil
}

// plain is a name with only its letters and digits, for a first look that costs nothing.
func plain(name string) string {
	var b strings.Builder
	for _, r := range norm.NFD.String(strings.ToLower(strings.ReplaceAll(name, "&", "and"))) {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
		}
	}
	return strings.TrimPrefix(b.String(), "the")
}

// spot reads the newest releases and says which are about something that is followed, and what speaks against each.
func (s *Server) spot(ctx context.Context, e *Engine) ([]spotted, error) {
	var lib []struct {
		ID        int    `json:"id"`
		Title     string `json:"title"`
		Original  string `json:"originalTitle"`
		On        bool   `json:"monitored"`
		Available bool   `json:"isAvailable"`
		Others    []struct {
			Title string `json:"title"`
		} `json:"alternateTitles"`
	}
	film := e.ID == "radarr"
	what := "series"
	if film {
		what = "movie"
	}
	if err := s.arr(ctx, e, "GET", what, nil, &lib); err != nil {
		return nil, err
	}
	names, follow := map[string]bool{}, map[int]bool{}
	for _, m := range lib {
		if !m.On || film && !m.Available {
			continue
		}
		follow[m.ID] = true
		names[plain(m.Title)], names[plain(m.Original)] = true, true
		for _, o := range m.Others {
			names[plain(o.Title)] = true
		}
	}
	delete(names, "")
	if len(names) == 0 {
		return nil, nil
	}
	w := s.watcher
	w.mu.Lock()
	last := w.at[e.ID]
	for k, r := range w.read {
		if time.Since(r.at) > watchKeep {
			delete(w.read, k)
		}
	}
	for k, at := range w.tried {
		if time.Since(at) > watchKeep {
			delete(w.tried, k)
		}
	}
	w.mu.Unlock()
	started := time.Now()
	all, err := s.newest(ctx, e, last)
	if err != nil {
		return nil, err
	}

	var out []spotted
	targets, profiles := map[string]*target{}, map[int]*rules{}
	for _, f := range all {
		name := plain(f.Title)
		known := false
		for n := range names {
			if known = strings.Contains(name, n); known {
				break
			}
		}
		if !known {
			continue
		}
		r, err := s.readName(ctx, e, f.Title)
		if err != nil {
			return nil, err
		}
		if r.movie == 0 && len(r.episodes) == 0 || !follow[cmp.Or(r.movie, r.series)] {
			continue
		}
		f.as, f.engine, f.Quality, f.Score = f.Title, e.ID, r.quality, r.score
		ids := []int{r.movie}
		if !film {
			ids, f.eps, f.whole = r.episodes, r.episodes, r.whole
		}
		x := spotted{f: f, pack: r.pack}
		wanted := false
		for _, id := range ids { // of a pack, one wanted episode is enough
			key := strconv.Itoa(id)
			t := targets[key]
			if t == nil {
				t = &target{Engine: e.ID}
				if film {
					t.Movie = id
				} else {
					t.Episode = id
				}
				if err := s.aim(ctx, e, t); err != nil {
					return nil, err
				}
				if t.want = profiles[t.profile]; t.want == nil {
					if t.want, err = s.rules(ctx, e, t.profile); err != nil {
						return nil, err
					}
					profiles[t.profile] = t.want
				}
				targets[key] = t
			}
			if x.t == nil {
				x.t = t
			}
			if !t.off && !t.showOff && (!t.have || t.want.upgrades) {
				wanted, x.t = true, t
				break
			}
		}
		if x.t.off || x.t.showOff {
			f.Rejections = append(f.Rejections, "Not monitored")
		}
		if x.pack {
			if !wanted {
				f.Rejections = append(f.Rejections, "Nothing in it is wanted")
			}
			if f.Rejected = len(f.Rejections) > 0; !f.Rejected {
				all := &target{Engine: e.ID, Series: r.series, Season: r.season, want: x.t.want}
				if !r.whole {
					all.group = r.episodes
				}
				if err := s.aim(ctx, e, all); err != nil {
					return nil, err
				}
				if all.off {
					f.Rejections = append(f.Rejections, "Not everything in it is monitored")
				}
				if r.whole && all.early {
					f.Rejections = append(f.Rejections, "Not every episode of the season has been on")
				}
				x.t = all
				weigh(f, all, all.want)
			}
		} else {
			weigh(f, x.t, x.t.want)
		}
		if hold := x.t.want.hold[f.Protocol]; !f.Rejected && !f.Published.IsZero() && time.Since(f.Published) < hold {
			f.Rejections, f.Rejected = append(f.Rejections, "Waiting for a better one, as the delay profile says"), true
		}
		out = append(out, x)
	}
	w.mu.Lock()
	w.at[e.ID] = started
	w.mu.Unlock()
	return out, nil
}

func (s *Server) readName(ctx context.Context, e *Engine, title string) (*readName, error) {
	w := s.watcher
	w.mu.Lock()
	r := w.read[e.ID+" "+title]
	w.mu.Unlock()
	if r != nil {
		return r, nil
	}
	p, err := s.parse(ctx, e, title)
	if err != nil {
		return nil, err
	}
	r = &readName{at: time.Now(), score: p.Score}
	i := p.ShowInfo
	if e.ID == "radarr" {
		i = p.MovieInfo
	}
	if i != nil {
		r.quality = i.Quality
		if p.Movie != nil {
			r.movie = p.Movie.ID
		}
		if p.Series != nil {
			r.series = p.Series.ID
		}
		for _, x := range p.Episodes {
			r.season = x.Season
			r.episodes = append(r.episodes, x.ID)
		}
		r.pack, r.whole = i.FullSeason || len(p.Episodes) > 1, i.FullSeason
	}
	w.mu.Lock()
	w.read[e.ID+" "+title] = r
	w.mu.Unlock()
	return r, nil
}

// newest asks every indexer for its newest releases. Usenet has many, so it is read back to the last round.
func (s *Server) newest(ctx context.Context, e *Engine, last time.Time) ([]*found, error) {
	var list []indexer
	if err := s.arr(ctx, e, "GET", "indexer", nil, &list); err != nil {
		return nil, err
	}
	var mu sync.Mutex
	var wg sync.WaitGroup
	var out []*found
	asked, answered := 0, 0
	seen := map[string]bool{}
	for _, i := range list {
		near, far, ok := s.through(&i)
		if !ok || !i.Watched {
			continue
		}
		asked++
		wg.Go(func() {
			c, cancel := context.WithTimeout(ctx, time.Minute)
			defer cancel()
			q := question(&target{Engine: e.ID}, &i, caps{})
			for _, k := range []string{"q", "season", "ep"} {
				q.Del(k)
			}
			var seeds int
			i.field("minimumSeeders", &seeds)
			for page := range watchPages {
				if page > 0 {
					q.Set("offset", strconv.Itoa(100*page))
				}
				var x struct {
					Items []feedItem `xml:"channel>item"`
				}
				from, err := s.direct(c, near, q, &x.Items)
				if from == nil {
					err = s.feed(c, near+"/api", q, &x)
				}
				if err != nil {
					log.Printf("%s didn't give its newest releases: %v", i.Name, err)
					return
				}
				oldest := time.Now()
				mu.Lock()
				if page == 0 {
					answered++
				}
				for _, r := range x.Items {
					f := newFound(&r, &i, near, far, seeds)
					if f == nil || seen[f.GUID] {
						continue
					}
					seen[f.GUID] = true
					f.from, f.at = from, time.Now()
					out = append(out, f)
					if !f.Published.IsZero() && f.Published.Before(oldest) {
						oldest = f.Published
					}
				}
				mu.Unlock()
				if i.Protocol != "usenet" || last.IsZero() || len(x.Items) == 0 || oldest.Before(last) {
					return
				}
			}
		})
	}
	wg.Wait()
	if asked > 0 && answered == 0 {
		return nil, fmt.Errorf("none of the %d indexers answered", asked)
	}
	slices.SortStableFunc(out, func(a, b *found) int { return b.Published.Compare(a.Published) })
	return out, nil
}

// getWatching says whether Plundarr watches for new releases itself, and when it last did.
func (s *Server) getWatching(w http.ResponseWriter, r *http.Request, _ *Session) {
	off := false
	s.store.Read(func(d *data) { off = d.LeaveWatching })
	s.watcher.mu.Lock()
	last := map[string]time.Time{}
	for k, at := range s.watcher.at {
		last[k] = at.UTC()
	}
	s.watcher.mu.Unlock()
	reply(w, http.StatusOK, map[string]any{"own": !off, "last": last})
}

func (s *Server) saveWatching(w http.ResponseWriter, r *http.Request, _ *Session) {
	var in struct{ Own bool }
	if !readJSON(w, r, &in) {
		return
	}
	if err := s.store.Change(func(d *data) { d.LeaveWatching = !in.Own }); err != nil {
		failErr(w, err)
		return
	}
	ok(w)
}
