package main

import (
	"bufio"
	"bytes"
	"cmp"
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// The compressor is this same program in a container that has ffmpeg and the graphics chip ("plundarr-server compressor"). It makes a
// smaller copy of a film or episode next to the original and compares the two. It never touches the original: compress.go decides what
// is made smaller, and puts the copy in the original's place.
//
// Several files are worked on at once: the graphics chip would stand idle while one is tried or compared, which the processor does.
//
// Plundarr keeps saying how many of them may go on. Without word from Plundarr they all stand still, so they can't be in the way of
// someone who is watching when Plundarr is away.

const (
	leash      = 10 * time.Second
	pieceLong  = 8.0  // seconds of film in one piece that is compared
	runUp      = 6.0  // seconds before it: the encoder starts too well, so the first pictures say little about a whole film
	trialAt    = 6    // pieces that are tried before the whole film
	checkAt    = 8    // pieces that are compared afterwards
	goodScore  = 94.0 // VMAF, from 0 to 100: what a trial has to reach. People don't see a difference from there on
	goodLow    = 88.0 // for the worst moments: 19 of 20 pictures have to be better
	fairScore  = 93.4 // what a film with much grain or noise may come down to, because more isn't to be had
	fairLow    = 86.0
	wholeScore = 92.5 // what the whole film has to reach: it comes out up to 1 lower than its trial
	wholeLow   = 82.0
	mostAtOnce = 8
	startAt    = 22   // the encoder's quality, lower is better and bigger
	worthwhile = 0.75 // the picture has to become at least this much smaller
)

const (
	finest   = 16 // the qualities that are tried
	coarsest = 25
	perStep  = 0.75 // about what the score loses from one quality to the next
)

type squeezeJob struct {
	File string `json:"file"`
	Out  string `json:"out"`
	Also bool   `json:"also"` // take HEVC too: big files can still be made much smaller
}

// shrunk is how a job ended.
type shrunk struct {
	OK      bool    `json:"ok"`
	Skip    bool    `json:"skip,omitempty"` // nothing went wrong, but this file is better left as it is
	Why     string  `json:"why,omitempty"`
	Was     int64   `json:"was,omitempty"`
	Now     int64   `json:"now,omitempty"`
	Score   float64 `json:"score,omitempty"`
	Low     float64 `json:"low,omitempty"`
	Quality int     `json:"quality,omitempty"`
	Seconds float64 `json:"seconds,omitempty"` // of work, without the pauses
}

type squeezeState struct {
	File   string  `json:"file"`
	Stamp  string  `json:"stamp"`           // of the original when the work began
	Stage  string  `json:"stage,omitempty"` // trying, compressing, checking
	Done   float64 `json:"done"`            // of the stage, from 0 to 1
	Speed  float64 `json:"speed,omitempty"` // times as fast as playing it
	Paused bool    `json:"paused"`
	Result *shrunk `json:"result,omitempty"` // once it has ended
}

// squeezeTick is what Plundarr says every few seconds. The answer is a list of squeezeState.
type squeezeTick struct {
	Files int      `json:"files"` // how many may go on, the oldest first
	Drop  []string `json:"drop"`  // that aren't needed any more, ended or not
}

type compressor struct {
	mu     sync.Mutex
	key    func() string
	ffmpeg string
	probe  string
	scorer []string // an ffmpeg that has libvmaf
	jobs   []*squeezing
	heard  time.Time
	files  int            // that may go on
	liked  map[string]int // the quality that was right for the last file of a folder: episodes are much alike
}

// squeezing is the work on one file.
type squeezing struct {
	*compressor
	st    squeezeState
	stop  context.CancelFunc
	cmd   *exec.Cmd
	may   bool
	idle  time.Duration // spent standing still
	since time.Time
}

func runCompressor() {
	keyFile := env("PLUNDARR_COMPRESS_KEY", "/key/key")
	c := &compressor{ffmpeg: env("PLUNDARR_FFMPEG", "/usr/lib/jellyfin-ffmpeg/ffmpeg"), probe: env("PLUNDARR_FFPROBE", "/usr/lib/jellyfin-ffmpeg/ffprobe"),
		scorer: strings.Fields(env("PLUNDARR_SCORER", "/usr/local/bin/score-ffmpeg")),
		key: func() string {
			raw, _ := os.ReadFile(keyFile)
			return strings.TrimSpace(string(raw))
		}}
	go func() {
		for range time.Tick(time.Second) {
			c.mu.Lock()
			c.holdAll()
			c.mu.Unlock()
		}
	}()
	addr := env("PLUNDARR_LISTEN", ":7576")
	log.Printf("Plundarr's compressor %s listening on %s", version, addr)
	log.Fatal("error: ", (&http.Server{Addr: addr, Handler: c, ReadHeaderTimeout: 10 * time.Second}).ListenAndServe())
}

func (c *compressor) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path == "/healthz" {
		w.Write([]byte("ok"))
		return
	}
	if key := c.key(); key == "" || subtle.ConstantTimeCompare([]byte(key), []byte(r.Header.Get("X-Api-Key"))) != 1 {
		fail(w, http.StatusUnauthorized, "Only Plundarr may ask this.")
		return
	}
	switch r.Method + " " + r.URL.Path {
	case "POST /tick":
		var in squeezeTick
		if !readJSON(w, r, &in) {
			return
		}
		c.mu.Lock()
		c.heard, c.files = time.Now(), in.Files
		c.jobs = slices.DeleteFunc(c.jobs, func(j *squeezing) bool {
			if !slices.Contains(in.Drop, j.st.File) {
				return false
			}
			j.stop()
			return true
		})
		c.holdAll()
		l := []squeezeState{}
		for _, j := range c.jobs {
			l = append(l, j.st)
		}
		c.mu.Unlock()
		reply(w, 200, l)
	case "POST /job":
		var in squeezeJob
		if !readJSON(w, r, &in) {
			return
		}
		if !path.IsAbs(in.File) || in.Out != in.File+smallTail {
			fail(w, http.StatusBadRequest, "That isn't a file it can make smaller.")
			return
		}
		i, err := os.Stat(in.File)
		if err != nil {
			fail(w, http.StatusNotFound, "That file isn't there.")
			return
		}
		c.mu.Lock()
		defer c.mu.Unlock()
		if len(c.jobs) >= mostAtOnce || slices.ContainsFunc(c.jobs, func(j *squeezing) bool { return j.st.File == in.File }) {
			fail(w, http.StatusConflict, "It is still busy.")
			return
		}
		ctx, stop := context.WithCancel(context.Background())
		j := &squeezing{compressor: c, stop: stop, st: squeezeState{File: in.File, Stamp: stampOf(i), Stage: "trying"}}
		c.jobs = append(c.jobs, j)
		c.holdAll()
		go j.work(ctx, in)
		ok(w)
	default:
		http.NotFound(w, r)
	}
}

// holdAll lets as many files go on as Plundarr said last, the oldest first. The caller has the lock.
func (c *compressor) holdAll() {
	n := c.files
	if time.Since(c.heard) > leash {
		n = 0
	}
	for _, j := range c.jobs {
		j.may = n > 0
		if j.st.Result == nil {
			n--
		}
		j.hold()
	}
}

// hold stops or continues the program that runs. The caller has the lock.
func (c *squeezing) hold() {
	still := !c.may && c.st.Result == nil
	if still && c.since.IsZero() {
		c.since = time.Now()
	} else if !still && !c.since.IsZero() {
		c.idle += time.Since(c.since)
		c.since = time.Time{}
	}
	c.st.Paused = still
	if c.cmd == nil || c.cmd.Process == nil {
		return
	}
	sig := syscall.SIGCONT
	if still {
		sig = syscall.SIGSTOP
	}
	syscall.Kill(-c.cmd.Process.Pid, sig)
}

// allowed waits until it may go on.
func (c *squeezing) allowed(ctx context.Context) error {
	for {
		c.mu.Lock()
		yes := c.may
		c.mu.Unlock()
		if yes || ctx.Err() != nil {
			return ctx.Err()
		}
		select {
		case <-ctx.Done():
		case <-time.After(200 * time.Millisecond):
		}
	}
}

// run runs a program that stands still when it has to, and hands over what it prints line by line.
func (c *squeezing) run(ctx context.Context, each func(string), name string, args ...string) error {
	if err := c.allowed(ctx); err != nil {
		return err
	}
	cmd := exec.Command(name, args...)
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	out, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	var said bytes.Buffer
	cmd.Stderr = &lastWords{b: &said}
	c.mu.Lock()
	if err = cmd.Start(); err == nil {
		c.cmd = cmd
		lastAtDisk(cmd.Process.Pid)
		c.hold()
	}
	c.mu.Unlock()
	if err != nil {
		return err
	}
	over := make(chan struct{})
	go func() {
		select {
		case <-ctx.Done():
			syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL)
		case <-over:
		}
	}()
	lines := bufio.NewScanner(out)
	lines.Buffer(nil, 4<<20)
	for lines.Scan() {
		if each != nil {
			each(lines.Text())
		}
	}
	io.Copy(io.Discard, out)
	c.mu.Lock() // so nobody gets a signal under this number after it is gone
	c.cmd = nil
	c.mu.Unlock()
	syscall.Kill(-cmd.Process.Pid, syscall.SIGCONT)
	err = cmd.Wait()
	close(over)
	if ctx.Err() != nil {
		return ctx.Err()
	}
	if err != nil {
		l := strings.Split(strings.TrimSpace(said.String()), "\n")
		return fmt.Errorf("%s: %v: %s", filepath.Base(name), err, l[len(l)-1])
	}
	return nil
}

// lastAtDisk lets everyone else read first.
func lastAtDisk(pid int) {
	const process, idle = 1, 3 << 13
	syscall.Syscall(syscall.SYS_IOPRIO_SET, process, uintptr(pid), idle)
}

// lastWords keeps the last few thousand letters of what a program says.
type lastWords struct{ b *bytes.Buffer }

func (t *lastWords) Write(p []byte) (int, error) {
	if t.b.Len() > 32<<10 {
		t.b.Next(t.b.Len() - 4<<10)
	}
	return t.b.Write(p)
}

func (c *squeezing) stage(name string, done, speed float64) {
	c.mu.Lock()
	c.st.Stage, c.st.Done, c.st.Speed = name, min(max(done, 0), 1), speed
	c.mu.Unlock()
}

func (c *squeezing) work(ctx context.Context, j squeezeJob) {
	start := time.Now()
	r, err := c.squeeze(ctx, j)
	if err != nil {
		r = &shrunk{Why: err.Error()}
	}
	if !r.OK {
		os.Remove(j.Out)
	}
	c.mu.Lock()
	idle := c.idle
	if !c.since.IsZero() {
		idle += time.Since(c.since)
	}
	r.Seconds = math.Round((time.Since(start) - idle).Seconds())
	c.stop()
	c.st = squeezeState{File: j.File, Stamp: c.st.Stamp, Result: r}
	c.holdAll() // the next one may go on
	c.mu.Unlock()
}

// ---- what is in a file

type track struct {
	Index       int
	Codec       string            `json:"codec_name"`
	Tag         string            `json:"codec_tag_string"`
	Kind        string            `json:"codec_type"`
	Profile     string            `json:"profile"`
	Pixels      string            `json:"pix_fmt"`
	Width       int               `json:"width"`
	Height      int               `json:"height"`
	Shape       string            `json:"sample_aspect_ratio"`
	Lines       string            `json:"field_order"`
	Transfer    string            `json:"color_transfer"`
	Primaries   string            `json:"color_primaries"`
	Space       string            `json:"color_space"`
	Range       string            `json:"color_range"`
	Rate        string            `json:"r_frame_rate"`
	Average     string            `json:"avg_frame_rate"`
	Channels    int               `json:"channels"`
	Disposition map[string]int    `json:"disposition"`
	Tags        map[string]string `json:"tags"`
	Side        []struct {
		Kind string `json:"side_data_type"`
	} `json:"side_data_list"`
}

// chapters says whether it is the track in which mp4 keeps the names of the chapters. A new one is made for the copy.
func (x *track) chapters() bool { return x.Kind == "data" && x.Tag == "text" }

// arranged are the tracks without the names of the chapters and with covers last, because a new mp4 puts those elsewhere.
func (v *contents) arranged() (l []track) {
	var covers []track
	for _, x := range v.Streams {
		switch {
		case x.chapters():
		case x.Disposition["attached_pic"] == 1:
			covers = append(covers, x)
		default:
			l = append(l, x)
		}
	}
	return append(l, covers...)
}

type contents struct {
	Streams  []track
	Chapters []struct {
		Start string `json:"start_time"`
		Tags  map[string]string
	}
	Format struct {
		Name     string `json:"format_name"`
		Duration string
		Size     string
		Start    string `json:"start_time"`
	}
}

func (v *contents) long() float64 { return digits(v.Format.Duration) }

func digits(s string) float64 {
	f, err := strconv.ParseFloat(s, 64)
	if err != nil || math.IsNaN(f) || math.IsInf(f, 0) {
		return 0
	}
	return f
}

func fraction(s string) float64 {
	a, b, two := strings.Cut(s, "/")
	if !two {
		return digits(a)
	}
	if digits(b) == 0 {
		return 0
	}
	return digits(a) / digits(b)
}

// picture is the place of the film itself among the video tracks, which can also be covers. -1 when that isn't clear.
func (v *contents) picture() (nth int, t *track) {
	n, nth := 0, -1
	for i := range v.Streams {
		x := &v.Streams[i]
		if x.Kind != "video" {
			continue
		}
		if x.Disposition["attached_pic"] == 0 && x.Codec != "mjpeg" && x.Codec != "png" {
			if nth >= 0 {
				return -1, nil
			}
			nth, t = n, x
		}
		n++
	}
	return nth, t
}

func (c *squeezing) look(ctx context.Context, file string) (*contents, error) {
	var raw strings.Builder
	err := c.run(ctx, func(l string) { raw.WriteString(l + "\n") }, c.probe, "-v", "error", "-show_format", "-show_streams", "-show_chapters", "-of", "json", file)
	if err != nil {
		return nil, err
	}
	var v contents
	if err := json.Unmarshal([]byte(raw.String()), &v); err != nil || len(v.Streams) == 0 {
		return nil, errors.New("ffprobe gave no answer")
	}
	return &v, nil
}

// leave says why a file is better left as it is, or nothing.
func (v *contents) leave(also bool) string {
	_, t := v.picture()
	switch {
	case t == nil:
		return "It has more than one picture track, or none."
	case t.Codec != "h264" && !(also && t.Codec == "hevc"):
		return "It is in an efficient format already."
	case t.Transfer == "smpte2084" || t.Transfer == "arib-std-b67" || len(t.Side) > 0 && slices.ContainsFunc(t.Side, func(s struct {
		Kind string `json:"side_data_type"`
	}) bool {
		return strings.Contains(s.Kind, "DOVI") || strings.Contains(s.Kind, "Rotation") || strings.Contains(s.Kind, "Display Matrix")
	}):
		return "Its colours or its shape would get lost."
	case t.Pixels != "yuv420p" && t.Pixels != "yuvj420p" && !(t.Pixels == "yuv420p10le" && t.Codec == "hevc"):
		return "The graphics chip can't read its kind of picture."
	case t.Lines != "" && t.Lines != "progressive" && t.Lines != "unknown":
		return "It is interlaced."
	case v.long() < 120 || fraction(t.Average) == 0:
		return "Its length or speed isn't clear."
	case !strings.Contains(v.Format.Name, "matroska") && !strings.Contains(v.Format.Name, "mp4"):
		return "Its container can't hold the new format."
	}
	return ""
}

// ---- making the copy

func chip() []string {
	return []string{"-init_hw_device", "vaapi=va:" + env("PLUNDARR_CHIP", "/dev/dri/renderD128"), "-init_hw_device", "qsv=qs@va", "-hwaccel", "vaapi", "-hwaccel_output_format", "vaapi"}
}

// encoder are the settings for the track nth of the video tracks. A full picture at least every 4 seconds keeps skipping quick.
// The quickest preset looks the same at the same quality, and the files are about 5% bigger. vpp_qsv, or the usual time base, would move pictures of an uneven film to even times.
func encoder(nth, quality int, t *track) []string {
	n := ":v:" + strconv.Itoa(nth)
	every := max(24, int(math.Round(fraction(t.Average)*4)))
	a := []string{"-filter" + n, "scale_vaapi=format=p010,hwmap=derive_device=qsv,format=qsv", "-enc_time_base" + n, "demux", "-c" + n, "hevc_qsv", "-profile" + n, "main10", "-preset" + n, "veryfast", "-global_quality" + n, strconv.Itoa(quality),
		"-extbrc" + n, "1", "-look_ahead_depth" + n, "40", "-b_strategy" + n, "1", "-bf" + n, "7", "-g" + n, strconv.Itoa(every)}
	for name, v := range map[string]string{"-color_primaries": t.Primaries, "-color_trc": t.Transfer, "-colorspace": t.Space, "-color_range": t.Range} {
		if v != "" && v != "unknown" && v != "reserved" {
			a = append(a, name+n, v)
		}
	}
	return a
}

// old are notes in a file about the picture it had: Jellyfin would show the old bitrate.
var oldNotes = []string{"BPS", "NUMBER_OF_BYTES", "NUMBER_OF_FRAMES", "_STATISTICS_WRITING_APP", "_STATISTICS_WRITING_DATE_UTC", "_STATISTICS_TAGS", "ENCODER_SETTINGS"}

func wholeArgs(v *contents, file, out string, quality int) []string {
	nth, t := v.picture()
	a := append([]string{"-hide_banner", "-nostdin", "-v", "error", "-y", "-progress", "pipe:1", "-stats_period", "1"}, chip()...)
	a = append(a, "-copyts", "-i", file, "-map", "0", "-map_metadata", "0", "-map_chapters", "0", "-c", "copy", "-max_muxing_queue_size", "4096")
	for i := range v.Streams {
		if x := &v.Streams[i]; x.chapters() {
			a = append(a, "-map", "-0:"+strconv.Itoa(x.Index)) // or the copy has them twice
		}
	}
	a = append(a, encoder(nth, quality, t)...)
	n := ":v:" + strconv.Itoa(nth)
	a = append(a, "-fps_mode"+n, "passthrough")
	// Once one track is told what it is, ffmpeg keeps that of the others. Otherwise it calls the first subtitles the usual ones.
	is := []string{}
	for k, on := range t.Disposition {
		if on == 1 {
			is = append(is, k)
		}
	}
	slices.Sort(is)
	a = append(a, "-disposition"+n, cmp.Or(strings.Join(is, "+"), "0"))
	for _, k := range oldNotes {
		for tag := range t.Tags {
			if u := strings.ToUpper(tag); u == k || strings.HasPrefix(u, k+"-") {
				a = append(a, "-metadata:s"+n, tag+"=")
			}
		}
	}
	if strings.Contains(v.Format.Name, "mp4") {
		return append(a, "-tag"+n, "hvc1", "-movflags", "+faststart", "-f", "mp4", out)
	}
	return append(a, "-default_mode", "passthrough", "-f", "matroska", out)
}

// atPlaces spreads pieces over a film, away from the titles at both ends.
func atPlaces(n int, seconds float64) (l []float64) {
	for i := range n {
		l = append(l, seconds*(0.08+0.8*(float64(i)+0.5)/float64(n)))
	}
	return l
}

func (c *squeezing) squeeze(ctx context.Context, j squeezeJob) (*shrunk, error) {
	was, err := os.Stat(j.File)
	if err != nil {
		return nil, err
	}
	v, err := c.look(ctx, j.File)
	if err != nil {
		return nil, err
	}
	if why := v.leave(j.Also); why != "" {
		return &shrunk{Skip: true, Why: why, Was: was.Size()}, nil
	}
	quality, why, err := c.try(ctx, j.File, v)
	if err != nil || why != "" {
		return &shrunk{Skip: true, Why: why, Was: was.Size()}, err
	}
	c.stage("compressing", 0, 0)
	begun, idle := time.Now(), c.stood()
	_, t := v.picture()
	rate := fraction(t.Average)
	err = c.run(ctx, func(l string) {
		// By the pictures that are done: the time ffmpeg tells stands still while it waits for a rare subtitle.
		if k, x, _ := strings.Cut(l, "="); k == "frame" && digits(x) > 0 {
			at := digits(x) / rate
			c.stage("compressing", at/v.long(), at/max(1, (time.Since(begun)-(c.stood()-idle)).Seconds()))
		}
	}, c.ffmpeg, wholeArgs(v, j.File, j.Out, quality)...)
	if err != nil {
		return nil, err
	}
	r := &shrunk{Was: was.Size(), Quality: quality}
	if err := c.check(ctx, j, v, r); err != nil {
		return nil, err
	}
	if now, err := os.Stat(j.File); err != nil || now.Size() != was.Size() || !now.ModTime().Equal(was.ModTime()) {
		return nil, errors.New("the original was changed meanwhile")
	}
	return r, nil
}

func (c *squeezing) stood() time.Duration {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.since.IsZero() {
		return c.idle + time.Since(c.since)
	}
	return c.idle
}

// try makes a few pieces smaller first. It finds the quality that nobody sees a difference with, and whether the file would become
// smaller at all: grainy films don't always.
func (c *squeezing) try(ctx context.Context, file string, v *contents) (quality int, why string, err error) {
	dir, err := os.MkdirTemp("", "try")
	if err != nil {
		return 0, "", err
	}
	defer os.RemoveAll(dir)
	nth, t := v.picture()
	var pieces []string
	for i, at := range atPlaces(trialAt, v.long()) {
		p := filepath.Join(dir, strconv.Itoa(i)+".mkv")
		if err := c.run(ctx, nil, c.ffmpeg, "-nostdin", "-v", "error", "-y", "-ss", fmt.Sprintf("%.3f", max(0, at-runUp)), "-i", file, "-map", "0:v:"+strconv.Itoa(nth), "-map_chapters", "-1", "-c", "copy", "-t", fmt.Sprint(runUp+pieceLong), p); err != nil {
			return 0, "", err
		}
		pieces = append(pieces, p)
	}
	type result struct{ score, low, share float64 }
	seen := map[int]*result{}
	rate := fraction(t.Average)
	from := (math.Floor(runUp*rate) + 0.5) / rate
	steps := 0
	one := func(q int) (*result, error) {
		if seen[q] != nil {
			return seen[q], nil
		}
		var was, now int64
		var all []float64
		for i, p := range pieces {
			out := p + ".small.mkv"
			a := append([]string{"-nostdin", "-v", "error", "-y"}, chip()...)
			a = append(append(a, "-i", p), encoder(0, q, t)...)
			if err := c.run(ctx, nil, c.ffmpeg, append(a, "-fps_mode:v:0", "passthrough", out)...); err != nil {
				return nil, err
			}
			was, now = was+sizeOf(p), now+sizeOf(out)
			l, err := c.score(ctx, p, out, from, pieceLong)
			if err != nil {
				return nil, err
			}
			all = append(all, l...)
			c.stage("trying", (float64(steps)+float64(i+1)/float64(len(pieces)))/3, 0)
		}
		steps++
		r := &result{share: float64(now) / float64(max(was, 1))}
		r.score, r.low = sumUp(all)
		seen[q] = r
		log.Printf("%s at quality %d: %.0f%% of the size, score %.1f, worst moments %.1f", path.Base(file), q, 100*r.share, r.score, r.low)
		return r, nil
	}
	folder := path.Dir(file)
	c.mu.Lock()
	q := cmp.Or(c.liked[folder], startAt)
	c.mu.Unlock()
	const much = "It wouldn't get much smaller without looking worse."
	best, fair := 0, 0
	for best == 0 || seen[best+1] == nil {
		r, err := one(q)
		if err != nil {
			return 0, "", err
		}
		next := nextQuality(q, r.score, r.low)
		if r.score >= goodScore && r.low >= goodLow {
			best = max(best, q)
			if next = min(next, coarsest); next <= q || seen[next] != nil {
				break
			}
		} else {
			if r.share <= worthwhile && r.score >= fairScore && r.low >= fairLow {
				fair = q // the next ones are better still
			}
			if best > 0 {
				break // the one before was right
			}
			if r.share > worthwhile || q == finest { // better would be even bigger
				break
			}
			if next = max(next, finest); seen[next] != nil {
				next = q - 1
			}
		}
		q = next
	}
	switch {
	case best > 0 && seen[best].share <= worthwhile:
		q = best
	case fair > 0:
		q = fair
	default:
		return 0, much, nil
	}
	c.mu.Lock()
	if c.liked == nil {
		c.liked = map[string]int{}
	}
	c.liked[folder] = q
	c.mu.Unlock()
	return q, "", nil
}

// nextQuality guesses from one try which quality is just good enough. It is q itself when that is the one.
func nextQuality(q int, score, low float64) int {
	spare := min(score-goodScore, low-goodLow) / perStep
	if spare < 0 {
		return q + int(math.Floor(spare))
	}
	return q + int(spare*0.8) // rather a little too good than another try
}

func sizeOf(file string) int64 {
	i, err := os.Stat(file)
	if err != nil {
		return 0
	}
	return i.Size()
}

// ---- comparing the two

// score gives a VMAF score per picture for a piece of both files, or for both whole when long is 0.
func (c *squeezing) score(ctx context.Context, was, now string, at, long float64) ([]float64, error) {
	f, err := os.CreateTemp("", "score*.json")
	if err != nil {
		return nil, err
	}
	f.Close()
	defer os.Remove(f.Name())
	var cut []string
	if long > 0 {
		cut = []string{"-ss", fmt.Sprintf("%.4f", at), "-t", fmt.Sprint(long)}
	}
	// Containers round the time of a picture differently, so they are paired by number.
	same := "format=yuv420p10le,settb=AVTB,setpts=N"
	// Every 5th picture, not every 4th: the encoder gives every 8th picture more, so that would always meet the same kind.
	a := append(append([]string{"-nostdin", "-v", "error"}, cut...), "-i", now)
	a = append(append(a, cut...), "-i", was, "-filter_complex",
		"[0:v:0]"+same+"[a];[1:v:0]"+same+"[b];[a][b]libvmaf=n_threads=2:n_subsample=5:log_fmt=json:log_path="+f.Name(), "-f", "null", "-")
	if err := c.run(ctx, nil, c.scorer[0], append(slices.Clone(c.scorer[1:]), a...)...); err != nil {
		return nil, err
	}
	raw, err := os.ReadFile(f.Name())
	if err != nil {
		return nil, err
	}
	return readScores(raw)
}

func readScores(raw []byte) (l []float64, err error) {
	var x struct {
		Frames []struct{ Metrics struct{ VMAF *float64 } }
	}
	if err := json.Unmarshal(raw, &x); err != nil {
		return nil, err
	}
	for _, p := range x.Frames {
		if p.Metrics.VMAF == nil {
			return nil, errors.New("a picture has no score")
		}
		l = append(l, *p.Metrics.VMAF)
	}
	if len(l) == 0 {
		return nil, errors.New("there was nothing to compare")
	}
	return l, nil
}

// sumUp gives the average, and what 19 of 20 pictures are better than.
func sumUp(l []float64) (score, low float64) {
	if len(l) == 0 {
		return 0, 0
	}
	l = slices.Sorted(slices.Values(l))
	for _, v := range l {
		score += v
	}
	return score / float64(len(l)), l[len(l)/20]
}

// packets is what a track consists of. Pictures aren't stored in the order they are shown in, so their times are added up.
type packets struct {
	N           int
	Bytes       int64
	Sum         float64
	First, Last float64
}

func (c *squeezing) count(ctx context.Context, file string, from, to float64) (map[int]*packets, error) {
	all, size, read := map[int]*packets{}, float64(max(sizeOf(file), 1)), 0.0
	err := c.run(ctx, func(l string) {
		p := strings.Split(l, ",")
		if len(p) < 3 {
			return
		}
		i, err := strconv.Atoi(p[0])
		if err != nil {
			return
		}
		t := all[i]
		if t == nil {
			t = &packets{First: math.Inf(1), Last: math.Inf(-1)}
			all[i] = t
		}
		b := digits(p[2])
		t.N++
		t.Bytes += int64(b)
		if p[1] != "N/A" {
			at := digits(p[1])
			t.Sum, t.First, t.Last = t.Sum+at, min(t.First, at), max(t.Last, at)
		}
		if read += b; t.N%2000 == 0 {
			c.stage("checking", from+(to-from)*read/size, 0)
		}
	}, c.probe, "-v", "error", "-show_entries", "packet=stream_index,pts_time,size", "-of", "csv=p=0", file)
	return all, err
}

// check refuses a copy that isn't complete, or that looks worse than the pieces promised.
func (c *squeezing) check(ctx context.Context, j squeezeJob, was *contents, r *shrunk) error {
	c.stage("checking", 0, 0)
	now, err := c.look(ctx, j.Out)
	if err != nil {
		return err
	}
	if err := sameContents(was, now); err != nil {
		return err
	}
	a, err := c.count(ctx, j.File, 0, 0.4)
	if err != nil {
		return err
	}
	b, err := c.count(ctx, j.Out, 0.4, 0.6)
	if err != nil {
		return err
	}
	_, t := was.picture()
	if err := samePackets(was.arrange(a), now.arrange(b), slices.IndexFunc(was.arranged(), func(x track) bool { return x.Index == t.Index })); err != nil {
		return err
	}
	var all []float64
	rate := fraction(t.Average)
	for i, at := range atPlaces(checkAt, was.long()) {
		// Halfway between two pictures, so both files start with the same one.
		at = a[t.Index].First + (math.Floor(at*rate)+0.5)/rate
		l, err := c.score(ctx, j.File, j.Out, at, pieceLong)
		if err != nil {
			return err
		}
		all = append(all, l...)
		c.stage("checking", 0.6+0.4*float64(i+1)/checkAt, 0)
	}
	r.Score, r.Low = sumUp(all)
	if r.Score < wholeScore || r.Low < wholeLow {
		r.Skip, r.Why = true, fmt.Sprintf("The smaller copy didn't look good enough: %.1f of 100.", r.Score)
		return nil
	}
	if r.Now = sizeOf(j.Out); r.Now == 0 || float64(r.Now) > 0.9*float64(r.Was) {
		r.Skip, r.Why = true, "It wouldn't get much smaller without looking worse."
		return nil
	}
	r.OK = true
	return nil
}

// sameContents compares what the two say they hold.
func sameContents(was, now *contents) error {
	x, y := was.arranged(), now.arranged()
	if len(x) != len(y) {
		return fmt.Errorf("the copy has %d tracks instead of %d", len(y), len(x))
	}
	if len(was.Chapters) != len(now.Chapters) {
		return fmt.Errorf("the copy has %d chapters instead of %d", len(now.Chapters), len(was.Chapters))
	}
	for i := range was.Chapters {
		if math.Abs(digits(was.Chapters[i].Start)-digits(now.Chapters[i].Start)) > 0.1 {
			return errors.New("the copy's chapters are at other places")
		}
	}
	if d := math.Abs(was.long() - now.long()); d > 1 {
		return fmt.Errorf("the copy's length differs by %.1f seconds", d)
	}
	_, film := was.picture()
	for i := range x {
		a, b := x[i], y[i]
		codec := a.Codec
		if a.Index == film.Index {
			codec = "hevc"
		}
		none := func(s string) string { return strings.Trim(cmp.Or(s, "und"), " ") }
		switch {
		case b.Kind != a.Kind || b.Codec != codec:
			return fmt.Errorf("track %d of the copy is %s instead of %s", i, b.Codec, codec)
		case none(a.Tags["language"]) != none(b.Tags["language"]) || a.Tags["title"] != b.Tags["title"]:
			return fmt.Errorf("track %d of the copy lost its name or language", i)
		case a.Index != b.Index && (a.Kind == "audio" || a.Kind == "subtitle"):
			return fmt.Errorf("track %d of the copy has another number", i) // saved subtitles go by it
		case a.Channels != b.Channels || a.Width != b.Width || a.Height != b.Height:
			return fmt.Errorf("track %d of the copy has another size", i)
		case a.Disposition["default"] != b.Disposition["default"] || a.Disposition["forced"] != b.Disposition["forced"] || a.Disposition["hearing_impaired"] != b.Disposition["hearing_impaired"]:
			return fmt.Errorf("track %d of the copy lost whether it is the usual one", i)
		}
		if a.Index == film.Index {
			for _, p := range [][2]string{{a.Transfer, b.Transfer}, {a.Primaries, b.Primaries}, {a.Space, b.Space}} {
				if p[0] != "" && p[0] != "unknown" && p[0] != p[1] {
					return errors.New("the copy has other colours")
				}
			}
			if s, n := fraction(strings.Replace(a.Shape, ":", "/", 1)), fraction(strings.Replace(b.Shape, ":", "/", 1)); s > 0 && math.Abs(s-cmp.Or(n, 1)) > 0.01 {
				return errors.New("the copy has another shape")
			}
		}
	}
	return nil
}

func (v *contents) arrange(all map[int]*packets) map[int]*packets {
	m := map[int]*packets{}
	for i, x := range v.arranged() {
		if p := all[x.Index]; p != nil {
			m[i] = p
		}
	}
	return m
}

// samePackets compares what is really in them: every picture at its own time, and all else untouched.
func samePackets(was, now map[int]*packets, film int) error {
	if was[film] == nil || now[film] == nil {
		return errors.New("there is no picture")
	}
	shift := now[film].First - was[film].First // the same for all, or sound and subtitles would be off
	if math.Abs(shift) > 0.05 {
		return fmt.Errorf("the copy starts %.2f seconds off", shift)
	}
	for i, a := range was {
		b := now[i]
		if b == nil || b.N != a.N {
			n := 0
			if b != nil {
				n = b.N
			}
			return fmt.Errorf("track %d of the copy has %d parts instead of %d", i, n, a.N)
		}
		if i != film && a.Bytes != b.Bytes {
			return fmt.Errorf("track %d of the copy isn't the same", i)
		}
		if math.IsInf(a.First, 0) {
			continue
		}
		if math.Abs(b.First-a.First-shift) > 0.02 || math.Abs(b.Last-a.Last-shift) > 0.02 || math.Abs((b.Sum-a.Sum)/float64(a.N)-shift) > 0.005 {
			return fmt.Errorf("track %d of the copy is out of step", i)
		}
	}
	return nil
}
