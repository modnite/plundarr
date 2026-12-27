package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/url"
	"os"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

type mediaRules struct {
	Script  bool   `json:"useScriptImport"`
	Rights  bool   `json:"setPermissionsLinux"`
	Dates   string `json:"fileDate"`
	Links   bool   `json:"copyUsingHardlinks"`
	Bin     string `json:"recycleBin"`
	Unwatch bool   `json:"autoUnmonitorPreviouslyDownloadedMovies"`
	Drop    bool   `json:"autoUnmonitorPreviouslyDownloadedEpisodes"`
	Extra   bool   `json:"importExtraFiles"`
	Endings string `json:"extraFileExtensions"`
	Titles  string `json:"episodeTitleRequired"`
}

// placing is one video on its way into the library.
type placing struct {
	video, to string
	name      string // of the release, as Radarr or Sonarr keep it
	look      importable
	old       *oldFile
	quality   string // the way it is written in a file's name
	done      bool
	own       bool // Plundarr looked inside itself
}

type shelfEpisode struct {
	ID     int    `json:"id"`
	Title  string `json:"title"`
	Season int    `json:"seasonNumber"`
	Number int    `json:"episodeNumber"`
	Have   bool   `json:"hasFile"`
	File   int    `json:"episodeFileId"`
	Air    string `json:"airDate"`
}

// shelve brings finished videos into the library, with the names Radarr or Sonarr would give them, and tells them. Anything out
// of the ordinary is an error before anything has moved, and then they do it. A torrent that is one file has no dir.
func (s *Server) shelve(ctx context.Context, x Sent, dir string, videos []string) error {
	e := s.engine(x.Engine)
	var n naming
	var how mediaRules
	var hands struct {
		Import bool `json:"enableCompletedDownloadHandling"`
	}
	if err := errors.Join(s.know(ctx, e, "config/downloadclient", &hands), s.know(ctx, e, "config/naming", &n), s.know(ctx, e, "config/mediamanagement", &how)); err != nil {
		return err
	}
	if !hands.Import {
		return errors.New("finished downloads aren't imported")
	}
	if how.Script || how.Rights || how.Dates != "none" {
		return errors.New("its settings ask for more than moving the file")
	}
	if x.Torrent && !how.Links {
		return errors.New("its settings ask for a copy")
	}
	if x.Group == nil && len(videos) != 1 {
		return fmt.Errorf("it holds %d videos", len(videos))
	}

	var l []*placing
	var root string
	verdict := func(error) {}
	for own := true; ; own = false {
		var err error
		l, err = s.examine(ctx, e, x, dir, videos, own)
		if !own {
			verdict(err)
		}
		if err != nil {
			return err
		}
		if x.Movie != 0 {
			root, err = s.nameFilm(ctx, e, &n, x, l[0])
		} else {
			root, err = s.nameEpisodes(ctx, e, &n, x, l, how.Titles == "never")
		}
		if err == nil && !(l[0].own && slices.ContainsFunc(l, func(p *placing) bool { return p.old != nil })) {
			break
		}
		if err == nil && s.away.is(e.ID) { // nobody else can say whether it is better
			if why, err := s.improve(ctx, e, x, l); err != nil || why != "" {
				return cmp.Or(err, errors.New(why))
			}
			break
		}
		if !own || !l[0].own {
			return err
		}
		// Whether it is better than what is there is for Radarr or Sonarr to say, and Plundarr sees if it would say the same.
		if why, bad := s.improve(ctx, e, x, l); err == nil && bad == nil {
			verdict = func(theirs error) { s.checkVerdict(e, x, why, theirs) }
		}
	}
	return s.settleIn(ctx, e, x, l, root, dir, &how)
}

// settleIn puts files that have their names in the library, and tells everyone.
func (s *Server) settleIn(ctx context.Context, e *Engine, x Sent, l []*placing, root, dir string, how *mediaRules) error {
	client := "SABnzbd"
	if x.Torrent {
		client = "qBittorrent"
	}
	rescan, files, id := "RescanSeries", "episodefile?seriesId=", x.Series
	if x.Movie != 0 {
		rescan, files, id = "RescanMovie", "moviefile?movieId=", x.Movie
	}
	if _, err := os.Stat(root); err != nil { // the disk may be gone, so it isn't made
		return errors.New("Plundarr can't reach the library's folder")
	}
	for _, p := range l {
		if p.old != nil {
			if how.Bin != "" || how.Unwatch || how.Drop {
				return errors.New("its settings ask for more than replacing the file")
			}
			if err := p.old.alone(p.to); err != nil && !(errors.Is(err, errOldSubs) && s.away.is(e.ID)) {
				return err
			}
			if x.Torrent && s.watched(ctx, p.old.Path) { // Radarr and Sonarr can't see it, so it can wait
				return errWatched
			}
		}
		if _, err := os.Lstat(p.to); err == nil && (p.old == nil || p.old.Path != p.to) {
			return errors.New("there is a file with that name already")
		}
	}

	var subs []*subtitle
	if how.Extra && dir != "" {
		var err error
		if subs, err = subtitles(dir, how.Endings, l); err != nil {
			return err
		}
	}

	moved := 0
	for _, p := range l {
		err := s.place(ctx, e, p, x.Torrent)
		if err != nil && moved == 0 && !p.done {
			return err
		}
		if err != nil {
			log.Printf("error: %s: %v", path.Base(p.video), err)
			continue
		}
		// From here on it is in the library, so nothing may go back to Radarr or Sonarr any more.
		moved++
		if p.done { // they were first with this one
			continue
		}
		s.mendSaved(p.to)
		bring(subs, p, x.Torrent)
		if p.old != nil && s.away.is(e.ID) { // Radarr and Sonarr see to these themselves
			alongside(p.old.Path, p.to)
		}
		var events []Event
		about := map[string]string{"importedPath": p.to, "droppedPath": p.video, "downloadClient": client, "downloadClientName": client, "indexer": x.Indexer, "releaseGroup": p.look.Group}
		for _, ep := range p.look.Episodes {
			one := x
			one.Episode, one.Group = ep.ID, nil
			events = append(events, one.event("downloadFolderImported", about))
		}
		if x.Movie != 0 {
			events = []Event{x.event("downloadFolderImported", about)}
		}
		for i := range events {
			// Into a new one: reading over the old one would spoil the text that the download itself still uses.
			var q foundQuality
			json.Unmarshal(p.look.Quality, &q)
			events[i].Quality = q
			events[i].Languages = p.look.Languages
		}
		s.store.Change(func(d *data) { d.note(events...) })
		if at, err := os.Stat(p.to); err == nil {
			s.register.add(e.ID, max(x.Movie, x.Series), x.Season, p, at.Size())
		}
		if p.old != nil && p.old.Path == p.to {
			s.toldJellyfin(ctx, s.jellyKey(), p.to, "Modified")
			continue
		}
		if p.old != nil {
			s.toldJellyfin(ctx, s.jellyKey(), p.old.Path, "Deleted")
		}
		s.toldJellyfin(ctx, s.jellyKey(), p.to, "Created")
	}
	placed := time.Now()
	mine := s.takenOf(e, x, l)
	if err := s.enlist(ctx, e, rescan, files, id, x, l); err != nil && s.gone(ctx, e, err) {
		if err := s.takeAlone(e, x, l); err != nil {
			log.Printf("error: can't put %s in the copy of %s's lists: %v", x.Title, e.Name, err)
		}
	} else if err != nil {
		log.Printf("error: %s hasn't taken in %s yet: %v", e.Name, x.Title, err)
	} else if err := s.copyOne(ctx, e, id, true); err != nil {
		log.Printf("can't renew %s in the copy of %s's lists: %v", x.Title, e.Name, err)
	} else {
		s.checkTaken(ctx, e, &mine)
	}
	if t := time.Since(placed); t > 3*time.Second {
		log.Printf("%s took %.1f s to take in %s", e.Name, t.Seconds(), x.Title)
	}
	if moved < len(l) {
		return fmt.Errorf("%d of %d files are left", len(l)-moved, len(l))
	}
	return nil
}

// examine looks at the files, itself when it can be certain, and otherwise by asking Radarr or Sonarr what they make of them.
func (s *Server) examine(ctx context.Context, e *Engine, x Sent, dir string, videos []string, own bool) ([]*placing, error) {
	var seen []importable
	reason := ""
	if own {
		if err := s.copyOne(ctx, e, max(x.Movie, x.Series), false); err != nil {
			log.Printf("can't add %s to the copy of %s's lists: %v", x.Title, e.Name, err)
		}
	}
	b := s.bookOf(e.ID)
	if own = own && b != nil && env("PLUNDARR_NAMES", "") != "arr"; own {
		for _, video := range videos {
			i, why := b.look(x, video, x.Group != nil && len(videos) > 1)
			if i == nil {
				log.Printf("%s looks inside %s: %s", e.Name, x.Title, why)
				reason, own = why, false
				break
			}
			seen = append(seen, *i)
		}
	}
	if !own {
		seen = nil
		q := url.Values{"folder": {cmp.Or(dir, videos[0])}, "filterExistingFiles": {"true"}}
		if err := s.arr(ctx, e, "GET", "manualimport?"+q.Encode(), nil, &seen); err != nil {
			if b == nil || !s.gone(ctx, e, err) {
				return nil, err
			}
			for _, video := range videos {
				i, why := b.judge(x, video, x.Group != nil && len(videos) > 1, false)
				if i == nil {
					return nil, errors.New(why)
				}
				seen = append(seen, *i)
			}
			own, reason = true, ""
		}
		if reason != "" {
			s.checkLook(e, b, x, videos, seen, reason)
		}
	}
	// The release's name has to go along, as it decides the score. They only take one with a group in it.
	type toldInfo struct {
		Group   string `json:"releaseGroup"`
		Edition string `json:"edition"`
		Whole   bool   `json:"fullSeason"`
	}
	var told struct {
		Movie   toldInfo        `json:"parsedMovieInfo"`
		Episode toldInfo        `json:"parsedEpisodeInfo"`
		Formats json.RawMessage `json:"customFormats"`
	}
	if own {
		p, r := b.guess(x.Title), readRelease(x.Title, b.film)
		told.Formats, told.Episode.Whole, told.Episode.Group = p.Formats, r.Whole, r.Group
		if b.film {
			told.Movie.Edition, _ = editionOf(x.Title)
		}
	} else if err := s.arr(ctx, e, "GET", "parse?title="+url.QueryEscape(x.Title), nil, &told); err != nil {
		return nil, err
	}
	group := told.Movie.Group + told.Episode.Group
	kept := group != "" && sceneName(x.Title)
	pack := told.Episode.Whole || len(videos) > 1
	if !kept && !pack && string(told.Formats) != "[]" {
		return nil, errors.New("its name wouldn't be kept")
	}
	var l []*placing
	for _, video := range videos {
		n := slices.IndexFunc(seen, func(i importable) bool { return i.Path == video })
		if n < 0 {
			return nil, errors.New("it doesn't see " + path.Base(video))
		}
		p := &placing{video: video, look: seen[n], name: x.Title, own: own}
		if len(p.look.Rejections) > 0 {
			return nil, errors.New(p.look.Rejections[0].Reason)
		}
		if pack { // a season's name says nothing about one episode, so then it is the file's own
			p.name = strings.TrimSuffix(path.Base(video), path.Ext(video))
			if p.look.Group == "" || !sceneName(p.name) {
				if p.name = ""; len(p.look.Formats) > 0 {
					return nil, errors.New("the name of a file wouldn't be kept")
				}
			}
		}
		var quality struct {
			Quality struct {
				ID   int
				Name string
			} `json:"quality"`
		}
		if json.Unmarshal(p.look.Quality, &quality) != nil || quality.Quality.Name == "" || quality.Quality.Name == "Unknown" {
			return nil, errors.New("its quality isn't clear")
		}
		if x.Torrent && quality.Quality.ID != x.Quality.Quality.ID { // its files can have other names than the release
			return nil, errors.New("the files say another quality than the release")
		}
		p.quality = qualityText(p.look.Quality)
		p.look.Edition = told.Movie.Edition
		if told.Episode.Whole {
			p.look.Kind = "seasonPack"
		}
		if x.Torrent && !pack {
			p.look.Group = cmp.Or(group, p.look.Group)
		}
		l = append(l, p)
	}
	return l, nil
}

// checkLook compares what Plundarr would have made of files it wasn't certain of with what Radarr or Sonarr make of them.
func (s *Server) checkLook(e *Engine, b *book, x Sent, videos []string, seen []importable, reason string) {
	for _, video := range videos {
		n := slices.IndexFunc(seen, func(i importable) bool { return i.Path == video })
		if n < 0 {
			continue
		}
		mine, why := b.judge(x, video, x.Group != nil && len(videos) > 1, false)
		if mine != nil {
			why = mine.unlike(&seen[n])
		}
		if why != "" {
			s.ledger.left(e.ID, leftLook, x.Title, reason+"; "+why)
			return
		}
	}
	s.ledger.own(e.ID, "files looked at, checked")
}

// unlike says what matters that two judgements of a file don't have in common.
func (i *importable) unlike(o *importable) string {
	about := func(i *importable) (string, string, string) {
		var q foundQuality
		json.Unmarshal(i.Quality, &q)
		var ids, formats []int
		if i.Movie != nil {
			ids = append(ids, i.Movie.ID)
		}
		for _, ep := range i.Episodes {
			ids = append(ids, ep.ID)
		}
		for _, raw := range i.Formats {
			var f struct{ ID int }
			json.Unmarshal(raw, &f)
			formats = append(formats, f.ID)
		}
		slices.Sort(ids)
		slices.Sort(formats)
		return fmt.Sprint(ids), q.Quality.Name, fmt.Sprint(formats)
	}
	what, quality, formats := about(i)
	what2, quality2, formats2 := about(o)
	switch {
	case what != what2:
		return "Plundarr takes it for something else"
	case quality != quality2:
		return "Plundarr says " + cmp.Or(quality, "nothing") + ", not " + cmp.Or(quality2, "nothing")
	case formats != formats2:
		return "Plundarr sees other formats in it"
	}
	return ""
}

// sceneName says whether Radarr and Sonarr keep a name with the file.
func sceneName(name string) bool { return !strings.Contains(name, " ") && strings.Contains(name, ".") }

var properTail = regexp.MustCompile(` v\d+( REAL)?$`)

var versionTail = regexp.MustCompile(` v\d+( REAL)?$| REAL$`)

// proper is how a corrected release is written: anime has a number.
func (p *placing) proper(anime bool) string {
	if anime {
		return p.quality
	}
	return properTail.ReplaceAllString(p.quality, " Proper$1")
}

// film is the name of a film's file, without its ending.
func (n *naming) film(title string, year int, p *placing) (string, bool) {
	return n.fill(n.Movie, map[string]string{"quality full": p.proper(false), "quality title": versionTail.ReplaceAllString(p.quality, ""), "movie title": title, "release year": strconv.Itoa(year)})
}

// shelfNamed is what a show's files are named by.
type shelfNamed struct {
	Title   string `json:"title"`
	Path    string `json:"path"`
	Type    string `json:"seriesType"`
	Folders bool   `json:"seasonFolder"`
}

var errName = errors.New("the name has something in it that Plundarr doesn't know")

// episodes is the name of a file with these episodes, in its folder and without its ending.
func (n *naming) episodes(show *shelfNamed, eps []shelfEpisode, p *placing) (string, error) {
	about := map[string]string{"quality full": p.proper(show.Type == "anime"), "quality title": versionTail.ReplaceAllString(p.quality, ""), "series title": show.Title,
		"episode title": episodeTitles(eps), "season": strconv.Itoa(eps[0].Season), "episode": strconv.Itoa(eps[0].Number)}
	format, folder := n.Standard, ""
	switch show.Type {
	case "anime":
		format = n.Anime
	case "daily":
		format, about["air-date"], about["air date"] = n.Daily, eps[0].Air, strings.ReplaceAll(eps[0].Air, "-", " ")
	}
	ok := true
	if len(eps) > 1 {
		if format, ok = n.several(format, eps); !ok {
			return "", errors.New("Plundarr doesn't know how it names several episodes")
		}
	}
	name, ok := n.fill(format, about)
	if ok && show.Folders {
		if folder, ok = n.fill(n.SeasonFolder, about); eps[0].Season == 0 {
			folder, ok = n.fill(n.Specials, about)
		}
	}
	if !ok {
		return "", errName
	}
	return path.Join(folder, name), nil
}

func (s *Server) nameFilm(ctx context.Context, e *Engine, n *naming, x Sent, p *placing) (root string, err error) {
	var m struct {
		Title string           `json:"title"`
		Year  int              `json:"year"`
		Path  string           `json:"path"`
		Have  bool             `json:"hasFile"`
		File  struct{ ID int } `json:"movieFile"`
	}
	if err := s.know(ctx, e, "movie/"+strconv.Itoa(x.Movie), &m); err != nil {
		return "", err
	}
	if m.Have {
		if p.old, err = s.oldFile(ctx, e, "moviefile", m.File.ID, nil); err != nil {
			return "", err
		}
	}
	if !n.Rename || p.look.Movie == nil || p.look.Movie.ID != x.Movie || m.Path == "" {
		return "", errors.New("it holds something else, or files keep their own names")
	}
	name, ok := n.film(m.Title, m.Year, p)
	if !ok {
		return "", errors.New("the name has something in it that Plundarr doesn't know")
	}
	p.to = path.Join(m.Path, name+strings.ToLower(path.Ext(p.video)))
	return path.Dir(path.Clean(m.Path)), nil
}

func (s *Server) nameEpisodes(ctx context.Context, e *Engine, n *naming, x Sent, l []*placing, untitled bool) (root string, err error) {
	var all []shelfEpisode
	var show shelfNamed
	if err := errors.Join(s.know(ctx, e, "episode?seriesId="+strconv.Itoa(x.Series), &all), s.know(ctx, e, "series/"+strconv.Itoa(x.Series), &show)); err != nil {
		return "", err
	}
	if !n.RenameShows || show.Path == "" || show.Type == "daily" {
		return "", errors.New("it is a daily show, or files keep their own names")
	}
	taken, wanted := map[int]bool{}, x.episodes()
	names := map[string]bool{}
	for _, p := range l {
		var eps []shelfEpisode
		for _, i := range p.look.Episodes {
			n := slices.IndexFunc(all, func(a shelfEpisode) bool { return a.ID == i.ID })
			if n < 0 || taken[i.ID] || !slices.Contains(wanted, i.ID) {
				return "", errors.New("it holds something else than its name says")
			}
			taken[i.ID] = true
			eps = append(eps, all[n])
		}
		if len(eps) == 0 {
			return "", errors.New("it holds something else than its name says")
		}
		slices.SortFunc(eps, func(a, b shelfEpisode) int { return cmp.Compare(a.Number, b.Number) })
		for _, ep := range eps {
			if ep.Season != x.Season {
				return "", errors.New("it holds more seasons")
			}
			if ep.Title == "" || strings.EqualFold(ep.Title, "TBA") && !untitled { // Sonarr calls it TBA then, and nameLate puts it right
				return "", errors.New("the episode has no title yet")
			}
			if ep.Have && (p.old == nil || p.old.ID != ep.File) {
				if p.old != nil {
					return "", errors.New("it takes the place of more files")
				}
				if p.old, err = s.oldFile(ctx, e, "episodefile", ep.File, func(id int) bool {
					return slices.ContainsFunc(eps, func(a shelfEpisode) bool { return a.ID == id })
				}, all...); err != nil {
					return "", err
				}
			}
		}
		name, err := n.episodes(&show, eps, p)
		if err != nil {
			return "", err
		}
		if p.to = path.Join(show.Path, name+strings.ToLower(path.Ext(p.video))); names[p.to] {
			return "", errors.New("two files would get the same name")
		}
		names[p.to] = true
	}
	if len(taken) < len(wanted) {
		return "", fmt.Errorf("it misses %d episodes", len(wanted)-len(taken))
	}
	return path.Dir(path.Clean(show.Path)), nil
}

var partTail = regexp.MustCompile(`(?i):?\s?(?:\(\d+\)|(?:part|pt\.?)\s?\d+)$`)

// episodeTitles is the title of a file. Parts of one story are written once.
func episodeTitles(eps []shelfEpisode) string {
	if len(eps) == 1 {
		return strings.TrimLeft(strings.TrimRight(eps[0].Title, " .?"), ".")
	}
	var l []string
	for _, e := range eps {
		if t := partTail.ReplaceAllString(strings.TrimRight(e.Title, " .?"), ""); !slices.Contains(l, t) {
			l = append(l, t)
		}
	}
	return strings.Join(l, " + ")
}

var episodeToken = regexp.MustCompile(`(?i)(E)\{episode(:0+)?\}`)

// several writes the numbers of a file with more episodes into a format.
func (n *naming) several(format string, eps []shelfEpisode) (string, bool) {
	m := episodeToken.FindStringSubmatchIndex(format)
	if m == nil {
		return "", false
	}
	width := 1
	if m[4] >= 0 {
		width = m[5] - m[4] - 1
	}
	letter := format[m[2]:m[3]]
	num := func(e shelfEpisode) string { return fmt.Sprintf("%0*d", width, e.Number) }
	last := eps[len(eps)-1]
	out := letter + num(eps[0])
	switch n.Several {
	case 0, 2, 3:
		for _, e := range eps[1:] {
			out += map[int]string{0: "-", 2: letter, 3: "-" + letter}[n.Several] + num(e)
		}
	case 4:
		out += "-" + num(last)
	case 5:
		out += "-" + letter + num(last)
	default:
		return "", false
	}
	if n.Several > 3 && last.Number-eps[0].Number != len(eps)-1 { // a range with a hole in it
		return "", false
	}
	return format[:m[0]] + out + format[m[1]:], true
}

// place moves one video. It is done already when Radarr or Sonarr took it a moment earlier.
func (s *Server) place(ctx context.Context, e *Engine, p *placing, stays bool) error {
	for _, d := range []string{path.Dir(path.Dir(p.to)), path.Dir(p.to)} { // a season's folder is in the show's
		if err := os.Mkdir(d, 0o775); err == nil {
			os.Chmod(d, 0o775) // whatever the system would rather have
		} else if !errors.Is(err, os.ErrExist) {
			return errors.New("Plundarr can't write in the library's folder")
		}
	}
	var err error
	switch {
	case p.old != nil:
		err = s.replace(ctx, e, p.old, p.video, p.to, stays)
	case stays:
		if os.Link(p.video, p.to) != nil {
			err = errors.New("the library can't have the same file as qBittorrent")
		}
	default:
		if os.Rename(p.video, p.to) != nil {
			err = errors.New("the file can't be moved in one go")
		}
	}
	if err != nil {
		_, gone := os.Lstat(p.video)
		if _, there := os.Lstat(p.to); there == nil && errors.Is(gone, os.ErrNotExist) {
			p.done = true
			return nil
		}
	}
	return err
}

// enlist has Radarr or Sonarr take the files into its list, and adds what it can't tell from the new names.
func (s *Server) enlist(ctx context.Context, e *Engine, rescan, files string, id int, x Sent, l []*placing) error {
	key := "movieId"
	if x.Movie == 0 {
		key = "seriesId"
	}
	if err := s.arr(ctx, e, "POST", "command", map[string]any{"name": rescan, key: id}, nil); err != nil {
		return err
	}
	kind, _, _ := strings.Cut(files, "?")
	left := map[string]*placing{}
	for _, p := range l {
		if _, err := os.Lstat(p.to); err == nil && !p.done {
			left[p.to] = p
		}
	}
	var ids []int
	for end := time.Now().Add(time.Minute); len(left) > 0 && time.Now().Before(end); time.Sleep(300 * time.Millisecond) {
		var have []map[string]json.RawMessage
		if s.arr(ctx, e, "GET", files+strconv.Itoa(id), nil, &have) != nil {
			continue
		}
		var told []map[string]json.RawMessage
		for _, f := range have {
			var at string
			var n int
			json.Unmarshal(f["path"], &at)
			p := left[at]
			if p == nil {
				continue
			}
			json.Unmarshal(f["id"], &n)
			f["quality"], f["languages"] = p.look.Quality, p.look.Languages
			if p.name != "" {
				f["sceneName"], _ = json.Marshal(p.name)
			}
			f["releaseGroup"], _ = json.Marshal(p.look.Group)
			if x.Movie != 0 {
				f["edition"], _ = json.Marshal(p.look.Edition)
			} else if p.look.Kind != "" {
				f["releaseType"], _ = json.Marshal(p.look.Kind)
			}
			var size int64
			json.Unmarshal(f["size"], &size)
			s.register.known(e.ID, at, size)
			told = append(told, f)
			delete(left, at)
			ids = append(ids, n)
		}
		if err := s.tell(ctx, e, kind, told); err != nil {
			return err
		}
		if len(left) == 0 {
			break
		}
	}
	if len(ids) > 0 {
		if err := s.sameName(ctx, e, key, id, ids, x); err != nil {
			return err
		}
	}
	if len(left) > 0 {
		return fmt.Errorf("it didn't find %d files", len(left))
	}
	return nil
}

// tell changes what Radarr or Sonarr know about files. All at once is quicker, and only then Sonarr takes in the kind of release.
func (s *Server) tell(ctx context.Context, e *Engine, kind string, l []map[string]json.RawMessage) error {
	if len(l) == 0 || kind == "episodefile" && s.arr(ctx, e, "PUT", kind+"/bulk", l, nil) == nil {
		return nil
	}
	for _, f := range l {
		if err := s.arr(ctx, e, "PUT", kind+"/"+string(f["id"]), f, nil); err != nil {
			return err
		}
	}
	return nil
}

// sameName asks Radarr or Sonarr whether they would have named the files differently, and has them do it if so.
func (s *Server) sameName(ctx context.Context, e *Engine, key string, id int, files []int, x Sent) error {
	p := "rename?movieId=" + strconv.Itoa(id)
	if x.Movie == 0 {
		p = fmt.Sprintf("rename?seriesId=%d&seasonNumber=%d", id, x.Season)
	}
	var l []struct {
		Movie   int    `json:"movieFileId"`
		Episode int    `json:"episodeFileId"`
		Old     string `json:"existingPath"`
		New     string `json:"newPath"`
	}
	if err := s.arr(ctx, e, "GET", p, nil, &l); err != nil {
		return err
	}
	var wrong []int
	for _, r := range l {
		if n := max(r.Movie, r.Episode); slices.Contains(files, n) {
			log.Printf("error: %s names %q %q", e.Name, r.Old, r.New)
			wrong = append(wrong, n)
		}
	}
	if wrong == nil {
		return nil
	}
	return s.arr(ctx, e, "POST", "command", map[string]any{"name": "RenameFiles", key: id, "files": wrong}, nil)
}
