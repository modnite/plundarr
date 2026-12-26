package main

import (
	"cmp"
	"context"
	"encoding/json"
	"net/url"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

// parsed is what a name says and what in the library it is about, written as Radarr and Sonarr do.
type parsed struct {
	Movie     *struct{ ID int } `json:"movie"`
	Series    *struct{ ID int } `json:"series"`
	Episodes  []parsedEpisode   `json:"episodes"`
	MovieInfo *parsedInfo       `json:"parsedMovieInfo"`
	ShowInfo  *parsedInfo       `json:"parsedEpisodeInfo"`
	Languages json.RawMessage   `json:"languages"`
	Formats   json.RawMessage   `json:"customFormats"`
	Score     int               `json:"customFormatScore"`
	own       bool
}

type parsedEpisode struct {
	ID     int `json:"id"`
	Season int `json:"seasonNumber"`
}

type parsedInfo struct {
	Quality    foundQuality `json:"quality"`
	FullSeason bool         `json:"fullSeason"`
	Year       int          `json:"year"`
	Season     int          `json:"seasonNumber"`
	Episodes   []int        `json:"episodeNumbers"`
}

// parse reads a name, itself when it is a clear one of something in the library, and otherwise with Radarr or Sonarr.
func (s *Server) parse(ctx context.Context, e *Engine, title string) (p parsed, err error) {
	if env("PLUNDARR_NAMES", "") != "arr" {
		if b := s.bookOf(e.ID); b != nil {
			if p := b.read(title); p != nil {
				s.ledger.own(e.ID, "names read")
				return *p, nil
			}
		}
	}
	err = s.arr(ctx, e, "GET", "parse?title="+url.QueryEscape(title), nil, &p)
	if err == nil && (p.Movie != nil || p.Series != nil && len(p.Episodes) > 0) { // otherwise it is nothing in the library
		s.ledger.left(e.ID, leftName, title, "its name isn't clear")
	}
	return p, err
}

// book finds titles of the library by name. It is made from the copy of Radarr's or Sonarr's lists.
type book struct {
	of      *shelf
	film    bool
	titles  map[string]*booked // nil when two have the same name
	formats []*format
	scores  map[int]map[int]int // of every format, by profile
}

type booked struct {
	id, year, profile int
	name              string // the title itself, not one of its other names
	odd               bool   // Sonarr knows it by other numbers
	language          json.RawMessage
	episodes, scene   map[[2]int]int // by the show's own numbers, and by those releases use
	torn              bool           // which of the two it is depends on who made the release
	own               []string
	seasons           map[int]int                // of every episode
	running           [3]map[int][]parsedEpisode // by the number fansubs give it, by the usual one, and specials
}

type format struct {
	id   int
	name string
	raw  json.RawMessage
	want []formatRule
}

type formatRule struct {
	is               *regexp.Regexp
	negate, required bool
}

type books struct {
	mu   sync.Mutex
	list map[string]*book
}

const bookOld = 20 * time.Minute // a copy that isn't kept up can't be trusted

func (s *Server) bookOf(id string) *book {
	h := s.library.of(id)
	if h == nil || time.Since(h.At) > bookOld {
		return nil
	}
	s.books.mu.Lock()
	defer s.books.mu.Unlock()
	if b := s.books.list[id]; b != nil && b.of == h {
		return b
	}
	b := newBook(h, id == "radarr")
	s.books.list[id] = b
	return b
}

func newBook(h *shelf, film bool) *book {
	b := &book{of: h, film: film, titles: map[string]*booked{}, scores: map[int]map[int]int{}}
	if b.formats = readFormats(h.Formats); b.formats == nil {
		return b // nothing is read without knowing the formats
	}
	var profiles []struct {
		ID    int `json:"id"`
		Items []struct {
			Format int `json:"format"`
			Score  int `json:"score"`
		} `json:"formatItems"`
	}
	json.Unmarshal(h.Profiles, &profiles)
	for _, p := range profiles {
		b.scores[p.ID] = map[int]int{}
		for _, x := range p.Items {
			b.scores[p.ID][x.Format] = x.Score
		}
	}
	for id, raw := range h.Titles {
		var x struct {
			Title    string          `json:"title"`
			Original string          `json:"originalTitle"`
			Year     int             `json:"year"`
			Profile  int             `json:"qualityProfileId"`
			Scene    bool            `json:"useSceneNumbering"`
			Type     string          `json:"seriesType"`
			Language json.RawMessage `json:"originalLanguage"`
			Others   []struct {
				Title  string `json:"title"`
				Season *int   `json:"seasonNumber"`
				Scene  *int   `json:"sceneSeasonNumber"`
				Origin string `json:"sceneOrigin"`
				About  string `json:"comment"`
			} `json:"alternateTitles"`
		}
		if json.Unmarshal(raw, &x) != nil {
			continue
		}
		t := &booked{id: id, name: plain(x.Title), year: x.Year, profile: x.Profile, odd: !film && x.Type != "standard", language: x.Language, episodes: map[[2]int]int{}, scene: map[[2]int]int{}, seasons: map[int]int{}}
		t.running = [3]map[int][]parsedEpisode{{}, {}, {}}
		if l := h.Episodes[id]; l != nil {
			for _, raw := range l.List {
				var e shelfItem
				if json.Unmarshal(raw, &e) == nil {
					t.episodes[[2]int{e.Season, e.Number}] = e.ID
					if x.Scene && e.SceneIn != nil && e.SceneNo > 0 {
						t.scene[[2]int{*e.SceneIn, e.SceneNo}] = e.ID
					}
					t.seasons[e.ID] = e.Season
					kind := 1
					if e.Season == 0 {
						kind = 2
					}
					t.running[0][e.Scene] = append(t.running[0][e.Scene], parsedEpisode{e.ID, e.Season})
					t.running[kind][e.Running] = append(t.running[kind][e.Running], parsedEpisode{e.ID, e.Season})
				}
			}
		}
		add := func(name string, t *booked) {
			k := plain(name)
			if k == "" {
				return
			}
			if was, ok := b.titles[k]; ok && (was == nil || was.id != t.id) {
				t = nil
			}
			b.titles[k] = t
		}
		add(x.Title, t)
		if film {
			add(x.Original, t)
		}
		for _, o := range x.Others {
			if o.Origin != "" { // some groups do use the show's own numbers
				t.torn = true
			}
			if o.Origin == "tvdb" {
				t.own = append(t.own, strings.FieldsFunc(strings.ToLower(o.About), func(r rune) bool { return strings.ContainsRune(" /,;|", r) })...)
			}
			if o.Season != nil && *o.Season > 0 || o.Scene != nil && *o.Scene > 0 {
				other := *t // a name for one season only
				other.odd = plain(o.Title) != t.name
				add(o.Title, &other)
				continue
			}
			add(o.Title, t)
		}
	}
	return b
}

// Names that are left to Radarr and Sonarr, as what they make of them is hard to say in advance.
var (
	oddName = re(`(?:^|[^a-z0-9])ml[-_. ]german|(?:^|[^a-z0-9])ts\(|\.\.\.$|-\.\.\.|\[eztv|(?:^|[^a-z0-9])iso(?:$|[^a-z0-9])|english-hindi|french-eng|pt-br|(?:^|[^a-z0-9])v[2-9](?:$|[^a-z0-9])|web\.[\[(-]|web-(?:[-_. ]|\w?$)|-(?:lat|rus|ita|eng|fre|fra|ger|hun|spa|esp|tur|ukr|kor|jap|vie|tel)$|\]\.web\.|web[-_. ]\d[-_. ]|(?:^|[^a-z0-9])(?:480|720|1080|2160)[-_. ]|[a-z0-9]-(?:greek|hindi|english|spanish|danish|dutch|finnish|korean|polish|russian|swedish|turkish|latino|japanese|chinese|norwegian|portuguese|arabic|tamil|telugu)|(?:^|[^a-z0-9])(?:dsnp|nf|amzn|hmax|atvp|hulu|pcok|max|it|cr)[-_. ][hx][-_. ]?26[45]|complete[-_. ].*(?:uhd[-_. ]blu|hd-?dvd)|dvd-r[a-z]|german[-_. ]dl[-_. ](?:ld|(?:true)?french)(?:$|[^a-z0-9])|\[(?:19|20)\d\d\].*(?:18|19|20)\d\d(?:$|[^0-9p])`)
	oddFilm = re(`german.*blu-?ray.*hevc|[-. ]web[-. ]720p|[-_. ][xv][-_. ]the[-_. ]`)
	oddShow = re(`(?:^|[^a-z0-9])bd(?:25|50|66|100)(?:$|[^a-z0-9])|(?:^|[^a-z0-9])s\d{1,2}[-_. ][^e].*\.\.\.$|(?:^|[^a-z0-9])s\d{1,3}[-_. ]?e\d{1,3}[-_. ]\d[kd](?:$|[^a-z0-9])|(?:^|[^a-z0-9])s\d{1,2}(?:e\d)?[-_. ].*part[-_. ]\d`)
	oddLow  = re(`_v\d(?:$|_)`)
)

// Fansub names have their own habits.
var fansub = regexp.MustCompile(`^\s*[\[【]`)

func (b *book) read(title string) *parsed {
	if b.formats == nil || b.film && fansub.MatchString(title) {
		return nil
	}
	r := readRelease(title, b.film)
	if strings.Contains(strings.ToLower(title), "[web]") && r.Quality.Quality.Name == "WEBDL-480p" {
		return nil
	}
	if r.Odd || oddName.MatchString(title) || b.film && oddFilm.MatchString(title) || !b.film && oddShow.MatchString(title) || oddLow.MatchString(title) {
		return nil
	}
	if fansub.MatchString(title) && r.Title != "" && strings.ContainsAny(r.Title[len(r.Title)-1:], "0123456789") {
		return nil
	}
	t := b.titles[plain(r.Title)]
	if m := nameYear.FindStringSubmatchIndex(r.Title); t == nil && !b.film && m != nil && m[2] > 1 && m[3] == len(r.Title) {
		if t = b.titles[plain(r.Title[:m[2]])]; t != nil && t.name != plain(r.Title[:m[2]]) { // "X-Men 97 2024"
			return nil
		}
	}
	if t == nil || t.odd {
		return nil
	}
	i := &parsedInfo{Quality: r.Quality, Year: r.Year, FullSeason: r.Whole, Season: max(0, r.Season), Episodes: r.Episodes}
	p := &parsed{own: true}
	if b.film {
		if r.Year != t.year {
			return nil
		}
		p.MovieInfo, p.Movie = i, &struct{ ID int }{t.id}
	} else {
		if r.Year != 0 && r.Year != t.year {
			return nil
		}
		p.ShowInfo, p.Series = i, &struct{ ID int }{t.id}
		scene := t.scene
		if group := strings.ToLower(r.Group); t.torn && r.Running == 0 {
			if slices.Contains(t.own, group) {
				scene = nil
			} else if !t.same(r) {
				return nil
			}
		}
		for _, n := range r.Episodes {
			id := cmp.Or(scene[[2]int{r.Season, n}], t.episodes[[2]int{r.Season, n}])
			if id == 0 {
				return nil
			}
			p.Episodes = append(p.Episodes, parsedEpisode{id, t.seasons[id]})
		}
		if r.Running > 0 {
			for _, l := range t.running {
				if p.Episodes = l[r.Running]; len(p.Episodes) > 0 {
					break
				}
			}
			if len(p.Episodes) != 1 {
				return nil
			}
		}
		if r.Whole {
			for _, l := range []map[[2]int]int{scene, t.episodes} {
				for k, id := range l {
					if k[0] == r.Season {
						p.Episodes = append(p.Episodes, parsedEpisode{id, t.seasons[id]})
					}
				}
				if len(p.Episodes) > 0 {
					break
				}
			}
			slices.SortFunc(p.Episodes, func(a, b parsedEpisode) int { return cmp.Compare(a.ID, b.ID) })
		}
		if len(p.Episodes) == 0 {
			return nil
		}
	}
	if len(t.language) == 0 {
		return nil
	}
	rest, own := afterTitle(title, r.Title), false
	if p.Languages, own = readLanguages(rest, b.film, t.language); !own && strings.Contains(rest, "_") {
		return nil // an underscore is a letter to some of their words and not to others
	}
	list := []json.RawMessage{}
	for _, f := range b.formats {
		yes := f.fits(title)
		if yes != f.fits("A Title "+rest) { // the title has a word a format looks for
			if !b.film {
				return nil
			}
			yes = !yes
		}
		if yes {
			list = append(list, f.raw)
			p.Score += b.scores[t.profile][f.id]
		}
	}
	p.Formats, _ = json.Marshal(list)
	return p
}

// same says whether a release has the same episodes by either way of counting.
func (t *booked) same(r *released) bool {
	if len(r.Episodes) == 0 {
		return false
	}
	for _, n := range r.Episodes {
		if id := t.scene[[2]int{r.Season, n}]; id != 0 && id != t.episodes[[2]int{r.Season, n}] {
			return false
		}
	}
	return true
}

// readFormats reads the custom formats that go by the name. With any other kind there are none, as the score wouldn't be right.
func readFormats(raw json.RawMessage) []*format {
	var l []struct {
		ID    int    `json:"id"`
		Name  string `json:"name"`
		Rules []struct {
			Kind     string `json:"implementation"`
			Negate   bool   `json:"negate"`
			Required bool   `json:"required"`
			Fields   []struct {
				Name  string          `json:"name"`
				Value json.RawMessage `json:"value"`
			} `json:"fields"`
		} `json:"specifications"`
	}
	if json.Unmarshal(raw, &l) != nil {
		return nil
	}
	out := []*format{}
	for _, x := range l {
		f := &format{id: x.ID, name: x.Name}
		f.raw, _ = json.Marshal(map[string]any{"id": x.ID, "name": x.Name})
		for _, r := range x.Rules {
			if r.Kind != "ReleaseTitleSpecification" {
				return nil
			}
			var text string
			for _, v := range r.Fields {
				if v.Name == "value" {
					json.Unmarshal(v.Value, &text)
				}
			}
			is, err := netRegexp("(?i)" + text)
			if err != nil || text == "" {
				return nil
			}
			f.want = append(f.want, formatRule{is, r.Negate, r.Required})
		}
		out = append(out, f)
	}
	return out
}

// fits says whether a name has a format: every required rule, and at least one of them all.
func (f *format) fits(title string) bool {
	any := false
	for _, r := range f.want {
		yes := r.is.MatchString(title) != r.negate
		if !yes && r.required {
			return false
		}
		any = any || yes
	}
	return any
}
