package main

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"log"
	"maps"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Plundarr keeps its own copy of the lists of films and shows, and works out the wanted list and the calendar from it. Radarr and
// Sonarr stay in charge of the lists: the copy follows them, and is compared with their answers. When one of them is
// down, its lists still come from the copy. Air dates are looked up at TVmaze too, to know them without Sonarr one day.

const (
	copyEvery    = 5 * time.Minute
	copyEpisodes = 6 * time.Hour // how long a show's episodes are good when nothing else changed
	compareEvery = time.Hour
	datesFresh   = 24 * time.Hour // for a show that goes on
	datesEnded   = 14 * 24 * time.Hour
	datesPause   = 1500 * time.Millisecond // TVmaze allows 20 questions in 10 seconds
	mazeURL      = "https://api.tvmaze.com/"
)

type shelf struct {
	At       time.Time                   `json:"at"`
	Titles   map[int]json.RawMessage     `json:"titles"`
	Episodes map[int]*shelfShow          `json:"episodes,omitempty"` // by show
	Profiles json.RawMessage             `json:"profiles"`
	Formats  json.RawMessage             `json:"formats"`
	Roots    json.RawMessage             `json:"roots,omitempty"`
	Tags     json.RawMessage             `json:"tags,omitempty"`
	RootsAt  time.Time                   `json:"rootsAt"`
	Dates    map[int]*mazeShow           `json:"dates,omitempty"`    // by TVDB id
	Also     map[string]json.RawMessage  `json:"also,omitempty"`     // settings
	Foreseen map[int]map[string]foreseen `json:"foreseen,omitempty"` // by show
	Films    map[int]*filmFacts          `json:"films,omitempty"`    // by TMDB id
	Sets     map[int]*setFacts           `json:"sets,omitempty"`     // collections, by TMDB id
}

type shelfShow struct {
	At   time.Time         `json:"at"`
	Mark uint64            `json:"mark"` // changes when the show does
	List []json.RawMessage `json:"list"`
}

type mazeShow struct {
	At    time.Time            `json:"at"`
	ID    int                  `json:"id"` // 0 when TVmaze doesn't know it
	Dates map[string]time.Time `json:"dates"`
	Names map[string]string    `json:"names,omitempty"`
	About *mazeAbout           `json:"about,omitempty"`
}

// mazeAbout is what Plundarr would need to keep a show by itself.
type mazeAbout struct {
	Name      string `json:"name"`
	Status    string `json:"status"`
	Premiered string `json:"premiered"`
	Runtime   int    `json:"averageRuntime"`
	Summary   string `json:"summary"`
	Image     *struct {
		Original string `json:"original"`
	} `json:"image,omitempty"`
}

type library struct {
	saving sync.Mutex
	mu     sync.Mutex
	dir    string
	maze   string
	tmdb   string
	shelf  map[string]*shelf
	report map[string]*comparison
}

// comparison says how the copy does against Radarr or Sonarr.
type comparison struct {
	Sets        int            `json:"sets,omitempty"` // collections that hold the same at TMDB
	OtherSets   []string       `json:"otherSets,omitempty"`
	At          time.Time      `json:"at"`
	Counts      map[string]int `json:"counts"`
	Same        bool           `json:"same"`
	Differences []string       `json:"differences"`
	Dates       map[string]int `json:"dates,omitempty"` // how TVmaze's air dates compare
	OtherDates  []string       `json:"otherDates,omitempty"`
	Shows       map[string]int `json:"shows,omitempty"` // whether TVmaze has the same episodes under the same numbers, or TMDB the same details
	OtherShows  []string       `json:"otherShows,omitempty"`
}

func newLibrary(dir string) *library {
	l := &library{dir: dir, maze: mazeURL, tmdb: tmdbURL, shelf: map[string]*shelf{}, report: map[string]*comparison{}}
	for _, id := range []string{"radarr", "sonarr"} {
		raw, err := os.ReadFile(l.path(id))
		if err != nil {
			continue
		}
		var s shelf
		if json.Unmarshal(raw, &s) != nil {
			log.Printf("The copy of %s's lists can't be read, so it is made again", id)
			continue
		}
		l.shelf[id] = &s
	}
	return l
}

func (l *library) path(id string) string { return filepath.Join(l.dir, "library-"+id+".json") }

func (l *library) save(id string) error {
	l.saving.Lock()
	defer l.saving.Unlock()
	l.mu.Lock()
	raw, err := json.Marshal(l.shelf[id])
	l.mu.Unlock()
	if err != nil {
		return err
	}
	tmp := l.path(id) + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, l.path(id))
}

func (l *library) of(id string) *shelf {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.shelf[id]
}

func (s *Server) libraryLoop(ctx context.Context, e *Engine) {
	wait, compared, said := 20*time.Second, time.Time{}, ""
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		wait = copyEvery
		if e.Addr() == "" {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 4*time.Minute)
		var err error
		if err = s.handOver(c, e); err == nil {
			err = s.tellChanges(c, e)
		}
		if err == nil {
			err = s.copyLibrary(c, e)
		}
		if err == nil {
			err = s.copyPast(c, e)
		}
		if err == nil {
			err = s.copyScreens(c, e)
		}
		if len(s.soons.of(e.ID))+len(s.changes.of(e.ID)) > 0 {
			wait = soonEvery
		}
		if err == nil && time.Since(compared) > compareEvery {
			if err = s.compare(c, e); err == nil {
				compared = time.Now()
				s.compareScreens(ctx, e)
			}
		}
		cancel()
		if ctx.Err() != nil {
			return
		}
		if err != nil && err.Error() != said {
			log.Printf("error: can't copy %s's lists: %v", e.Name, err)
		}
		said = ""
		if err != nil {
			said = err.Error()
			if s.gone(ctx, e, err) {
				s.keepUp(ctx, e)
			}
		} else if e.ID == "sonarr" {
			s.mazeDates(ctx)
			s.foresee()
		} else {
			s.filmsFacts(ctx)
			s.setsFacts(ctx)
		}
		s.ledger.save()
	}
}

func markOf(raw []byte) uint64 {
	h := fnv.New64a()
	h.Write(raw)
	return h.Sum64()
}

// copyLibrary brings the copy up to date. Episodes are only read again for shows that changed.
func (s *Server) copyLibrary(ctx context.Context, e *Engine) error {
	what := "series"
	if e.ID == "radarr" {
		what = "movie"
	}
	var list []json.RawMessage
	n := &shelf{At: time.Now().UTC(), Titles: map[int]json.RawMessage{}}
	if err := s.arr(ctx, e, "GET", what, nil, &list); err != nil {
		return err
	}
	if err := s.arr(ctx, e, "GET", "qualityprofile", nil, &n.Profiles); err != nil {
		return err
	}
	if err := s.arr(ctx, e, "GET", "customformat", nil, &n.Formats); err != nil {
		return err
	}
	old := s.library.of(e.ID)
	if old == nil {
		old = &shelf{}
	}
	// Reading the folders makes the disks look through them, so that isn't done each time.
	n.Roots, n.Tags, n.RootsAt, n.Also = old.Roots, old.Tags, old.RootsAt, old.Also
	if time.Since(n.RootsAt) > copyEpisodes || len(n.Also) < len(alsoOf(e.ID)) {
		n.Also = s.keepAlso(ctx, e, old.Also)
		var roots, tags json.RawMessage
		if s.arr(ctx, e, "GET", "rootfolder", nil, &roots) == nil && s.arr(ctx, e, "GET", "tag", nil, &tags) == nil {
			n.Roots, n.Tags, n.RootsAt = roots, tags, n.At
		} // otherwise the next round
	}
	if len(list) == 0 && len(old.Titles) > 5 {
		return errors.New("it suddenly has no titles, so the copy stays as it was")
	}
	for _, raw := range list {
		var x struct{ ID int }
		if json.Unmarshal(raw, &x) != nil || x.ID == 0 {
			return errors.New("an answer Plundarr doesn't understand")
		}
		n.Titles[x.ID] = raw
	}
	n.Films, n.Foreseen, n.Sets = old.Films, old.Foreseen, old.Sets
	if e.ID == "sonarr" {
		n.Episodes, n.Dates = map[int]*shelfShow{}, old.Dates
		for id, raw := range n.Titles {
			have, mark := old.Episodes[id], markOf(raw)
			if have != nil && have.Mark == mark && time.Since(have.At) < copyEpisodes {
				n.Episodes[id] = have
				continue
			}
			x := &shelfShow{At: time.Now().UTC(), Mark: mark}
			if err := s.arr(ctx, e, "GET", fmt.Sprintf("episode?seriesId=%d&includeEpisodeFile=true", id), nil, &x.List); err != nil {
				return err
			}
			n.Episodes[id] = x
		}
	}
	s.library.mu.Lock()
	s.library.shelf[e.ID] = n
	s.library.mu.Unlock()
	s.away.set(e.ID, false)
	if e.ID == "sonarr" {
		s.settle(n)
	}
	return s.library.save(e.ID)
}

// copyOne adds a title to the copy that came after the last round, or reads one again that changed.
func (s *Server) copyOne(ctx context.Context, e *Engine, id int, again bool) error {
	what := "series"
	if e.ID == "radarr" {
		what = "movie"
	}
	knows := func(h *shelf) bool {
		return h == nil || !again && h.Titles[id] != nil && (e.ID == "radarr" || h.Episodes[id] != nil && len(h.Episodes[id].List) > 0)
	}
	if knows(s.library.of(e.ID)) {
		return nil
	}
	var raw json.RawMessage
	if err := s.arr(ctx, e, "GET", fmt.Sprintf("%s/%d", what, id), nil, &raw); err != nil {
		return err
	}
	// Without a mark, the next round reads the episodes again.
	x := &shelfShow{At: time.Now().UTC()}
	if e.ID == "sonarr" {
		if err := s.arr(ctx, e, "GET", fmt.Sprintf("episode?seriesId=%d&includeEpisodeFile=true", id), nil, &x.List); err != nil {
			return err
		}
	}
	s.library.mu.Lock()
	defer s.library.mu.Unlock()
	old := s.library.shelf[e.ID]
	if knows(old) {
		return nil
	}
	n := *old
	n.Titles = maps.Clone(old.Titles)
	n.Titles[id] = raw
	if e.ID == "sonarr" {
		n.Episodes = maps.Clone(old.Episodes)
		n.Episodes[id] = x
	}
	s.library.shelf[e.ID] = &n
	return nil
}

// shelfItem is what the wanted list and the calendar need to know of a film or an episode.
type shelfItem struct {
	raw json.RawMessage

	ID       int        `json:"id"`
	Title    string     `json:"title"`
	Sort     string     `json:"sortTitle"`
	Year     int        `json:"year"`
	On       bool       `json:"monitored"`
	Have     bool       `json:"hasFile"`
	Profile  int        `json:"qualityProfileId"`
	Cinemas  *time.Time `json:"inCinemas"`
	Digital  *time.Time `json:"digitalRelease"`
	Physical *time.Time `json:"physicalRelease"`
	TVDb     int        `json:"tvdbId"`

	Series  int        `json:"seriesId"`
	Season  int        `json:"seasonNumber"`
	Number  int        `json:"episodeNumber"`
	Aired   *time.Time `json:"airDateUtc"`
	Runtime int        `json:"runtime"`
	Running int        `json:"absoluteEpisodeNumber"` // counted through all seasons, as fansubs do
	Scene   int        `json:"sceneAbsoluteEpisodeNumber"`
	SceneIn *int       `json:"sceneSeasonNumber"` // where releases put it, when that is somewhere else
	SceneNo int        `json:"sceneEpisodeNumber"`

	MovieFile   *shelfFile `json:"movieFile"`
	EpisodeFile *shelfFile `json:"episodeFile"`

	show *shelfItem
}

type shelfFile struct {
	Quality foundQuality `json:"quality"`
}

func (x *shelfItem) on() bool { return x.On && (x.show == nil || x.show.On) }

func (x *shelfItem) name() string {
	if x.show != nil {
		return fmt.Sprintf("%s S%02dE%02d", x.show.Title, x.Season, x.Number)
	}
	return x.Title
}

// items lists every film, or every episode.
func (h *shelf) items() []*shelfItem {
	read := func(raw json.RawMessage) *shelfItem {
		x := &shelfItem{raw: raw}
		if json.Unmarshal(raw, x) != nil {
			return nil
		}
		return x
	}
	var out []*shelfItem
	for id, raw := range h.Titles {
		x := read(raw)
		if x == nil {
			continue
		}
		if h.Episodes == nil {
			out = append(out, x)
			continue
		}
		if l := h.Episodes[id]; l != nil {
			for _, raw := range l.List {
				if e := read(raw); e != nil {
					e.show = x
					out = append(out, e)
				}
			}
		}
	}
	return out
}

// below says for every profile which qualities aren't good enough yet. A profile without upgrades is content with anything it
// allows, as in Radarr.
func (h *shelf) below() map[int]map[int]bool {
	var l []struct {
		ID       int           `json:"id"`
		Upgrades bool          `json:"upgradeAllowed"`
		Cutoff   int           `json:"cutoff"`
		Items    []profileItem `json:"items"`
	}
	json.Unmarshal(h.Profiles, &l)
	out := map[int]map[int]bool{}
	for _, p := range l {
		low := map[int]bool{}
		for _, i := range p.Items { // from worst to best
			if !p.Upgrades && i.Allowed || p.Upgrades && (i.ID != 0 && i.ID == p.Cutoff || i.Quality != nil && i.Quality.ID == p.Cutoff) {
				break
			}
			if i.Quality != nil {
				low[i.Quality.ID] = true
			}
			for _, x := range i.Items {
				if x.Quality != nil {
					low[x.Quality.ID] = true
				}
			}
		}
		out[p.ID] = low
	}
	return out
}

// missing is what is followed and out, but not there. Films count as soon as they have a year, as in Radarr.
func (h *shelf) missing(on bool, now time.Time) []*shelfItem {
	return slices.DeleteFunc(h.items(), func(x *shelfItem) bool {
		if x.Have || x.on() != on {
			return true
		}
		return x.show == nil && x.Year == 0 || x.show != nil && (x.Aired == nil || x.Aired.Add(time.Duration(x.Runtime)*time.Minute).After(now))
	})
}

// cutoff is what is there, but not as good as the profile wants.
func (h *shelf) cutoff(on bool) []*shelfItem {
	low := h.below()
	return slices.DeleteFunc(h.items(), func(x *shelfItem) bool {
		f, profile := cmp.Or(x.MovieFile, x.EpisodeFile), x.Profile
		if x.show != nil {
			profile = x.show.Profile
		}
		return !x.Have || f == nil || x.on() != on || !low[profile][f.Quality.Quality.ID]
	})
}

func (h *shelf) calendar(from, to time.Time, all bool) []*shelfItem {
	in := func(t *time.Time) bool { return t != nil && !t.Before(from) && !t.After(to) }
	return slices.DeleteFunc(h.items(), func(x *shelfItem) bool {
		return !all && !x.on() || !in(x.Aired) && !in(x.Cinemas) && !in(x.Digital) && !in(x.Physical)
	})
}

// compare holds the copy's wanted list and calendar against Radarr's or Sonarr's.
func (s *Server) compare(ctx context.Context, e *Engine) error {
	h := s.library.of(e.ID)
	now := time.Now().UTC().Truncate(time.Second)
	from, to := now.AddDate(0, 0, -60), now.AddDate(0, 0, 120)
	got := &comparison{At: now, Counts: map[string]int{}, Differences: []string{}}
	check := func(what, ask string, mine []*shelfItem) error {
		var raw json.RawMessage
		if err := s.arr(ctx, e, "GET", ask, nil, &raw); err != nil {
			return err
		}
		var theirs []shelfItem
		if json.Unmarshal(raw, &theirs) != nil {
			var page struct{ Records []shelfItem }
			if err := json.Unmarshal(raw, &page); err != nil {
				return err
			}
			theirs = page.Records
		}
		names := map[int]string{}
		for _, x := range mine {
			names[x.ID] = x.name()
		}
		for _, x := range theirs {
			if _, ok := names[x.ID]; !ok {
				got.Differences = append(got.Differences, fmt.Sprintf("%s: only %s has %s (%d)", what, e.Name, x.Title, x.ID))
			}
			delete(names, x.ID)
		}
		for _, n := range names {
			got.Differences = append(got.Differences, fmt.Sprintf("%s: only Plundarr has %s", what, n))
		}
		got.Counts[what] = len(theirs)
		return nil
	}
	span := "calendar?start=" + url.QueryEscape(from.Format(time.RFC3339)) + "&end=" + url.QueryEscape(to.Format(time.RFC3339))
	for _, x := range []struct {
		what, ask string
		mine      []*shelfItem
	}{
		{"wanted", "wanted/missing?page=1&pageSize=10000&monitored=true", h.missing(true, now)},
		{"wanted, not followed", "wanted/missing?page=1&pageSize=10000&monitored=false", h.missing(false, now)},
		{"could be better", "wanted/cutoff?page=1&pageSize=10000&monitored=true", h.cutoff(true)},
		{"calendar", span, h.calendar(from, to, false)},
		{"calendar, everything", span + "&unmonitored=true", h.calendar(from, to, true)},
	} {
		if err := check(x.what, x.ask, x.mine); err != nil {
			return err
		}
	}
	got.Counts["titles"], got.Same = len(h.Titles), len(got.Differences) == 0
	if len(h.Dates) > 0 {
		got.Dates, got.OtherDates = map[string]int{}, []string{}
		theirs := map[int]map[epNumber]string{} // by show, how TVmaze numbers an episode
		for _, x := range h.items() {
			if x.show == nil || x.Season == 0 || x.Aired == nil {
				continue
			}
			m := h.Dates[x.show.TVDb]
			if m == nil {
				continue
			}
			if theirs[x.Series] == nil {
				theirs[x.Series] = map[epNumber]string{}
				same, _ := renumber(h.Episodes[x.Series].own(), m.episodes())
				for k, n := range same {
					theirs[x.Series][n] = fmt.Sprintf("%dx%d", k.Season, k.Number)
				}
			}
			at, ok := m.Dates[theirs[x.Series][epNumber{x.Season, x.Number}]]
			switch d := at.Sub(*x.Aired).Abs(); {
			case !ok:
				got.Dates["unknown"]++
			case d <= 36*time.Hour:
				got.Dates["same"]++
			default:
				got.Dates["other"]++
				if x.on() && x.Aired.After(from) {
					got.OtherDates = append(got.OtherDates, fmt.Sprintf("%s: Sonarr %s, TVmaze %s", x.name(), x.Aired.Format(time.DateOnly), at.Format(time.DateOnly)))
				}
			}
		}
		slices.Sort(got.OtherDates)
		for id, raw := range h.Titles {
			if show := h.Episodes[id]; show != nil && fieldsOf(raw)["statistics"] != nil && !sameJSON(raw, tally(raw, show.List, h.At)) {
				got.Differences = append(got.Differences, titleOf(raw)+": its episodes are counted in another way")
			}
		}
		got.Shows, got.OtherShows = h.againstMaze(now)
	}
	log.Printf("%s: Plundarr %s", e.Name, s.ledger.today(e.ID))
	source := "TVmaze's episodes"
	if e.ID == "radarr" && len(h.Films) > 0 {
		source = "TMDB's details"
		got.Shows, got.OtherShows = h.againstTMDb()
		got.Sets, got.OtherSets = h.againstSets()
		log.Printf("TMDB's collections compared with Radarr's: %d the same, %d others %s", got.Sets, len(got.OtherSets), strings.Join(got.OtherSets[:min(5, len(got.OtherSets))], "; "))
	}
	slices.Sort(got.Differences)
	s.library.mu.Lock()
	was := s.library.report[e.ID]
	s.library.report[e.ID] = got
	s.library.mu.Unlock()
	if was == nil || !slices.Equal(was.Differences, got.Differences) {
		log.Printf("%s's lists compared with Plundarr's copy: %d titles, %d wanted, %d on the calendar, %d differences %s", e.Name, len(h.Titles), got.Counts["wanted"], got.Counts["calendar"], len(got.Differences),
			strings.Join(got.Differences[:min(5, len(got.Differences))], "; "))
	}
	if len(got.Shows) > 0 && (was == nil || !maps.Equal(was.Shows, got.Shows) || !slices.Equal(was.OtherShows, got.OtherShows)) {
		log.Printf("%s compared with %s's: %d titles the same, %d others, %d unknown, %d not asked yet. %s", source, e.Name, got.Shows["same"], got.Shows["other"], got.Shows["unknown"], got.Shows["not asked yet"],
			strings.Join(got.OtherShows, "; "))
	}
	return nil
}

// mazeDates looks up the air dates of shows at TVmaze, one at a time.
func (s *Server) mazeDates(ctx context.Context) {
	h := s.library.of("sonarr")
	if h == nil {
		return
	}
	changed := false
	for _, raw := range h.Titles {
		var x struct {
			Title  string `json:"title"`
			TVDb   int    `json:"tvdbId"`
			Status string `json:"status"`
		}
		if json.Unmarshal(raw, &x) != nil || x.TVDb == 0 {
			continue
		}
		s.library.mu.Lock()
		have := s.library.shelf["sonarr"].Dates[x.TVDb]
		s.library.mu.Unlock()
		fresh := datesFresh
		if x.Status == "ended" {
			fresh = datesEnded
		}
		if have != nil && time.Since(have.At) < fresh && (have.ID == 0 || have.About != nil) {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 30*time.Second)
		m, err := s.askMaze(c, x.TVDb)
		cancel()
		if err != nil {
			if ctx.Err() == nil {
				log.Printf("TVmaze didn't give the air dates of %s: %v", x.Title, err)
			}
			break // later again
		}
		s.library.mu.Lock()
		n := s.library.shelf["sonarr"]
		dates := map[int]*mazeShow{x.TVDb: m}
		for k, v := range n.Dates {
			if k != x.TVDb {
				dates[k] = v
			}
		}
		n.Dates = dates
		s.library.mu.Unlock()
		changed = true
		select {
		case <-ctx.Done():
			return
		case <-time.After(datesPause):
		}
	}
	if changed {
		if err := s.library.save("sonarr"); err != nil {
			log.Print("error: can't save the copy of Sonarr's lists: ", err)
		}
	}
}

func (s *Server) askMaze(ctx context.Context, tvdb int) (*mazeShow, error) {
	m := &mazeShow{At: time.Now().UTC(), Dates: map[string]time.Time{}, Names: map[string]string{}}
	head := map[string]string{"User-Agent": "Plundarr"}
	var show struct {
		ID int
		mazeAbout
	}
	if err := s.call(ctx, "TVmaze", "GET", s.library.maze+"lookup/shows?thetvdb="+strconv.Itoa(tvdb), head, nil, &show); codeOf(err) == http.StatusNotFound {
		return m, nil
	} else if err != nil {
		return nil, err
	}
	var l []struct {
		Season int       `json:"season"`
		Number int       `json:"number"`
		Name   string    `json:"name"`
		At     time.Time `json:"airstamp"`
	}
	if err := s.call(ctx, "TVmaze", "GET", fmt.Sprintf("%sshows/%d/episodes", s.library.maze, show.ID), head, nil, &l); err != nil {
		return nil, err
	}
	m.ID, m.About = show.ID, &show.mazeAbout
	for _, x := range l {
		m.Names[fmt.Sprintf("%dx%d", x.Season, x.Number)] = x.Name
		if !x.At.IsZero() {
			m.Dates[fmt.Sprintf("%dx%d", x.Season, x.Number)] = x.At.UTC()
		}
	}
	return m, nil
}

// againstMaze says for how many shows TVmaze could take Sonarr's place, and names the others. An episode that isn't on yet
// doesn't count. A few that TVmaze doesn't have are no trouble, as nothing is ever taken off the list for that.
func (h *shelf) againstMaze(now time.Time) (map[string]int, []string) {
	count, others := map[string]int{}, []string{}
	for id, raw := range h.Titles {
		var show struct {
			Title  string `json:"title"`
			TVDb   int    `json:"tvdbId"`
			Status string `json:"status"`
		}
		if json.Unmarshal(raw, &show) != nil {
			continue
		}
		switch m := h.Dates[show.TVDb]; {
		case m == nil:
			count["not asked yet"]++
		case m.ID == 0 && show.Status == "ended":
			count["same"]++ // there is nothing new to come
		case m.ID == 0:
			count["unknown"]++
			others = append(others, show.Title+": not at TVmaze")
		default:
			own := h.Episodes[id].own()
			same, _ := renumber(own, m.episodes())
			theirs, all, gone := map[epNumber]bool{}, 0, 0
			for _, n := range same {
				theirs[n] = true
			}
			for n, x := range own {
				if !x.Aired.IsZero() && x.Aired.Before(now) {
					if all++; !theirs[n] {
						gone++
					}
				}
			}
			if gone > 1 && gone*20 > all {
				count["other"]++
				others = append(others, fmt.Sprintf("%s: of %d episodes, %d can't be found", show.Title, all, gone))
			} else {
				count["same"]++
			}
		}
	}
	slices.Sort(others)
	return count, others
}

type spareKey struct{}

// fromCopy answers a question for Radarr or Sonarr from the copy, when they don't answer themselves.
func (s *Server) fromCopy(e *Engine, what string, q url.Values, w http.ResponseWriter) bool {
	h := s.library.of(e.ID)
	if h == nil {
		return false
	}
	h = s.soons.onto(e.ID, h)
	raws := func(l []*shelfItem) []json.RawMessage {
		out := make([]json.RawMessage, 0, len(l))
		for _, x := range l {
			out = append(out, x.raw)
		}
		return out
	}
	yes := func(name string, otherwise bool) bool {
		v, err := strconv.ParseBool(q.Get(name))
		if err != nil {
			return otherwise
		}
		return v
	}
	when := func(x *shelfItem) time.Time {
		for _, t := range []*time.Time{x.Aired, x.Digital, x.Physical, x.Cinemas} {
			if t != nil {
				return *t
			}
		}
		return time.Time{}
	}
	titles, one := "series", "episode"
	if e.ID == "radarr" {
		titles, one = "movie", "movie"
	}
	var out any
	own, known := s.answer(e, h, what, q)
	switch base, id, _ := strings.Cut(what, "/"); {
	case known:
		out = own
	case what == titles:
		l := make([]json.RawMessage, 0, len(h.Titles))
		for _, id := range slices.Sorted(func(yield func(int) bool) {
			for id := range h.Titles {
				if !yield(id) {
					return
				}
			}
		}) {
			l = append(l, h.Titles[id])
		}
		out = l
	case strings.HasPrefix(what, "config/") && h.Also[configOf(what)] != nil:
		out = h.Also[configOf(what)]
	case what == "collection" && q.Get("tmdbId") != "":
		var l []json.RawMessage
		json.Unmarshal(h.Also[what], &l)
		out = slices.DeleteFunc(l, func(raw json.RawMessage) bool { return string(fieldsOf(raw)["tmdbId"]) != q.Get("tmdbId") })
	case h.settings(base) != nil && len(*h.settings(base)) > 0 && id == "":
		out = *h.settings(base)
	case h.settings(base) != nil:
		var l []json.RawMessage
		json.Unmarshal(*h.settings(base), &l)
		n := slices.IndexFunc(l, func(raw json.RawMessage) bool { return string(fieldsOf(raw)["id"]) == id })
		if n < 0 {
			return false
		}
		out = l[n]
	case what == titles+"/lookup" || what == "movie/lookup/tmdb" || what == "movie/lookup/imdb" || what == "credit":
		c, cancel := context.WithTimeout(context.Background(), 8*time.Second)
		defer cancel()
		l, err := []map[string]any{}, error(nil)
		switch {
		case e.ID == "sonarr" && what == "series/lookup":
			l, err = s.lookupShow(c, q.Get("term"))
		case e.ID == "radarr" && what == "credit":
			var x soon
			n, _ := strconv.Atoi(q.Get("movieId"))
			if json.Unmarshal(h.Titles[n], &x) != nil || x.TMDb == 0 {
				return false
			}
			l, err = s.filmPeople(c, x.TMDb)
		case e.ID == "radarr" && what == titles+"/lookup":
			l, err = s.lookupFilm(c, q.Get("term"))
		case e.ID == "radarr":
			term := "tmdb:" + q.Get("tmdbId")
			if strings.HasSuffix(what, "imdb") {
				term = "imdb:" + q.Get("imdbId")
			}
			if l, err = s.lookupFilm(c, term); err == nil && len(l) == 0 {
				return false
			}
		default:
			return false
		}
		if err != nil {
			log.Printf("Nothing else could answer for %s: %v", e.Name, err)
			return false
		}
		if out = l; strings.HasPrefix(what, "movie/lookup/") {
			out = l[0]
		}
	case base == titles || base == one:
		n, err := strconv.Atoi(id)
		if base == "episode" && id == "" {
			n, err = strconv.Atoi(q.Get("seriesId"))
			x := h.Episodes[n]
			if err != nil || x == nil {
				return false
			}
			season, all := q.Get("seasonNumber"), []json.RawMessage{}
			for _, raw := range x.List {
				var y shelfItem
				if json.Unmarshal(raw, &y) == nil && (season == "" || season == strconv.Itoa(y.Season)) {
					all = append(all, raw)
				}
			}
			out = all
			break
		}
		if err != nil {
			return false
		}
		if base == titles {
			raw, ok := h.Titles[n]
			if !ok {
				return false
			}
			out = raw
			break
		}
		l := h.items()
		i := slices.IndexFunc(l, func(x *shelfItem) bool { return x.ID == n })
		if i < 0 {
			return false
		}
		out = l[i].raw
	case what == "calendar":
		from, err := time.Parse(time.RFC3339, q.Get("start"))
		to, err2 := time.Parse(time.RFC3339, q.Get("end"))
		if err != nil {
			from, err = time.Parse(time.DateOnly, q.Get("start"))
		}
		if err2 != nil {
			to, err2 = time.Parse(time.DateOnly, q.Get("end"))
		}
		if err != nil || err2 != nil {
			return false
		}
		l := h.calendar(from, to, yes("unmonitored", false))
		slices.SortFunc(l, func(a, b *shelfItem) int { return cmp.Or(when(a).Compare(when(b)), cmp.Compare(a.ID, b.ID)) })
		out = s.withShow(raws(l), l, yes("includeSeries", false))
	case what == "wanted/missing" || what == "wanted/cutoff":
		l := h.missing(yes("monitored", true), time.Now())
		if what == "wanted/cutoff" {
			l = h.cutoff(yes("monitored", true))
		}
		slices.SortFunc(l, func(a, b *shelfItem) int {
			if a.show == nil {
				return cmp.Or(cmp.Compare(a.Sort, b.Sort), cmp.Compare(a.ID, b.ID))
			}
			return cmp.Or(when(b).Compare(when(a)), cmp.Compare(a.ID, b.ID))
		})
		page, _ := strconv.Atoi(q.Get("page"))
		size, _ := strconv.Atoi(q.Get("pageSize"))
		page, size = max(1, page), cmp.Or(max(0, size), 10)
		start := min(len(l), (page-1)*size)
		part := l[start:min(len(l), start+size)]
		out = map[string]any{"page": page, "pageSize": size, "totalRecords": len(l), "records": s.withShow(raws(part), part, yes("includeSeries", false))}
	default:
		return false
	}
	w.Header().Set("X-Plundarr-Copy", h.At.Format(time.RFC3339))
	raw, err := json.Marshal(out)
	if err != nil {
		return false
	}
	reply(w, http.StatusOK, json.RawMessage(bytes.ReplaceAll(raw, []byte(`"/MediaCover/`), []byte(`"/`+e.ID+`/MediaCover/`))))
	return true
}

// withShow puts the show into every episode, for who asked for that.
func (s *Server) withShow(l []json.RawMessage, from []*shelfItem, want bool) []json.RawMessage {
	if !want {
		return l
	}
	for n, x := range from {
		if x.show == nil {
			continue
		}
		m := map[string]json.RawMessage{}
		if json.Unmarshal(x.raw, &m) != nil {
			continue
		}
		m["series"] = x.show.raw
		if raw, err := json.Marshal(m); err == nil {
			l[n] = raw
		}
	}
	return l
}

// getLibrary says how the copy is doing.
func (s *Server) getLibrary(w http.ResponseWriter, r *http.Request, _ *Session) {
	out := map[string]any{}
	s.library.mu.Lock()
	for id, h := range s.library.shelf {
		out[id] = map[string]any{"at": h.At, "titles": len(h.Titles), "compared": s.library.report[id]}
	}
	s.library.mu.Unlock()
	reply(w, http.StatusOK, out)
}
