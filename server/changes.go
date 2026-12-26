package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"maps"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Plundarr knows what a change to a title, an episode, a profile or a tag does. While Radarr and Sonarr are there they make
// the change, and Plundarr checks that it would have come to the same. When one doesn't answer, Plundarr makes the change in
// its copy of the lists and has it made there too as soon as that one is back.

// change is something an app asked of Radarr or Sonarr.
type change struct {
	At     time.Time       `json:"at"`
	Engine string          `json:"engine"`
	Method string          `json:"method"`
	What   string          `json:"what"` // such as movie/12
	Query  string          `json:"query,omitempty"`
	Body   json.RawMessage `json:"body,omitempty"`
}

type fields = map[string]json.RawMessage

var errNotOurs = errors.New("not a change Plundarr knows")

// changes are those that Radarr or Sonarr still has to hear of.
type changes struct {
	mu      sync.Mutex
	telling sync.Mutex
	path    string
	list    []change
}

func newChanges(dir string) *changes {
	l := &changes{path: filepath.Join(dir, "changes.json")}
	if raw, err := os.ReadFile(l.path); err == nil && json.Unmarshal(raw, &l.list) != nil {
		log.Print("error: the changes that wait for Radarr or Sonarr can't be read")
	}
	return l
}

func (l *changes) of(engine string) []change {
	l.mu.Lock()
	defer l.mu.Unlock()
	return slices.DeleteFunc(slices.Clone(l.list), func(c change) bool { return c.Engine != engine })
}

func (l *changes) set(next []change) error {
	raw, err := json.Marshal(next)
	if err == nil {
		if err = os.WriteFile(l.path+".tmp", raw, 0o600); err == nil {
			err = os.Rename(l.path+".tmp", l.path)
		}
	}
	if err == nil {
		l.list = next
	}
	return err
}

func (l *changes) add(c change) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.set(append(slices.Clone(l.list), c))
}

// took removes the oldest one of an engine.
func (l *changes) took(engine string) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	n := slices.IndexFunc(l.list, func(c change) bool { return c.Engine == engine })
	if n < 0 {
		return nil
	}
	return l.set(slices.Delete(slices.Clone(l.list), n, n+1))
}

func toRaw(v any) json.RawMessage { raw, _ := json.Marshal(v); return raw }

func fieldsOf(raw json.RawMessage) fields {
	var f fields
	json.Unmarshal(raw, &f)
	return f
}

// known says whether a request is a change Plundarr can make itself.
func (c *change) known() bool {
	kind, id, _ := strings.Cut(c.What, "/")
	_, err := strconv.Atoi(id)
	one := err == nil
	put, del := c.Method == http.MethodPut, c.Method == http.MethodDelete
	titles := map[string]string{"radarr": "movie", "sonarr": "series"}[c.Engine]
	switch kind {
	case titles:
		return (one || id == "editor") && (put || del)
	case "episode":
		return c.Engine == "sonarr" && put && (one || id == "monitor")
	case "qualityprofile", "tag", "customformat":
		return one && (put || del)
	}
	return false
}

// apply makes a change in a copy of the lists. The answer is what Radarr or Sonarr would say. The shelf itself stays as it is,
// because others may be reading it.
func (h *shelf) apply(c change) (*shelf, any, error) {
	if !c.known() {
		return nil, nil, errNotOurs
	}
	n := *h
	n.Titles = maps.Clone(h.Titles)
	if h.Episodes != nil {
		n.Episodes = maps.Clone(h.Episodes)
	}
	kind, id, _ := strings.Cut(c.What, "/")
	nr, _ := strconv.Atoi(id)
	body := fieldsOf(c.Body)
	if c.Method == http.MethodPut && body == nil {
		return nil, nil, errors.New("it can't be read")
	}
	switch kind {
	case "movie", "series":
		ids := []int{nr}
		if id == "editor" {
			ids = nil
			json.Unmarshal(body[map[string]string{"movie": "movieIds", "series": "seriesIds"}[kind]], &ids)
		}
		var done []json.RawMessage
		for _, i := range ids {
			old := fieldsOf(n.Titles[i])
			if old == nil {
				return nil, nil, &statusError{code: http.StatusNotFound}
			}
			if c.Method == http.MethodDelete {
				delete(n.Titles, i)
				delete(n.Episodes, i)
				continue
			}
			if id == "editor" {
				edit(old, body)
			} else if err := n.replace(i, old, body); err != nil {
				return nil, nil, err
			}
			n.Titles[i] = toRaw(old)
			done = append(done, n.Titles[i])
		}
		if c.Method == http.MethodDelete {
			return &n, map[string]any{}, nil
		}
		if id != "editor" {
			return &n, done[0], nil
		}
		return &n, done, nil
	case "episode":
		ids := []int{nr}
		if id == "monitor" {
			ids = nil
			json.Unmarshal(body["episodeIds"], &ids)
		}
		done := n.follow(func(e *shelfItem) bool { return slices.Contains(ids, e.ID) }, string(body["monitored"]) == "true")
		if len(done) == 0 {
			return nil, nil, &statusError{code: http.StatusNotFound}
		}
		if id != "monitor" {
			return &n, done[0], nil
		}
		return &n, done, nil
	}
	list := map[string]*json.RawMessage{"qualityprofile": &n.Profiles, "tag": &n.Tags, "customformat": &n.Formats}[kind]
	var l []json.RawMessage
	json.Unmarshal(*list, &l)
	at := slices.IndexFunc(l, func(raw json.RawMessage) bool {
		var x struct{ ID int }
		return json.Unmarshal(raw, &x) == nil && x.ID == nr
	})
	if at < 0 {
		return nil, nil, &statusError{code: http.StatusNotFound}
	}
	if c.Method == http.MethodDelete {
		if kind == "customformat" {
			return nil, nil, errNotOurs // it is also in every profile
		}
		for _, raw := range n.Titles {
			var x struct {
				Profile int   `json:"qualityProfileId"`
				Tags    []int `json:"tags"`
			}
			if json.Unmarshal(raw, &x) == nil && (kind == "qualityprofile" && x.Profile == nr || kind == "tag" && slices.Contains(x.Tags, nr)) {
				return nil, nil, errors.New("it is in use")
			}
		}
		*list = toRaw(slices.Delete(slices.Clone(l), at, at+1))
		return &n, map[string]any{}, nil
	}
	body["id"] = toRaw(nr)
	l = slices.Clone(l)
	l[at] = toRaw(body)
	*list = toRaw(l)
	return &n, l[at], nil
}

// What someone can choose for a title. The rest is about the title itself, and an app may have an older version of that.
var chosen = []string{"monitored", "qualityProfileId", "minimumAvailability", "path", "tags", "seasonFolder", "seriesType", "monitorNewItems", "seasons"}

// replace is a change of one title. Following a season or not does the same with its episodes, but only when it wasn't so yet.
func (h *shelf) replace(id int, old, body fields) error {
	type season struct {
		Number int  `json:"seasonNumber"`
		On     bool `json:"monitored"`
	}
	var was, is []season
	json.Unmarshal(old["seasons"], &was)
	json.Unmarshal(body["seasons"], &is)
	for _, k := range chosen {
		if v, ok := body[k]; ok && k != "seasons" {
			old[k] = v
		}
	}
	if old["folderName"] != nil && body["path"] != nil {
		old["folderName"] = body["path"]
	}
	if body["seasons"] == nil {
		return nil
	}
	var all []fields
	if json.Unmarshal(old["seasons"], &all) != nil {
		return errors.New("its seasons can't be read")
	}
	for i, w := range was {
		for _, n := range is {
			if n.Number == w.Number && n.On != w.On {
				all[i]["monitored"] = toRaw(n.On)
				h.follow(func(e *shelfItem) bool { return e.Series == id && e.Season == n.Number }, n.On)
			}
		}
	}
	old["seasons"] = toRaw(all)
	return nil
}

// edit is a change of several titles at once.
func edit(old, body fields) {
	for _, k := range []string{"monitored", "qualityProfileId", "minimumAvailability", "seasonFolder", "seriesType", "monitorNewItems"} {
		if v := body[k]; v != nil && string(v) != "null" {
			old[k] = v
		}
	}
	var root, at string
	json.Unmarshal(body["rootFolderPath"], &root)
	json.Unmarshal(old["path"], &at)
	if root = strings.TrimRight(root, "/"); root != "" && at != "" && path.Dir(at) != root {
		old["path"] = toRaw(root + "/" + path.Base(at))
		if old["folderName"] != nil {
			old["folderName"] = old["path"]
		}
		if old["rootFolderPath"] != nil {
			old["rootFolderPath"] = body["rootFolderPath"]
		}
	}
	if body["tags"] == nil || string(body["tags"]) == "null" {
		return
	}
	var tags, given []int
	var how string
	json.Unmarshal(old["tags"], &tags)
	json.Unmarshal(body["tags"], &given)
	json.Unmarshal(body["applyTags"], &how)
	switch how {
	case "remove":
		tags = slices.DeleteFunc(tags, func(t int) bool { return slices.Contains(given, t) })
	case "replace":
		tags = given
	default:
		tags = append(tags, given...)
	}
	slices.Sort(tags)
	if tags = slices.Compact(tags); tags == nil {
		tags = []int{}
	}
	old["tags"] = toRaw(tags)
}

// follow turns following on or off for episodes, and gives them back.
func (h *shelf) follow(which func(*shelfItem) bool, on bool) (done []json.RawMessage) {
	for id, show := range h.Episodes {
		var list []json.RawMessage
		for i, raw := range show.List {
			var e shelfItem
			if json.Unmarshal(raw, &e) != nil || !which(&e) {
				continue
			}
			if list == nil {
				list = slices.Clone(show.List)
			}
			f := fieldsOf(raw)
			f["monitored"] = toRaw(on)
			list[i] = toRaw(f)
			done = append(done, list[i])
		}
		if list != nil {
			x := *show
			x.List = list
			h.Episodes[id] = &x
		}
	}
	return done
}

// touched are the titles a change is about.
func (h *shelf) touched(c change) (ids []int) {
	kind, id, _ := strings.Cut(c.What, "/")
	body := fieldsOf(c.Body)
	nr, err := strconv.Atoi(id)
	switch kind {
	case "movie", "series":
		if err == nil {
			return []int{nr}
		}
		json.Unmarshal(body[map[string]string{"movie": "movieIds", "series": "seriesIds"}[kind]], &ids)
	case "episode":
		eps := []int{nr}
		if err != nil {
			json.Unmarshal(body["episodeIds"], &eps)
		}
		for show, x := range h.Episodes {
			for _, raw := range x.List {
				var e shelfItem
				if json.Unmarshal(raw, &e) == nil && slices.Contains(eps, e.ID) {
					ids = append(ids, show)
					break
				}
			}
		}
	}
	return ids
}

// unlike says in what the choices for a title differ between two copies.
func unlike(a, b *shelf, id int) []string {
	x, y := fieldsOf(a.Titles[id]), fieldsOf(b.Titles[id])
	if (x == nil) != (y == nil) {
		return []string{"whether it is there"}
	}
	var out []string
	for _, k := range chosen {
		if k == "seasons" {
			on := func(raw json.RawMessage) string {
				var l []struct {
					N  int  `json:"seasonNumber"`
					On bool `json:"monitored"`
				}
				json.Unmarshal(raw, &l)
				return fmt.Sprint(l)
			}
			if on(x[k]) != on(y[k]) {
				out = append(out, k)
			}
		} else if !sameJSON(x[k], y[k]) {
			out = append(out, k)
		}
	}
	on := func(h *shelf) map[int]bool {
		m := map[int]bool{}
		if h.Episodes[id] != nil {
			for _, raw := range h.Episodes[id].List {
				var e shelfItem
				if json.Unmarshal(raw, &e) == nil {
					m[e.ID] = e.On
				}
			}
		}
		return m
	}
	if !maps.Equal(on(a), on(b)) {
		out = append(out, "episodes")
	}
	return out
}

func sameJSON(a, b json.RawMessage) bool {
	var x, y any
	json.Unmarshal(a, &x)
	json.Unmarshal(b, &y)
	return bytes.Equal(toRaw(x), toRaw(y))
}

// keepChange makes a change in the copy because Radarr or Sonarr didn't answer. It says what to tell the app.
func (s *Server) keepChange(e *Engine, c change) (any, error) {
	l := s.library
	answer, err := func() (any, error) {
		l.mu.Lock()
		defer l.mu.Unlock()
		h := l.shelf[e.ID]
		if h == nil {
			return nil, errNotOurs
		}
		next, answer, err := h.apply(c)
		if err == nil {
			err = s.changes.add(c)
		}
		if err == nil {
			l.shelf[e.ID] = next
		}
		return answer, err
	}()
	if err != nil {
		return nil, err
	}
	if err := l.save(e.ID); err != nil {
		log.Print("error: can't save the copy of the lists: ", err)
	}
	log.Printf("%s doesn't answer, so Plundarr keeps a change for it: %s %s", e.Name, c.Method, c.What)
	return answer, nil
}

// tellChanges has the changes made that Radarr or Sonarr missed, oldest first.
func (s *Server) tellChanges(ctx context.Context, e *Engine) error {
	s.changes.telling.Lock()
	defer s.changes.telling.Unlock()
	for _, c := range s.changes.of(e.ID) {
		body := any(c.Body)
		if len(c.Body) == 0 {
			body = nil
		}
		p := c.What
		if c.Query != "" {
			p += "?" + c.Query
		}
		if kind, id, _ := strings.Cut(c.What, "/"); c.Method == http.MethodPut && id != "editor" && (kind == "movie" || kind == "series") {
			// What the app sent is as old as the change; only what someone chose is taken from it.
			var now json.RawMessage
			err := s.arr(ctx, e, "GET", c.What, nil, &now)
			if err == nil {
				f, b := fieldsOf(now), fieldsOf(c.Body)
				one := shelf{}
				one.replace(0, f, b)
				body = f
			} else if codeOf(err) != http.StatusNotFound {
				return err
			}
		}
		if err := s.arr(ctx, e, c.Method, p, body, nil); err != nil {
			if n := codeOf(err); n < 400 || n >= 500 || n == http.StatusUnauthorized {
				return fmt.Errorf("can't make a change it missed yet: %w", err)
			}
			if c.Method != http.MethodDelete || codeOf(err) != http.StatusNotFound {
				log.Printf("error: %s refuses a change it missed, %s %s: %v", e.Name, c.Method, c.What, err)
				s.ledger.left(e.ID, leftSetting, c.Method+" "+c.What, "refused: "+err.Error())
			}
		} else {
			log.Printf("%s made a change it missed: %s %s", e.Name, c.Method, c.What)
		}
		if err := s.changes.took(e.ID); err != nil {
			return err
		}
	}
	return nil
}

// checkChange looks whether Plundarr would have come to the same as Radarr or Sonarr.
func (s *Server) checkChange(e *Engine, c change, before *shelf) {
	if before == nil {
		return
	}
	ids := before.touched(c)
	mine, _, err := before.apply(c)
	if errors.Is(err, errNotOurs) || len(ids) == 0 {
		return
	}
	what := func(id int) string {
		var t struct{ Title string }
		json.Unmarshal(before.Titles[id], &t)
		return t.Title
	}
	if err != nil {
		s.ledger.left(e.ID, leftSetting, what(ids[0]), "Plundarr: "+err.Error())
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	differ := map[int][]string{}
	for try := range 2 { // Sonarr sometimes says it's done a little before it shows
		time.Sleep(changeSettles + time.Duration(try)*5*changeSettles)
		for _, id := range ids {
			if err := s.copyOne(ctx, e, id, true); codeOf(err) == http.StatusNotFound {
				s.library.forget(e.ID, id)
			} else if err != nil {
				return // it says nothing about the change
			}
		}
		clear(differ)
		now := s.library.of(e.ID)
		for _, id := range ids {
			if d := unlike(mine, now, id); len(d) > 0 {
				differ[id] = d
			}
		}
		if len(differ) == 0 {
			break
		}
	}
	for _, id := range ids {
		if d := differ[id]; len(d) > 0 {
			log.Printf("%s made something else of a change to %s than Plundarr: %s", e.Name, what(id), strings.Join(d, ", "))
			s.ledger.left(e.ID, leftSetting, what(id), c.Method+" "+c.What+": other "+strings.Join(d, ", "))
		} else {
			s.ledger.own(e.ID, "changes checked")
		}
	}
}

var changeSettles = 2 * time.Second

func (l *library) forget(engine string, id int) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if h := l.shelf[engine]; h != nil && h.Titles[id] != nil {
		n := *h
		n.Titles, n.Episodes = maps.Clone(h.Titles), maps.Clone(h.Episodes)
		delete(n.Titles, id)
		delete(n.Episodes, id)
		l.shelf[engine] = &n
	}
}

// changing passes a change on, and sees to the copy.
func (s *Server) changing(e *Engine, c change, next http.Handler, w http.ResponseWriter, r *http.Request) {
	if kind, id, _ := strings.Cut(c.What, "/"); c.Method == http.MethodDelete && (kind == "movie" || kind == "series") {
		if nr, _ := strconv.Atoi(id); nr >= soonTitle && nr < soonEpisode { // it was never handed over
			for _, x := range s.soons.of(e.ID) {
				if x.id() == nr {
					s.soons.change(&x, false)
				}
			}
			reply(w, http.StatusOK, map[string]any{})
			return
		}
	}
	if len(s.changes.of(e.ID)) > 0 { // the older ones first, or they would undo this one
		ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
		err := s.tellChanges(ctx, e)
		cancel()
		if err != nil {
			if answer, err := s.keepChange(e, c); err == nil {
				reply(w, http.StatusAccepted, answer)
				return
			}
		}
	}
	before := s.library.of(e.ID)
	asked, kept := r.Context(), false
	r = r.WithContext(context.WithValue(asked, spareKey{}, func(w http.ResponseWriter) bool {
		if asked.Err() != nil {
			return false // whoever asked is gone
		}
		answer, err := s.keepChange(e, c)
		if err != nil {
			if !errors.Is(err, errNotOurs) {
				log.Printf("error: can't keep a change for %s: %v", e.Name, err)
			}
			return false
		}
		kept = true
		code := http.StatusOK
		if c.Method == http.MethodPut {
			code = http.StatusAccepted
		}
		reply(w, code, answer)
		return true
	}))
	k := &codeKeeper{ResponseWriter: w, code: http.StatusOK}
	next.ServeHTTP(k, r)
	if !kept && k.code < 300 {
		go s.checkChange(e, c, before)
	}
}

type codeKeeper struct {
	http.ResponseWriter
	code int
}

func (k *codeKeeper) WriteHeader(code int) { k.code = code; k.ResponseWriter.WriteHeader(code) }

func queryOf(u *url.URL) string {
	q := u.Query()
	q.Del("apikey")
	return q.Encode()
}
