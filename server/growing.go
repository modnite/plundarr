package main

import (
	"context"
	"crypto/sha1"
	"encoding/hex"
	"errors"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	pieceLook  = time.Second      // how often to ask which pieces have arrived while someone waits for one
	pieceTrust = 4 * time.Second  // a piece shared with another file can't be checked here, so it gets time to reach the disk
	pieceWait  = 10 * time.Minute // give up when nothing new arrives for this long
)

// growing is a file inside a torrent that is still downloading. It can be read like a whole file: a read waits until the
// part it needs has arrived and matches its checksum.
type growing struct {
	q    *qbit
	hash string
	file qbFile

	mu     sync.Mutex
	piece  int64 // size of a piece
	offset int64 // where the file starts, counted from the start of the torrent
	sums   []string
	good   map[int64]bool
	seen   map[int64]time.Time
	states []int
	asked  time.Time
	paths  []string

	times, stutters bool // whether it has been looked at for display times, and lacks them
}

func openGrowing(ctx context.Context, q *qbit, hash string, index int) (*growing, error) {
	g := &growing{q: q, hash: hash, good: map[int64]bool{}, seen: map[int64]time.Time{}}
	h := url.Values{"hash": {hash}}
	var files []qbFile
	if err := q.call(ctx, "GET", "torrents/files", h, &files); err != nil {
		return nil, err
	}
	var before int64
	found := false
	for i, f := range files {
		if f.Index == index || f.Index == 0 && i == index {
			g.file, found = f, true
			break
		}
		before += f.Size
	}
	if !found || len(g.file.Pieces) != 2 {
		return nil, errors.New("that file isn't in the download")
	}
	var props struct {
		PieceSize int64 `json:"piece_size"`
	}
	if err := q.call(ctx, "GET", "torrents/properties", h, &props); err != nil {
		return nil, err
	}
	if props.PieceSize <= 0 {
		return nil, errors.New("the download has no file list yet")
	}
	g.piece, g.offset = props.PieceSize, before
	// Some torrents line every file up with a piece, using filler that isn't listed.
	if before/g.piece != g.file.Pieces[0] {
		g.offset = g.file.Pieces[0] * g.piece
	}
	if err := q.call(ctx, "GET", "torrents/pieceHashes", h, &g.sums); err != nil {
		return nil, err
	}
	return g, g.look(ctx)
}

// look refreshes which pieces have arrived. The caller holds no lock.
func (g *growing) look(ctx context.Context) error {
	g.mu.Lock()
	defer g.mu.Unlock()
	if time.Since(g.asked) < pieceLook {
		return nil
	}
	var st []int
	if err := g.q.call(ctx, "GET", "torrents/pieceStates", url.Values{"hash": {g.hash}}, &st); err != nil {
		return err
	}
	list, err := g.q.torrents(ctx, g.hash)
	if err != nil {
		return err
	}
	if len(list) == 0 {
		return errors.New("the download was removed")
	}
	g.states, g.asked, g.paths = st, time.Now(), nil
	for n := range g.seen { // the same torrent can be removed and started again
		if !g.done(n) {
			delete(g.seen, n)
			delete(g.good, n)
		}
	}
	for _, dir := range []string{list[0].DownloadPath, list[0].SavePath} {
		if dir != "" {
			p := path.Join(dir, g.file.Name)
			g.paths = append(g.paths, p, p+".!qB")
		}
	}
	return nil
}

func (g *growing) open() (*os.File, error) {
	g.mu.Lock()
	paths := g.paths
	g.mu.Unlock()
	for _, p := range paths {
		if f, err := os.Open(p); err == nil {
			return f, nil
		}
	}
	return nil, errors.New("Plundarr can't see the download's folder")
}

// arrived reads only what is there.
type arrived struct {
	g *growing
	f *os.File
}

var errNotThere = errors.New("it isn't there yet")

func (a arrived) ReadAt(b []byte, at int64) (int, error) {
	for n := (a.g.offset + at) / a.g.piece; n <= (a.g.offset+at+int64(len(b))-1)/a.g.piece; n++ {
		if !a.g.ready(a.f, n) {
			return 0, errNotThere
		}
	}
	return a.f.ReadAt(b, at)
}

// choppy says whether it would stutter, and whether that can be told already. The answer is kept once there is one.
func (g *growing) choppy() (bad, sure bool) {
	if videoKind(g.file.Name) != "video/mp4" || g.piece == 0 {
		return false, true
	}
	g.mu.Lock()
	sure, bad = g.times, g.stutters
	g.mu.Unlock()
	if sure {
		return bad, true
	}
	f, err := g.open()
	if err != nil {
		return false, true
	}
	defer f.Close()
	if bad, err = choppy(arrived{g, f}, g.file.Size); errors.Is(err, errNotThere) {
		return false, false
	}
	if g.mu.Lock(); bad {
		log.Printf("%s has no display times, so it can't be watched before it is saved", g.file.Name)
	}
	g.times, g.stutters = true, bad
	g.mu.Unlock()
	return bad, true
}

func (g *growing) done(n int64) bool { return n >= 0 && n < int64(len(g.states)) && g.states[n] == 2 }

// ready says whether a piece can be read now.
func (g *growing) ready(f io.ReaderAt, n int64) bool {
	g.mu.Lock()
	have, good := g.done(n), g.good[n]
	first, ok := g.seen[n]
	if have && !ok {
		first = time.Now()
		g.seen[n] = first
	}
	g.mu.Unlock()
	if good || !have {
		return good
	}
	from := n*g.piece - g.offset
	pass := false
	if from < 0 || from+g.piece > g.file.Size || n >= int64(len(g.sums)) || len(g.sums[n]) != 2*sha1.Size {
		pass = time.Since(first) >= pieceTrust
	} else {
		h := sha1.New()
		c, err := io.Copy(h, io.NewSectionReader(f, from, g.piece))
		pass = err == nil && c == g.piece && hex.EncodeToString(h.Sum(nil)) == g.sums[n]
	}
	if pass {
		g.mu.Lock()
		g.good[n] = true
		g.mu.Unlock()
	}
	return pass
}

func (g *growing) wait(ctx context.Context, f io.ReaderAt, n int64) error {
	for start := time.Now(); !g.ready(f, n); {
		if time.Since(start) > pieceWait {
			return errors.New("nothing arrived for too long")
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(pieceLook / 3):
		}
		if err := g.look(ctx); err != nil && strings.Contains(err.Error(), "removed") {
			return err
		}
	}
	return nil
}

// front is how much of the file has arrived without a gap, counted from the start, and whether its end is there too.
// Players need the end because that is where many files keep their index.
func (g *growing) front() (size int64, end bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	n := g.file.Pieces[0]
	for n <= g.file.Pieces[1] && g.done(n) {
		n++
	}
	return max(0, min(n*g.piece-g.offset, g.file.Size)), g.done(g.file.Pieces[1])
}

// byteRange reads a Range header with one range.
func byteRange(v string, size int64) (from, to int64, partial, ok bool) {
	from, to = 0, size-1
	r, is := strings.CutPrefix(v, "bytes=")
	if !is || strings.Contains(r, ",") {
		return from, to, false, true
	}
	a, b, is := strings.Cut(r, "-")
	if !is {
		return 0, 0, false, false
	}
	x, errA := strconv.ParseInt(a, 10, 64)
	y, errB := strconv.ParseInt(b, 10, 64)
	switch {
	case a == "" && errB == nil && y > 0:
		from = max(0, size-y)
	case errA == nil && x >= 0 && b == "":
		from = x
	case errA == nil && x >= 0 && errB == nil && y >= x:
		from, to = x, min(y, size-1)
	default:
		return 0, 0, false, false
	}
	return from, to, true, from < size
}

func videoKind(name string) string {
	switch strings.ToLower(path.Ext(name)) {
	case ".mp4", ".m4v":
		return "video/mp4"
	case ".mkv":
		return "video/x-matroska"
	case ".webm":
		return "video/webm"
	case ".avi":
		return "video/x-msvideo"
	case ".ts":
		return "video/mp2t"
	}
	return "application/octet-stream"
}

func (g *growing) serve(w http.ResponseWriter, r *http.Request) {
	if err := g.look(r.Context()); err != nil {
		failErr(w, err)
		return
	}
	from, to, partial, ok := byteRange(r.Header.Get("Range"), g.file.Size)
	h := w.Header()
	h.Set("Accept-Ranges", "bytes")
	h.Set("Cache-Control", "no-store")
	size := strconv.FormatInt(g.file.Size, 10)
	if !ok {
		h.Set("Content-Range", "bytes */"+size)
		fail(w, http.StatusRequestedRangeNotSatisfiable, "There is no such part.")
		return
	}
	h.Set("Content-Type", videoKind(g.file.Name))
	h.Set("Content-Length", strconv.FormatInt(to-from+1, 10))
	var f *os.File
	if r.Method != http.MethodHead {
		var err error
		for try := 0; ; try++ { // the file is made when its first piece arrives, and moves when the last one does
			if f, err = g.open(); err == nil || try > 60 {
				break
			}
			select {
			case <-r.Context().Done():
				return
			case <-time.After(pieceLook):
			}
			g.look(r.Context())
		}
		if err != nil {
			h.Del("Content-Length")
			failErr(w, err)
			return
		}
		defer f.Close()
	}
	if partial {
		h.Set("Content-Range", "bytes "+strconv.FormatInt(from, 10)+"-"+strconv.FormatInt(to, 10)+"/"+size)
		w.WriteHeader(http.StatusPartialContent)
	}
	if f == nil {
		return
	}
	if fl, is := w.(http.Flusher); is {
		fl.Flush()
	}
	for at := from; at <= to; {
		n := (g.offset + at) / g.piece
		if g.wait(r.Context(), f, n) != nil {
			return
		}
		next := min((n+1)*g.piece-g.offset, to+1)
		if _, err := io.Copy(w, io.NewSectionReader(f, at, next-at)); err != nil {
			return
		}
		at = next
	}
}
