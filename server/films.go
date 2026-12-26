package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"os"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// What Plundarr knows about films without Radarr comes from TMDB, for which everybody needs a key of their own. With a key,
// films can be looked up and added while Radarr doesn't answer, and TMDB's information is held against Radarr's every day.
// This product uses the TMDB API but is not endorsed or certified by TMDB.

const (
	tmdbURL     = "https://api.themoviedb.org/3/"
	tmdbPicture = "https://image.tmdb.org/t/p/"
	filmFresh   = 24 * time.Hour
	filmPause   = 100 * time.Millisecond
)

// tmdbFilm is a film as TMDB gives it. A search gives less.
type tmdbFilm struct {
	ID        int     `json:"id"`
	Title     string  `json:"title"`
	Original  string  `json:"original_title"`
	Language  string  `json:"original_language"`
	IMDb      string  `json:"imdb_id"`
	Overview  string  `json:"overview"`
	Released  string  `json:"release_date"`
	Runtime   int     `json:"runtime"`
	Homepage  string  `json:"homepage"`
	Poster    string  `json:"poster_path"`
	Backdrop  string  `json:"backdrop_path"`
	Votes     int     `json:"vote_count"`
	Score     float64 `json:"vote_average"`
	Liked     float64 `json:"popularity"`
	Languages []struct {
		Code string `json:"iso_639_1"`
		Name string `json:"english_name"`
	} `json:"spoken_languages"`
	Genres []struct {
		Name string `json:"name"`
	} `json:"genres"`
	Studios []struct {
		Name string `json:"name"`
	} `json:"production_companies"`
	Collection *struct {
		ID   int    `json:"id"`
		Name string `json:"name"`
	} `json:"belongs_to_collection"`
	Dates struct {
		Results []struct {
			Country string `json:"iso_3166_1"`
			Dates   []struct {
				Type   int       `json:"type"`
				At     time.Time `json:"release_date"`
				Rating string    `json:"certification"`
			} `json:"release_dates"`
		} `json:"results"`
	} `json:"release_dates"`
	Videos struct {
		Results []struct {
			Key  string `json:"key"`
			Site string `json:"site"`
			Type string `json:"type"`
		} `json:"results"`
	} `json:"videos"`
	Credits struct {
		Cast []tmdbPerson `json:"cast"`
		Crew []tmdbPerson `json:"crew"`
	} `json:"credits"`
}

type tmdbPerson struct {
	ID         int    `json:"id"`
	Name       string `json:"name"`
	Picture    string `json:"profile_path"`
	Character  string `json:"character"`
	Job        string `json:"job"`
	Department string `json:"department"`
	Order      int    `json:"order"`
}

// filmFacts is what is kept of a film to hold against Radarr.
type filmFacts struct {
	At       time.Time  `json:"at"`
	Gone     bool       `json:"gone,omitempty"` // TMDB doesn't have it
	Title    string     `json:"title"`
	Year     int        `json:"year"`
	IMDb     string     `json:"imdbId,omitempty"`
	Runtime  int        `json:"runtime"`
	Cinemas  *time.Time `json:"inCinemas,omitempty"`
	Digital  *time.Time `json:"digitalRelease,omitempty"`
	Physical *time.Time `json:"physicalRelease,omitempty"`
	Poster   string     `json:"poster,omitempty"`
	Details  fields     `json:"details,omitempty"`
}

var errNoKey = errors.New("there is no TMDB key")

func (s *Server) tmdbKey() string {
	if k := strings.TrimSpace(os.Getenv("PLUNDARR_TMDB_KEY")); k != "" {
		return k
	}
	k := ""
	s.store.Read(func(d *data) { k = d.TMDbKey })
	return k
}

// tmdbAsk never puts the address in an error, as that has the key in it.
func (s *Server) tmdbAsk(ctx context.Context, key, what string, q url.Values, out any) error {
	if key == "" {
		return errNoKey
	}
	if q == nil {
		q = url.Values{}
	}
	head := map[string]string{"Accept": "application/json"}
	if strings.Count(key, ".") == 2 { // the long kind, a read access token
		head["Authorization"] = "Bearer " + key
	} else {
		q.Set("api_key", key)
	}
	return s.call(ctx, "TMDB", "GET", s.library.tmdb+what+"?"+q.Encode(), head, nil, out)
}

func (s *Server) film(ctx context.Context, id int) (*tmdbFilm, error) {
	var x tmdbFilm
	if err := s.tmdbAsk(ctx, s.tmdbKey(), "movie/"+strconv.Itoa(id), url.Values{"append_to_response": {"release_dates,videos,credits"}}, &x); err != nil {
		return nil, err
	}
	return &x, nil
}

// first is the earliest day in any country with one of these kinds of release.
func (x *tmdbFilm) first(kinds ...int) *time.Time {
	var day *time.Time
	for _, c := range x.Dates.Results {
		for _, d := range c.Dates {
			if at := d.At.UTC().Truncate(24 * time.Hour); slices.Contains(kinds, d.Type) && !d.At.IsZero() && (day == nil || at.Before(*day)) {
				day = &at
			}
		}
	}
	return day
}

// facts has the dates as Radarr picks them: the first wide release in cinemas, or else a limited one, and television counts
// as digital.
func (x *tmdbFilm) facts() *filmFacts {
	f := &filmFacts{At: time.Now().UTC(), Title: x.Title, IMDb: x.IMDb, Runtime: x.Runtime, Cinemas: cmp.Or(x.first(3), x.first(2)), Digital: x.first(4, 6), Physical: x.first(5), Poster: x.Poster}
	if len(x.Released) >= 4 {
		f.Year, _ = strconv.Atoi(x.Released[:4])
	}
	return f
}

// asRadarr writes a film the way Radarr does when it looks one up.
func (x *tmdbFilm) asRadarr(now time.Time) map[string]any {
	f := x.facts()
	past := func(t *time.Time) bool { return t != nil && !t.After(now) }
	status := "announced"
	if past(f.Digital) || past(f.Physical) || f.Cinemas != nil && f.Cinemas.AddDate(0, 0, 90).Before(now) {
		status = "released"
	} else if past(f.Cinemas) {
		status = "inCinemas"
	}
	genres := []string{}
	for _, g := range x.Genres {
		genres = append(genres, g.Name)
	}
	folder := fileSafe(x.Title)
	if f.Year != 0 {
		folder += fmt.Sprintf(" (%d)", f.Year)
	}
	out := map[string]any{
		"title": x.Title, "originalTitle": x.Original, "sortTitle": strings.TrimPrefix(strings.ToLower(x.Title), "the "), "cleanTitle": plain(x.Title), "titleSlug": strconv.Itoa(x.ID),
		"tmdbId": x.ID, "imdbId": x.IMDb, "overview": x.Overview, "year": f.Year, "runtime": x.Runtime, "website": x.Homepage, "status": status, "isAvailable": status == "released",
		"genres": genres, "folder": folder, "monitored": true, "minimumAvailability": "released", "hasFile": false, "qualityProfileId": 0, "popularity": x.Liked,
		"tags": []any{}, "alternateTitles": []any{}, "ratings": map[string]any{"tmdb": map[string]any{"votes": x.Votes, "value": x.Score, "type": "user"}},
	}
	for name, at := range map[string]*time.Time{"inCinemas": f.Cinemas, "digitalRelease": f.Digital, "physicalRelease": f.Physical} {
		if at != nil {
			out[name] = at.Format(time.RFC3339)
		}
	}
	for _, l := range x.Languages {
		if l.Code == x.Language {
			out["originalLanguage"] = map[string]any{"name": l.Name}
		}
	}
	if len(x.Studios) > 0 {
		out["studio"] = x.Studios[0].Name
	}
	if x.Collection != nil {
		out["collection"] = map[string]any{"title": x.Collection.Name, "tmdbId": x.Collection.ID}
	}
	for _, v := range x.Videos.Results {
		if v.Site == "YouTube" && v.Type == "Trailer" {
			out["youTubeTrailerId"] = v.Key
			break
		}
	}
	for _, c := range x.Dates.Results {
		for _, d := range c.Dates {
			if c.Country == "US" && d.Rating != "" && out["certification"] == nil {
				out["certification"] = d.Rating
			}
		}
	}
	images := []any{}
	for _, p := range [][2]string{{"poster", x.Poster}, {"fanart", x.Backdrop}} {
		if p[1] != "" {
			images = append(images, map[string]any{"coverType": p[0], "url": tmdbPicture + "original" + p[1], "remoteUrl": tmdbPicture + "original" + p[1]})
		}
	}
	out["images"] = images
	if x.Poster != "" {
		out["remotePoster"] = tmdbPicture + "original" + x.Poster
	}
	return out
}

// lookupFilm answers a search for a film from TMDB. "tmdb:5" and "imdb:tt5" ask for one film, as at Radarr.
func (s *Server) lookupFilm(ctx context.Context, term string) ([]map[string]any, error) {
	term, key := strings.TrimSpace(term), s.tmdbKey()
	out := []map[string]any{}
	if key == "" {
		return nil, errNoKey
	}
	if term == "" {
		return out, nil
	}
	var ids []int
	kind, id, _ := strings.Cut(strings.ToLower(term), ":")
	switch id = strings.TrimSpace(id); {
	case (kind == "tmdb" || kind == "tmdbid") && id != "":
		n, err := strconv.Atoi(id)
		if err != nil {
			return out, nil
		}
		ids = []int{n}
	case (kind == "imdb" || kind == "imdbid") && id != "":
		var found struct {
			Films []struct{ ID int } `json:"movie_results"`
		}
		if err := s.tmdbAsk(ctx, key, "find/"+url.PathEscape(id), url.Values{"external_source": {"imdb_id"}}, &found); err != nil {
			return nil, err
		}
		for _, x := range found.Films {
			ids = append(ids, x.ID)
		}
	default:
		search := func(q url.Values) error {
			var found struct{ Results []struct{ ID int } }
			err := s.tmdbAsk(ctx, key, "search/movie", q, &found)
			for _, x := range found.Results {
				ids = append(ids, x.ID)
			}
			return err
		}
		// The apps put the year behind a title. When nothing fits, it belongs to the title.
		if m := lastYearRE.FindStringSubmatch(term); m != nil {
			if err := search(url.Values{"query": {m[1]}, "year": {m[2]}}); err != nil {
				return nil, err
			}
		}
		if len(ids) == 0 {
			if err := search(url.Values{"query": {term}}); err != nil {
				return nil, err
			}
		}
	}
	// A search leaves out the dates and more, so each film is asked for as well.
	ids = ids[:min(len(ids), 12)]
	films, errs := make([]*tmdbFilm, len(ids)), make([]error, len(ids))
	var wg sync.WaitGroup
	for i, id := range ids {
		wg.Go(func() { films[i], errs[i] = s.film(ctx, id) })
	}
	wg.Wait()
	now := time.Now()
	for i, x := range films {
		if x != nil {
			out = append(out, x.asRadarr(now))
		} else if codeOf(errs[i]) != http.StatusNotFound {
			return nil, errs[i]
		}
	}
	return out, nil
}

// filmPeople gives who made a film and who is in it, as Radarr does.
func (s *Server) filmPeople(ctx context.Context, tmdb int) ([]map[string]any, error) {
	x, err := s.film(ctx, tmdb)
	if err != nil {
		return nil, err
	}
	out := []map[string]any{}
	add := func(kind string, l []tmdbPerson) {
		for _, p := range l {
			y := map[string]any{"id": len(out) + 1, "personName": p.Name, "personTmdbId": p.ID, "type": kind, "order": p.Order, "images": []any{}}
			if kind == "cast" {
				y["character"] = p.Character
			} else {
				y["job"], y["department"] = p.Job, p.Department
			}
			if p.Picture != "" {
				y["images"] = []any{map[string]any{"coverType": "headshot", "url": tmdbPicture + "h632" + p.Picture, "remoteUrl": tmdbPicture + "h632" + p.Picture}}
			}
			out = append(out, y)
		}
	}
	add("cast", x.Credits.Cast)
	add("crew", x.Credits.Crew)
	return out, nil
}

// soonFilm gives a film as it stands in the lists while it waits for Radarr.
func (s *Server) soonFilm(ctx context.Context, x *soon, asked map[string]any) (map[string]any, error) {
	show := map[string]any{}
	if f, err := s.film(ctx, x.TMDb); err == nil {
		show = f.asRadarr(time.Now())
	} else if !errors.Is(err, errNoKey) {
		log.Printf("TMDB didn't give the details of %v: %v", asked["title"], err) // Radarr finds them later
	}
	return show, nil
}

// filmsFacts asks TMDB about the films in the lists, one at a time.
func (s *Server) filmsFacts(ctx context.Context) {
	h, key := s.library.of("radarr"), s.tmdbKey()
	if h == nil || key == "" {
		return
	}
	changed := false
	for _, raw := range h.Titles {
		var x struct {
			Title string `json:"title"`
			TMDb  int    `json:"tmdbId"`
		}
		if json.Unmarshal(raw, &x) != nil || x.TMDb == 0 {
			continue
		}
		s.library.mu.Lock()
		have := s.library.shelf["radarr"].Films[x.TMDb]
		s.library.mu.Unlock()
		if have != nil && time.Since(have.At) < filmFresh && (have.Gone || have.Details != nil) {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 20*time.Second)
		film, err := s.film(c, x.TMDb)
		cancel()
		f := &filmFacts{At: time.Now().UTC(), Gone: true}
		if film != nil {
			f = film.facts()
			f.Details = film.detailsOf(f.At)
		} else if codeOf(err) != http.StatusNotFound {
			if ctx.Err() == nil {
				log.Printf("TMDB didn't give the details of %s: %v", x.Title, err)
			}
			break // later again
		}
		s.library.mu.Lock()
		n := s.library.shelf["radarr"]
		films := map[int]*filmFacts{x.TMDb: f}
		for k, v := range n.Films {
			if k != x.TMDb {
				films[k] = v
			}
		}
		n.Films = films
		s.library.mu.Unlock()
		changed = true
		select {
		case <-ctx.Done():
			return
		case <-time.After(filmPause):
		}
	}
	if changed {
		if err := s.library.save("radarr"); err != nil {
			log.Print("error: can't save the copy of Radarr's lists: ", err)
		}
	}
}

// againstTMDb counts for how many films TMDB says the same as Radarr, and names what differs at the others.
func (h *shelf) againstTMDb() (map[string]int, []string) {
	count, others := map[string]int{}, []string{}
	for _, raw := range h.Titles {
		var x struct {
			filmFacts
			TMDb   int `json:"tmdbId"`
			Images []struct {
				Kind string `json:"coverType"`
				URL  string `json:"remoteUrl"`
			} `json:"images"`
		}
		if json.Unmarshal(raw, &x) != nil {
			continue
		}
		f := h.Films[x.TMDb]
		if f == nil {
			count["not asked yet"]++
			continue
		}
		if f.Gone {
			count["unknown"]++
			others = append(others, x.Title+": not at TMDB")
			continue
		}
		var l []string
		day := func(what string, a, b *time.Time) {
			if (a == nil) != (b == nil) || a != nil && !a.Truncate(24*time.Hour).Equal(*b) {
				l = append(l, what)
			}
		}
		if f.Title != x.Title {
			l = append(l, "title")
		}
		if f.Year != x.Year {
			l = append(l, "year")
		}
		if f.IMDb != x.IMDb {
			l = append(l, "IMDb number")
		}
		if f.Runtime != x.Runtime {
			l = append(l, "running time")
		}
		day("cinema date", x.Cinemas, f.Cinemas)
		day("digital date", x.Digital, f.Digital)
		day("disc date", x.Physical, f.Physical)
		poster := ""
		for _, i := range x.Images {
			if i.Kind == "poster" {
				poster = i.URL
			}
		}
		if f.Poster == "" && poster != "" || !strings.HasSuffix(poster, f.Poster) {
			l = append(l, "poster")
		}
		if f.Details != nil && len(l) == 0 {
			have := fieldsOf(raw)
			for _, k := range otherDetails(raw, f.Details, h.At) {
				if string(have[k]) != `""` && have[k] != nil { // what Radarr doesn't have is only more
					l = append(l, k)
				}
			}
		}
		if len(l) == 0 {
			count["same"]++
			continue
		}
		count["other"]++
		others = append(others, x.Title+": "+strings.Join(l, ", "))
	}
	slices.Sort(others)
	return count, others
}

// getTMDb says whether there is a key, never which.
func (s *Server) getTMDb(w http.ResponseWriter, r *http.Request, _ *Session) {
	reply(w, http.StatusOK, map[string]any{"set": s.tmdbKey() != "", "fixed": os.Getenv("PLUNDARR_TMDB_KEY") != ""})
}

// saveTMDb keeps a key once TMDB takes it. An empty one removes it.
func (s *Server) saveTMDb(w http.ResponseWriter, r *http.Request, _ *Session) {
	var in struct{ Key string }
	if !readJSON(w, r, &in) {
		return
	}
	in.Key = strings.TrimSpace(in.Key)
	if in.Key != "" {
		err := s.tmdbAsk(r.Context(), in.Key, "configuration", nil, nil)
		if c := codeOf(err); c == http.StatusUnauthorized || c == http.StatusForbidden {
			fail(w, http.StatusBadRequest, "TMDB doesn't accept that key.")
			return
		} else if err != nil {
			fail(w, http.StatusBadGateway, "TMDB didn't answer, so the key couldn't be checked.")
			return
		}
	}
	if err := s.store.Change(func(d *data) { d.TMDbKey = in.Key }); err != nil {
		failErr(w, err)
		return
	}
	ok(w)
}
