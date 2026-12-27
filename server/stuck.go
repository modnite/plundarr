package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/url"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Radarr and Sonarr stop at a finished download when anything about it is unclear, and wait for someone to look. Plundarr looks
// instead: what is certainly the right thing goes into the library, what can't be used is blocked and something else is looked for,
// and what isn't needed any more is taken out of the queue. Fakes are stopped before they have come in.

const (
	stuckLook  = 10 * time.Second
	stuckRest  = 90 * time.Second // Radarr and Sonarr get this long to sort it out themselves
	stuckLong  = time.Hour        // for trouble that can pass, such as a full disk
	stuckDead  = 6 * time.Hour    // a torrent that got nothing for this long isn't coming
	stuckEarly = 24 * time.Hour   // before an episode is on. Torrents from before that are fakes
	stuckTries = 3                // downloads of one title to refuse in a week before it is left at that
	stuckWeek  = 7 * 24 * time.Hour
	lateNames  = 21 * 24 * time.Hour // how long after it was on an episode can still get its title
)

var (
	programFile = regexp.MustCompile(`(?i)\.(exe|scr|bat|cmd|com|msi|lnk|vbs|ps1|js|jar|pif|hta|apk|dmg|url)$`)
	archiveFile = regexp.MustCompile(`(?i)\.(rar|r\d\d|zip|z\d\d|7z|001|tar|gz|bz2|xz|cab|arj|ace)$`)
	discFile    = regexp.MustCompile(`(?i)\.(m2ts|vob|iso|img|mpe?g|flv|divx|ogm|3gp|rmvb|asf|m2v)$`) // rare, but Radarr and Sonarr know them
	yearIn      = regexp.MustCompile(`(?:^|[^0-9])((?:19|20)\d\d)(?:[^0-9p]|$)`)

	stuckPasses  = regexp.MustCompile(`(?i)being unpacked|locked file|free space|valid local path|intermediate path|does not exist|not accessible|access to|permission|denied`)
	stuckUseless = regexp.MustCompile(`(?i)^sample$|no audio|executable|dangerous|rejected extension|archive|invalid video|unsupported|no files found|unable to parse`)
	stuckNeeded  = regexp.MustCompile(`(?i)not an? (quality )?(revision )?upgrade|already imported|contains more episodes|custom format upgrade`)
	tbaName      = regexp.MustCompile(`\bTBA\b`)
)

type stuck struct {
	mu    sync.Mutex
	since map[string]time.Time // when a download was first seen waiting
	fine  map[string]bool      // torrents whose files were looked at
	moved map[string]progress
	tried map[string]int    // times a download was put in the library without it getting there
	said  map[string]notice // by engine and title
	names time.Time
}

type progress struct {
	have float64
	at   time.Time
}

func newStuck() *stuck {
	return &stuck{since: map[string]time.Time{}, fine: map[string]bool{}, moved: map[string]progress{}, tried: map[string]int{}, said: map[string]notice{}}
}

// notices are the few things that need a person after all.
func (k *stuck) notices() (l []notice) {
	k.mu.Lock()
	defer k.mu.Unlock()
	for _, n := range k.said {
		l = append(l, n)
	}
	slices.SortFunc(l, func(a, b notice) int { return strings.Compare(a.Message, b.Message) })
	return l
}

func (k *stuck) say(key, engine, text string) {
	k.mu.Lock()
	defer k.mu.Unlock()
	if text == "" {
		delete(k.said, key)
		return
	}
	if k.said[key].Message != text {
		log.Print("Someone has to look: ", text)
	}
	k.said[key] = notice{Engine: engine, Message: text}
}

// waited says for how long a download has been waiting.
func (k *stuck) waited(id string) time.Duration {
	k.mu.Lock()
	defer k.mu.Unlock()
	if k.since[id].IsZero() {
		k.since[id] = time.Now()
	}
	return time.Since(k.since[id])
}

// queued is a download as Radarr or Sonarr list it, with one of these for each episode.
type queued struct {
	ID       int     `json:"id"`
	Download string  `json:"downloadId"`
	Title    string  `json:"title"`
	Protocol string  `json:"protocol"`
	Status   string  `json:"status"`
	State    string  `json:"trackedDownloadState"`
	Health   string  `json:"trackedDownloadStatus"`
	Left     float64 `json:"sizeleft"`
	Movie    int     `json:"movieId"`
	Series   int     `json:"seriesId"`
	Season   int     `json:"seasonNumber"`
	Episode  int     `json:"episodeId"`
	Messages []struct {
		Title    string   `json:"title"`
		Messages []string `json:"messages"`
	} `json:"statusMessages"`
	Ep struct {
		Air time.Time `json:"airDateUtc"`
	} `json:"episode"`
	Show struct {
		Type     string `json:"seriesType"`
		Language struct {
			Name string `json:"name"`
		} `json:"originalLanguage"`
	} `json:"series"`
}

func (r *queued) reasons() (l []string) {
	for _, m := range r.Messages {
		l = append(l, m.Messages...)
		if len(m.Messages) == 0 {
			l = append(l, m.Title)
		}
	}
	return l
}

// waiting says whether a finished download got stuck.
func (r *queued) waiting() bool {
	return r.Status == "completed" && (r.State == "importBlocked" || r.State == "importPending" && r.Health == "warning")
}

// meant is what a download was started for.
type meant struct {
	movie, series, season int
	episodes              []int
	picked                bool // by a person
	own                   bool // Plundarr started it
	known                 bool
	quality, languages    json.RawMessage
}

func (m *meant) key(engine string) string {
	if m.movie != 0 {
		return fmt.Sprintf("%s %d", engine, m.movie)
	}
	eps := slices.Clone(m.episodes)
	slices.Sort(eps)
	if len(eps) > 1 {
		return fmt.Sprintf("%s %d s%d", engine, m.series, m.season)
	}
	return fmt.Sprintf("%s %v", engine, eps)
}

func (s *Server) stuckLoop(ctx context.Context, e *Engine) {
	if env("PLUNDARR_STUCK", "") == "leave" {
		return
	}
	said := ""
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(stuckLook):
		}
		off := false
		s.store.Read(func(d *data) { off = d.LeaveDownloads })
		if off || e.Addr() == "" || e.APIKey() == "" {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 5*time.Minute)
		err := s.unstick(c, e)
		if err == nil && e.ID == "sonarr" {
			err = s.nameLate(c, e)
		}
		cancel()
		if err != nil && err.Error() != said {
			log.Printf("error: can't look after %s's downloads: %v", e.Name, err)
		}
		if said = ""; err != nil {
			said = err.Error()
		}
	}
}

// unstick looks through the queue once.
func (s *Server) unstick(ctx context.Context, e *Engine) error {
	var q struct {
		Records []queued `json:"records"`
	}
	p := "queue?pageSize=" + strconv.Itoa(importListed) + "&includeUnknownMovieItems=true&includeUnknownSeriesItems=true&includeEpisode=true&includeSeries=true"
	if err := s.askArr(ctx, e, "GET", p, nil, &q); err != nil {
		return err
	}
	groups := map[string][]queued{}
	var order []string
	for _, r := range q.Records {
		if r.Download == "" {
			continue
		}
		if groups[r.Download] == nil {
			order = append(order, r.Download)
		}
		groups[r.Download] = append(groups[r.Download], r)
	}
	busy := map[string]bool{} // Plundarr is still at these itself
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			busy[strings.ToUpper(x.ID)] = !x.Left
		}
	})
	k := s.stuck
	k.mu.Lock()
	for id := range k.since {
		if strings.HasPrefix(id, e.ID+" ") && !slices.ContainsFunc(groups[strings.TrimPrefix(id, e.ID+" ")], func(r queued) bool { return r.waiting() }) {
			delete(k.since, id)
			delete(k.tried, id)
		}
	}
	for id := range k.said {
		if strings.HasPrefix(id, e.ID+" ") && groups[strings.TrimPrefix(id, e.ID+" ")] == nil {
			delete(k.said, id)
		}
	}
	k.mu.Unlock()

	torrents := map[string]qbTorrent{}
	client := s.torrentClient()
	if client != nil {
		var ids []string
		for _, id := range order {
			if groups[id][0].Protocol == "torrent" {
				ids = append(ids, id)
			}
		}
		l, err := client.torrents(ctx, ids...)
		if err != nil {
			client = nil
		}
		for _, t := range l {
			torrents[strings.ToUpper(t.Hash)] = t
		}
	}
	for _, id := range order {
		g := groups[id]
		if t, ok := torrents[strings.ToUpper(id)]; ok && client != nil {
			why, again := s.badTorrent(ctx, e, client, t, g)
			if why != "" {
				m, err := s.meantFor(ctx, e, g)
				if err != nil {
					return err
				}
				if err := s.refuse(ctx, e, g, m, why, again); err != nil {
					return err
				}
				continue
			}
		}
		if busy[strings.ToUpper(id)] || !g[0].waiting() || k.waited(e.ID+" "+id) < stuckRest {
			continue
		}
		if err := s.unblock(ctx, e, g); err != nil {
			log.Printf("error: %s is stuck at %s: %v", g[0].Title, e.Name, err)
		}
	}
	return nil
}

// badTorrent says why a torrent can't become anything, and whether to look for another one.
func (s *Server) badTorrent(ctx context.Context, e *Engine, q *qbit, t qbTorrent, g []queued) (why string, again bool) {
	k, h := s.stuck, strings.ToLower(t.Hash)
	k.mu.Lock()
	fine := k.fine[h]
	k.mu.Unlock()
	if !fine {
		var files []qbFile
		if q.call(ctx, "GET", "torrents/files", url.Values{"hash": {h}}, &files) == nil && len(files) > 0 { // a magnet link has none at first
			if why := wrongFiles(files); why != "" {
				return why, !tooEarly(g)
			}
			k.mu.Lock()
			k.fine[h] = true
			k.mu.Unlock()
		}
		// Anime is often on elsewhere days before the date in the lists.
		if g[0].Show.Type != "anime" && g[0].Show.Language.Name != "Japanese" && t.Progress < 1 && tooEarly(g) {
			if m, err := s.meantFor(ctx, e, g); err == nil && m.known && !m.picked && !m.own {
				return "it is from before the episode was on", false
			}
		}
	}
	if t.Progress >= 1 || slices.Contains([]string{"stoppedDL", "pausedDL", "queuedDL", "checkingDL", "checkingResumeData", "moving"}, t.State) {
		k.mu.Lock()
		delete(k.moved, h)
		k.mu.Unlock()
		return "", false
	}
	k.mu.Lock()
	defer k.mu.Unlock()
	if was, ok := k.moved[h]; !ok || was.have != t.Progress {
		k.moved[h] = progress{t.Progress, time.Now()}
	} else if time.Since(was.at) > stuckDead {
		delete(k.moved, h)
		return fmt.Sprintf("nothing of it came in for %.0f hours", stuckDead.Hours()), true
	}
	return "", false
}

func tooEarly(g []queued) bool {
	return !slices.ContainsFunc(g, func(r queued) bool { return r.Episode == 0 || r.Ep.Air.IsZero() || time.Until(r.Ep.Air) < stuckEarly })
}

// wrongFiles says why files can't be a film or an episode. Sizes count, as a real one can have odd small files beside it.
func wrongFiles(files []qbFile) string {
	var video, archive, program int64
	for _, f := range files {
		switch {
		case sampleFile.MatchString(f.Name):
		case videoFile.MatchString(f.Name) || discFile.MatchString(f.Name):
			video += max(f.Size, 1)
		case archiveFile.MatchString(f.Name):
			archive += max(f.Size, 1)
		case programFile.MatchString(f.Name):
			program += max(f.Size, 1)
		}
	}
	switch {
	case program > video:
		return "it holds a program instead of a video"
	case archive > video:
		return "it is packed in an archive"
	case video == 0:
		return "it holds no video"
	}
	return ""
}

// meantFor finds out what a download was started for.
func (s *Server) meantFor(ctx context.Context, e *Engine, g []queued) (*meant, error) {
	m := &meant{}
	id := g[0].Download
	s.store.Read(func(d *data) {
		for _, x := range d.Events {
			if x.EventType == "grabbed" && strings.EqualFold(x.DownloadID, id) && (x.MovieID != 0) == (e.ID == "radarr") {
				m.own, m.known, m.movie, m.series = true, true, x.MovieID, x.SeriesID
				m.languages = x.Languages
				m.quality, _ = json.Marshal(x.Quality)
				if x.EpisodeID != 0 && !slices.Contains(m.episodes, x.EpisodeID) {
					m.episodes = append(m.episodes, x.EpisodeID)
				}
			}
		}
	})
	if !m.own {
		var h struct {
			Records []struct {
				Kind      string          `json:"eventType"`
				Movie     int             `json:"movieId"`
				Series    int             `json:"seriesId"`
				Episode   int             `json:"episodeId"`
				Quality   json.RawMessage `json:"quality"`
				Languages json.RawMessage `json:"languages"`
				Data      struct {
					How string `json:"releaseSource"`
				} `json:"data"`
			} `json:"records"`
		}
		if err := s.askArr(ctx, e, "GET", "history?pageSize=500&downloadId="+url.QueryEscape(id), nil, &h); err != nil {
			return nil, err
		}
		for _, r := range h.Records {
			if r.Kind != "grabbed" {
				continue
			}
			m.known, m.movie, m.series = true, r.Movie, r.Series
			m.quality, m.languages = r.Quality, r.Languages
			m.picked = m.picked || r.Data.How == "InteractiveSearch"
			if r.Episode != 0 && !slices.Contains(m.episodes, r.Episode) {
				m.episodes = append(m.episodes, r.Episode)
			}
		}
	}
	if !m.known { // it was put in the queue by hand, and Radarr or Sonarr made something of its name
		for _, r := range g {
			m.movie, m.series = r.Movie, r.Series
			if r.Episode != 0 && !slices.Contains(m.episodes, r.Episode) {
				m.episodes = append(m.episodes, r.Episode)
			}
		}
	}
	for _, r := range g {
		m.season = max(m.season, r.Season)
	}
	return m, nil
}

// refuse removes a download with its files, sees to it that it isn't taken again, and has something else looked for.
func (s *Server) refuse(ctx context.Context, e *Engine, g []queued, m *meant, why string, again bool) error {
	if !m.known { // someone put it there, so it isn't Plundarr's to remove
		if g[0].Protocol == "torrent" && g[0].Status == "completed" {
			return s.aside(ctx, e, g, why)
		}
		s.stuck.say(e.ID+" "+g[0].Download, e.ID, fmt.Sprintf("%s can't be used: %s", g[0].Title, why))
		return nil
	}
	key := m.key(e.ID)
	if m.movie == 0 && len(m.episodes) == 0 {
		again = false
	}
	if again {
		n := 0
		s.store.Change(func(d *data) {
			if d.Refused == nil {
				d.Refused = map[string][]time.Time{}
			}
			for k, l := range d.Refused {
				if l = slices.DeleteFunc(l, func(at time.Time) bool { return time.Since(at) > stuckWeek }); len(l) == 0 {
					delete(d.Refused, k)
				} else {
					d.Refused[k] = l
				}
			}
			d.Refused[key] = append(d.Refused[key], time.Now().UTC())
			n = len(d.Refused[key])
		})
		if n > stuckTries {
			again = false
			log.Printf("%s: %d downloads in a week couldn't be used, so the next one is a new release", g[0].Title, n)
		}
	}
	// A race between two torrents ends with it.
	s.store.Change(func(d *data) {
		for _, x := range d.Sent {
			if strings.EqualFold(x.ID, g[0].Download) && x.Second != nil {
				d.Drop = append(d.Drop, x.Second.ID)
			}
		}
	})
	p := fmt.Sprintf("queue/%d?removeFromClient=true&blocklist=true&skipRedownload=%v", g[0].ID, m.own || !again)
	if err := s.askArr(ctx, e, "DELETE", p, nil, nil); err != nil {
		return err
	}
	log.Printf("Refused %s: %s. Looking for another one: %v", g[0].Title, why, again)
	if m.own {
		s.blockOwn(e.ID, func(x *Event) bool { return strings.EqualFold(x.DownloadID, g[0].Download) }, again)
	}
	s.ledger.own(e.ID, "stuck downloads refused")
	return nil
}

// aside takes a download out of the queue that isn't needed. A torrent stays in qBittorrent and is still shared.
func (s *Server) aside(ctx context.Context, e *Engine, g []queued, why string) error {
	if g[0].Protocol == "torrent" {
		q := s.torrentClient()
		if q == nil {
			return errors.New("Plundarr can't reach qBittorrent")
		}
		l, err := q.torrents(ctx, g[0].Download)
		if err != nil || len(l) == 0 {
			return cmp.Or(err, errors.New("qBittorrent doesn't have it"))
		}
		if l[0].Category == "" || strings.HasSuffix(l[0].Category, importedTail) {
			return errors.New("it is out of the way in qBittorrent already")
		}
		if err := q.file(ctx, l[0], l[0].Category+importedTail); err != nil {
			return err
		}
		go s.poke(e.ID)
	} else if err := s.askArr(ctx, e, "DELETE", fmt.Sprintf("queue/%d?removeFromClient=true&blocklist=true&skipRedownload=true", g[0].ID), nil, nil); err != nil {
		return err
	}
	log.Printf("Took %s out of %s's queue: %s", g[0].Title, e.Name, why)
	s.ledger.own(e.ID, "stuck downloads put aside")
	return nil
}

// looked is what Radarr or Sonarr make of a file in a stuck download.
type looked struct {
	importable
	Season int               `json:"seasonNumber"`
	Series *struct{ ID int } `json:"series"`
	Size   int64             `json:"size"`
	Flags  int               `json:"indexerFlags"`
}

func (l *looked) says(what *regexp.Regexp) bool {
	return slices.ContainsFunc(l.Rejections, func(r struct {
		Reason string `json:"reason"`
	}) bool {
		return what.MatchString(r.Reason)
	})
}

// unblock settles one download that waits for someone.
func (s *Server) unblock(ctx context.Context, e *Engine, g []queued) error {
	k, id := s.stuck, e.ID+" "+g[0].Download
	var why []string
	for _, r := range g {
		for _, w := range r.reasons() {
			if !slices.Contains(why, w) {
				why = append(why, w)
			}
		}
	}
	said := cmp.Or(strings.Join(why, "; "), "no reason given")
	m, err := s.meantFor(ctx, e, g)
	if err != nil {
		return err
	}
	// The title may have been removed from the library after its download was started.
	gone := !m.known && m.movie == 0 && m.series == 0
	if !gone {
		err := s.askArr(ctx, e, "GET", map[bool]string{true: "movie/" + strconv.Itoa(m.movie), false: "series/" + strconv.Itoa(m.series)}[e.ID == "radarr"], nil, nil)
		if gone = codeOf(err) == 404; err != nil && !gone {
			return err
		}
	}
	if gone {
		if m.known && g[0].Protocol == "usenet" { // nobody can use it any more, and SABnzbd would keep it for good
			log.Printf("Removed %s: it is for something that isn't in the library any more", g[0].Title)
			return s.askArr(ctx, e, "DELETE", fmt.Sprintf("queue/%d?removeFromClient=true&blocklist=false&skipRedownload=true", g[0].ID), nil, nil)
		}
		if g[0].Protocol == "torrent" {
			return s.aside(ctx, e, g, "it is for something that isn't in the library")
		}
		k.say(id, e.ID, fmt.Sprintf("%s was downloaded, but %s doesn't know what it is.", g[0].Title, e.Name))
		return nil
	}

	var l []looked
	err = s.askArr(ctx, e, "GET", "manualimport?filterExistingFiles=true&downloadId="+url.QueryEscape(g[0].Download), nil, &l)
	l = slices.DeleteFunc(l, func(f looked) bool { return !videoFile.MatchString(f.Path) && !discFile.MatchString(f.Path) })
	trouble := err != nil || len(l) > 0 && slices.ContainsFunc(l, func(f looked) bool { return f.says(stuckPasses) }) || len(l) == 0 && slices.ContainsFunc(why, stuckPasses.MatchString)
	if trouble { // the download itself may be fine
		if k.waited(id) > stuckLong {
			k.say(id, e.ID, fmt.Sprintf("%s is downloaded but can't be saved: %s", g[0].Title, said))
		}
		return nil
	}
	if len(l) == 0 {
		return s.refuse(ctx, e, g, m, said, true)
	}
	if e.ID == "radarr" {
		return s.unblockFilm(ctx, e, g, m, l, said)
	}
	return s.unblockEpisodes(ctx, e, g, m, l, said)
}

func (s *Server) unblockFilm(ctx context.Context, e *Engine, g []queued, m *meant, l []looked, said string) error {
	f := slices.MaxFunc(l, func(a, b looked) int { return cmp.Compare(a.Size, b.Size) })
	var film struct {
		Title   string `json:"title"`
		Year    int    `json:"year"`
		Runtime int    `json:"runtime"`
	}
	if err := s.askArr(ctx, e, "GET", "movie/"+strconv.Itoa(m.movie), nil, &film); err != nil {
		return err
	}
	switch {
	case f.says(stuckUseless):
		return s.refuse(ctx, e, g, m, said, true)
	case f.says(stuckNeeded) && !m.picked:
		return s.aside(ctx, e, g, "the library has one that is as good")
	case f.Movie != nil && f.Movie.ID != 0 && f.Movie.ID != m.movie:
		return s.refuse(ctx, e, g, m, "it is another film", true)
	}
	if why := otherYear(g[0].Title, film.Title, film.Year); why != "" {
		return s.refuse(ctx, e, g, m, why, true)
	}
	if why := s.wrongLength(f.Path, film.Runtime, 0.8, 1.35, 40); why != "" {
		return s.refuse(ctx, e, g, m, why, true)
	}
	return s.bringIn(ctx, e, g, m, []map[string]any{f.order(g[0].Download, m)}, said)
}

// otherYear says when a name has years in it and none of them is the film's.
func otherYear(name, title string, year int) string {
	var years []int
	for rest := name; ; {
		at := yearIn.FindStringSubmatchIndex(rest)
		if at == nil {
			break
		}
		y, _ := strconv.Atoi(rest[at[2]:at[3]])
		if !strings.Contains(title, rest[at[2]:at[3]]) {
			years = append(years, y)
		}
		rest = rest[at[3]:]
	}
	if year == 0 || len(years) == 0 || slices.ContainsFunc(years, func(y int) bool { return y >= year-1 && y <= year+1 }) {
		return ""
	}
	return fmt.Sprintf("it is from %d and the film from %d", years[len(years)-1], year)
}

// wrongLength compares how long a video is with how long it should be. A fake, a sample or something else is hardly ever as long.
func (s *Server) wrongLength(file string, minutes int, least, most, shortest float64) string {
	in, err := readInside(file)
	if err != nil {
		if slices.Contains([]string{".mkv", ".mp4", ".m4v", ".avi"}, strings.ToLower(path.Ext(file))) {
			return "its video can't be read"
		}
		return "Plundarr can't tell what is in it"
	}
	long := in.Seconds / 60
	if minutes <= 0 {
		if long < shortest {
			return fmt.Sprintf("it is only %.0f minutes long", long)
		}
		return ""
	}
	if long < least*float64(minutes) || long > most*float64(minutes) {
		return fmt.Sprintf("it is %.0f minutes long and should be about %d", long, minutes)
	}
	return ""
}

func (s *Server) unblockEpisodes(ctx context.Context, e *Engine, g []queued, m *meant, l []looked, said string) error {
	var all []struct {
		ID      int  `json:"id"`
		Season  int  `json:"seasonNumber"`
		Have    bool `json:"hasFile"`
		On      bool `json:"monitored"`
		Runtime int  `json:"runtime"`
	}
	var show struct {
		Runtime int `json:"runtime"`
	}
	if err := errors.Join(s.askArr(ctx, e, "GET", "episode?seriesId="+strconv.Itoa(m.series), nil, &all), s.askArr(ctx, e, "GET", "series/"+strconv.Itoa(m.series), nil, &show)); err != nil {
		return err
	}
	var orders []map[string]any
	var bad []string
	needed, taken := 0, []int{}
	for _, f := range l {
		var ids []int
		for _, ep := range f.Episodes {
			ids = append(ids, ep.ID)
		}
		if len(ids) == 0 && len(l) == 1 && len(m.episodes) == 1 {
			ids = m.episodes // its name says nothing, but it was got for this one
		}
		name := path.Base(f.Path)
		switch {
		case f.says(stuckNeeded) && !m.picked:
			needed++
			continue
		case f.says(stuckUseless):
			bad = append(bad, name+" isn't an episode")
			continue
		case len(ids) == 0 || f.Series != nil && f.Series.ID != 0 && f.Series.ID != m.series:
			bad = append(bad, name+" doesn't say which episode it is")
			continue
		case slices.ContainsFunc(ids, func(id int) bool { return len(m.episodes) > 0 && !slices.Contains(m.episodes, id) }):
			bad = append(bad, name+" is another episode")
			continue
		case slices.ContainsFunc(ids, func(id int) bool { return slices.Contains(taken, id) }):
			bad = append(bad, name+" is there twice")
			continue
		}
		minutes := 0
		for _, ep := range all {
			if slices.Contains(ids, ep.ID) {
				minutes += cmp.Or(ep.Runtime, show.Runtime)
			}
		}
		if why := s.wrongLength(f.Path, minutes, 0.5, 2, 3); why != "" {
			bad = append(bad, name+": "+why)
			continue
		}
		taken = append(taken, ids...)
		f.Episodes = nil
		o := f.order(g[0].Download, m)
		o["seriesId"], o["episodeIds"] = m.series, ids
		orders = append(orders, o)
	}
	if len(orders) > 0 {
		return s.bringIn(ctx, e, g, m, orders, said)
	}
	// Whatever could be used is in the library by now. What is still missing is looked for by itself.
	var missing []int
	have := false
	for _, ep := range all {
		if slices.Contains(m.episodes, ep.ID) {
			have = have || ep.Have
			if !ep.Have && ep.On {
				missing = append(missing, ep.ID)
			}
		}
	}
	if !have && needed == 0 {
		return s.refuse(ctx, e, g, m, cmp.Or(strings.Join(bad, "; "), said), true)
	}
	if err := s.aside(ctx, e, g, "the library has what can be used of it"); err != nil {
		return err
	}
	for _, id := range missing {
		go s.another(&target{Engine: e.ID, Series: m.series, Episode: id}, 1)
	}
	return nil
}

// order is how Radarr and Sonarr are told to take a file in although they would rather ask.
func (l *looked) order(download string, m *meant) map[string]any {
	o := map[string]any{"path": l.Path, "downloadId": download, "releaseGroup": l.Group, "indexerFlags": l.Flags, "quality": l.Quality, "languages": l.Languages}
	if l.Kind != "" {
		o["releaseType"] = l.Kind
	}
	if m.movie != 0 {
		o["movieId"] = m.movie
	}
	var q foundQuality
	if (json.Unmarshal(l.Quality, &q) != nil || q.Quality.ID == 0) && len(m.quality) > 0 {
		o["quality"] = m.quality
	}
	var langs []struct{ ID int }
	if (json.Unmarshal(l.Languages, &langs) != nil || len(langs) == 0 || langs[0].ID == 0) && len(m.languages) > 0 && string(m.languages) != "null" {
		o["languages"] = m.languages
	}
	return o
}

// bringIn has files taken in, and sees whether they got there.
func (s *Server) bringIn(ctx context.Context, e *Engine, g []queued, m *meant, files []map[string]any, said string) error {
	k, id := s.stuck, e.ID+" "+g[0].Download
	k.mu.Lock()
	k.tried[id]++
	try := k.tried[id]
	k.mu.Unlock()
	if try > 2 && s.away.is(e.ID) { // the release may be fine, so it waits
		k.say(id, e.ID, fmt.Sprintf("%s is downloaded, but Plundarr can't save it without %s: %s", g[0].Title, e.Name, said))
		return nil
	}
	if try > 2 {
		return s.refuse(ctx, e, g, m, e.Name+" can't take it in: "+said, true)
	}
	run := func(cmd map[string]any) error {
		var c struct {
			ID     int    `json:"id"`
			Status string `json:"status"`
		}
		if err := s.askArr(ctx, e, "POST", "command", cmd, &c); err != nil {
			return err
		}
		for end := time.Now().Add(2 * time.Minute); c.ID != 0 && c.Status != "completed" && time.Now().Before(end); {
			if c.Status == "failed" || c.Status == "aborted" {
				return errors.New("its import failed")
			}
			select {
			case <-ctx.Done():
				return ctx.Err()
			case <-time.After(stuckPoll):
			}
			if err := s.askArr(ctx, e, "GET", "command/"+strconv.Itoa(c.ID), nil, &c); err != nil {
				return err
			}
		}
		return nil
	}
	if err := run(map[string]any{"name": "ManualImport", "importMode": "auto", "files": files}); err != nil {
		return err
	}
	got, err := s.arrived(ctx, e, m, files)
	if err == nil && !got { // Sonarr sometimes puts a file in its place without listing it
		again := map[string]any{"name": "RescanMovie", "movieId": m.movie}
		if m.movie == 0 {
			again = map[string]any{"name": "RescanSeries", "seriesId": m.series}
		}
		if err = run(again); err == nil {
			got, err = s.arrived(ctx, e, m, files)
		}
	}
	if err != nil {
		return err
	}
	if !got {
		return errors.New("it was put in the library but isn't there")
	}
	log.Printf("Saved %s, which %s had stopped at: %s", g[0].Title, e.Name, said)
	s.ledger.own(e.ID, "stuck downloads saved")
	go s.poke(e.ID)
	return nil
}

var stuckPoll = time.Second

func (s *Server) arrived(ctx context.Context, e *Engine, m *meant, files []map[string]any) (bool, error) {
	if m.movie != 0 {
		var film struct {
			Have bool `json:"hasFile"`
		}
		err := s.askArr(ctx, e, "GET", "movie/"+strconv.Itoa(m.movie), nil, &film)
		return film.Have, err
	}
	var all []struct {
		ID   int  `json:"id"`
		Have bool `json:"hasFile"`
	}
	if err := s.askArr(ctx, e, "GET", "episode?seriesId="+strconv.Itoa(m.series), nil, &all); err != nil {
		return false, err
	}
	for _, f := range files {
		for _, id := range f["episodeIds"].([]int) {
			if !slices.ContainsFunc(all, func(ep struct {
				ID   int  `json:"id"`
				Have bool `json:"hasFile"`
			}) bool {
				return ep.ID == id && ep.Have
			}) {
				return false, nil
			}
		}
	}
	return true, nil
}

// nameLate gives episodes that came in before their title was known the right name.
func (s *Server) nameLate(ctx context.Context, e *Engine) error {
	if time.Since(s.stuck.names) < time.Hour {
		return nil
	}
	s.stuck.names = time.Now()
	var shows []struct {
		ID   int       `json:"id"`
		Last time.Time `json:"previousAiring"`
	}
	if err := s.know(ctx, e, "series", &shows); err != nil {
		return err
	}
	for _, x := range shows {
		if time.Since(x.Last) > lateNames {
			continue
		}
		var l []struct {
			File int    `json:"episodeFileId"`
			Old  string `json:"existingPath"`
			New  string `json:"newPath"`
		}
		if err := s.askArr(ctx, e, "GET", "rename?seriesId="+strconv.Itoa(x.ID), nil, &l); err != nil {
			return err
		}
		var ids []int
		for _, r := range l {
			if tbaName.MatchString(path.Base(r.Old)) && !tbaName.MatchString(path.Base(r.New)) {
				log.Printf("%s got its title: %s", path.Base(r.Old), path.Base(r.New))
				ids = append(ids, r.File)
			}
		}
		if ids != nil {
			if err := s.askArr(ctx, e, "POST", "command", map[string]any{"name": "RenameFiles", "seriesId": x.ID, "files": ids}, nil); err != nil {
				return err
			}
		}
	}
	return nil
}
