package main

import (
	"cmp"
	"encoding/json"
	"fmt"
	"maps"
	"slices"
	"time"
)

// TVmaze numbers some shows in another way than Sonarr: one season where Sonarr has two, or a year's count that differs. What
// Sonarr already has shows how the two relate, and new episodes get their numbers by that.

const sameDay = 36 * time.Hour // the two name different hours for the same evening

type epNumber struct{ Season, Number int }

func (a epNumber) compare(b epNumber) int {
	return cmp.Or(cmp.Compare(a.Season, b.Season), cmp.Compare(a.Number, b.Number))
}

type epFact struct {
	Name  string
	Aired time.Time // zero when nobody knows
}

func (m *mazeShow) episodes() map[epNumber]epFact {
	out := map[epNumber]epFact{}
	for k, name := range m.Names {
		var n epNumber
		if _, err := fmt.Sscanf(k, "%dx%d", &n.Season, &n.Number); err == nil && n.Season > 0 {
			out[n] = epFact{Name: name, Aired: m.Dates[k]}
		}
	}
	return out
}

// own is what a show has in the copy, without specials.
func (x *shelfShow) own() map[epNumber]epFact {
	out := map[epNumber]epFact{}
	if x == nil {
		return out
	}
	for _, raw := range x.List {
		var e struct {
			ID     int        `json:"id"`
			Season int        `json:"seasonNumber"`
			Number int        `json:"episodeNumber"`
			Title  string     `json:"title"`
			Aired  *time.Time `json:"airDateUtc"`
		}
		if json.Unmarshal(raw, &e) == nil && e.Season > 0 && e.ID < newEpisode {
			f := epFact{Name: e.Title}
			if e.Aired != nil {
				f.Aired = *e.Aired
			}
			out[epNumber{e.Season, e.Number}] = f
		}
	}
	return out
}

// on says whether an episode is followed.
func (x *shelfShow) on(n epNumber) bool {
	return slices.ContainsFunc(x.List, func(raw json.RawMessage) bool {
		var e shelfItem
		return json.Unmarshal(raw, &e) == nil && e.Season == n.Season && e.Number == n.Number && e.On
	})
}

// renumber finds for each of TVmaze's episodes the number it has in the copy, and the numbers of those that aren't there yet.
func renumber(own, maze map[epNumber]epFact) (same map[epNumber]epNumber, ahead map[epNumber]epFact) {
	same, ahead = map[epNumber]epNumber{}, map[epNumber]epFact{}
	used := map[epNumber]bool{}
	mine, theirs := slices.SortedFunc(maps.Keys(own), epNumber.compare), slices.SortedFunc(maps.Keys(maze), epNumber.compare)
	near := func(a, b epFact) bool {
		return !a.Aired.IsZero() && !b.Aired.IsZero() && a.Aired.Sub(b.Aired).Abs() <= sameDay
	}
	named := func(a, b epFact) bool { return plain(a.Name) != "" && plain(a.Name) == plain(b.Name) }
	for _, fits := range []func(a, b epFact, m, t epNumber) bool{
		func(a, b epFact, _, _ epNumber) bool { return named(a, b) && near(a, b) },
		func(a, b epFact, m, t epNumber) bool { return m == t && (near(a, b) || named(a, b)) },
		func(a, b epFact, m, t epNumber) bool { return m.Number == t.Number && near(a, b) },
		func(a, b epFact, _, _ epNumber) bool { return near(a, b) },
	} {
		for _, t := range theirs {
			if _, ok := same[t]; ok {
				continue
			}
			for _, m := range mine {
				if !used[m] && fits(own[m], maze[t], m, t) {
					same[t], used[m] = m, true
					break
				}
			}
		}
	}
	if len(same) == 0 {
		return same, ahead
	}
	alike := true
	for t, m := range same {
		alike = alike && t == m
	}
	for _, n := range theirs { // the two count alike, so this one only has another name and date
		if _, ok := own[n]; ok && alike && !used[n] {
			if _, ok := same[n]; !ok {
				same[n] = n
			}
		}
	}
	last := slices.MaxFunc(slices.Collect(maps.Keys(same)), epNumber.compare)
	at := same[last]
	for _, t := range theirs {
		if t.compare(last) <= 0 || maze[t].Aired.IsZero() { // without a date it is only a plan
			continue
		}
		n := epNumber{at.Season + t.Season - last.Season, t.Number}
		if t.Season == last.Season {
			n.Number = at.Number + t.Number - last.Number
		}
		if _, ok := own[n]; !ok {
			ahead[n] = maze[t]
		}
	}
	return same, ahead
}

// foreseen is an episode TVmaze has and Sonarr hasn't yet, under the number Plundarr would give it.
type foreseen struct {
	At   time.Time `json:"at"`
	Name string    `json:"name"`
	Date time.Time `json:"date"`
	On   *bool     `json:"on,omitempty"` // followed
}

// foresee writes down new episodes before Sonarr has them, and looks what became of the earlier ones.
func (s *Server) foresee() {
	l := s.library
	l.mu.Lock()
	h := l.shelf["sonarr"]
	if h == nil {
		l.mu.Unlock()
		return
	}
	next := map[int]map[string]foreseen{}
	type outcome struct {
		title string
		right bool
		why   string
	}
	var news []outcome
	now := time.Now().UTC()
	for id, raw := range h.Titles {
		var t struct {
			Title string `json:"title"`
			TVDb  int    `json:"tvdbId"`
		}
		m := (*mazeShow)(nil)
		if json.Unmarshal(raw, &t) == nil {
			m = h.Dates[t.TVDb]
		}
		if m == nil || m.ID == 0 {
			continue
		}
		own := h.Episodes[id].own()
		_, ahead := renumber(own, m.episodes())
		keep := map[string]foreseen{}
		for n, f := range ahead {
			on, _ := follows(fieldsOf(raw), n.Season)
			keep[fmt.Sprintf("%dx%d", n.Season, n.Number)] = foreseen{now, f.Name, f.Aired, &on}
		}
		for k, f := range h.Foreseen[id] {
			var n epNumber
			fmt.Sscanf(k, "%dx%d", &n.Season, &n.Number)
			e, there := own[n]
			_, still := keep[k]
			switch {
			case still:
				again := keep[k]
				again.At = f.At
				keep[k] = again
			case there:
				right := plain(e.Name) == plain(f.Name) || !e.Aired.IsZero() && e.Aired.Sub(f.Date).Abs() <= sameDay
				if f.On != nil && right && *f.On != h.Episodes[id].on(n) {
					news = append(news, outcome{fmt.Sprintf("%s S%02dE%02d", t.Title, n.Season, n.Number), false, fmt.Sprintf("Plundarr would follow it: %v, Sonarr: %v", *f.On, !*f.On)})
					continue
				}
				news = append(news, outcome{fmt.Sprintf("%s S%02dE%02d", t.Title, n.Season, n.Number), right,
					fmt.Sprintf("Plundarr expected %s on %s, Sonarr has %s on %s", f.Name, f.Date.Format(time.DateOnly), e.Name, e.Aired.Format(time.DateOnly))})
			}
		}
		if len(keep) > 0 {
			next[id] = keep
		}
	}
	h.Foreseen = next
	l.mu.Unlock()
	for _, x := range news {
		if x.right {
			s.ledger.own("sonarr", "episodes numbered ahead")
		} else {
			s.ledger.left("sonarr", leftNumber, x.title, x.why)
		}
	}
}
