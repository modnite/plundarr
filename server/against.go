package main

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"math/rand/v2"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"time"
)

// While Radarr and Sonarr are there, Plundarr answers some of their questions as well once an hour, and compares.

const againstTitles = 6 // how many titles to ask about each time

// checkedAsk is something to compare an answer to.
type checkedAsk struct {
	ask string
	by  string   // what tells the things in a list apart
	not []string // what doesn't have to be the same
}

func (s *Server) questions(e *Engine, h *shelf, ids []int) []checkedAsk {
	title, file, sums := "movieId", "moviefile", []string{"includeMovie=true"}
	if e.ID == "sonarr" {
		title, file, sums = "seriesId", "episodefile", []string{"includeSeries=true", "includeEpisode=true"}
	}
	l := []checkedAsk{
		{"queue?pageSize=1000&includeUnknownMovieItems=true&includeUnknownSeriesItems=true", "downloadId episodeId", []string{"id", "sizeleft", "timeleft", "estimatedCompletionTime", "added", "statusMessages", "outputPath", "size", "downloadClientHasPostImportCategory"}},
		{"history?page=1&pageSize=100&sortKey=date&sortDirection=descending", "id", []string{"data"}},
		{"history?page=2&pageSize=20&sortKey=date&sortDirection=descending&eventType=1&" + strings.Join(sums, "&"), "id", []string{"data", "movie", "series", "episode"}},
		{"blocklist?page=1&pageSize=1000", "id", []string{"movie", "series"}},
		{"diskspace", "path", []string{"freeSpace"}},
	}
	for _, k := range []string{"downloadclient", "indexer", "importlist", "notification", "releaseprofile", "remotepathmapping", "autotagging", "metadata", "config/naming", "config/mediamanagement", "config/downloadclient", "config/indexer", "config/importlist", "config/ui",
		"downloadclient/schema", "language", "indexerflag"} {
		l = append(l, checkedAsk{k, "id name implementation", []string{"fields", "presets", "message"}})
	}
	for _, id := range ids {
		n := strconv.Itoa(id)
		l = append(l, checkedAsk{file + "?" + title + "=" + n, "id", nil}, checkedAsk{"rename?" + title + "=" + n, "movieFileId episodeFileId", nil},
			checkedAsk{map[string]string{"movieId": "history/movie", "seriesId": "history/series"}[title] + "?" + title + "=" + n, "id", []string{"data"}})
	}
	return l
}

// mine is what Plundarr would say.
func (s *Server) mine(e *Engine, ask string) json.RawMessage {
	what, query, _ := strings.Cut(ask, "?")
	q, _ := url.ParseQuery(query)
	k := &kept{head: http.Header{}, code: http.StatusOK}
	if !s.fromCopy(e, what, q, k) || k.code != http.StatusOK {
		return nil
	}
	return k.body.Bytes()
}

// differs says in what two answers are different, or nothing.
func (q *checkedAsk) differs(mine, theirs json.RawMessage) string {
	if mine == nil {
		return "Plundarr has no answer"
	}
	list := func(raw json.RawMessage) (map[string]fields, []string) {
		var l []fields
		if json.Unmarshal(raw, &l) != nil {
			if f := fieldsOf(raw); f["records"] != nil {
				json.Unmarshal(f["records"], &l)
			} else {
				l = []fields{f}
			}
		}
		out, dates := map[string]fields{}, []string{}
		for _, f := range l {
			k := ""
			for _, by := range strings.Fields(q.by) {
				k += strings.ToUpper(string(f[by])) + " "
			}
			out[k], dates = f, append(dates, string(f["date"])) // what happened in one second has no order
		}
		return out, dates
	}
	a, first := list(mine)
	b, second := list(theirs)
	for k := range b {
		if a[k] == nil {
			return "Plundarr misses " + strings.TrimSpace(k)
		}
	}
	for k := range a {
		if b[k] == nil {
			return "only Plundarr has " + strings.TrimSpace(k)
		}
	}
	for k, x := range b {
		for name, v := range x {
			if !slices.Contains(q.not, name) && !sameJSON(plainNull(name, a[k][name]), plainNull(name, v)) {
				return fmt.Sprintf("other %s of %s: %.200s instead of %.200s", name, strings.TrimSpace(k), a[k][name], v)
			}
		}
	}
	if strings.HasPrefix(q.ask, "history") && !slices.Equal(first, second) {
		return "another order"
	}
	return ""
}

// plainNull has one way of writing nothing, and one order for formats.
func plainNull(name string, raw json.RawMessage) json.RawMessage {
	if len(raw) == 0 || string(raw) == `""` || string(raw) == "[]" {
		return json.RawMessage("null")
	}
	var l []struct{ ID int }
	if name == "customFormats" && json.Unmarshal(raw, &l) == nil {
		slices.SortFunc(l, func(a, b struct{ ID int }) int { return a.ID - b.ID })
		return toRaw(l)
	}
	return raw
}

// compareScreens asks Radarr or Sonarr the same as Plundarr itself, and writes down where the answers differ.
func (s *Server) compareScreens(ctx context.Context, e *Engine) {
	h := s.library.of(e.ID)
	if h == nil || len(h.Titles) == 0 {
		return
	}
	ids := h.titleIDs()
	rand.Shuffle(len(ids), func(a, b int) { ids[a], ids[b] = ids[b], ids[a] })
	same, other := s.compareAsks(ctx, e, h, ids[:min(againstTitles, len(ids))])
	for range same {
		s.ledger.own(e.ID, "answers, checked")
	}
	for ask, why := range other {
		s.ledger.left(e.ID, leftAnswer, ask, why)
		log.Printf("Plundarr answers %s in another way than %s: %s", ask, e.Name, why)
	}
}

func (s *Server) compareAsks(ctx context.Context, e *Engine, h *shelf, ids []int) (same int, other map[string]string) {
	other = map[string]string{}
	for _, q := range s.questions(e, h, ids) {
		why := ""
		for try := range 3 { // things change while they are asked
			if try > 0 {
				time.Sleep(time.Duration(try) * changeSettles)
				if try == 2 && strings.HasPrefix(q.ask, "history") && s.copyPast(ctx, e) != nil {
					return
				}
			}
			var theirs json.RawMessage
			if s.arr(ctx, e, "GET", q.ask, nil, &theirs) != nil {
				why = "" // it says nothing about Plundarr
				break
			}
			if why = q.differs(s.mine(e, q.ask), theirs); why == "" {
				same++
				break
			}
		}
		if ctx.Err() != nil {
			return
		}
		if why != "" {
			other[q.ask] = why
		}
	}
	return same, other
}
