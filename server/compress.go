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
// compressor.go); this part picks the files, and puts the smaller file in the original's place, under the same name. So Radarr, Sonarr
// and Jellyfin keep what they know about it, such as how far someone watched.
//
// It goes on while people watch. A film that is played as it is doesn't notice. One that Jellyfin converts needs the same graphics chip,
// so that gets room for as long as it has little ready. A file never changes while someone plays or downloads it.
//
// It is off until someone turns it on. The original is kept for some days in a folder next to the new file.
//
// A file that is still shared is left alone: the library and the torrent are the same file on the disk, so a smaller copy would take
// more space, not less. It gets its turn once the torrent is gone.

const (
	smallTail     = ".small" + comingTail // of a copy that is being made
	originals     = ".plundarr-original"  // folder; Jellyfin, Radarr and Sonarr pass over names with a dot
	compressTick  = 2 * time.Second
	compressFiles = 3                // at once: two keep the graphics chip busy, while another one is tried or compared
	compressStart = 6 * time.Second  // a film that is converted gets the chip for itself when it starts, or when someone skips in it
	compressThin  = 20.0             // seconds that are ready of a converted film: with less, nothing else runs
	compressThick = 90.0             // with less, one file goes on
	compressUsed  = 10 * time.Minute // how long a file counts as used after someone read from it
	compressHold  = 5 * time.Minute  // other jobs on the server touch <config>/compressor/hold while they are busy: one file goes on. Older than this it is forgotten
	compressStill = 10 * time.Minute // how long a paused film still counts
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

// fileAtWork is a file the compressor is busy with.
type fileAtWork struct {
	candidate
	st squeezeState
	id string // in Jellyfin
}

// use is who reads a film through Plundarr.
type use struct {
	n  int // now
	at time.Time
}

type compress struct {
	mu     sync.Mutex
	path   string
	dir    string
	url    string
	client *http.Client
	files  map[string]*madeSmall
	there  bool // the compressor answers
	why    string
	jobs   []*fileAtWork
	opened time.Time       // when a film that is converted was started, or skipped in
	parts  map[string]int  // the last piece that was asked for, of every film that is converted
	used   map[string]*use // by the film's number in Jellyfin
	left   []candidate
	shared int  // files that wait until their torrent is gone
	relist bool // the settings were changed
	wake   chan struct{}
	key    string
}

func newCompress(dir string) *compress {
	c := &compress{path: filepath.Join(dir, "compress.json"), dir: filepath.Join(dir, "compressor"), url: strings.TrimRight(env("PLUNDARR_COMPRESSOR_URL", ""), "/"),
		client: &http.Client{Timeout: 5 * time.Second}, files: map[string]*madeSmall{}, parts: map[string]int{}, used: map[string]*use{}, wake: make(chan struct{}, 1)}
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

var (
	readsFilm = regexp.MustCompile(`(?i)^/(?:emby/)?(?:videos|items|audio)/([0-9a-f-]{32,36})/(stream|download|file|original|master\.|main\.|live\.|hls)`)
	filmPart  = regexp.MustCompile(`(?i)/hls[^/]*/.*?(\d+)\.(?:ts|mp4|m4s)$`)
)

func plainID(id string) string { return strings.ToLower(strings.ReplaceAll(id, "-", "")) }

// opens notices who reads which film. The compressor makes room before Jellyfin starts to convert one.
func (c *compress) opens(r *http.Request) (over func()) {
	p := strings.TrimPrefix(r.URL.Path, "/jellyfin")
	m := readsFilm.FindStringSubmatch(p)
	if m == nil {
		return func() {}
	}
	id, q := plainID(m[1]), r.URL.Query()
	c.mu.Lock()
	defer c.mu.Unlock()
	u := c.used[id]
	if u == nil {
		u = &use{}
		c.used[id] = u
	}
	u.n, u.at = u.n+1, time.Now()
	start := false
	switch kind := strings.ToLower(m[2]); kind {
	case "hls":
		if n := filmPart.FindStringSubmatch(p); n != nil {
			who := id + cmp.Or(q.Get("PlaySessionId"), q.Get("playSessionId"))
			at, _ := strconv.Atoi(n[1])
			last, known := c.parts[who]
			start = !known || at < last-1 || at > last+2
			if len(c.parts) > 500 {
				clear(c.parts)
			}
			c.parts[who] = at
		}
	case "stream":
		start = !strings.EqualFold(cmp.Or(q.Get("static"), q.Get("Static")), "true")
	}
	if start {
		c.opened = time.Now()
		select {
		case c.wake <- struct{}{}:
		default:
		}
	}
	return func() {
		c.mu.Lock()
		u.n, u.at = u.n-1, time.Now()
		c.mu.Unlock()
	}
}

// inUse says whether someone reads a film, or did a moment ago. The caller has the lock.
func (c *compress) inUse(id string) bool {
	for k, u := range c.used {
		if u.n <= 0 && time.Since(u.at) > compressUsed {
			delete(c.used, k)
		}
	}
	return c.used[plainID(id)] != nil
}

// withCompress notices who reads a film through Plundarr. Everyone else is seen in Jellyfin's own list.
func (s *Server) withCompress(e *Engine, next http.Handler) http.Handler {
	if e.ID != "jellyfin" {
		return next
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if s.smaller.url != "" {
			defer s.smaller.opens(r)()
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
		if slices.ContainsFunc(c.jobs, func(j *fileAtWork) bool { return j.File == x.File }) {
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
	files, why := 0, ""
	if set.On {
		files, why = s.compressRoomFor(ctx)
	}
	var l []squeezeState
	err := c.ask(ctx, "POST", "/tick", squeezeTick{Files: files}, &l)
	c.mu.Lock()
	c.there, c.why = err == nil, why
	c.mu.Unlock()
	if err != nil {
		return false
	}
	var drop []string
	jobs, busy := []*fileAtWork{}, 0
	for _, st := range l {
		x := s.squeezedOf(st)
		switch {
		case !set.On || x == nil:
			drop = append(drop, st.File)
		case st.Result == nil:
			jobs, busy = append(jobs, x), busy+1
		case st.Result.OK && s.beingUsed(ctx, x):
			jobs = append(jobs, x) // it gets its place later
		default:
			s.compressed(ctx, x.candidate, st.Stamp, st.Result, set)
			drop, again = append(drop, st.File), true
		}
	}
	c.mu.Lock()
	again = again || len(c.jobs) > len(jobs) // the compressor may have been started again, and its files get another turn
	c.jobs = jobs
	c.mu.Unlock()
	if len(drop) > 0 {
		if c.ask(ctx, "POST", "/tick", squeezeTick{Files: files, Drop: drop}, nil) != nil {
			return again
		}
	}
	if set.On && !again {
		s.compressNext(ctx, set.Also, files-busy)
	}
	return again
}

// squeezedOf finds what a file of the compressor is. It may have been started before Plundarr was.
func (s *Server) squeezedOf(st squeezeState) *fileAtWork {
	c := s.smaller
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, x := range c.jobs {
		if x.File == st.File {
			x.st = st
			return x
		}
	}
	for i, x := range c.left {
		if x.File == st.File {
			c.left = slices.Delete(slices.Clone(c.left), i, i+1)
			return &fileAtWork{candidate: x, st: st}
		}
	}
	return nil
}

// beingUsed says whether someone plays or downloads a file. Another one in its place would break that off.
func (s *Server) beingUsed(ctx context.Context, x *fileAtWork) bool {
	if x.id == "" {
		x.id, _ = s.itemOf(ctx, x.File)
	}
	c := s.smaller
	c.mu.Lock()
	used := x.id != "" && c.inUse(x.id)
	c.mu.Unlock()
	return used || s.watched(ctx, x.File)
}

// compressRoomFor says how many files may be worked on now, and why it isn't the usual number.
func (s *Server) compressRoomFor(ctx context.Context) (files int, why string) {
	c := s.smaller
	c.mu.Lock()
	starts := time.Since(c.opened) < compressStart
	c.mu.Unlock()
	if starts {
		return 0, "Making room for a stream."
	}
	ready := math.Inf(1)
	if x := s.jellyKey(); x.Token != "" {
		ready = s.streamsReady(ctx, x)
	}
	if ready < compressThin {
		return 0, "Making room for a stream."
	}
	if ready < compressThick {
		return 1, ""
	}
	if i, err := os.Stat(filepath.Join(c.dir, "hold")); err == nil && time.Since(i.ModTime()) < compressHold {
		return 1, ""
	}
	return compressFiles, ""
}

// streamsReady is how many seconds are ready of the converted film that has the least. Films that are played as they are don't count,
// nor one that has stood still for a while.
func (s *Server) streamsReady(ctx context.Context, x *Session) float64 {
	var l []struct {
		NowPlayingItem *struct{ RunTimeTicks float64 }
		LastPausedDate time.Time
		PlayState      struct {
			IsPaused      bool
			PositionTicks float64
		}
		TranscodingInfo *struct {
			IsVideoDirect        bool
			CompletionPercentage *float64
		}
	}
	least := math.Inf(1)
	if s.jelly(ctx, x, "GET", "/Sessions", nil, &l) != nil {
		return compressThin // it isn't clear, so one file goes on
	}
	for _, p := range l {
		t, still := p.TranscodingInfo, p.PlayState.IsPaused && !p.LastPausedDate.IsZero() && time.Since(p.LastPausedDate) > compressStill
		if p.NowPlayingItem == nil || t == nil || t.IsVideoDirect || still {
			continue
		}
		if t.CompletionPercentage == nil || p.NowPlayingItem.RunTimeTicks == 0 {
			least = min(least, compressThin)
			continue
		}
		if *t.CompletionPercentage >= 99.5 {
			continue // all of it is ready
		}
		least = min(least, (*t.CompletionPercentage/100*p.NowPlayingItem.RunTimeTicks-p.PlayState.PositionTicks)/1e7)
	}
	return least
}

// compressNext starts on up to n more files.
func (s *Server) compressNext(ctx context.Context, also bool, n int) {
	c := s.smaller
	c.mu.Lock()
	l, need := slices.Clone(c.left), int64(compressRoom)
	for _, x := range c.jobs {
		need += x.Size
	}
	c.mu.Unlock()
	for i := 0; i < len(l) && n > 0; i++ {
		x := l[i]
		f, err := os.Lstat(x.File)
		if err != nil || !f.Mode().IsRegular() || links(f) > 1 {
			continue // it is shared, or gone
		}
		if roomAt(path.Dir(x.File)) < need+f.Size() {
			c.mu.Lock()
			c.why = "The disk is too full."
			c.mu.Unlock()
			return
		}
		if err := c.ask(ctx, "POST", "/job", squeezeJob{File: x.File, Out: x.File + smallTail, Also: also}, nil); err != nil {
			log.Print("error: can't start making a file smaller: ", err)
			return
		}
		c.mu.Lock()
		c.jobs, c.left = append(c.jobs, &fileAtWork{candidate: x, st: squeezeState{File: x.File, Stage: "trying"}}), l[i+1:]
		c.mu.Unlock()
		need, n = need+f.Size(), n-1
	}
}

// compressed takes in what the compressor made.
func (s *Server) compressed(ctx context.Context, x candidate, stamp string, r *shrunk, set Compress) {
	c := s.smaller
	c.mu.Lock()
	old := c.files[x.File]
	m := &madeSmall{Stamp: stamp, At: time.Now().UTC(), Name: x.name, Was: r.Was, Engine: x.engine.ID, Title: x.title}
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

// itemOf is a file's number in Jellyfin.
func (s *Server) itemOf(ctx context.Context, file string) (string, error) {
	var got struct{ Items []struct{ Id, Path string } }
	if err := s.jelly(ctx, s.jellyKey(), "GET", "/Items?Recursive=true&Fields=Path&IncludeItemTypes=Movie,Episode&EnableImages=false&EnableUserData=false", nil, &got); err != nil {
		return "", err
	}
	for _, i := range got.Items {
		if i.Path == file {
			return i.Id, nil
		}
	}
	return "", errors.New("it isn't in Jellyfin's library")
}

// readAgain has Jellyfin read what is in a file. It wouldn't by itself, as the file has the time it always had.
func (s *Server) readAgain(ctx context.Context, file string) error {
	id, err := s.itemOf(ctx, file)
	if err != nil {
		return err
	}
	return s.jelly(ctx, s.jellyKey(), "POST", "/Items/"+id+"/Refresh?metadataRefreshMode=FullRefresh&imageRefreshMode=None", nil, nil)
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
	now := []map[string]any{}
	for _, x := range c.jobs {
		stage := x.st.Stage
		if x.st.Result != nil {
			stage = "used"
		}
		now = append(now, map[string]any{"name": x.name, "size": x.Size, "stage": stage, "done": x.st.Done, "speed": x.st.Speed, "paused": x.st.Paused})
	}
	out["now"] = now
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
