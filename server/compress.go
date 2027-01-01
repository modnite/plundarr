package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"log"
	"math"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// Plundarr makes films and episodes in an old format (H.264) smaller, without a visible difference. The compressor does the work (see
// compressor.go); this part picks the files, makes the compressor stand still while someone watches, and puts the smaller file in the
// original's place, under the same name. So Radarr, Sonarr and Jellyfin keep what they know about it, such as how far someone watched.
//
// It is off until someone turns it on. The original is kept for some days in a folder next to the new file.
//
// A file that is still shared is left alone: the library and the torrent are the same file on the disk, so a smaller copy would take
// more space, not less. It gets its turn once the torrent is gone.

const (
	smallTail     = ".small" + comingTail // of a copy that is being made
	originals     = ".plundarr-original"  // folder; Jellyfin, Radarr and Sonarr pass over names with a dot
	compressTick  = 2 * time.Second
	compressCalm  = time.Minute      // after someone watched
	compressHold  = 5 * time.Minute  // other jobs on the server touch <config>/compressor/hold while they need the disk; older than this it is forgotten
	compressStill = 10 * time.Minute // how long a paused film still counts as watching
	compressAge   = 3 * time.Hour    // a new download is left alone at first: it may still be checked or replaced
	compressAgain = 24 * time.Hour   // after something went wrong
	compressTries = 2
	compressRoom  = 40 << 30 // free space it never goes under
	compressLeast = 1200     // kbit/s; under this there is nothing to win
	compressAlso  = 3500     // the same for HEVC
)

// Compress are the settings.
type Compress struct {
	On   bool `json:"on"`
	Keep int  `json:"keep"` // days an original is kept
	Also bool `json:"also"` // big HEVC files too
	// Skip are titles to leave alone, as "radarr/12" or "sonarr/34".
	Skip []string `json:"skip,omitempty"`
}

const compressKeep = 7

// madeSmall is what became of a file.
type madeSmall struct {
	Stamp    string    `json:"stamp"` // of the file as it is now, or when it was looked at
	At       time.Time `json:"at"`
	Name     string    `json:"name,omitempty"`
	OK       bool      `json:"ok,omitempty"`
	Why      string    `json:"why,omitempty"` // it was left as it is
	Failed   int       `json:"failed,omitempty"`
	Was      int64     `json:"was,omitempty"`
	Now      int64     `json:"now,omitempty"`
	Score    float64   `json:"score,omitempty"`
	Original string    `json:"original,omitempty"` // where it is kept
	Until    time.Time `json:"until,omitzero"`
	Engine   string    `json:"engine,omitempty"` // who knows the file, and as what
	Title    int       `json:"title,omitempty"`
}

type compress struct {
	mu     sync.Mutex
	path   string
	dir    string
	url    string
	client *http.Client
	files  map[string]*madeSmall
	state  squeezeState
	there  bool // the compressor answers
	why    string
	job    *candidate
	stamp  string
	seen   time.Time // when someone last watched
	left   []candidate
	shared int  // files that wait until their torrent is gone
	relist bool // the settings were changed
	wake   chan struct{}
	key    string
}

func newCompress(dir string) *compress {
	c := &compress{path: filepath.Join(dir, "compress.json"), dir: filepath.Join(dir, "compressor"), url: strings.TrimRight(env("PLUNDARR_COMPRESSOR_URL", ""), "/"),
		client: &http.Client{Timeout: 5 * time.Second}, files: map[string]*madeSmall{}, wake: make(chan struct{}, 1)}
	if raw, err := os.ReadFile(c.path); err == nil {
		json.Unmarshal(raw, &c.files)
	}
	return c
}

// save keeps what was done. The caller has the lock.
func (c *compress) save() error {
	raw, err := json.Marshal(c.files)
	if err == nil {
		err = os.WriteFile(c.path+".tmp", raw, 0o600)
	}
	if err == nil {
		err = os.Rename(c.path+".tmp", c.path)
	}
	if err != nil {
		log.Print("error: can't keep what was made smaller: ", err)
	}
	return err
}

// secret is what the compressor knows Plundarr by. It reads the file itself.
func (c *compress) secret() (string, error) {
	if c.key != "" {
		return c.key, nil
	}
	file := filepath.Join(c.dir, "key")
	if raw, err := os.ReadFile(file); err == nil && len(strings.TrimSpace(string(raw))) >= 32 {
		c.key = strings.TrimSpace(string(raw))
		return c.key, nil
	}
	if err := os.MkdirAll(c.dir, 0o700); err != nil {
		return "", err
	}
	k := newKey()
	if err := os.WriteFile(file, []byte(k), 0o600); err != nil {
		return "", err
	}
	c.key = k
	return k, nil
}

func (c *compress) ask(ctx context.Context, method, p string, body, out any) error {
	key, err := c.secret()
	if err != nil {
		return err
	}
	raw := []byte("{}")
	if body != nil {
		raw, _ = json.Marshal(body)
	}
	q, err := http.NewRequestWithContext(ctx, method, c.url+p, strings.NewReader(string(raw)))
	if err != nil {
		return err
	}
	q.Header.Set("X-Api-Key", key)
	res, err := c.client.Do(q)
	if err != nil {
		return errors.New("the compressor didn't answer")
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("the compressor said %s", res.Status)
	}
	if out == nil {
		return nil
	}
	return json.NewDecoder(res.Body).Decode(out)
}

// someone is called when a film is opened, so the compressor makes room before Jellyfin starts on it.
func (c *compress) someone() {
	c.mu.Lock()
	c.seen = time.Now()
	c.mu.Unlock()
	select {
	case c.wake <- struct{}{}:
	default:
	}
}

var opensFilm = regexp.MustCompile(`(?i)^(/emby)?(/items/[^/]+/playbackinfo|/videos/.+|/audio/.+|/sessions/playing(/progress)?)$`)

// withCompress notices who opens a film through Plundarr. Everyone else is seen in Jellyfin's own list.
func (s *Server) withCompress(e *Engine, next http.Handler) http.Handler {
	if e.ID != "jellyfin" {
		return next
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if s.smaller.url != "" && opensFilm.MatchString(strings.TrimPrefix(r.URL.Path, "/jellyfin")) {
			s.smaller.someone()
		}
		next.ServeHTTP(w, r)
	})
}

// ---- which files

type candidate struct {
	engine  *Engine
	title   int
	name    string
	hevc    bool
	File    string
	Size    int64
	seconds float64
}

func (c candidate) rate() float64 { return float64(c.Size) * 8 / 1000 / max(c.seconds, 1) }

// wins is a guess at how much a second of work gives back. HEVC is smaller to begin with.
func (c candidate) wins() float64 {
	if c.hevc {
		return c.rate() * 0.5
	}
	return c.rate() * 0.75
}

var (
	oldFormat = regexp.MustCompile(`(?i)^(x264|h\.?264|avc)$`)
	newFormat = regexp.MustCompile(`(?i)^(x265|h\.?265|hevc)$`)
)

// clock reads "1:42:10" or "42:10".
func clock(s string) (sec float64) {
	for _, p := range strings.Split(s, ":") {
		sec = sec*60 + digits(p)
	}
	return sec
}

// oldFiles are the files in the old format, the biggest for their length first: those win the most in the same time.
func (h *shelf) oldFiles(e *Engine, also bool) (l []candidate) {
	seen := map[string]bool{}
	add := func(raw json.RawMessage, title int, name string) {
		var f struct {
			Path      string
			Size      int64
			DateAdded time.Time
			MediaInfo struct{ VideoCodec, RunTime, VideoDynamicRange string }
		}
		if raw == nil || json.Unmarshal(raw, &f) != nil || !path.IsAbs(f.Path) || seen[f.Path] || time.Since(f.DateAdded) < compressAge {
			return
		}
		least := 0.0
		switch i := f.MediaInfo; {
		case i.VideoDynamicRange != "":
			return // HDR stays as it is
		case oldFormat.MatchString(i.VideoCodec):
			least = compressLeast
		case also && newFormat.MatchString(i.VideoCodec):
			least = compressAlso
		default:
			return
		}
		if x := strings.ToLower(path.Ext(f.Path)); x != ".mkv" && x != ".mp4" && x != ".m4v" {
			return
		}
		seen[f.Path] = true
		c := candidate{engine: e, title: title, name: name, File: f.Path, Size: f.Size, seconds: clock(f.MediaInfo.RunTime), hevc: least == compressAlso}
		if c.seconds > 0 && c.rate() >= least {
			l = append(l, c)
		}
	}
	named := func(id int) string {
		var t struct{ Title string }
		json.Unmarshal(h.Titles[id], &t)
		return t.Title
	}
	for id, raw := range h.Titles {
		add(fieldsOf(raw)["movieFile"], id, named(id))
	}
	for id, show := range h.Episodes {
		for _, raw := range show.List {
			var x struct{ SeasonNumber, EpisodeNumber int }
			json.Unmarshal(raw, &x)
			add(fieldsOf(raw)["episodeFile"], id, fmt.Sprintf("%s S%02dE%02d", named(id), x.SeasonNumber, x.EpisodeNumber))
		}
	}
	return l
}

// due are the files that still have to be made smaller.
func (s *Server) due() []candidate {
	var l []candidate
	set := s.compressSettings()
	for _, id := range []string{"radarr", "sonarr"} {
		if e, h := s.engine(id), s.library.of(id); e != nil && h != nil {
			l = append(l, h.oldFiles(e, set.Also)...)
		}
	}
	slices.SortFunc(l, func(a, b candidate) int {
		return cmp.Or(cmp.Compare(b.wins(), a.wins()), strings.Compare(a.File, b.File))
	})
	c := s.smaller
	c.mu.Lock()
	defer c.mu.Unlock()
	c.shared, c.relist = 0, false
	return slices.DeleteFunc(l, func(x candidate) bool {
		if slices.Contains(set.Skip, x.engine.ID+"/"+strconv.Itoa(x.title)) {
			return true
		}
		i, err := os.Lstat(x.File)
		if err != nil || !i.Mode().IsRegular() {
			return true
		}
		if links(i) > 1 && (c.files[x.File] == nil || !c.files[x.File].OK) {
			c.shared++
			return true
		}
		m := c.files[x.File]
		if m == nil || m.Stamp != stampOf(i) {
			return false
		}
		return m.Failed == 0 || m.Failed >= compressTries || time.Since(m.At) < compressAgain
	})
}

func links(i os.FileInfo) uint64 {
	if x, ok := i.Sys().(*syscall.Stat_t); ok {
		return uint64(x.Nlink)
	}
	return 1
}

// roomAt is the free space on a disk. The tests say how much that is.
var roomAt = func(dir string) int64 {
	var f syscall.Statfs_t
	if syscall.Statfs(dir, &f) != nil {
		return 0
	}
	return int64(f.Bavail) * int64(f.Bsize)
}

// ---- the work

func (s *Server) compressSettings() (c Compress) {
	c = Compress{Keep: compressKeep}
	s.store.Read(func(d *data) {
		if d.Compress != nil {
			c = *d.Compress
		}
	})
	return c
}

func (s *Server) compressLoop(ctx context.Context) {
	c := s.smaller
	if c.url == "" {
		return
	}
	if _, err := c.secret(); err != nil {
		log.Print("error: can't make a key for the compressor: ", err)
	}
	var listed, cleaned time.Time
	for {
		select {
		case <-ctx.Done():
			return
		case <-c.wake:
		case <-time.After(compressTick):
		}
		if time.Since(cleaned) > time.Hour {
			s.dropOriginals(time.Now())
			cleaned = time.Now()
		}
		set := s.compressSettings()
		c.mu.Lock()
		relist := c.relist
		c.mu.Unlock()
		if relist || time.Since(listed) > 5*time.Minute {
			l := s.due()
			c.mu.Lock()
			c.left = l
			c.mu.Unlock()
			listed = time.Now()
		}
		if s.compressStep(ctx, set) {
			listed = time.Time{}
		}
	}
}

// compressStep says whether the list has to be made again.
func (s *Server) compressStep(ctx context.Context, set Compress) (again bool) {
	c := s.smaller
	why := s.compressWaits(ctx)
	var st squeezeState
	err := c.ask(ctx, "POST", "/tick", map[string]bool{"go": set.On && why == ""}, &st)
	c.mu.Lock()
	c.there, c.why, c.state = err == nil, why, st
	job := c.job
	c.mu.Unlock()
	if err != nil {
		return false
	}
	if st.Busy {
		if !set.On || job == nil { // it was turned off, or Plundarr was started again meanwhile
			c.ask(ctx, "DELETE", "/job", nil, nil)
			c.mu.Lock()
			c.job = nil
			c.mu.Unlock()
		}
		return false
	}
	if job != nil {
		if st.Result != nil && st.File == job.File {
			s.compressed(ctx, *job, st.Result, set)
		} // otherwise the compressor was started again, and the file gets another turn
		c.mu.Lock()
		c.job = nil
		c.mu.Unlock()
		return true
	}
	if !set.On || why != "" {
		return false
	}
	return s.compressNext(ctx, set.Also)
}

// someonePlays says whether Jellyfin plays anything. A film that has stood still for a while doesn't count: people fall asleep.
func (s *Server) someonePlays(ctx context.Context, x *Session) bool {
	var l []struct {
		NowPlayingItem *struct{}
		LastPausedDate time.Time
		PlayState      struct{ IsPaused bool }
	}
	if s.jelly(ctx, x, "GET", "/Sessions", nil, &l) != nil {
		return true
	}
	for _, p := range l {
		still := p.PlayState.IsPaused && !p.LastPausedDate.IsZero() && time.Since(p.LastPausedDate) > compressStill
		if p.NowPlayingItem != nil && !still {
			return true
		}
	}
	return false
}

// compressWaits says why nothing may run now.
func (s *Server) compressWaits(ctx context.Context) string {
	c := s.smaller
	if x := s.jellyKey(); x.Token != "" && s.someonePlays(ctx, x) {
		c.mu.Lock()
		c.seen = time.Now()
		c.mu.Unlock()
	}
	c.mu.Lock()
	calm := time.Since(c.seen) > compressCalm
	c.mu.Unlock()
	if !calm {
		return "Someone is watching."
	}
	busy := false
	s.steps.Range(func(any, any) bool { busy = true; return false })
	if busy {
		return "A download is being unpacked."
	}
	if i, err := os.Stat(filepath.Join(c.dir, "hold")); err == nil && time.Since(i.ModTime()) < compressHold {
		return "Another job is reading the films."
	}
	return ""
}

func (s *Server) compressNext(ctx context.Context, also bool) (again bool) {
	c := s.smaller
	c.mu.Lock()
	l := slices.Clone(c.left)
	c.mu.Unlock()
	for n, x := range l {
		i, err := os.Lstat(x.File)
		if err != nil || !i.Mode().IsRegular() || links(i) > 1 {
			continue // it is shared, or gone
		}
		if roomAt(path.Dir(x.File)) < compressRoom+i.Size() {
			c.mu.Lock()
			c.why = "The disk is too full."
			c.mu.Unlock()
			return false
		}
		if err := c.ask(ctx, "POST", "/job", squeezeJob{File: x.File, Out: x.File + smallTail, Also: also}, nil); err != nil {
			log.Print("error: can't start making a file smaller: ", err)
			return false
		}
		c.mu.Lock()
		c.job, c.stamp, c.left = &x, stampOf(i), l[n+1:]
		c.mu.Unlock()
		return false
	}
	return false
}

// compressed takes in what the compressor made.
func (s *Server) compressed(ctx context.Context, x candidate, r *shrunk, set Compress) {
	c := s.smaller
	c.mu.Lock()
	old := c.files[x.File]
	m := &madeSmall{Stamp: c.stamp, At: time.Now().UTC(), Name: x.name, Was: r.Was, Engine: x.engine.ID, Title: x.title}
	c.mu.Unlock()
	small := x.File + smallTail
	defer os.Remove(small)
	err := error(nil)
	switch {
	case r.OK:
		if err = s.takePlace(x.File, small, m, set.Keep); err == nil {
			m.OK, m.Now, m.Score = true, r.Now, r.Score
		}
	case r.Skip:
		m.Why = r.Why
	default:
		err = errors.New(r.Why)
	}
	if err != nil {
		m.Why, m.Failed = err.Error(), 1
		if old != nil && old.Stamp == m.Stamp {
			m.Failed += old.Failed
		}
		log.Printf("error: %s wasn't made smaller: %v", path.Base(x.File), err)
	}
	c.mu.Lock()
	c.files[x.File] = m
	c.save()
	c.mu.Unlock()
	if !m.OK {
		return
	}
	log.Printf("%s is %.1f GB instead of %.1f GB (score %.1f of 100, %.0f minutes)", path.Base(x.File), float64(r.Now)/1e9, float64(r.Was)/1e9, r.Score, r.Seconds/60)
	if err := s.readAgain(ctx, x.File); err != nil {
		log.Print("Jellyfin doesn't know about a smaller file yet: ", err)
	}
	s.toldArr(ctx, m)
}

// readAgain has Jellyfin read what is in a file. It wouldn't by itself, as the file has the time it always had.
func (s *Server) readAgain(ctx context.Context, file string) error {
	x := s.jellyKey()
	var got struct{ Items []struct{ Id, Path string } }
	if err := s.jelly(ctx, x, "GET", "/Items?Recursive=true&Fields=Path&IncludeItemTypes=Movie,Episode&EnableImages=false&EnableUserData=false", nil, &got); err != nil {
		return err
	}
	for _, i := range got.Items {
		if i.Path == file {
			return s.jelly(ctx, x, "POST", "/Items/"+i.Id+"/Refresh?metadataRefreshMode=FullRefresh&imageRefreshMode=None", nil, nil)
		}
	}
	return errors.New("it isn't in Jellyfin's library")
}

// toldArr has Radarr or Sonarr look at the file again.
func (s *Server) toldArr(ctx context.Context, m *madeSmall) {
	e := s.engine(m.Engine)
	if e == nil {
		return
	}
	what := map[string]any{"name": "RescanMovie", "movieId": m.Title}
	if e.ID == "sonarr" {
		what = map[string]any{"name": "RescanSeries", "seriesId": m.Title}
	}
	if err := s.arr(ctx, e, "POST", "command", what, nil); err != nil {
		log.Printf("%s doesn't know the new size of a file yet: %v", e.Name, err)
	}
}

// takePlace puts the smaller file in the original's place. There is a complete file under the name at every moment.
func (s *Server) takePlace(file, small string, m *madeSmall, keep int) error {
	now, err := os.Lstat(file)
	if err != nil {
		return err
	}
	if stampOf(now) != m.Stamp || links(now) > 1 {
		return errors.New("the original was changed meanwhile")
	}
	f, err := os.OpenFile(small, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	if own, ok := now.Sys().(*syscall.Stat_t); ok {
		f.Chown(int(own.Uid), int(own.Gid))
	}
	f.Chmod(now.Mode().Perm())
	err = f.Sync()
	f.Close()
	if err != nil {
		return err
	}
	// The same time as the original. With another one Jellyfin throws away the subtitles, the chapter pictures and the previews for
	// skipping that it made before, and those are still right.
	if err := os.Chtimes(small, now.ModTime(), now.ModTime()); err != nil {
		return err
	}
	if keep > 0 {
		dir := path.Join(path.Dir(file), originals)
		if err := os.Mkdir(dir, 0o755); err != nil && !errors.Is(err, fs.ErrExist) {
			return err
		}
		m.Original, m.Until = path.Join(dir, path.Base(file)), m.At.Add(time.Duration(keep)*24*time.Hour)
		os.Remove(m.Original)
		if err := os.Link(file, m.Original); err != nil {
			os.Remove(dir)
			m.Original = ""
			return errors.New("the original can't be kept: " + err.Error())
		}
	}
	if err := os.Rename(small, file); err != nil {
		if m.Original != "" {
			os.Remove(m.Original)
			m.Original = ""
		}
		return err
	}
	if i, err := os.Stat(file); err == nil {
		m.Stamp = stampOf(i)
	}
	return nil
}

// dropOriginals removes the originals that were kept long enough.
func (s *Server) dropOriginals(now time.Time) {
	c := s.smaller
	c.mu.Lock()
	defer c.mu.Unlock()
	news := false
	for file, m := range c.files {
		if m.Original == "" || now.Before(m.Until) {
			continue
		}
		if i, err := os.Stat(file); err != nil || stampOf(i) != m.Stamp {
			// Something else is there now. The original isn't needed for that either.
			log.Printf("The original of %s goes, though that file was changed or removed", path.Base(file))
		}
		if err := os.Remove(m.Original); err != nil && !errors.Is(err, fs.ErrNotExist) {
			log.Print("error: can't remove an original: ", err)
			continue
		}
		os.Remove(path.Dir(m.Original)) // only when it is empty
		m.Original, news = "", true
	}
	if news {
		c.save()
	}
}

// putBack brings an original back.
func (s *Server) putBack(ctx context.Context, file string) error {
	c := s.smaller
	c.mu.Lock()
	m := c.files[file]
	if m == nil || m.Original == "" {
		c.mu.Unlock()
		return errors.New("the original isn't there any more")
	}
	if i, err := os.Stat(file); err != nil || stampOf(i) != m.Stamp {
		c.mu.Unlock()
		return errors.New("that file was changed or moved since")
	}
	err := os.Rename(m.Original, file)
	if err == nil {
		os.Remove(path.Dir(m.Original))
		m.Original, m.OK, m.Why, m.At = "", false, "The original was put back.", time.Now().UTC()
		if i, err := os.Stat(file); err == nil {
			m.Stamp = stampOf(i)
		}
		c.save()
	}
	c.mu.Unlock()
	if err != nil {
		return err
	}
	s.toldArr(ctx, m)
	return s.readAgain(ctx, file)
}

// ---- what the page shows

func (s *Server) getCompress(w http.ResponseWriter, r *http.Request, _ *Session) {
	type done struct {
		File  string    `json:"file"`
		Name  string    `json:"name"`
		At    time.Time `json:"at"`
		Was   int64     `json:"was"`
		Now   int64     `json:"now"`
		Score float64   `json:"score"`
		Back  bool      `json:"back"` // the original can still be put back
	}
	c, set := s.smaller, s.compressSettings()
	c.mu.Lock()
	defer c.mu.Unlock()
	recent, saved, kept, asItIs := []done{}, int64(0), int64(0), 0
	for file, m := range c.files {
		switch {
		case m.OK:
			saved += m.Was - m.Now
			if m.Original != "" {
				kept += m.Was
			}
			recent = append(recent, done{file, m.Name, m.At, m.Was, m.Now, math.Round(m.Score*10) / 10, m.Original != ""})
		case m.Failed == 0:
			asItIs++
		}
	}
	slices.SortFunc(recent, func(a, b done) int { return b.At.Compare(a.At) })
	n := len(recent)
	recent = recent[:min(n, 50)]
	left, seconds := int64(0), 0.0
	for _, x := range c.left {
		left, seconds = left+x.Size, seconds+x.seconds
	}
	out := map[string]any{"installed": c.url != "", "there": c.there, "on": set.On, "also": set.Also, "keep": set.Keep, "done": n, "saved": saved, "kept": kept, "asItIs": asItIs, "shared": c.shared,
		"left": len(c.left), "leftSize": left, "leftSeconds": math.Round(seconds), "waiting": c.why, "recent": recent}
	if c.job != nil && c.state.Busy {
		out["now"] = map[string]any{"name": c.job.name, "size": c.job.Size, "stage": c.state.Stage, "done": c.state.Done, "speed": c.state.Speed, "paused": c.state.Paused}
	}
	reply(w, http.StatusOK, out)
}

func (s *Server) saveCompress(w http.ResponseWriter, r *http.Request, _ *Session) {
	in := struct {
		On, Also *bool
		Keep     *int
		Skip     *[]string
	}{}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Keep != nil && (*in.Keep < 0 || *in.Keep > 90) {
		fail(w, http.StatusBadRequest, "Originals can be kept for 0 to 90 days.")
		return
	}
	set := s.compressSettings()
	if in.On != nil {
		set.On = *in.On
	}
	if in.Also != nil {
		set.Also = *in.Also
	}
	if in.Keep != nil {
		set.Keep = *in.Keep
	}
	if in.Skip != nil {
		set.Skip = *in.Skip
	}
	if err := s.store.Change(func(d *data) { d.Compress = &set }); err != nil {
		failErr(w, err)
		return
	}
	s.smaller.mu.Lock()
	s.smaller.relist = true
	s.smaller.mu.Unlock()
	ok(w)
}

func (s *Server) postPutBack(w http.ResponseWriter, r *http.Request, _ *Session) {
	var in struct{ File string }
	if !readJSON(w, r, &in) {
		return
	}
	if s.watched(r.Context(), in.File) {
		fail(w, http.StatusConflict, "Someone is watching it.")
		return
	}
	if err := s.putBack(r.Context(), in.File); err != nil {
		failErr(w, err)
		return
	}
	ok(w)
}
