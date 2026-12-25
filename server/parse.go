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
				return *p, nil
			}
		}
	}
	err = s.arr(ctx, e, "GET", "parse?title="+url.QueryEscape(title), nil, &p)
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
	odd               bool // Sonarr knows it by other numbers
	language          json.RawMessage
	episodes          map[[2]int]int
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
			} `json:"alternateTitles"`
		}
		if json.Unmarshal(raw, &x) != nil {
			continue
		}
		t := &booked{id: id, year: x.Year, profile: x.Profile, odd: x.Scene || !film && x.Type != "standard", language: x.Language, episodes: map[[2]int]int{}}
		if l := h.Episodes[id]; l != nil {
			for _, raw := range l.List {
				var e shelfItem
				if json.Unmarshal(raw, &e) == nil {
					t.episodes[[2]int{e.Season, e.Number}] = e.ID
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
			if o.Season != nil && *o.Season > 0 || o.Scene != nil && *o.Scene > 0 {
				other := *t // a name for one season only
				other.odd = true
				add(o.Title, &other)
				continue
			}
			add(o.Title, t)
		}
	}
	return b
}

// Another language is Radarr's or Sonarr's to judge. They take the title's own when a name says nothing.
var otherLanguage = mark(`fra|italiano|espanol|francese|dutch\w*|french\w*|german\w*|swedish\w*|bgsubs?|\w*subs|nlsubs?|multi\d?|multisubs?|dual|(?:dual|multi)[-_. ]audio|vf[fiq2]?|vostfr|vost|truefrench|subfrench|french|fr|francais|german|ger|deutsch|de|dl|italian|ita|it|spanish|spa|esp|es|castellano|latino|lat|portuguese|dublado|legendado|pt|pt[-_. ]?br|por|russian|rus|ru|ukr|ukrainian|polish|pol|pl|lektor|czech|cz|hungarian|hun|dutch|nl|flemish|swedish|swe|swesub|danish|dan|norwegian|nor|nordic|finnish|fin|icelandic|greek|gr|turkish|tur|hebrew|heb|arabic|ara|hindi|hin|tamil|tam|telugu|tel|bengali|korean|kor|japanese|jpn|jap|jp|chinese|chi|chs|cht|mandarin|cantonese|vietnamese|vie|thai|english|eng|en|romanian|ro|rodubbed|bulgarian|bgaudio|persian|fa|indonesian|ind|catalan|cat|lithuanian|lit|latvian|lav|slovak|sk|croatian|serbian|malayalam|kannada|marathi|urdu|original`)

// clearQuality says whether a name gives its size and its source in the usual words, once each. Old and odd names don't.
func clearQuality(title string) bool {
	if clearDisc.MatchString(title) && !clearCoded.MatchString(title) {
		return false
	}
	sizes, sources := map[string]bool{}, map[string]bool{}
	for _, x := range clearSize.FindAllStringSubmatch(title, -1) {
		sizes[strings.ToLower(x[1])] = true
	}
	for _, x := range clearSource.FindAllStringSubmatch(title, -1) {
		sources[strings.ToLower(notWord.ReplaceAllString(x[1], ""))] = true
	}
	return len(sizes) == 1 && len(sources) == 1 && !clearOdd.MatchString(title)
}

var (
	webDL       = re(`\bweb[-_. ]dl\b`)
	clearSize   = re(`(?:^|[^a-z0-9])((?:480|576|720|1080|2160)p)\b`)
	clearSource = re(`(?:^|[^a-z0-9])(blu-?ray|bdrip|brrip|web[-. ]dl|webdl|webrip|hdtv|web)\b`)
	clearCoded  = mark(`[xh][-_. ]?26[45]|av1`)
	clearDisc   = mark(`avc|hevc|vc-?1|mpeg-?2|blu-?ray`)
	clearOdd    = mark(`web-rip|dvd\w*|hd-?dvd\w*|br|bd|hdtvrip|tvrip|cam\w*|hdcam|ts|hdts|tc|hdtc|telesync|telecine|scr|\w*screener|workprint|r5|pal|ntsc|4k|dsr\w*|pdtv|ds4k|pre|line|3d|iso`)
)

// Fansub names have their own habits.
var fansub = regexp.MustCompile(`^\s*[\[【]`)

func (b *book) read(title string) *parsed {
	if b.formats == nil || fansub.MatchString(title) {
		return nil
	}
	r := readRelease(title, b.film)
	if r.Odd || !clearQuality(title) {
		return nil
	}
	t := b.titles[plain(r.Title)]
	if t == nil || t.odd {
		return nil
	}
	// The title may hold such a word itself, so only what comes after it counts.
	rest := title
	if n := strings.LastIndexAny(r.Title, " "); n >= 0 {
		last := r.Title[n+1:]
		if at := strings.Index(title, last); at >= 0 {
			rest = title[at+len(last):]
		}
	}
	if otherLanguage.MatchString(webDL.ReplaceAllString(rest, " webdl ")) {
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
		for _, n := range r.Episodes {
			id := t.episodes[[2]int{r.Season, n}]
			if id == 0 {
				return nil
			}
			p.Episodes = append(p.Episodes, parsedEpisode{id, r.Season})
		}
		if r.Whole {
			for k, id := range t.episodes {
				if k[0] == r.Season {
					p.Episodes = append(p.Episodes, parsedEpisode{id, k[0]})
				}
			}
			slices.SortFunc(p.Episodes, func(a, b parsedEpisode) int { return cmp.Compare(a.ID, b.ID) })
		}
		if len(p.Episodes) == 0 {
			return nil
		}
	}
	p.Languages = json.RawMessage(`[` + string(t.language) + `]`)
	if len(t.language) == 0 {
		return nil
	}
	list := []json.RawMessage{}
	for _, f := range b.formats {
		if f.fits(title) {
			list = append(list, f.raw)
			p.Score += b.scores[t.profile][f.id]
		}
	}
	p.Formats, _ = json.Marshal(list)
	return p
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
