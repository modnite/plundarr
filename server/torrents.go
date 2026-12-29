package main

import (
	"bytes"
	"cmp"
	"context"
	"crypto/sha1"
	"encoding/base32"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"mime/multipart"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

// Plundarr gives torrents to qBittorrent itself and saves them when they are done, like it does with Usenet downloads. The
// library gets a second name for the same file, so qBittorrent goes on sharing it and it takes no extra space.

const (
	importedTail = "-imported" // category of what is saved, so that Radarr and Sonarr don't try to
	shareLook    = 10 * time.Minute
)

type torrentWay struct {
	q        *qbit
	category string
}

// torrentWay is how Radarr or Sonarr gives torrents to qBittorrent.
func (s *Server) torrentWay(ctx context.Context, engine string) (*torrentWay, error) {
	q := s.torrentClient()
	if q == nil {
		return nil, errLeave
	}
	l, err := s.clients(ctx, engine)
	if err != nil {
		return nil, err
	}
	c := bestClient(l, "QBittorrent")
	if c == nil || !c.Remove {
		return nil, errLeave
	}
	f := indexer{Fields: c.Fields}
	w := &torrentWay{q: q}
	var after string
	var state, layout, soon, late int
	f.field("movieCategory", &w.category)
	f.field("tvCategory", &w.category)
	f.field("movieImportedCategory", &after)
	f.field("tvImportedCategory", &after)
	f.field("initialState", &state)
	f.field("contentLayout", &layout)
	f.field("recentMoviePriority", &soon)
	f.field("recentTvPriority", &soon)
	f.field("olderMoviePriority", &late)
	f.field("olderTvPriority", &late)
	if w.category == "" || after != "" || state != 0 || layout != 0 || soon != 0 || late != 0 { // more than Plundarr does
		return nil, errLeave
	}
	return w, nil
}

// torrentFile is a torrent, or the link that stands for one.
type torrentFile struct {
	hash, magnet string
	raw          []byte
	files        []qbFile // not known of a magnet link
}

var magnetHash = regexp.MustCompile(`(?i)[?&]xt=urn:btih:([a-z0-9]+)`)

func readMagnet(link string) (*torrentFile, error) {
	m := magnetHash.FindStringSubmatch(link)
	if m == nil {
		return nil, errors.New("its magnet link has no number Plundarr knows")
	}
	h := strings.ToLower(m[1])
	if len(h) == 32 {
		b, err := base32.StdEncoding.DecodeString(strings.ToUpper(h))
		if err != nil {
			return nil, errors.New("its magnet link isn't right")
		}
		h = hex.EncodeToString(b)
	}
	if _, err := hex.DecodeString(h); err != nil || len(h) != 40 {
		return nil, errors.New("its magnet link isn't right")
	}
	return &torrentFile{hash: h, magnet: link}, nil
}

// skipBencode gives what follows the value that raw starts with.
func skipBencode(raw []byte, deep int) ([]byte, bool) {
	if len(raw) == 0 || deep > 50 {
		return nil, false
	}
	switch c := raw[0]; {
	case c == 'i':
		n := bytes.IndexByte(raw, 'e')
		return raw[max(n, 0)+1:], n > 0
	case c == 'l' || c == 'd':
		raw = raw[1:]
		for ok := true; ; {
			if len(raw) > 0 && raw[0] == 'e' {
				return raw[1:], true
			}
			if raw, ok = skipBencode(raw, deep+1); !ok {
				return nil, false
			}
		}
	case c >= '0' && c <= '9':
		n := bytes.IndexByte(raw, ':')
		if n < 0 || n > 10 {
			return nil, false
		}
		size, err := strconv.Atoi(string(raw[:n]))
		if err != nil || size > len(raw)-n-1 {
			return nil, false
		}
		return raw[n+1+size:], true
	}
	return nil, false
}

func readTorrent(raw []byte) (*torrentFile, error) {
	bad := errors.New("the site sent something else than a torrent")
	if len(raw) == 0 || raw[0] != 'd' {
		return nil, bad
	}
	for at := raw[1:]; len(at) > 0 && at[0] != 'e'; {
		value, ok := skipBencode(at, 0)
		if !ok {
			return nil, bad
		}
		next, ok := skipBencode(value, 0)
		if !ok {
			return nil, bad
		}
		if string(at[:len(at)-len(value)]) == "4:info" {
			info := value[:len(value)-len(next)]
			if !bytes.Contains(info, []byte("6:pieces")) {
				return nil, errors.New("it is a kind of torrent Plundarr doesn't know")
			}
			h := sha1.Sum(info)
			return &torrentFile{hash: hex.EncodeToString(h[:]), raw: raw, files: torrentFiles(info)}, nil
		}
		at = next
	}
	return nil, bad
}

// bencode reads one value: a number, a text, a list or a map.
func bencode(raw []byte, deep int) (v any, rest []byte, ok bool) {
	rest, ok = skipBencode(raw, deep)
	if !ok {
		return nil, nil, false
	}
	switch raw[0] {
	case 'i':
		n, err := strconv.ParseInt(string(raw[1:len(raw)-len(rest)-1]), 10, 64)
		return n, rest, err == nil
	case 'l', 'd':
		var l []any
		at := raw[1:]
		for at[0] != 'e' {
			var x any
			if x, at, ok = bencode(at, deep+1); !ok {
				return nil, nil, false
			}
			l = append(l, x)
		}
		if raw[0] == 'l' {
			return l, rest, true
		}
		m := map[string]any{}
		for i := 0; i+1 < len(l); i += 2 {
			if k, ok := l[i].(string); ok {
				m[k] = l[i+1]
			}
		}
		return m, rest, true
	}
	return string(raw[bytes.IndexByte(raw, ':')+1 : len(raw)-len(rest)]), rest, true
}

// torrentFiles lists what a torrent holds.
func torrentFiles(info []byte) (l []qbFile) {
	v, _, _ := bencode(info, 0)
	m, _ := v.(map[string]any)
	size := func(m map[string]any) int64 { n, _ := m["length"].(int64); return n }
	many, _ := m["files"].([]any)
	for _, x := range many {
		f, _ := x.(map[string]any)
		parts, _ := f["path"].([]any)
		var name []string
		for _, p := range parts {
			t, _ := p.(string)
			name = append(name, t)
		}
		l = append(l, qbFile{Name: strings.Join(name, "/"), Size: size(f)})
	}
	if name, _ := m["name"].(string); many == nil && name != "" {
		l = append(l, qbFile{Name: name, Size: size(m)})
	}
	return l
}

// torrent gets the torrent of a release.
func (s *Server) torrent(ctx context.Context, f *found) (*torrentFile, error) {
	ctx, cancel := context.WithTimeout(ctx, 2*fetchWait)
	defer cancel()
	link := f.near
	if f.from != nil {
		var err error
		if link, err = f.from.open(ctx, link); err != nil {
			return nil, err
		}
	}
	if strings.HasPrefix(link, "magnet:") {
		return readMagnet(link)
	}
	r, err := http.NewRequestWithContext(ctx, "GET", link, nil)
	if err != nil {
		return nil, errors.New("the site's link isn't right")
	}
	magnet := ""
	c := http.Client{CheckRedirect: func(r *http.Request, via []*http.Request) error {
		if r.URL.Scheme == "magnet" {
			magnet = r.URL.String()
			return http.ErrUseLastResponse
		}
		if len(via) > 9 {
			return errors.New("too many redirects")
		}
		return nil
	}}
	res, err := c.Do(r)
	if err != nil {
		return nil, errors.New("the site doesn't answer")
	}
	defer res.Body.Close()
	if magnet != "" {
		return readMagnet(magnet)
	}
	if res.StatusCode != 200 {
		return nil, fmt.Errorf("the site answered %d", res.StatusCode)
	}
	raw, err := io.ReadAll(io.LimitReader(res.Body, 32<<20))
	if err != nil {
		return nil, errors.New("the site stopped halfway")
	}
	if strings.HasPrefix(string(raw[:min(len(raw), 8)]), "magnet:") {
		return readMagnet(strings.TrimSpace(string(raw)))
	}
	return readTorrent(raw)
}

func (w *torrentWay) add(ctx context.Context, t *torrentFile, limits map[string]string) error {
	var b bytes.Buffer
	m := multipart.NewWriter(&b)
	m.WriteField("category", w.category)
	// The start and end first and the rest in order, so that it can be watched while it comes in.
	m.WriteField("sequentialDownload", "true")
	m.WriteField("firstLastPiecePrio", "true")
	for k, v := range limits {
		m.WriteField(k, v)
	}
	if t.magnet != "" {
		m.WriteField("urls", t.magnet)
	} else if p, err := m.CreateFormFile("torrents", t.hash+".torrent"); err == nil {
		p.Write(t.raw)
	}
	m.Close()
	if err := w.q.send(ctx, "POST", "torrents/add", b.String(), m.FormDataContentType(), nil); err != nil {
		return err
	}
	for range 25 { // it says yes before it has looked at it
		if l, err := w.q.torrents(ctx, t.hash); err == nil && len(l) > 0 {
			return nil
		}
		time.Sleep(200 * time.Millisecond)
	}
	return errors.New("qBittorrent didn't take it")
}

// seedLimits is how long an indexer wants its torrents shared, as set in Radarr or Sonarr.
func (s *Server) seedLimits(ctx context.Context, f *found) map[string]string {
	l, _ := s.indexers(ctx, s.engine(f.engine))
	out := map[string]string{}
	for _, i := range l {
		if i.ID == f.IndexerID {
			var ratio, minutes float64
			i.field("seedCriteria.seedRatio", &ratio)
			i.field("seedCriteria.seedTime", &minutes)
			if ratio > 0 {
				out["ratioLimit"] = strconv.FormatFloat(ratio, 'f', -1, 64)
			}
			if minutes > 0 {
				out["seedingTimeLimit"] = strconv.Itoa(int(minutes))
			}
		}
	}
	return out
}

// sendTorrent gives a torrent to qBittorrent, in the way send does it for Usenet.
func (s *Server) sendTorrent(ctx context.Context, t *target, f *found, want *rules, try int) error {
	w, err := s.torrentWay(ctx, t.Engine)
	if err != nil {
		return errLeave
	}
	type fetched struct {
		file *torrentFile
		err  error
	}
	got := make(chan fetched, 1)
	go func() {
		x, err := s.torrent(ctx, f)
		got <- fetched{x, err}
	}()
	if want != nil {
		if err := s.objects(ctx, t, f, want); err != nil {
			return err
		}
	}
	x := <-got
	if x.err != nil {
		return x.err
	}
	if why := wrongFiles(x.file.files); why != "" && len(x.file.files) > 0 {
		return errors.New(why)
	}
	if l, err := w.q.torrents(ctx, x.file.hash); err != nil || len(l) > 0 { // it has that one already
		return errLeave
	}
	if err := w.add(ctx, x.file, s.seedLimits(ctx, f)); err != nil {
		log.Printf("error: can't send %s to qBittorrent: %v", f.Title, err)
		return errLeave
	}
	// Radarr and Sonarr write these numbers in capitals.
	id := strings.ToUpper(x.file.hash)
	s.sent(t, f, Sent{ID: id, Torrent: true, Try: try, Picked: t.picked}, torrentAbout(f))
	if t.others != nil {
		go s.second(t, f, id, t.others)
	}
	return nil
}

func torrentAbout(f *found) map[string]string {
	about := map[string]string{"downloadClient": "qBittorrent", "downloadClientName": "qBittorrent", "protocol": "2"}
	if f.Seeders != nil {
		about["seeders"] = strconv.Itoa(*f.Seeders)
	}
	return about
}

var torrentDone = []string{"uploading", "stalledUP", "queuedUP", "forcedUP", "stoppedUP", "pausedUP"}

// followTorrents saves the torrents that are done.
func (s *Server) followTorrents(ctx context.Context, engine string, list []Sent, missing map[string]int) error {
	w, err := s.torrentWay(ctx, engine)
	if errors.Is(err, errLeave) {
		for _, x := range list {
			s.done(x)
		}
		return nil
	} else if err != nil {
		return err
	}
	var ids []string
	for _, x := range list {
		ids = append(ids, x.ID)
	}
	for _, x := range list {
		if x.Second != nil { // what follows is about one torrent
			if err := s.race(ctx, w, x, missing); err != nil {
				return err
			}
		}
	}
	list = slices.DeleteFunc(slices.Clone(list), func(x Sent) bool { return x.Second != nil })
	have, err := w.q.torrents(ctx, ids...)
	if err != nil {
		return err
	}
	for _, x := range list {
		n := slices.IndexFunc(have, func(t qbTorrent) bool { return strings.EqualFold(t.Hash, x.ID) })
		if n < 0 {
			if missing[x.ID]++; missing[x.ID] > 20 { // someone removed it
				delete(missing, x.ID)
				s.done(x)
			}
			continue
		}
		missing[x.ID] = 0
		t := have[n]
		if t.Progress < 1 || !slices.Contains(torrentDone, t.State) {
			continue
		}
		if t.Category != w.category && t.Category != w.category+importedTail { // someone keeps it for something else
			s.done(x)
			continue
		}
		if at, ok := s.waits.Load(x.ID); ok && time.Since(at.(time.Time)) < watchedLook {
			continue
		}
		at := time.Now()
		// Radarr and Sonarr look every minute, so it is taken out of their sight first.
		var err error
		if t.Category == w.category {
			err = w.q.file(ctx, t, w.category+importedTail)
		}
		if err == nil {
			err = s.saveTorrent(ctx, x, t.Content)
		}
		if errors.Is(err, errWatched) {
			log.Printf("%s waits: someone is watching the file it replaces", x.Title)
			s.waits.Store(x.ID, time.Now())
			continue
		}
		s.waits.Delete(x.ID)
		if err != nil {
			log.Printf("%s saves %s: %v", s.engine(engine).Name, x.Title, err)
			s.ledger.left(engine, leftSave, x.Title, err.Error())
			if err := w.q.unfile(ctx, t, w.category); err != nil {
				log.Printf("error: can't give %s back to %s: %v", x.Title, s.engine(engine).Name, err)
				continue // again in a second
			}
			s.done(x)
			go s.poke(engine)
			continue
		}
		log.Printf("Saved %s to the library in %.1f s", x.Title, time.Since(at).Seconds())
		s.ledger.own(engine, "saved")
		s.store.Change(func(d *data) {
			delete(d.Sent, x.ID)
			if !slices.Contains(d.Sharing, t.Hash) {
				d.Sharing = append(d.Sharing, t.Hash)
			}
		})
		go s.poke(engine)
	}
	return nil
}

func (s *Server) saveTorrent(ctx context.Context, x Sent, content string) error {
	content = filepath.Clean(content)
	i, err := os.Stat(content)
	if err != nil || !filepath.IsAbs(content) {
		return errors.New("Plundarr can't reach qBittorrent's folder")
	}
	dir, videos := "", []string{content}
	if i.IsDir() {
		dir = content
		if videos, err = videosIn(dir); err != nil {
			return err
		}
	} else if !videoFile.MatchString(content) {
		return errors.New("it isn't a video")
	}
	return s.shelve(ctx, x, dir, videos)
}

// file puts a torrent in another category without moving its files.
func (q *qbit) file(ctx context.Context, t qbTorrent, category string) error {
	h := url.Values{"hashes": {t.Hash}}
	if t.Auto {
		if err := q.call(ctx, "POST", "torrents/setAutoManagement", url.Values{"hashes": {t.Hash}, "enable": {"false"}}, nil); err != nil {
			return err
		}
	}
	h.Set("category", category)
	if q.call(ctx, "POST", "torrents/setCategory", h, nil) == nil {
		return nil
	}
	q.call(ctx, "POST", "torrents/createCategory", url.Values{"category": {category}, "savePath": {""}}, nil) // it wasn't there yet
	return q.call(ctx, "POST", "torrents/setCategory", h, nil)
}

func (q *qbit) unfile(ctx context.Context, t qbTorrent, category string) error {
	h := url.Values{"hashes": {t.Hash}, "category": {category}}
	if err := q.call(ctx, "POST", "torrents/setCategory", h, nil); err != nil || !t.Auto {
		return err
	}
	return q.call(ctx, "POST", "torrents/setAutoManagement", url.Values{"hashes": {t.Hash}, "enable": {"true"}}, nil)
}

// shareLoop removes saved torrents once qBittorrent has stopped them because they were shared enough. The library keeps the video.
func (s *Server) shareLoop(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(shareLook):
		}
		c, cancel := context.WithTimeout(ctx, time.Minute)
		if err := s.shared(c); err != nil {
			log.Print("error: can't look after shared torrents: ", err)
		}
		cancel()
	}
}

func (s *Server) shared(ctx context.Context) error {
	var ids []string
	s.store.Read(func(d *data) { ids = slices.Clone(d.Sharing) })
	q := s.torrentClient()
	if len(ids) == 0 || q == nil {
		return nil
	}
	l, err := q.torrents(ctx, ids...)
	if err != nil {
		return err
	}
	var all struct {
		RatioOn bool    `json:"max_ratio_enabled"`
		Ratio   float64 `json:"max_ratio"`
		TimeOn  bool    `json:"max_seeding_time_enabled"`
		Time    float64 `json:"max_seeding_time"` // minutes
	}
	if err := q.call(ctx, "GET", "app/preferences", nil, &all); err != nil {
		return err
	}
	limit := func(own float64, on bool, general float64) float64 {
		if own == -2 && on {
			return general
		}
		return own
	}
	var stay []string
	for _, t := range l {
		ratio, minutes := limit(t.RatioLimit, all.RatioOn, all.Ratio), limit(t.TimeLimit, all.TimeOn, all.Time)
		stopped := t.State == "stoppedUP" || t.State == "pausedUP"
		enough := ratio >= 0 && t.Ratio >= ratio || minutes >= 0 && t.Shared >= minutes*60
		if stopped && enough && strings.HasSuffix(t.Category, importedTail) {
			if err := q.call(ctx, "POST", "torrents/delete", url.Values{"hashes": {t.Hash}, "deleteFiles": {"true"}}, nil); err == nil {
				log.Printf("%s is shared enough, so qBittorrent lets go of it", cmp.Or(t.Name, t.Hash))
				continue
			}
		}
		stay = append(stay, t.Hash)
	}
	return s.store.Change(func(d *data) { // some may have come in meanwhile
		d.Sharing = slices.DeleteFunc(d.Sharing, func(h string) bool { return slices.Contains(ids, h) && !slices.Contains(stay, h) })
	})
}

// ownTorrents adds what Plundarr gave to qBittorrent itself to the queue of Radarr or Sonarr, which see it within a minute.
func (s *Server) ownTorrents(ctx context.Context, engine string, queue []arrivingRecord) []arrivingRecord {
	mine := map[string]bool{}
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			mine[x.ID] = x.Torrent && x.Engine == engine
		}
	})
	for _, r := range queue {
		delete(mine, strings.ToUpper(r.DownloadID))
	}
	if !slices.Contains(mapValues(mine), true) {
		return queue
	}
	raw, err := json.Marshal(s.events(ctx, engine, time.Now().Add(-14*24*time.Hour)))
	if err != nil {
		return queue
	}
	var past []arrivingRecord
	json.Unmarshal(raw, &past)
	for _, r := range past {
		if r.EventType == "grabbed" && mine[r.DownloadID] {
			r.Protocol = "torrent"
			queue = append(queue, r)
		}
	}
	return queue
}

func mapValues(m map[string]bool) (l []bool) {
	for _, v := range m {
		l = append(l, v)
	}
	return l
}
