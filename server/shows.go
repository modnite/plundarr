package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"log"
	"maps"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// While Radarr or Sonarr doesn't answer, a title can still be looked up and added. TMDB knows the films (see films.go), and
// TVmaze the shows and their episodes. Plundarr keeps what was asked for, lists it with the others, and hands it over as soon
// as Radarr or Sonarr is back.
// What is said about shows comes from TVmaze.com, under CC BY-SA.

const (
	soonTitle   = 1_000_000_000 // a title that waits has this plus its number at TVDB or TMDB as its number
	soonEpisode = 1_500_000_000 // plus TVmaze's number
	soonEvery   = 20 * time.Second
)

var (
	markupRE   = regexp.MustCompile(`<[^>]*>`)
	lastYearRE = regexp.MustCompile(`^(.+?)\s+\(?((?:19|20)\d\d)\)?$`)
)

// soon is a title that waits for Radarr or Sonarr.
type soon struct {
	TVDb     int               `json:"tvdbId,omitempty"` // of a show
	TMDb     int               `json:"tmdbId,omitempty"` // of a film
	Body     json.RawMessage   `json:"body"`             // what an app asked
	Show     json.RawMessage   `json:"show"`
	Episodes []json.RawMessage `json:"episodes"`
}

func (x *soon) engine() string {
	if x.TMDb != 0 {
		return "radarr"
	}
	return "sonarr"
}

func (x *soon) id() int { return soonTitle + cmp.Or(x.TMDb, x.TVDb) }

type soons struct {
	mu   sync.Mutex
	file string
	list []soon
}

func newSoons(dir string) *soons {
	l := &soons{file: filepath.Join(dir, "shows-to-add.json")}
	if raw, err := os.ReadFile(l.file); err == nil {
		if err := json.Unmarshal(raw, &l.list); err != nil {
			log.Print("error: can't read the titles that wait: ", err)
		}
	}
	return l
}

func (l *soons) of(engine string) []soon {
	l.mu.Lock()
	defer l.mu.Unlock()
	return slices.DeleteFunc(slices.Clone(l.list), func(x soon) bool { return x.engine() != engine })
}

// change drops a title from the list, and adds it anew when asked to.
func (l *soons) change(old *soon, again bool) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	list := slices.DeleteFunc(slices.Clone(l.list), func(x soon) bool { return x.TVDb == old.TVDb && x.TMDb == old.TMDb })
	if again {
		list = append(list, *old)
	}
	raw, err := json.Marshal(list)
	if err != nil {
		return err
	}
	if err := os.WriteFile(l.file+".tmp", raw, 0o600); err != nil {
		return err
	}
	if err := os.Rename(l.file+".tmp", l.file); err != nil {
		return err
	}
	l.list = list
	return nil
}

// onto gives a copy of the lists with the titles that wait. Only what people see has them: nothing is searched for or saved
// for a title before Radarr or Sonarr has it.
func (l *soons) onto(engine string, h *shelf) *shelf {
	list := l.of(engine)
	if len(list) == 0 {
		return h
	}
	n := *h
	n.Titles, n.Episodes = maps.Clone(h.Titles), maps.Clone(h.Episodes)
	if n.Episodes == nil && engine == "sonarr" {
		n.Episodes = map[int]*shelfShow{}
	}
	for _, x := range list {
		n.Titles[x.id()] = x.Show
		if engine == "sonarr" {
			n.Episodes[x.id()] = &shelfShow{List: x.Episodes}
		}
	}
	return &n
}

// mazeSeries is a show as TVmaze gives it.
type mazeSeries struct {
	ID int
	mazeAbout
	Language string   `json:"language"`
	Genres   []string `json:"genres"`
	Network  *struct {
		Name string `json:"name"`
	} `json:"network"`
	Channel *struct {
		Name string `json:"name"`
	} `json:"webChannel"`
	Rating struct {
		Average float64 `json:"average"`
	} `json:"rating"`
	Externals struct {
		TVDb int    `json:"thetvdb"`
		IMDb string `json:"imdb"`
	} `json:"externals"`
}

type mazeEpisode struct {
	ID      int       `json:"id"`
	Season  int       `json:"season"`
	Number  int       `json:"number"`
	Name    string    `json:"name"`
	Day     string    `json:"airdate"`
	At      time.Time `json:"airstamp"`
	Runtime int       `json:"runtime"`
	Summary string    `json:"summary"`
}

func bare(markup string) string {
	return strings.TrimSpace(html.UnescapeString(markupRE.ReplaceAllString(markup, "")))
}

func (s *Server) mazeAsk(ctx context.Context, what string, out any) error {
	return s.call(ctx, "TVmaze", "GET", s.library.maze+what, map[string]string{"User-Agent": "Plundarr"}, nil, out)
}

// asSonarr writes a show the way Sonarr does when it looks one up.
func (x *mazeSeries) asSonarr() map[string]any {
	year := 0
	if len(x.Premiered) >= 4 {
		year, _ = strconv.Atoi(x.Premiered[:4])
	}
	status := "continuing"
	switch x.Status {
	case "Ended":
		status = "ended"
	case "In Development":
		status = "upcoming"
	}
	genres := []string{}
	for _, g := range x.Genres {
		genres = append(genres, strings.ReplaceAll(g, "-", " "))
	}
	out := map[string]any{
		"title": x.Name, "sortTitle": strings.TrimPrefix(strings.ToLower(x.Name), "the "), "cleanTitle": plain(x.Name), "titleSlug": strconv.Itoa(x.Externals.TVDb),
		"status": status, "ended": status == "ended", "overview": bare(x.Summary), "year": year, "runtime": x.Runtime, "tvdbId": x.Externals.TVDb, "tvMazeId": x.ID,
		"imdbId": x.Externals.IMDb, "genres": genres, "seriesType": "standard", "monitored": true, "monitorNewItems": "all", "seasonFolder": true, "qualityProfileId": 0,
		"seasons": []any{}, "images": []any{}, "tags": []any{}, "ratings": map[string]any{"votes": 0, "value": x.Rating.Average},
	}
	if x.Network != nil {
		out["network"] = x.Network.Name
	} else if x.Channel != nil {
		out["network"] = x.Channel.Name
	}
	if x.Premiered != "" {
		out["firstAired"] = x.Premiered + "T00:00:00Z"
	}
	if x.Language != "" {
		out["originalLanguage"] = map[string]any{"name": x.Language}
	}
	if x.Image != nil && x.Image.Original != "" {
		out["remotePoster"] = x.Image.Original
		out["images"] = []any{map[string]any{"coverType": "poster", "url": x.Image.Original, "remoteUrl": x.Image.Original}}
	}
	return out
}

// lookupShow answers a search for a show from TVmaze. Shows without a TVDB number are left out, as Sonarr couldn't take them.
func (s *Server) lookupShow(ctx context.Context, term string) ([]map[string]any, error) {
	term = strings.TrimSpace(term)
	out := []map[string]any{}
	if term == "" {
		return out, nil
	}
	if id, ok := strings.CutPrefix(strings.ToLower(term), "tvdb:"); ok {
		n, err := strconv.Atoi(strings.TrimSpace(id))
		if err != nil {
			return out, nil
		}
		x, err := s.mazeByTVDb(ctx, n)
		if err != nil || x == nil {
			return out, err
		}
		return append(out, x.asSonarr()), nil
	}
	var found []struct{ Show mazeSeries }
	if err := s.mazeAsk(ctx, "search/shows?q="+url.QueryEscape(term), &found); err != nil {
		return nil, err
	}
	// The apps put the year behind a title, which TVmaze takes for a part of it.
	if m := lastYearRE.FindStringSubmatch(term); m != nil && len(found) == 0 {
		if err := s.mazeAsk(ctx, "search/shows?q="+url.QueryEscape(m[1]), &found); err != nil {
			return nil, err
		}
		slices.SortStableFunc(found, func(a, b struct{ Show mazeSeries }) int {
			other := func(x mazeSeries) int {
				if strings.HasPrefix(x.Premiered, m[2]) {
					return 0
				}
				return 1
			}
			return cmp.Compare(other(a.Show), other(b.Show))
		})
	}
	for _, x := range found {
		if x.Show.Externals.TVDb != 0 {
			out = append(out, x.Show.asSonarr())
		}
	}
	return out, nil
}

// mazeByTVDb gives nil when TVmaze doesn't know the show.
func (s *Server) mazeByTVDb(ctx context.Context, tvdb int) (*mazeSeries, error) {
	var x mazeSeries
	if err := s.mazeAsk(ctx, "lookup/shows?thetvdb="+strconv.Itoa(tvdb), &x); codeOf(err) == http.StatusNotFound {
		return nil, nil
	} else if err != nil {
		return nil, err
	}
	x.Externals.TVDb = tvdb
	return &x, nil
}

func fileSafe(name string) string {
	return strings.TrimRight(strings.Map(func(r rune) rune {
		if strings.ContainsRune(`\/:*?"<>|`, r) {
			return -1
		}
		return r
	}, name), " .")
}

// addSoon keeps a title for Radarr or Sonarr, and gives it as they would.
func (s *Server) addSoon(ctx context.Context, e *Engine, body []byte) (json.RawMessage, error) {
	var ask struct {
		TVDb  int    `json:"tvdbId"`
		TMDb  int    `json:"tmdbId"`
		Title string `json:"title"`
		Year  int    `json:"year"`
		Root  string `json:"rootFolderPath"`
		Path  string `json:"path"`
	}
	if err := json.Unmarshal(body, &ask); err != nil {
		return nil, err
	}
	x := soon{TVDb: ask.TVDb, Body: slices.Clone(body)}
	if e.ID == "radarr" {
		x.TVDb, x.TMDb = 0, ask.TMDb
	}
	if x.id() <= soonTitle || ask.Title == "" {
		return nil, errors.New("it has no title or number")
	}
	if h := s.library.of(e.ID); h != nil {
		for _, raw := range h.Titles {
			var have soon
			if json.Unmarshal(raw, &have) == nil && (x.TMDb != 0 && have.TMDb == x.TMDb || x.TVDb != 0 && have.TVDb == x.TVDb) {
				return nil, errors.New("it is in the library already")
			}
		}
	}
	var asked map[string]any
	if err := json.Unmarshal(body, &asked); err != nil {
		return nil, err
	}
	var show, set map[string]any
	var err error
	name := fileSafe(ask.Title)
	if e.ID == "radarr" {
		show, err = s.soonFilm(ctx, &x, asked)
		if ask.Year != 0 {
			name += fmt.Sprintf(" (%d)", ask.Year)
		}
		set = map[string]any{"hasFile": false, "movieFileId": 0, "sizeOnDisk": 0}
	} else {
		show, set, err = s.soonSeries(ctx, &x, asked)
	}
	if err != nil {
		return nil, err
	}
	// What the app asked for goes before what was looked up.
	maps.Copy(show, asked)
	maps.Copy(show, set)
	delete(show, "addOptions")
	if ask.Path == "" {
		show["path"] = strings.TrimRight(ask.Root, "/") + "/" + name
	}
	show["id"], show["added"] = x.id(), time.Now().UTC()
	if x.Show, err = json.Marshal(show); err != nil {
		return nil, err
	}
	if err := s.soons.change(&x, true); err != nil {
		return nil, err
	}
	log.Printf("%s doesn't answer, so Plundarr keeps %s for it", e.Name, ask.Title)
	return x.Show, nil
}

// soonSeries gives a show and its episodes as they stand in the lists while they wait for Sonarr. The second part goes before
// what an app asked for.
func (s *Server) soonSeries(ctx context.Context, x *soon, asked map[string]any) (map[string]any, map[string]any, error) {
	show, seasons := map[string]any{}, map[int]int{}
	options, _ := asked["addOptions"].(map[string]any)
	monitor, _ := options["monitor"].(string)
	x.Episodes = []json.RawMessage{}
	m, err := s.mazeByTVDb(ctx, x.TVDb)
	if err == nil && m != nil {
		show = m.asSonarr()
		var l []mazeEpisode
		if err = s.mazeAsk(ctx, fmt.Sprintf("shows/%d/episodes", m.ID), &l); err == nil {
			on, now := asked["monitored"] != false && monitor != "none", time.Now()
			for _, e := range l {
				if e.Number == 0 {
					continue
				}
				seasons[e.Season]++
				y := map[string]any{"id": soonEpisode + e.ID, "seriesId": x.id(), "tvdbId": 0, "episodeFileId": 0, "seasonNumber": e.Season, "episodeNumber": e.Number, "title": e.Name,
					"runtime": e.Runtime, "overview": bare(e.Summary), "hasFile": false, "monitored": on && (monitor != "future" || e.At.After(now))}
				if e.Day != "" && !e.At.IsZero() {
					y["airDate"], y["airDateUtc"] = e.Day, e.At.UTC()
				}
				raw, err := json.Marshal(y)
				if err != nil {
					return nil, nil, err
				}
				x.Episodes = append(x.Episodes, raw)
			}
		}
	}
	if err != nil {
		log.Printf("TVmaze didn't give the episodes of %v: %v", asked["title"], err) // Sonarr finds them later
	}
	set := map[string]any{"statistics": map[string]any{"seasonCount": len(seasons), "episodeFileCount": 0, "episodeCount": len(x.Episodes), "totalEpisodeCount": len(x.Episodes), "sizeOnDisk": 0, "percentOfEpisodes": 0}}
	if len(seasons) > 0 {
		l := []any{}
		for _, n := range slices.Sorted(maps.Keys(seasons)) {
			l = append(l, map[string]any{"seasonNumber": n, "monitored": monitor != "none",
				"statistics": map[string]any{"episodeFileCount": 0, "episodeCount": seasons[n], "totalEpisodeCount": seasons[n], "sizeOnDisk": 0, "percentOfEpisodes": 0}})
		}
		set["seasons"] = l
	}
	return show, set, nil
}

// handOver gives Radarr or Sonarr the titles that were added while it was away.
func (s *Server) handOver(ctx context.Context, e *Engine) error {
	list := s.soons.of(e.ID)
	if len(list) == 0 {
		return nil
	}
	titles, keys := "series", []string{"qualityProfileId", "languageProfileId", "rootFolderPath", "path", "monitored", "monitorNewItems", "seasonFolder", "seriesType", "tags", "addOptions"}
	if e.ID == "radarr" {
		titles, keys = "movie", []string{"qualityProfileId", "rootFolderPath", "path", "monitored", "minimumAvailability", "tags", "addOptions"}
	}
	var have []soon
	if err := s.arr(ctx, e, "GET", titles, nil, &have); err != nil {
		return err
	}
	for _, x := range list {
		var body map[string]any
		if err := json.Unmarshal(x.Body, &body); err != nil {
			return err
		}
		title := fmt.Sprint(body["title"])
		if !slices.ContainsFunc(have, func(h soon) bool { return x.TMDb != 0 && h.TMDb == x.TMDb || x.TVDb != 0 && h.TVDb == x.TVDb }) {
			// Their own answer has all names and details; from the app comes only what someone chose.
			term := "tvdb%3A" + strconv.Itoa(x.TVDb)
			if e.ID == "radarr" {
				term = "tmdb%3A" + strconv.Itoa(x.TMDb)
			}
			var found []map[string]any
			if err := s.arr(ctx, e, "GET", titles+"/lookup?term="+term, nil, &found); err != nil {
				return fmt.Errorf("can't add %s yet: %w", title, err)
			}
			if len(found) > 0 {
				for _, k := range keys {
					if v, ok := body[k]; ok {
						found[0][k] = v
					}
				}
				body = found[0]
			}
			delete(body, "id")
			if err := s.arr(ctx, e, "POST", titles, body, nil); err != nil {
				if c := codeOf(err); c != http.StatusBadRequest && c != http.StatusConflict {
					return fmt.Errorf("can't add %s yet: %w", title, err)
				}
				log.Printf("error: %s doesn't want %s, which was added while it was away: %v", e.Name, title, err)
			} else {
				log.Printf("%s has %s now, which was added while it was away", e.Name, title)
			}
		}
		if err := s.soons.change(&x, false); err != nil {
			return err
		}
	}
	return nil
}
