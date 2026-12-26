package main

import (
	"context"
	"encoding/json"
	"log"
	"maps"
	"slices"
	"strconv"
	"strings"
	"time"
)

// While Radarr or Sonarr is away the details of titles still change: a film comes out, an episode gets a name or another day.
// Plundarr puts what TMDB and TVmaze say in the copy then. The rest of the time it only holds that against theirs.

// filmDetails are what is taken over from TMDB. Votes and popularity change every hour, so those aren't compared.
var filmDetails = []string{"title", "originalTitle", "year", "imdbId", "overview", "runtime", "website", "status", "genres", "studio", "collection", "youTubeTrailerId", "certification", "inCinemas", "digitalRelease", "physicalRelease", "releaseDate", "isAvailable"}

// detailsOf is what is kept of a film's details.
func (x *tmdbFilm) detailsOf(now time.Time) fields {
	all, out := fieldsOf(toRaw(x.asRadarr(now))), fields{}
	for _, k := range append([]string{"images", "originalLanguage"}, filmDetails...) {
		if all[k] != nil {
			out[k] = all[k]
		}
	}
	return out
}

// out says how far a film is on a day: its state, whether it can be got when that is asked, and when it is out at home.
func outBy(f fields, now time.Time) (status string, available bool, home *time.Time) {
	at := func(k string) *time.Time {
		var t time.Time
		if json.Unmarshal(f[k], &t) != nil || t.IsZero() {
			return nil
		}
		return &t
	}
	past := func(t *time.Time) bool { return t != nil && !t.After(now) }
	cinemas, digital, disc := at("inCinemas"), at("digitalRelease"), at("physicalRelease")
	switch {
	case digital != nil && (disc == nil || digital.Before(*disc)):
		home = digital
	case disc != nil:
		home = disc
	case cinemas != nil:
		t := cinemas.AddDate(0, 0, 90)
		home = &t
	}
	switch status = "announced"; {
	case past(home):
		status = "released"
	case past(cinemas):
		status = "inCinemas"
	}
	switch strings.Trim(string(f["minimumAvailability"]), `"`) {
	case "announced", "tba":
		return status, true, home
	case "inCinemas":
		return status, status != "announced", home
	}
	return status, status == "released", home
}

// renewFilm gives a film the details that TMDB has now, and the state it has on this day.
func renewFilm(raw json.RawMessage, d fields, now time.Time) json.RawMessage {
	f := fieldsOf(raw)
	if f == nil {
		return raw
	}
	if d != nil {
		for _, k := range filmDetails {
			if d[k] != nil {
				f[k] = d[k]
			} else if slices.Contains([]string{"inCinemas", "digitalRelease", "physicalRelease"}, k) {
				delete(f, k) // taken back
			}
		}
		f["images"] = newImages(f["images"], d["images"])
	}
	status, available, home := outBy(f, now)
	f["status"], f["isAvailable"] = toRaw(status), toRaw(available)
	if delete(f, "releaseDate"); home != nil {
		f["releaseDate"] = toRaw(home.UTC().Format(time.RFC3339))
	}
	return toRaw(f)
}

// newImages takes over pictures that are other ones now.
func newImages(old, now json.RawMessage) json.RawMessage {
	var had, have []fields
	json.Unmarshal(old, &had)
	if json.Unmarshal(now, &have) != nil {
		return old
	}
	for _, i := range have {
		n := slices.IndexFunc(had, func(h fields) bool { return string(h["coverType"]) == string(i["coverType"]) })
		switch {
		case n < 0:
			had = append(had, i)
		case tail(had[n]["remoteUrl"]) != tail(i["remoteUrl"]):
			had[n] = i
		}
	}
	return toRaw(had)
}

func tail(url json.RawMessage) string {
	return strings.Trim(string(url[strings.LastIndex(string(url), "/")+1:]), `"`)
}

// otherDetails says which details of a film would become something else than Radarr has.
func otherDetails(raw json.RawMessage, d fields, now time.Time) (l []string) {
	have, mine := fieldsOf(raw), fieldsOf(renewFilm(raw, d, now))
	for _, k := range filmDetails {
		if !sameJSON(have[k], mine[k]) {
			l = append(l, k)
		}
	}
	return l
}

// ---- shows

const nearly = 36 * time.Hour // TVmaze and TVDB can count a late broadcast to another day

// renewEpisodes gives episodes the day and the name they have at TVmaze, as far as that is news: an episode that was on stays as
// it is, and only a missing name is filled in.
func renewEpisodes(show *shelfShow, m *mazeShow, now time.Time) (list []json.RawMessage, changed []string) {
	maze := m.episodes()
	same, _ := renumber(show.own(), maze)
	list = slices.Clone(show.List)
	for i, raw := range list {
		var e shelfItem
		if json.Unmarshal(raw, &e) != nil || e.Season == 0 {
			continue
		}
		at := epNumber{e.Season, e.Number}
		n, ok := same[at]
		if !ok && e.ID < newEpisode {
			continue
		}
		if !ok {
			n = at
		}
		is, f := maze[n], fieldsOf(raw)
		var day time.Time
		var name string
		json.Unmarshal(f["airDateUtc"], &day)
		json.Unmarshal(f["title"], &name)
		what := ""
		if d := is.Aired.Sub(day); !is.Aired.IsZero() && (day.IsZero() || day.After(now) && (d > nearly || d < -nearly)) {
			what = " day"
			f["airDate"], f["airDateUtc"] = toRaw(is.Aired.UTC().Format(time.DateOnly)), toRaw(is.Aired.UTC().Format(time.RFC3339))
		}
		if noTitle(name) && !noTitle(is.Name) {
			what += " name"
			f["title"] = toRaw(is.Name)
		}
		if what != "" {
			list[i] = toRaw(f)
			changed = append(changed, "S"+strconv.Itoa(e.Season)+"E"+strconv.Itoa(e.Number)+what)
		}
	}
	return list, changed
}

func noTitle(name string) bool {
	return name == "" || name == "TBA" || name == "TBD" || strings.HasPrefix(name, "Episode ")
}

// tally counts a show's episodes the way Sonarr does, and finds the last one that was on and the next one.
func tally(raw json.RawMessage, list []json.RawMessage, now time.Time) json.RawMessage {
	t := fieldsOf(raw)
	if t == nil {
		return raw
	}
	type sum struct {
		files, count, all int
		next, last        time.Time
	}
	each := map[int]*sum{}
	whole := &sum{}
	for _, raw := range list {
		var e struct {
			Season int       `json:"seasonNumber"`
			On     bool      `json:"monitored"`
			File   int       `json:"episodeFileId"`
			At     time.Time `json:"airDateUtc"`
		}
		if json.Unmarshal(raw, &e) != nil {
			continue
		}
		if each[e.Season] == nil {
			each[e.Season] = &sum{}
		}
		for _, x := range []*sum{each[e.Season], whole} {
			x.all++
			if e.File > 0 {
				x.files++
			}
			if e.File > 0 || e.On && !e.At.IsZero() && e.At.Before(now) {
				x.count++
			}
			if e.On && e.At.After(now) && (x.next.IsZero() || e.At.Before(x.next)) {
				x.next = e.At
			}
			if e.On && !e.At.IsZero() && e.At.Before(now) && e.At.After(x.last) {
				x.last = e.At
			}
		}
	}
	set := func(f fields, k string, at time.Time) {
		if delete(f, k); !at.IsZero() {
			f[k] = toRaw(at.UTC().Format(time.RFC3339))
		}
	}
	fill := func(raw json.RawMessage, x *sum) json.RawMessage {
		f := fieldsOf(raw)
		if f == nil {
			f = fields{"sizeOnDisk": toRaw(0), "releaseGroups": toRaw([]string{})}
		}
		f["episodeFileCount"], f["episodeCount"], f["totalEpisodeCount"] = toRaw(x.files), toRaw(x.count), toRaw(x.all)
		if f["percentOfEpisodes"] = toRaw(0); x.count > 0 {
			f["percentOfEpisodes"] = toRaw(float64(x.files) * 100 / float64(x.count))
		}
		return toRaw(f)
	}
	var seasons []fields
	json.Unmarshal(t["seasons"], &seasons)
	for _, f := range seasons {
		n, _ := strconv.Atoi(string(f["seasonNumber"]))
		x := each[n]
		if x == nil {
			continue
		}
		stats := fieldsOf(fill(f["statistics"], x))
		set(stats, "nextAiring", x.next)
		set(stats, "previousAiring", x.last)
		f["statistics"] = toRaw(stats)
	}
	if seasons != nil {
		t["seasons"] = toRaw(seasons)
	}
	t["statistics"] = fill(t["statistics"], whole)
	set(t, "nextAiring", whole.next)
	set(t, "previousAiring", whole.last)
	return toRaw(t)
}

// stateOf is how Sonarr calls what TVmaze says about a show.
func (m *mazeShow) stateOf(was string) string {
	switch {
	case m.About == nil:
		return was
	case m.About.Status == "Ended":
		return "ended"
	case m.About.Status == "Running":
		return "continuing"
	}
	return was // to be determined, or in development
}

// ---- while they are away

const renewAfter = 6 * time.Hour // a server that is only being updated is back long before

// renew brings the titles up to date by what TMDB and TVmaze said last. Until the server has been away for long only what
// follows from the day itself changes.
func (h *shelf) renew(now time.Time) (*shelf, int) {
	n, changed := *h, 0
	n.Titles, n.Episodes = maps.Clone(h.Titles), maps.Clone(h.Episodes)
	long := now.Sub(h.At) > renewAfter
	for id, raw := range h.Titles {
		var x struct {
			TMDb   int    `json:"tmdbId"`
			TVDb   int    `json:"tvdbId"`
			Status string `json:"status"`
		}
		if json.Unmarshal(raw, &x) != nil {
			continue
		}
		var is json.RawMessage
		if show := h.Episodes[id]; h.Episodes == nil {
			var d fields
			if f := h.Films[x.TMDb]; long && f != nil && !f.Gone && f.At.After(h.At) {
				d = f.Details
			}
			is = renewFilm(raw, d, now)
		} else if show == nil {
			continue
		} else {
			list, f := show.List, fieldsOf(raw)
			if m := h.Dates[x.TVDb]; long && m != nil && m.ID != 0 && m.At.After(h.At) {
				var news []string
				if list, news = renewEpisodes(show, m, now); len(news) > 0 {
					y := *show
					y.List, y.Mark = list, 0
					n.Episodes[id] = &y
				}
			}
			is = tally(toRaw(f), list, now)
			if m := h.Dates[x.TVDb]; long && m != nil && m.ID != 0 && m.At.After(h.At) {
				f = fieldsOf(is)
				if state := m.stateOf(x.Status); state == "ended" || f["nextAiring"] != nil {
					f["status"], f["ended"] = toRaw(state), toRaw(state == "ended")
				}
				is = toRaw(f)
			}
		}
		if n.Episodes[id] != h.Episodes[id] || !sameJSON(raw, is) {
			n.Titles[id] = is
			changed++
		}
	}
	if h.Episodes == nil {
		n.Episodes = nil
	}
	return &n, changed
}

// keepUp is a round of the copy while the server is away.
func (s *Server) keepUp(ctx context.Context, e *Engine) {
	if e.ID == "sonarr" {
		s.mazeDates(ctx)
		s.foresee()
		s.growWhileAway()
	} else {
		s.filmsFacts(ctx)
		s.setsFacts(ctx)
		s.addNews(ctx, e)
	}
	s.library.mu.Lock()
	h, changed := s.library.shelf[e.ID], 0
	if h != nil {
		var n *shelf
		if n, changed = h.renew(time.Now()); changed > 0 {
			s.library.shelf[e.ID] = n
		}
	}
	s.library.mu.Unlock()
	if changed == 0 {
		return
	}
	log.Printf("%s doesn't answer, so Plundarr renewed the details of %d titles itself", e.Name, changed)
	if err := s.library.save(e.ID); err != nil {
		log.Print("error: can't save the copy of the lists: ", err)
	}
}

func titleOf(raw json.RawMessage) string {
	var x struct{ Title string }
	json.Unmarshal(raw, &x)
	return x.Title
}
