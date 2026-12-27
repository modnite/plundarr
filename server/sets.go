package main

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"maps"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"time"
)

// Radarr adds the films that come to a collection someone follows. TMDB has the same collections, so Plundarr can see to that
// while Radarr is away, and holds what is in them against Radarr's the rest of the time.

// alsoLists are the settings beside the ones the shelf names that are a list, in which one thing can be changed.
var alsoLists = []string{"collection", "exclusions", "importlistexclusion", "qualitydefinition", "delayprofile",
	"downloadclient", "indexer", "importlist", "notification", "releaseprofile", "remotepathmapping", "autotagging", "metadata"}

type setFacts struct {
	At    time.Time      `json:"at"`
	Films map[int]string `json:"films"` // their titles, by TMDB id
}

type collection struct {
	TMDb    int    `json:"tmdbId"`
	Title   string `json:"title"`
	On      bool   `json:"monitored"`
	Root    string `json:"rootFolderPath"`
	Profile int    `json:"qualityProfileId"`
	Search  bool   `json:"searchOnAdd"`
	When    string `json:"minimumAvailability"`
	Tags    []int  `json:"tags"`
	Films   []struct {
		TMDb int `json:"tmdbId"`
	} `json:"movies"`
}

func (h *shelf) collections() (l []collection) {
	json.Unmarshal(h.Also["collection"], &l)
	return l
}

// setsFacts asks TMDB once a day what is in each collection.
func (s *Server) setsFacts(ctx context.Context) {
	h, key := s.library.of("radarr"), s.tmdbKey()
	if h == nil || key == "" {
		return
	}
	next := map[int]*setFacts{}
	changed := false
	for _, c := range h.collections() {
		have := h.Sets[c.TMDb]
		if have != nil {
			next[c.TMDb] = have
		}
		if c.TMDb == 0 || have != nil && time.Since(have.At) < filmFresh {
			continue
		}
		var x struct {
			Parts []struct {
				ID    int    `json:"id"`
				Title string `json:"title"`
			} `json:"parts"`
		}
		one, cancel := context.WithTimeout(ctx, 20*time.Second)
		err := s.tmdbAsk(one, key, "collection/"+strconv.Itoa(c.TMDb), nil, &x)
		cancel()
		if err != nil && codeOf(err) != http.StatusNotFound {
			if ctx.Err() == nil {
				log.Printf("TMDB didn't give what is in %s: %v", c.Title, err)
			}
			for _, c := range h.collections() { // later again
				if f := h.Sets[c.TMDb]; f != nil {
					next[c.TMDb] = f
				}
			}
			break
		}
		f := &setFacts{At: time.Now().UTC(), Films: map[int]string{}}
		for _, p := range x.Parts {
			f.Films[p.ID] = p.Title
		}
		next[c.TMDb], changed = f, true
		select {
		case <-ctx.Done():
			return
		case <-time.After(filmPause):
		}
	}
	if !changed {
		return
	}
	s.library.mu.Lock()
	n := *s.library.shelf["radarr"]
	n.Sets = next
	s.library.shelf["radarr"] = &n
	s.library.mu.Unlock()
	if err := s.library.save("radarr"); err != nil {
		log.Print("error: can't save the copy of Radarr's lists: ", err)
	}
}

// againstSets counts how many collections hold the same films at TMDB, and says what differs in the others.
func (h *shelf) againstSets() (same int, others []string) {
	for _, c := range h.collections() {
		f := h.Sets[c.TMDb]
		if f == nil {
			continue
		}
		var l []string
		for id, title := range f.Films {
			if !slices.ContainsFunc(c.Films, func(x struct {
				TMDb int `json:"tmdbId"`
			}) bool {
				return x.TMDb == id
			}) {
				l = append(l, "only TMDB has "+title)
			}
		}
		for _, x := range c.Films {
			if _, ok := f.Films[x.TMDb]; !ok {
				l = append(l, fmt.Sprintf("only Radarr has %d", x.TMDb))
			}
		}
		if len(l) == 0 {
			same++
			continue
		}
		slices.Sort(l)
		others = append(others, c.Title+": "+strings.Join(l, ", "))
	}
	return same, others
}

// news are the films that came to a followed collection after Radarr last looked. One that Radarr knows of and that isn't in the
// library was taken out by someone, so it stays out.
func (h *shelf) news() (l []map[string]any) {
	out := map[int]bool{}
	var no []struct {
		TMDb int `json:"tmdbId"`
	}
	json.Unmarshal(h.Also["exclusions"], &no)
	for _, x := range no {
		out[x.TMDb] = true
	}
	for _, raw := range h.Titles {
		var x soon
		json.Unmarshal(raw, &x)
		out[x.TMDb] = true
	}
	for _, c := range h.collections() {
		f := h.Sets[c.TMDb]
		if !c.On || f == nil || len(c.Films) == 0 || !f.At.After(h.At) {
			continue
		}
		for _, x := range c.Films {
			out[x.TMDb] = true
		}
		for _, id := range slices.Sorted(maps.Keys(f.Films)) {
			if out[id] || f.Films[id] == "" {
				continue
			}
			out[id] = true
			l = append(l, map[string]any{"title": f.Films[id], "tmdbId": id, "qualityProfileId": c.Profile, "rootFolderPath": c.Root, "minimumAvailability": c.When, "monitored": true,
				"tags": append([]int{}, c.Tags...), "addOptions": map[string]any{"searchForMovie": c.Search, "monitor": "movieOnly"}})
		}
	}
	return l
}

// addNews adds those while Radarr is away for long.
func (s *Server) addNews(ctx context.Context, e *Engine) {
	h := s.library.of(e.ID)
	if h == nil || time.Since(h.At) < renewAfter {
		return
	}
	for _, body := range h.news() {
		id := body["tmdbId"].(int)
		if slices.ContainsFunc(s.soons.of(e.ID), func(x soon) bool { return x.TMDb == id }) {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 20*time.Second)
		film, err := s.film(c, id)
		if err == nil {
			body["year"] = film.facts().Year
			_, err = s.addSoon(c, e, toRaw(body))
		}
		cancel()
		if err != nil {
			log.Printf("error: can't add %v from a followed collection: %v", body["title"], err)
		} else {
			log.Printf("Radarr doesn't answer, so Plundarr added %v from a followed collection", body["title"])
		}
	}
}
