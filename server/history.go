package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"net/url"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"
)

// Apps ask Radarr and Sonarr for the history and for blocked releases. What Plundarr did itself is added to the answers on
// the way, so an app doesn't have to know who did what.

const ownEvents = 1_000_000_000 // Plundarr's events have higher numbers

// Kinds of events as Radarr and Sonarr number them.
var eventNumbers = map[string]string{"1": "grabbed", "3": "downloadFolderImported", "4": "downloadFailed"}

// kept holds an answer back so that it can be added to.
type kept struct {
	head http.Header
	code int
	body bytes.Buffer
}

func (k *kept) Header() http.Header         { return k.head }
func (k *kept) WriteHeader(code int)        { k.code = code }
func (k *kept) Write(b []byte) (int, error) { return k.body.Write(b) }

// withOwn adds Plundarr's own downloads to what Radarr or Sonarr say and do. It runs after the account was checked.
func (s *Server) withOwn(e *Engine, next http.Handler) http.Handler {
	if e.ID != "radarr" && e.ID != "sonarr" {
		return next
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		what := strings.Trim(strings.TrimPrefix(strings.ToLower(r.URL.Path), "/"+e.ID+"/api/"+e.API+"/"), "/")
		id, _ := strconv.Atoi(what[strings.LastIndex(what, "/")+1:])
		if r.Method == http.MethodGet {
			q, name := r.URL.Query(), pictureIn(e, r.URL.Path)
			r = r.WithContext(context.WithValue(r.Context(), spareKey{}, func(w http.ResponseWriter) bool {
				if name != "" {
					return s.picture(e, name, w)
				}
				return s.fromCopy(e, what, q, w)
			}))
		}
		if r.Method == http.MethodPost && (what == "series" && e.ID == "sonarr" || what == "movie" && e.ID == "radarr") {
			body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 1<<20))
			if err != nil {
				fail(w, http.StatusBadRequest, "Plundarr can't read that.")
				return
			}
			r.Body, r.ContentLength = io.NopCloser(bytes.NewReader(body)), int64(len(body))
			asked := r.Context()
			r = r.WithContext(context.WithValue(asked, spareKey{}, func(w http.ResponseWriter) bool {
				if asked.Err() != nil {
					return false // whoever asked is gone
				}
				c, cancel := context.WithTimeout(context.Background(), 8*time.Second)
				defer cancel()
				show, err := s.addSoon(c, e, body)
				if err != nil {
					log.Printf("error: can't keep a title for %s: %v", e.Name, err)
					return false
				}
				reply(w, http.StatusCreated, show)
				return true
			}))
		}
		if c := (change{At: time.Now().UTC(), Engine: e.ID, Method: r.Method, What: what, Query: queryOf(r.URL)}); c.known() {
			body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 8<<20))
			if err != nil || len(body) > 0 && !json.Valid(body) {
				fail(w, http.StatusBadRequest, "Plundarr can't read that.")
				return
			}
			r.Body, r.ContentLength, c.Body = io.NopCloser(bytes.NewReader(body)), int64(len(body)), body
			s.changing(e, c, next, w, r)
			return
		}
		alone := false // Plundarr did it, because Radarr or Sonarr doesn't answer
		if r.Method == http.MethodGet && strings.HasPrefix(what, "command/") && id >= ownEvents {
			if x, ok := s.orders.answer(what); ok {
				reply(w, http.StatusOK, x)
				return
			}
		}
		if (r.Method == http.MethodPost || r.Method == http.MethodDelete || r.Method == http.MethodPut) && what != "movie" && what != "series" {
			var err error
			if r, err = s.spareAct(e, what, r, &alone); err != nil {
				fail(w, http.StatusBadRequest, "Plundarr can't read that.")
				return
			}
		}
		switch {
		case r.Method == http.MethodGet && slices.Contains([]string{"history", "history/since", "history/movie", "history/series", "blocklist"}, what):
			k := &kept{head: http.Header{}, code: 200}
			next.ServeHTTP(k, r)
			body := k.body.Bytes()
			if k.code == 200 {
				body = s.addOwn(r.Context(), e, what, r.URL.Query(), body)
			}
			for n, v := range k.head {
				w.Header()[n] = v
			}
			w.Header().Set("Content-Length", strconv.Itoa(len(body)))
			w.WriteHeader(k.code)
			w.Write(body)
		case r.Method == http.MethodGet && (what == "queue" || what == "queue/details"):
			r.Header.Del("Accept-Encoding")
			k := &kept{head: http.Header{}, code: 200}
			next.ServeHTTP(k, r)
			body := k.body.Bytes()
			if k.code == 200 {
				body = s.withSteps(body)
			}
			for n, v := range k.head {
				w.Header()[n] = v
			}
			w.Header().Set("Content-Length", strconv.Itoa(len(body)))
			w.WriteHeader(k.code)
			w.Write(body)
		case r.Method == http.MethodGet && what == "health":
			r.Header.Del("Accept-Encoding")
			k := &kept{head: http.Header{}, code: 200}
			next.ServeHTTP(k, r)
			body := k.body.Bytes()
			if k.code == 200 {
				body = addNotices(filepath.Dir(s.store.path), e.ID, body, s.stuck.notices()...)
			}
			for n, v := range k.head {
				w.Header()[n] = v
			}
			w.Header().Set("Content-Length", strconv.Itoa(len(body)))
			w.WriteHeader(k.code)
			w.Write(body)
		case r.Method == http.MethodGet && s.register.tells(e.ID, what):
			q := r.URL.Query()
			r.Header.Del("Accept-Encoding")
			k := &kept{head: http.Header{}, code: 200}
			next.ServeHTTP(k, r)
			body := k.body.Bytes()
			if k.code == 200 {
				body = s.register.addTo(e.ID, what, q, body)
			}
			for n, v := range k.head {
				w.Header()[n] = v
			}
			w.Header().Set("Content-Length", strconv.Itoa(len(body)))
			w.WriteHeader(k.code)
			w.Write(body)
		case r.Method == http.MethodPost && strings.HasPrefix(what, "history/failed/") && id >= ownEvents:
			s.blockOwn(e.ID, func(x *Event) bool { return x.ID == id }, true)
			reply(w, http.StatusOK, map[string]any{})
		case r.Method == http.MethodDelete && strings.HasPrefix(what, "blocklist/") && id >= ownEvents:
			s.allowOwn([]int{id})
			reply(w, http.StatusOK, map[string]any{})
		case r.Method == http.MethodDelete && what == "blocklist/bulk":
			ids := idsIn(r)
			s.allowOwn(ids)
			next.ServeHTTP(w, r)
		case r.Method == http.MethodDelete && strings.HasPrefix(what, "queue/") && strings.EqualFold(r.URL.Query().Get("blocklist"), "true"):
			ids := []int{id}
			if what == "queue/bulk" {
				ids = idsIn(r)
			}
			names := s.inQueue(r.Context(), e, ids)
			if next.ServeHTTP(w, r); alone {
				return
			}
			s.blockOwn(e.ID, func(x *Event) bool { return slices.Contains(names, x.DownloadID) }, !strings.EqualFold(r.URL.Query().Get("skipRedownload"), "true"))
		case r.Method == http.MethodPost && what == "movie":
			s.addAndGet(e, next, w, r)
		default:
			next.ServeHTTP(w, r)
		}
	})
}

// addAndGet adds a film, and when it has to be searched for right away does that itself, as Radarr takes much longer.
func (s *Server) addAndGet(e *Engine, next http.Handler, w http.ResponseWriter, r *http.Request) {
	raw, _ := io.ReadAll(io.LimitReader(r.Body, 8<<20))
	var film, how map[string]json.RawMessage
	json.Unmarshal(raw, &film)
	json.Unmarshal(film["addOptions"], &how)
	quick := string(how["searchForMovie"]) == "true"
	if quick {
		how["searchForMovie"] = json.RawMessage("false")
		film["addOptions"], _ = json.Marshal(how)
		raw, _ = json.Marshal(film)
	}
	r.Body, r.ContentLength = io.NopCloser(bytes.NewReader(raw)), int64(len(raw))
	r.Header.Set("Content-Length", strconv.Itoa(len(raw)))
	k := &kept{head: http.Header{}, code: 200}
	next.ServeHTTP(k, r)
	for n, v := range k.head {
		w.Header()[n] = v
	}
	w.WriteHeader(k.code)
	w.Write(k.body.Bytes())
	var made struct {
		ID        int  `json:"id"`
		Available bool `json:"isAvailable"`
	}
	json.Unmarshal(k.body.Bytes(), &made)
	if !quick || k.code/100 != 2 || made.ID == 0 {
		return
	}
	go func() {
		if made.Available {
			s.another(&target{Engine: e.ID, Movie: made.ID}, 1)
			return
		}
		c, cancel := context.WithTimeout(context.Background(), time.Minute)
		defer cancel()
		if err := s.arr(c, e, "POST", "command", map[string]any{"name": "MoviesSearch", "movieIds": []int{made.ID}}, nil); err != nil {
			log.Print("error: can't have Radarr search for a new film: ", err)
		}
	}()
}

// idsIn reads the numbers a request is about and leaves the request as it was.
func idsIn(r *http.Request) []int {
	raw, _ := io.ReadAll(io.LimitReader(r.Body, 1<<20))
	r.Body = io.NopCloser(bytes.NewReader(raw))
	var in struct{ IDs []int }
	json.Unmarshal(raw, &in)
	return in.IDs
}

func (s *Server) inQueue(ctx context.Context, e *Engine, ids []int) (names []string) {
	var q struct {
		Records []struct {
			ID         int    `json:"id"`
			DownloadID string `json:"downloadId"`
		} `json:"records"`
	}
	s.know(ctx, e, "queue?pageSize="+strconv.Itoa(importListed), &q)
	for _, r := range q.Records {
		if slices.Contains(ids, r.ID) && r.DownloadID != "" {
			names = append(names, r.DownloadID)
		}
	}
	return names
}

func (s *Server) allowOwn(ids []int) {
	s.store.Change(func(d *data) {
		for i := range d.Events {
			if slices.Contains(ids, d.Events[i].ID) {
				d.Events[i].Allowed = true
			}
		}
	})
}

// blockOwn marks downloads Plundarr sent as failed, and looks for something else if asked to.
func (s *Server) blockOwn(engine string, which func(*Event) bool, again bool) {
	var l []Event
	s.store.Change(func(d *data) {
		for i := range d.Events {
			if x := d.Events[i]; x.EventType == "grabbed" && (x.MovieID != 0) == (engine == "radarr") && which(&x) {
				l = append(l, x)
			}
		}
		for _, x := range l {
			delete(d.Sent, x.DownloadID)
			x.EventType, x.Date = "downloadFailed", time.Now().UTC()
			x.Data = map[string]string{"message": "Marked as failed", "size": x.Data["size"], "indexer": x.Data["indexer"], "downloadClient": "SABnzbd"}
			d.note(x)
		}
	})
	for _, x := range l {
		if again {
			go s.another(&target{Engine: engine, Movie: x.MovieID, Series: x.SeriesID, Episode: x.EpisodeID}, 1)
		}
	}
}

// another looks for a release without anyone waiting for the answer.
func (s *Server) another(t *target, try int) {
	c, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	if t.Episode != 0 && t.Season == 0 {
		var ep struct {
			Season int `json:"seasonNumber"`
		}
		s.know(c, s.engine(t.Engine), "episode/"+strconv.Itoa(t.Episode), &ep)
		t.Season = ep.Season
	}
	if got, err := s.get(c, t, try); err != nil {
		log.Printf("error: can't look for a release of %s: %v", t.title, err)
	} else {
		log.Printf("Looked for %s: %v", t.title, got["result"])
	}
}

type blockedRelease struct {
	Event
	EpisodeIDs []int  `json:"episodeIds,omitempty"`
	Protocol   string `json:"protocol"`
	Indexer    string `json:"indexer"`
	Message    string `json:"message"`
}

func (s *Server) addOwn(ctx context.Context, e *Engine, what string, q url.Values, body []byte) []byte {
	arg := func(name string) string {
		for k, v := range q {
			if strings.EqualFold(k, name) {
				return v[0]
			}
		}
		return ""
	}
	if p := arg("page"); p != "" && p != "1" {
		return body
	}
	var since time.Time
	if what == "history/since" {
		since, _ = time.Parse(time.RFC3339, arg("date"))
	}
	kind := arg("eventType")
	if n := eventNumbers[kind]; n != "" {
		kind = n
	}
	media, _ := strconv.Atoi(arg(map[string]string{"radarr": "movieId", "sonarr": "seriesId"}[e.ID]))
	var own []any
	var at []time.Time
	for _, x := range s.events(ctx, e.ID, since) {
		if media != 0 && media != x.MovieID+x.SeriesID {
			continue
		}
		if what == "blocklist" {
			if x.EventType == "downloadFailed" && !x.Allowed {
				b := blockedRelease{Event: x, Protocol: "usenet", Indexer: x.Data["indexer"], Message: x.Data["message"]}
				if x.EpisodeID != 0 {
					b.EpisodeIDs = []int{x.EpisodeID}
				}
				own, at = append(own, b), append(at, x.Date)
			}
		} else if kind == "" || strings.EqualFold(kind, x.EventType) {
			own, at = append(own, x), append(at, x.Date)
		}
	}
	if len(own) == 0 {
		return body
	}

	var list []json.RawMessage
	var page map[string]json.RawMessage
	size := 0
	if json.Unmarshal(body, &list) != nil {
		if json.Unmarshal(body, &page) != nil || json.Unmarshal(page["records"], &list) != nil {
			return body
		}
		json.Unmarshal(page["pageSize"], &size)
	}
	type dated struct {
		at  time.Time
		raw json.RawMessage
	}
	var all []dated
	var oldest time.Time
	for _, raw := range list {
		var x struct {
			Date time.Time `json:"date"`
		}
		json.Unmarshal(raw, &x)
		if oldest.IsZero() || x.Date.Before(oldest) {
			oldest = x.Date
		}
		all = append(all, dated{x.Date, raw})
	}
	full := size > 0 && len(list) >= size // older ones come with a longer page
	for i, x := range own {
		if raw, err := json.Marshal(x); err == nil && !(full && at[i].Before(oldest)) {
			all = append(all, dated{at[i], bytes.ReplaceAll(raw, []byte(`"/MediaCover/`), []byte(`"/`+e.ID+`/MediaCover/`))})
		}
	}
	if arg("sortDirection") != "ascending" {
		slices.SortStableFunc(all, func(a, b dated) int { return b.at.Compare(a.at) })
	} else {
		slices.SortStableFunc(all, func(a, b dated) int { return a.at.Compare(b.at) })
	}
	list = list[:0]
	for _, x := range all {
		list = append(list, x.raw)
	}
	var out any = list
	if page != nil {
		var total int
		json.Unmarshal(page["totalRecords"], &total)
		page["records"], _ = json.Marshal(list)
		page["totalRecords"], _ = json.Marshal(total + len(own))
		out = page
	}
	if raw, err := json.Marshal(out); err == nil {
		return raw
	}
	return body
}
