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

// While Sonarr doesn't answer, a show can still be looked up and added. TVmaze knows the shows and their episodes. Plundarr
// keeps what was asked for, shows it with the others, and hands it to Sonarr as soon as that is back.
// The information comes from TVmaze.com, under CC BY-SA.

const (
	soonShow    = 1_000_000_000 // a show that Sonarr doesn't have yet has this plus its TVDB id as its number
	soonEpisode = 1_500_000_000 // plus TVmaze's number
	soonEvery   = 20 * time.Second
)

var (
	markupRE   = regexp.MustCompile(`<[^>]*>`)
	lastYearRE = regexp.MustCompile(`^(.+?)\s+\(?((?:19|20)\d\d)\)?$`)
)

// soon is a show that waits for Sonarr.
type soon struct {
	TVDb     int               `json:"tvdbId"`
	Body     json.RawMessage   `json:"body"` // what an app asked Sonarr
	Show     json.RawMessage   `json:"show"`
	Episodes []json.RawMessage `json:"episodes"`
}

type soons struct {
	mu   sync.Mutex
	file string
	list []soon
}

func newSoons(dir string) *soons {
	l := &soons{file: filepath.Join(dir, "shows-to-add.json")}
	if raw, err := os.ReadFile(l.file); err == nil {
		if err := json.Unmarshal(raw, &l.list); err != nil {
			log.Print("error: can't read the shows that wait for Sonarr: ", err)
		}
	}
	return l
}

func (l *soons) all() []soon {
	l.mu.Lock()
	defer l.mu.Unlock()
	return slices.Clone(l.list)
}

// change drops a show from the list, and adds one when it is given.
func (l *soons) change(tvdb int, add *soon) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	list := slices.DeleteFunc(slices.Clone(l.list), func(x soon) bool { return x.TVDb == tvdb })
	if add != nil {
		list = append(list, *add)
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

// onto gives a copy of the lists with the shows that wait. Only what people see has them: nothing is searched for or saved
// for a show before Sonarr has it.
func (l *soons) onto(h *shelf) *shelf {
	list := l.all()
	if len(list) == 0 {
		return h
	}
	n := *h
	n.Titles, n.Episodes = maps.Clone(h.Titles), maps.Clone(h.Episodes)
	if n.Episodes == nil {
		n.Episodes = map[int]*shelfShow{}
	}
	for _, x := range list {
		n.Titles[soonShow+x.TVDb], n.Episodes[soonShow+x.TVDb] = x.Show, &shelfShow{List: x.Episodes}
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

// addSoon keeps a show for Sonarr, and gives it as Sonarr would.
func (s *Server) addSoon(ctx context.Context, body []byte) (json.RawMessage, error) {
	var ask struct {
		TVDb    int    `json:"tvdbId"`
		Title   string `json:"title"`
		Year    int    `json:"year"`
		On      *bool  `json:"monitored"`
		Root    string `json:"rootFolderPath"`
		Path    string `json:"path"`
		Options struct {
			Monitor string `json:"monitor"`
		} `json:"addOptions"`
	}
	if err := json.Unmarshal(body, &ask); err != nil {
		return nil, err
	}
	if ask.TVDb <= 0 || ask.Title == "" {
		return nil, errors.New("it has no title or TVDB number")
	}
	if h := s.library.of("sonarr"); h != nil {
		for _, raw := range h.Titles {
			var have struct {
				TVDb int `json:"tvdbId"`
			}
			if json.Unmarshal(raw, &have) == nil && have.TVDb == ask.TVDb {
				return nil, errors.New("it is in the library already")
			}
		}
	}
	show := map[string]any{}
	x := soon{TVDb: ask.TVDb, Body: slices.Clone(body), Episodes: []json.RawMessage{}}
	id, now := soonShow+ask.TVDb, time.Now().UTC()
	seasons := map[int]int{}
	m, err := s.mazeByTVDb(ctx, ask.TVDb)
	if err == nil && m != nil {
		show = m.asSonarr()
		var l []mazeEpisode
		if err = s.mazeAsk(ctx, fmt.Sprintf("shows/%d/episodes", m.ID), &l); err == nil {
			on := (ask.On == nil || *ask.On) && ask.Options.Monitor != "none"
			for _, e := range l {
				if e.Number == 0 {
					continue
				}
				seasons[e.Season]++
				y := map[string]any{"id": soonEpisode + e.ID, "seriesId": id, "tvdbId": 0, "episodeFileId": 0, "seasonNumber": e.Season, "episodeNumber": e.Number, "title": e.Name,
					"runtime": e.Runtime, "overview": bare(e.Summary), "hasFile": false, "monitored": on && (ask.Options.Monitor != "future" || e.At.After(now))}
				if e.Day != "" && !e.At.IsZero() {
					y["airDate"], y["airDateUtc"] = e.Day, e.At.UTC()
				}
				raw, err := json.Marshal(y)
				if err != nil {
					return nil, err
				}
				x.Episodes = append(x.Episodes, raw)
			}
		}
	}
	if err != nil {
		log.Printf("TVmaze didn't give the episodes of %s: %v", ask.Title, err) // Sonarr finds them later
	}
	// What the app asked for goes before what TVmaze says.
	var asked map[string]any
	if err := json.Unmarshal(body, &asked); err != nil {
		return nil, err
	}
	maps.Copy(show, asked)
	delete(show, "addOptions")
	l := []any{}
	for _, n := range slices.Sorted(maps.Keys(seasons)) {
		l = append(l, map[string]any{"seasonNumber": n, "monitored": ask.Options.Monitor != "none",
			"statistics": map[string]any{"episodeFileCount": 0, "episodeCount": seasons[n], "totalEpisodeCount": seasons[n], "sizeOnDisk": 0, "percentOfEpisodes": 0}})
	}
	if len(l) > 0 {
		show["seasons"] = l
	}
	if ask.Path == "" {
		name := strings.Map(func(r rune) rune {
			if strings.ContainsRune(`\/:*?"<>|`, r) {
				return -1
			}
			return r
		}, ask.Title)
		show["path"] = strings.TrimRight(ask.Root, "/") + "/" + name
	}
	show["id"], show["added"] = id, now
	show["statistics"] = map[string]any{"seasonCount": len(l), "episodeFileCount": 0, "episodeCount": len(x.Episodes), "totalEpisodeCount": len(x.Episodes), "sizeOnDisk": 0, "percentOfEpisodes": 0}
	if x.Show, err = json.Marshal(show); err != nil {
		return nil, err
	}
	if err := s.soons.change(x.TVDb, &x); err != nil {
		return nil, err
	}
	log.Printf("Sonarr doesn't answer, so Plundarr keeps %s for it (%d episodes)", ask.Title, len(x.Episodes))
	return x.Show, nil
}

// handOver gives Sonarr the shows that were added while it was away.
func (s *Server) handOver(ctx context.Context, e *Engine) error {
	list := s.soons.all()
	if len(list) == 0 {
		return nil
	}
	var have []struct {
		TVDb int `json:"tvdbId"`
	}
	if err := s.arr(ctx, e, "GET", "series", nil, &have); err != nil {
		return err
	}
	for _, x := range list {
		var body map[string]any
		if err := json.Unmarshal(x.Body, &body); err != nil {
			return err
		}
		title := fmt.Sprint(body["title"])
		if !slices.ContainsFunc(have, func(h struct {
			TVDb int `json:"tvdbId"`
		}) bool {
			return h.TVDb == x.TVDb
		}) {
			// Sonarr's own answer has its names and seasons; from the app comes only what someone chose.
			var found []map[string]any
			if err := s.arr(ctx, e, "GET", "series/lookup?term=tvdb%3A"+strconv.Itoa(x.TVDb), nil, &found); err != nil {
				return fmt.Errorf("can't add %s yet: %w", title, err)
			}
			if len(found) > 0 {
				for _, k := range []string{"qualityProfileId", "languageProfileId", "rootFolderPath", "path", "monitored", "monitorNewItems", "seasonFolder", "seriesType", "tags", "addOptions"} {
					if v, ok := body[k]; ok {
						found[0][k] = v
					}
				}
				body = found[0]
			}
			delete(body, "id")
			if err := s.arr(ctx, e, "POST", "series", body, nil); err != nil {
				if c := codeOf(err); c != http.StatusBadRequest && c != http.StatusConflict {
					return fmt.Errorf("can't add %s yet: %w", title, err)
				}
				log.Printf("error: Sonarr doesn't want %s, which was added while it was away: %v", title, err)
			} else {
				log.Printf("Sonarr has %s now, which was added while it was away", title)
			}
		}
		if err := s.soons.change(x.TVDb, nil); err != nil {
			return err
		}
	}
	return nil
}
