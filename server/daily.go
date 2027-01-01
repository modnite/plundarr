package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// A guest account is one that anybody may use, so what it can add is counted for each browser, phone or TV on its own.

const (
	RoleGuest = "guest" // adds titles too, but only so many a day

	dayMost = 3 // titles a day, unless an administrator chose another number
)

// dayKind is what the count of a day is kept for. Movies and shows share one. To give each its own, return the engine.
func dayKind(engine string) string { return "" }

// dayNames are the names a title goes by in the count. A show is one title, whichever seasons or episodes are asked for. To count
// seasons, put the season in them.
func dayNames(engine string, id, outer int) (l []string) {
	if id != 0 {
		l = append(l, fmt.Sprintf("%s %d", engine, id))
	}
	if outer != 0 { // TMDB's number for a movie, TVDB's for a show
		l = append(l, fmt.Sprintf("%s of %d", engine, outer))
	}
	return l
}

type dayCount struct {
	Day    string     `json:"day"`
	Titles [][]string `json:"titles"`
}

// dayZone is where the day begins at midnight.
var dayZone = sync.OnceValue(func() *time.Location {
	name := env("PLUNDARR_TIMEZONE", "")
	if name == "" {
		return time.Local
	}
	z, err := time.LoadLocation(name)
	if err != nil {
		log.Printf("error: PLUNDARR_TIMEZONE: %q isn't a time zone", name)
		return time.Local
	}
	return z
})

func today(now time.Time) string { return now.In(dayZone()).Format(time.DateOnly) }

// Most is how many titles a day someone may get. 0 is no limit.
func (s *Store) Most(x *Session) int {
	if x.Admin || x.Setup {
		return 0
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.d.role(x) != RoleGuest {
		return 0
	}
	if s.d.DayMost > 0 {
		return s.d.DayMost
	}
	return dayMost
}

// guestKey is who a count belongs to: the account, and the browser or device it is used on.
func (x *Session) guestKey() string {
	if x.Visitor != "" {
		return x.UserID + " " + x.Visitor
	}
	return x.UserID + " " + x.DeviceID
}

// reserve puts titles in someone's count of today. It changes nothing and says false when there is no room for all of them. back
// takes out again what wasn't in it before.
func (s *Store) reserve(x *Session, most int, now time.Time, titles ...[]string) (back func(), ok bool) {
	day, key := today(now), x.guestKey()
	added := [][]string{}
	s.Change(func(d *data) {
		for k, c := range d.Days {
			if c.Day != day {
				delete(d.Days, k)
			}
		}
		var c dayCount
		if old := d.Days[key]; old != nil {
			for _, t := range old.Titles {
				c.Titles = append(c.Titles, slices.Clone(t))
			}
		}
		c.Day = day
		for _, t := range titles {
			same := func(o []string) bool {
				return slices.ContainsFunc(t, func(n string) bool { return slices.Contains(o, n) })
			}
			if i := slices.IndexFunc(c.Titles, same); i >= 0 {
				for _, n := range t {
					if !slices.Contains(c.Titles[i], n) {
						c.Titles[i] = append(c.Titles[i], n)
					}
				}
				continue
			}
			c.Titles, added = append(c.Titles, t), append(added, t)
		}
		for _, t := range added {
			if kind := kindOf(t); titlesOf(c.Titles, kind) > most {
				return
			}
		}
		if ok = true; len(titles) > 0 {
			if d.Days == nil {
				d.Days = map[string]*dayCount{}
			}
			d.Days[key] = &c
		}
	})
	return func() {
		s.Change(func(d *data) {
			if c := d.Days[key]; c != nil && c.Day == day {
				c.Titles = slices.DeleteFunc(c.Titles, func(o []string) bool {
					return slices.ContainsFunc(added, func(t []string) bool { return len(t) > 0 && slices.Contains(o, t[0]) })
				})
			}
		})
	}, ok
}

func kindOf(title []string) string {
	if len(title) == 0 {
		return ""
	}
	engine, _, _ := strings.Cut(title[0], " ")
	return dayKind(engine)
}

func titlesOf(l [][]string, kind string) (n int) {
	for _, t := range l {
		if kindOf(t) == kind {
			n++
		}
	}
	return n
}

// left is how many more titles someone may get today.
func (s *Store) left(x *Session, most int) int {
	n := 0
	s.Read(func(d *data) {
		if c := d.Days[x.guestKey()]; c != nil && c.Day == today(time.Now()) {
			n = len(c.Titles)
		}
	})
	return max(0, most-n)
}

// rationed lets a request through that gets something, and counts it. Whatever fails isn't counted.
func (s *Server) rationed(w http.ResponseWriter, r *http.Request, x *Session, titles func(ctx context.Context, body []byte) ([][]string, error), next http.Handler) {
	most := s.store.Most(x)
	if most == 0 || r.Method != http.MethodPost {
		next.ServeHTTP(w, r)
		return
	}
	raw, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 4<<20))
	if err != nil {
		denied(w, http.StatusBadRequest, "That request couldn't be read.")
		return
	}
	l, err := titles(r.Context(), raw)
	if err != nil {
		denied(w, http.StatusBadRequest, "That request couldn't be read.")
		return
	}
	r.Body = io.NopCloser(bytes.NewReader(raw))
	if len(l) == 0 {
		next.ServeHTTP(w, r)
		return
	}
	back, ok := s.store.reserve(x, most, time.Now(), l...)
	if !ok {
		what := "titles"
		if most == 1 {
			what = "title"
		}
		denied(w, http.StatusTooManyRequests, fmt.Sprintf("Guests can get %d %s a day. Try again tomorrow.", most, what))
		return
	}
	said := &answer{ResponseWriter: w}
	done := false
	defer func() {
		if !done || said.code >= 300 {
			back()
		}
	}()
	next.ServeHTTP(said, r)
	done = true
	// What was just added has a number now, and later questions come with that.
	if e, id := engineOf(l[0]), (struct{ ID int }{}); len(l) == 1 && said.code < 300 && strings.HasSuffix(strings.TrimRight(r.URL.Path, "/"), map[string]string{"radarr": "/movie", "sonarr": "/series"}[e]) && json.Unmarshal(said.body.Bytes(), &id) == nil && id.ID != 0 {
		s.store.reserve(x, most, time.Now(), append(slices.Clone(l[0]), dayNames(e, id.ID, 0)...))
	}
}

func engineOf(title []string) string {
	engine, _, _ := strings.Cut(title[0], " ")
	return engine
}

// answer remembers what was said.
type answer struct {
	http.ResponseWriter
	code int
	body bytes.Buffer
}

func (a *answer) WriteHeader(code int) {
	if a.code == 0 {
		a.code = code
	}
	a.ResponseWriter.WriteHeader(code)
}

func (a *answer) Write(b []byte) (int, error) {
	if a.code == 0 {
		a.code = http.StatusOK
	}
	if a.body.Len() < 4<<20 {
		a.body.Write(b)
	}
	return a.ResponseWriter.Write(b)
}

func (a *answer) Unwrap() http.ResponseWriter { return a.ResponseWriter }

// named finds the other number of a title that is in the library, so adding it again isn't another title.
func (s *Server) named(ctx context.Context, e *Engine, id int) []string {
	var t struct{ TmdbID, TvdbID int }
	if e.ID == "radarr" {
		s.know(ctx, e, "movie/"+strconv.Itoa(id), &t)
		return dayNames(e.ID, id, t.TmdbID)
	}
	s.know(ctx, e, "series/"+strconv.Itoa(id), &t)
	return dayNames(e.ID, id, t.TvdbID)
}

// showOf is the show an episode belongs to.
func (s *Server) showOf(ctx context.Context, episode int) (int, error) {
	var ep struct{ SeriesID int }
	if err := s.know(ctx, s.engine("sonarr"), "episode/"+strconv.Itoa(episode), &ep); err != nil {
		return 0, err
	}
	if ep.SeriesID == 0 {
		return 0, fmt.Errorf("episode %d has no show", episode)
	}
	return ep.SeriesID, nil
}

var errNoTitle = fmt.Errorf("it doesn't say which title")

// arrTitles are the titles a request to Radarr or Sonarr gets.
func (s *Server) arrTitles(e *Engine, p string) func(context.Context, []byte) ([][]string, error) {
	return func(ctx context.Context, raw []byte) ([][]string, error) {
		var in struct {
			TmdbID, TvdbID, ID int
			Name               string
			MovieIDs           []int
			SeriesID           int
			EpisodeIDs         []int
		}
		if err := json.Unmarshal(raw, &in); err != nil {
			return nil, err
		}
		if !strings.HasSuffix(strings.TrimRight(strings.ToLower(p), "/"), "/command") {
			outer := in.TmdbID
			if e.ID == "sonarr" {
				outer = in.TvdbID
			}
			if outer == 0 {
				return nil, errNoTitle
			}
			return [][]string{dayNames(e.ID, 0, outer)}, nil
		}
		if in.Name == "RefreshMonitoredDownloads" {
			return nil, nil
		}
		ids := in.MovieIDs
		if e.ID == "sonarr" {
			ids = nil
			if in.SeriesID != 0 {
				ids = []int{in.SeriesID}
			}
			if len(in.EpisodeIDs) > 200 {
				return nil, errNoTitle
			}
			for _, n := range in.EpisodeIDs {
				show, err := s.showOf(ctx, n)
				if err != nil {
					return nil, err
				}
				ids = append(ids, show)
			}
		}
		if len(ids) == 0 || len(ids) > 1000 {
			return nil, errNoTitle
		}
		slices.Sort(ids)
		ids = slices.Compact(ids)
		l := [][]string{}
		for _, id := range ids {
			if len(ids) > 50 { // far too many anyway, so there is no need to look each of them up
				l = append(l, dayNames(e.ID, id, 0))
			} else {
				l = append(l, s.named(ctx, e, id))
			}
		}
		return l, nil
	}
}

// getTitle is the title Plundarr's own search is asked for.
func (s *Server) getTitle(ctx context.Context, raw []byte) ([][]string, error) {
	var b target
	if err := json.Unmarshal(raw, &b); err != nil {
		return nil, err
	}
	e, id := s.engine(b.Engine), b.Movie
	if e == nil || b.Engine != "radarr" && b.Engine != "sonarr" {
		return nil, errNoTitle
	}
	if b.Engine == "sonarr" {
		id = b.Series
		if b.Episode != 0 { // what is got is this episode, whatever show stands beside it
			show, err := s.showOf(ctx, b.Episode)
			if err != nil {
				return nil, err
			}
			id = show
		}
	}
	if id == 0 {
		return nil, errNoTitle
	}
	return [][]string{s.named(ctx, e, id)}, nil
}

// getRationed is Plundarr's own search for whoever may add titles.
func (s *Server) getRationed(w http.ResponseWriter, r *http.Request) {
	if x := s.session(r); x != nil && !s.hasKey(r) {
		s.rationed(w, r, x, s.getTitle, http.HandlerFunc(s.postGet))
		return
	}
	s.postGet(w, r)
}

// ---- who is who

const visitCookie = "plundarr_visit" // tells guests apart, also after signing out and in again

var visitShape = regexp.MustCompile(`^[a-z0-9-]{16,64}$`)

// visitor is this browser's mark, which stays when someone signs out. Without one it gets old, or a new one, and the cookie to keep it.
func visitor(r *http.Request, old string) (string, *http.Cookie) {
	if c, err := r.Cookie(visitCookie); err == nil && visitShape.MatchString(c.Value) {
		return c.Value, nil
	}
	if !visitShape.MatchString(old) {
		old = newKey()
	}
	return old, &http.Cookie{Name: visitCookie, Value: old, Path: "/", HttpOnly: true, SameSite: http.SameSiteLaxMode, Secure: isHTTPS(r), MaxAge: 400 * 24 * 3600}
}

var deviceInHeader = regexp.MustCompile(`(?i)\bDevice(Id)?="([^"]*)"`)

// link gives an app that is signed in to Jellyfin a key for Radarr and Sonarr, so the people who use it can add titles with
// nothing else to fill in. The key can do what the account may, and works as long as the sign-in does.
func (s *Server) link(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Access-Control-Allow-Origin", "*")
	who, token := try{"link " + caller(r).String(), 30}, jellyfinToken(r)
	if !s.limit.allowed(who) {
		denied(w, http.StatusTooManyRequests, "Too many tries. Wait 15 minutes.")
		return
	}
	x := &Session{App: true}
	for _, h := range []string{"Authorization", "X-Emby-Authorization"} {
		for _, m := range deviceInHeader.FindAllStringSubmatch(r.Header.Get(h), -1) {
			if m[1] == "" {
				x.Agent = m[2]
			} else {
				x.DeviceID = m[2]
			}
		}
	}
	e := s.engine("jellyfin")
	if token == "" || len(token) > 200 || strings.ContainsAny(token, "\"\r\n") || x.DeviceID == "" || len(x.DeviceID) > 200 || e == nil || e.Addr() == "" {
		denied(w, http.StatusUnauthorized, "Sign in first.")
		return
	}
	if x.Agent == "" || len(x.Agent) > 60 {
		x.Agent = "Phone or TV"
	}
	var u struct {
		ID     string `json:"Id"`
		Name   string
		Policy struct{ IsAdministrator, IsDisabled bool }
	}
	err := s.call(r.Context(), "Jellyfin", "GET", e.Addr()+"/Users/Me", map[string]string{"Authorization": `MediaBrowser Token="` + token + `"`}, nil, &u)
	if err != nil || u.ID == "" || u.Policy.IsDisabled {
		if c := codeOf(err); err != nil && c != 400 && c != 401 && c != 403 {
			failErr(w, err)
			return
		}
		s.limit.failed(who)
		denied(w, http.StatusUnauthorized, "Sign in first.")
		return
	}
	x.Token, x.User, x.UserID, x.Admin = token, u.Name, u.ID, u.Policy.IsAdministrator
	s.store.Change(func(d *data) { // the one it had before
		d.Sessions = slices.DeleteFunc(d.Sessions, func(o Session) bool { return o.App && o.UserID == x.UserID && o.DeviceID == x.DeviceID })
	})
	key, err := s.store.AddSession(x)
	if err != nil {
		denied(w, http.StatusInternalServerError, "Couldn't save the device.")
		return
	}
	engines := []*Engine{}
	for _, e := range s.engines {
		if e.ID == "radarr" || e.ID == "sonarr" || x.Admin && e.API != "" {
			engines = append(engines, e)
		}
	}
	reply(w, 200, map[string]any{"role": s.store.Role(x), "user": x.User, "file": s.setupFile(r, key, engines)})
}
