package main

import (
	"cmp"
	"context"
	"encoding/json"
	"fmt"
	"net/url"
	"regexp"
	"slices"
	"strconv"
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
	var mine *parsed
	if b := s.bookOf(e.ID); b != nil && !(err == nil && p.Movie == nil && p.Series == nil) {
		mine = b.guess(title)
	}
	switch {
	case err != nil:
		if ctx.Err() == nil && codeOf(err) == 0 && mine != nil { // it doesn't answer
			s.ledger.own(e.ID, "names read")
			return *mine, nil
		}
	case p.Movie == nil && len(p.Episodes) == 0: // nothing in the library
	case mine == nil:
		s.ledger.left(e.ID, leftName, title, "Plundarr can't read it")
	default:
		if d := mine.unlike(&p); d != "" {
			s.ledger.left(e.ID, leftName, title, d)
		} else {
			s.ledger.own(e.ID, "names read, checked")
		}
	}
	return p, err
}

// unlike says what matters that two readings of a name don't have in common.
func (p *parsed) unlike(o *parsed) string {
	about := func(p *parsed) (string, string) {
		i, id := p.MovieInfo, 0
		if p.Series != nil {
			i, id = p.ShowInfo, p.Series.ID
		} else if p.Movie != nil {
			id = p.Movie.ID
		}
		var eps []int
		for _, e := range p.Episodes {
			eps = append(eps, e.ID)
		}
		slices.Sort(eps)
		quality := ""
		if i != nil {
			quality = i.Quality.Quality.Name
		}
		return fmt.Sprint(id, eps), quality
	}
	what, quality := about(p)
	what2, quality2 := about(o)
	switch {
	case what != what2:
		return "Plundarr takes it for something else: " + what + ", not " + what2
	case quality != quality2:
		return "Plundarr reads " + quality + ", not " + quality2
	case p.Score != o.Score:
		return fmt.Sprintf("Plundarr gives it %d points, not %d", p.Score, o.Score)
	}
	return ""
}

// book finds titles of the library by name. It is made from the copy of Radarr's or Sonarr's lists.
type book struct {
	of      *shelf
	film    bool
	titles  map[string]*booked    // nil when two have the same name
	dated   map[datedName]*booked // films, also those that share a name
	short   map[datedName]*booked // films without the small words in their names
	formats []*format
	scores  map[int]map[int]int     // of every format, by profile
	made    map[int]json.RawMessage // the language each title was made in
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

type datedName struct {
	name string
	year int
}

type format struct {
	id   int
	name string
	raw  json.RawMessage
	want []formatRule
}

// A rule goes by the name (is) or by a language.
type formatRule struct {
	is               *regexp.Regexp
	language         int
	except           bool // any language but that one
	negate, required bool
}

const languageMade = -2 // the one the title was made in

type books struct {
	mu   sync.Mutex
	list map[string]*book
}

const bookOld = 20 * time.Minute // a copy that isn't kept up can't be trusted

func (s *Server) bookOf(id string) *book {
	h := s.library.of(id)
	if h == nil || time.Since(h.At) > bookOld && !s.away.is(id) {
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
	b := &book{of: h, film: film, titles: map[string]*booked{}, dated: map[datedName]*booked{}, short: map[datedName]*booked{}, scores: map[int]map[int]int{}, made: map[int]json.RawMessage{}}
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
		b.made[id] = x.Language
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
			if film {
				d := datedName{k, t.year}
				if was, ok := b.dated[d]; !ok {
					b.dated[d] = t
				} else if was != nil && was.id != t.id {
					b.dated[d] = nil
				}
			}
			if was, ok := b.titles[k]; ok && (was == nil || was.id != t.id) {
				t = nil
			}
			b.titles[k] = t
		}
		shorten := func(name string) {
			if d := (datedName{fewWords(name), x.Year}); film && d.name != "" && x.Year != 0 {
				if was, ok := b.short[d]; ok && (was == nil || was.id != t.id) {
					b.short[d] = nil
				} else {
					b.short[d] = t
				}
			}
		}
		shorten(x.Title)
		shorten(x.Original)
		for _, o := range x.Others {
			shorten(o.Title)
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

// read reads a name when it's clear what Radarr and Sonarr make of it.
func (b *book) read(title string) *parsed { return b.readAs(title, true) }

// guess reads a name as Plundarr sees it, also when they may see it in another way.
func (b *book) guess(title string) *parsed { return b.readAs(title, false) }

// seasonNumber says whether a name that titleNumber fits has a season and the number of an episode in it: "A Show S2  09".
func (b *book) seasonNumber(m []string) bool {
	t := b.titles[plain(tidyTitle(m[2]))]
	season, _ := strconv.Atoi(m[3] + m[4])
	n, _ := strconv.Atoi(m[5])
	at := [2]int{season, n}
	return t != nil && season > 0 && cmp.Or(t.scene[at], t.episodes[at]) != 0
}

var smallWords = re(`[^a-z0-9]+(?:a|an|the|and|or|of|&)(?:[^a-z0-9]+(?:a|an|the|and|or|of|&))*[^a-z0-9]+`)

// fewWords is a plain name without small words inside it. Radarr passes over those too, so that
// "Willy Wonka the Chocolate Factory" is "Willy Wonka & the Chocolate Factory".
func fewWords(name string) string {
	return plain(smallWords.ReplaceAllString(name, " "))
}

// find looks for the title in the other ways people write one: in two languages, or with its year.
func (b *book) find(name string, r *released) *released {
	knows := func(r *released) bool {
		if b.titles[plain(r.Title)] != nil || b.dated[datedName{plain(r.Title), r.Year}] != nil {
			return true
		}
		bare := titleYear.ReplaceAllString(r.Title, "")
		if t := b.titles[plain(bare)]; bare != "" && t != nil {
			if y, _ := strconv.Atoi(strings.Trim(r.Title[len(bare):], " ()[]")); y != 0 {
				r.Title, r.Year = bare, y
			}
			return true
		}
		return false
	}
	if m := titleNumber.FindStringSubmatch(name); m != nil && !b.film && len(r.Episodes) == 0 && (!r.Whole || b.seasonNumber(m)) {
		r := *r
		r.Whole = false // "S2  09" is one episode, not all of season 2
		x := r
		x.Title, x.Season, x.Running = tidyTitle(m[2]), -1, 0
		if n, _ := strconv.Atoi(m[5]); n > 0 && (n < 1900 || n > 2100) && knows(&x) {
			if x.Running = n; m[3]+m[4] != "" {
				x.Season, _ = strconv.Atoi(m[3] + m[4])
				x.Running, x.Episodes = 0, []int{n}
			}
			x.Group = cmp.Or(m[1], x.Group)
			return &x
		}
	}
	if knows(r) {
		return r
	}
	end := len(name) // where the title stops
	for _, is := range []*regexp.Regexp{nameYear, titleSeason} {
		if m := is.FindStringIndex(name); m != nil && m[0] > 0 {
			end = min(end, m[0])
		}
	}
	whole := func(x *released) *released { // what it is made of stands elsewhere in the name
		x.Quality, x.Source, x.Group = r.Quality, r.Source, cmp.Or(x.Group, r.Group)
		return x
	}
	for at := end; at > 0; { // the last of the names is mostly the English one
		if at = strings.LastIndexAny(name[:at], "/|("); at < 0 {
			break
		}
		if x := readRelease(strings.ReplaceAll(strings.TrimSpace(name[at+1:]), "/", "-"), b.film); knows(x) {
			return whole(x)
		}
		x := readRelease(strings.TrimSpace(name[:at])+" "+strings.ReplaceAll(name[end:], "/", "-"), b.film)
		if knows(x) {
			return whole(x)
		}
	}
	if tag := nameTag.FindStringIndex(name); tag != nil && tag[0] == 0 {
		if x := readRelease(strings.TrimLeft(name[tag[1]:], " ._-"), b.film); knows(x) {
			x.Group = strings.Trim(name[:tag[1]], "[]-_. ")
			return x
		}
	}
	return r
}

var (
	titleYear   = regexp.MustCompile(`[-_. ]*[\[(]?(?:19|20)\d\d[\])]?$`)
	titleNumber = re(`^(?:\[([^\]]*)\][-_. ]*)?(.+?)(?:[-_. ]+(?:s(\d{1,2})|(\d)(?:st|nd|rd|th)[-_. ]season))?[-_. ]+(\d{2,4})(?:v\d)?(?:[-_. ]+end)?(?:[-_. ]*[\[(].*|\.[a-z0-9]{2,4})?$`)
	titleSeason = re(`[-_. (\[,]s\d{1,3}[-_. ]?(?:e\d|[-_. \])]|$)|[-_. (\[]season[-_. ]\d`)
)

func (b *book) readAs(title string, sure bool) *parsed {
	if b.formats == nil || sure && b.film && fansub.MatchString(title) {
		return nil
	}
	r := readRelease(title, b.film)
	if !sure {
		r = b.find(title, r)
	}
	if sure && strings.Contains(strings.ToLower(title), "[web]") && r.Quality.Quality.Name == "WEBDL-480p" {
		return nil
	}
	if sure && (r.Odd || oddName.MatchString(title) || b.film && oddFilm.MatchString(title) || !b.film && oddShow.MatchString(title) || oddLow.MatchString(title)) {
		return nil
	}
	if sure && fansub.MatchString(title) && r.Title != "" && strings.ContainsAny(r.Title[len(r.Title)-1:], "0123456789") {
		return nil
	}
	if m := titleNumber.FindStringSubmatch(title); sure && !b.film && r.Whole && m != nil && b.seasonNumber(m) {
		return nil
	}
	t := b.titles[plain(r.Title)]
	if t == nil && !sure { // two films with one name: Radarr has the last word on those
		t = b.dated[datedName{plain(r.Title), r.Year}]
	}
	if _, twins := b.titles[plain(r.Title)]; t == nil && b.film && !twins && r.Year != 0 {
		t = b.short[datedName{fewWords(r.Title), r.Year}]
	}
	if m := nameYear.FindStringSubmatchIndex(r.Title); t == nil && !b.film && m != nil && m[2] > 1 && m[3] == len(r.Title) {
		if t = b.titles[plain(r.Title[:m[2]])]; t != nil && t.name != plain(r.Title[:m[2]]) { // "X-Men 97 2024"
			return nil
		}
	}
	if t == nil || sure && t.odd {
		return nil
	}
	i := &parsedInfo{Quality: r.Quality, Year: r.Year, FullSeason: r.Whole, Season: max(0, r.Season), Episodes: r.Episodes}
	p := &parsed{own: true}
	if b.film {
		if d := r.Year - t.year; d != 0 && (sure || r.Year != 0 && d != 1 && d != -1) {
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
			} else if sure && !t.same(r) {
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
				if p.Episodes = l[r.Running]; len(p.Episodes) == 1 || sure && len(p.Episodes) > 0 {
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
	if p.Languages, own = readLanguages(rest, b.film, t.language); sure && !own && strings.Contains(rest, "_") {
		return nil // an underscore is a letter to some of their words and not to others
	}
	list := []json.RawMessage{}
	for _, f := range b.formats {
		yes := f.fits(title, p.Languages, t.language)
		if yes != f.fits("A Title "+rest, p.Languages, t.language) { // the title has a word a format looks for
			if sure && !b.film {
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

// readFormats reads the custom formats that go by the name or the language. With any other kind there are none, as the score wouldn't be right.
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
			if r.Kind == "LanguageSpecification" {
				rule, known := formatRule{negate: r.Negate, required: r.Required}, false
				for _, v := range r.Fields {
					switch v.Name {
					case "value":
						known = json.Unmarshal(v.Value, &rule.language) == nil
					case "exceptLanguage":
						json.Unmarshal(v.Value, &rule.except)
					}
				}
				if !known || rule.language == -1 {
					return nil
				}
				f.want = append(f.want, rule)
				continue
			}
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
			f.want = append(f.want, formatRule{is: is, negate: r.Negate, required: r.Required})
		}
		out = append(out, f)
	}
	return out
}

// fits says whether a release has a format. The rules about the name and those about the language each have to agree: every
// required one, and at least one of them all.
func (f *format) fits(title string, languages, made json.RawMessage) bool {
	type language struct {
		ID int `json:"id"`
	}
	var has []language
	var own language
	if f.byLanguage() {
		json.Unmarshal(languages, &has)
		json.Unmarshal(made, &own)
	}
	var asked, met [2]bool
	for _, r := range f.want {
		kind, yes := 0, false
		if r.is != nil {
			yes = r.is.MatchString(title)
		} else {
			kind = 1
			want := r.language
			if want == languageMade {
				want = own.ID
			}
			yes = slices.ContainsFunc(has, func(l language) bool { return (l.ID == want) != r.except })
		}
		if yes = yes != r.negate; !yes && r.required {
			return false
		}
		asked[kind], met[kind] = true, met[kind] || yes
	}
	return asked == met && asked != [2]bool{}
}

func (f *format) byLanguage() bool {
	return slices.ContainsFunc(f.want, func(r formatRule) bool { return r.is == nil })
}

func (f *format) byName() bool {
	return slices.ContainsFunc(f.want, func(r formatRule) bool { return r.is != nil })
}
