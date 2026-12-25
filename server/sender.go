package main

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math/rand/v2"
	"mime/multipart"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
)

// Plundarr sends Usenet downloads to SABnzbd itself and saves them to the library. They get the category Radarr or Sonarr
// looks at, so those list the download like their own. They also save it themselves when Plundarr leaves it, which it does
// with everything out of the ordinary.

// Sent is a download Plundarr started and hasn't finished with.
type Sent struct {
	ID      string       `json:"id"` // SABnzbd's
	Engine  string       `json:"engine"`
	Movie   int          `json:"movieId,omitempty"`
	Series  int          `json:"seriesId,omitempty"`
	Season  int          `json:"seasonNumber,omitempty"`
	Episode int          `json:"episodeId,omitempty"`
	Title   string       `json:"title"`
	Indexer string       `json:"indexer"`
	Size    int64        `json:"size"`
	Quality foundQuality `json:"quality"`
	Try     int          `json:"try"`
	At      time.Time    `json:"at"`
	Left    bool         `json:"left,omitempty"` // to Radarr or Sonarr
	Torrent bool         `json:"torrent,omitempty"`
}

// Event is what happened to a download, in the shape of Radarr's and Sonarr's history.
type Event struct {
	ID         int               `json:"id"`
	EventType  string            `json:"eventType"`
	Date       time.Time         `json:"date"`
	Release    string            `json:"sourceTitle"`
	DownloadID string            `json:"downloadId"`
	Quality    foundQuality      `json:"quality"`
	Languages  json.RawMessage   `json:"languages,omitempty"`
	MovieID    int               `json:"movieId,omitempty"`
	SeriesID   int               `json:"seriesId,omitempty"`
	EpisodeID  int               `json:"episodeId,omitempty"`
	Data       map[string]string `json:"data"`
	Allowed    bool              `json:"allowed,omitempty"` // may be picked again although it failed
	Movie      json.RawMessage   `json:"movie,omitempty"`
	Series     json.RawMessage   `json:"series,omitempty"`
	Episode    json.RawMessage   `json:"episode,omitempty"`
}

const (
	eventsKept = 500
	sendTries  = 3
	checkWait  = 4 * time.Second // for knowing whether a release is complete
	checkAhead = 3               // releases to look at together once one wasn't complete
	checkMost  = 8               // releases to check before settling for one that isn't
	fetchWait  = 6 * time.Second // an indexer that hasn't sent the list of articles by then is passed over
)

var errLeave = errors.New("left to the server")

type sabClient struct {
	base, key, category, complete string
	priority                      int
}

// arrClient is a download client as Radarr and Sonarr have it.
type arrClient struct {
	Kind     string `json:"implementation"`
	On       bool   `json:"enable"`
	Remove   bool   `json:"removeCompletedDownloads"`
	Priority int    `json:"priority"`
	Tags     []int  `json:"tags"`
	Fields   []struct {
		Name  string          `json:"name"`
		Value json.RawMessage `json:"value"`
	} `json:"fields"`
}

func (s *Server) clients(ctx context.Context, engine string) (l []arrClient, err error) {
	err = s.arr(ctx, s.engine(engine), "GET", "downloadclient", nil, &l)
	return l, err
}

func bestClient(l []arrClient, kind string) (best *arrClient) {
	for n, c := range l {
		if c.On && c.Kind == kind && len(c.Tags) == 0 && (best == nil || c.Priority < best.Priority) {
			best = &l[n]
		}
	}
	return best
}

// sab is how Radarr or Sonarr reaches SABnzbd, with the key from SABnzbd's own settings.
func (s *Server) sab(ctx context.Context, engine string) (*sabClient, error) {
	if !s.news.on() {
		return nil, errLeave
	}
	s.news.mu.Lock()
	key, complete := s.news.conf.key, s.news.conf.complete
	s.news.mu.Unlock()
	l, err := s.clients(ctx, engine)
	if err != nil {
		return nil, err
	}
	best := bestClient(l, "Sabnzbd")
	if best == nil || !best.Remove || key == "" || complete == "" {
		return nil, errLeave
	}
	f := indexer{Fields: best.Fields}
	var host, base, category string
	var port, priority int
	var tls bool
	f.field("host", &host)
	f.field("port", &port)
	f.field("urlBase", &base)
	f.field("useSsl", &tls)
	f.field("movieCategory", &category)
	f.field("tvCategory", &category)
	f.field("recentMoviePriority", &priority)
	f.field("recentTvPriority", &priority)
	if host == "" || category == "" {
		return nil, errLeave
	}
	u := url.URL{Scheme: "http", Host: host + ":" + strconv.Itoa(port), Path: path.Join("/", base, "api")}
	if tls {
		u.Scheme = "https"
	}
	return &sabClient{base: u.String(), key: key, category: category, priority: priority, complete: complete}, nil
}

func (c *sabClient) call(ctx context.Context, q url.Values, body io.Reader, kind string, out any) error {
	q.Set("output", "json")
	q.Set("apikey", c.key)
	method := "GET"
	if body != nil {
		method = "POST"
	}
	r, err := http.NewRequestWithContext(ctx, method, c.base+"?"+q.Encode(), body)
	if err != nil {
		return errors.New("SABnzbd's address isn't right")
	}
	if kind != "" {
		r.Header.Set("Content-Type", kind)
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		return errors.New("SABnzbd doesn't answer") // the error itself holds the key
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return fmt.Errorf("SABnzbd answered %d", res.StatusCode)
	}
	if json.NewDecoder(io.LimitReader(res.Body, 16<<20)).Decode(out) != nil {
		return errors.New("SABnzbd gave an answer Plundarr doesn't understand")
	}
	return nil
}

func (c *sabClient) add(ctx context.Context, title string, nzb []byte) (string, error) {
	var b bytes.Buffer
	m := multipart.NewWriter(&b)
	w, err := m.CreateFormFile("name", cleanName(title)+".nzb")
	if err != nil {
		return "", err
	}
	w.Write(nzb)
	m.Close()
	var got struct {
		Status bool     `json:"status"`
		IDs    []string `json:"nzo_ids"`
		Error  string   `json:"error"`
	}
	q := url.Values{"mode": {"addfile"}, "cat": {c.category}, "priority": {strconv.Itoa(c.priority)}, "nzbname": {cleanName(title)}}
	if err := c.call(ctx, q, &b, m.FormDataContentType(), &got); err != nil {
		return "", err
	}
	if !got.Status || len(got.IDs) == 0 {
		return "", errors.New(cmp.Or(got.Error, "SABnzbd didn't take it"))
	}
	return got.IDs[0], nil
}

type sabSlot struct {
	ID      string `json:"nzo_id"`
	Status  string `json:"status"`
	Storage string `json:"storage"`
	Why     string `json:"fail_message"`
}

func (c *sabClient) slots(ctx context.Context, mode string) ([]sabSlot, error) {
	type list struct{ Slots []sabSlot }
	var got struct{ Queue, History list }
	err := c.call(ctx, url.Values{"mode": {mode}, "limit": {"200"}}, nil, "", &got)
	return append(got.Queue.Slots, got.History.Slots...), err
}

func (c *sabClient) forget(ctx context.Context, id string) error {
	var got any
	return c.call(ctx, url.Values{"mode": {"history"}, "name": {"delete"}, "del_files": {"1"}, "archive": {"0"}, "value": {id}}, nil, "", &got)
}

// fetch gets a release's list of articles from the indexer.
func (s *Server) fetch(ctx context.Context, f *found) ([]byte, error) {
	c, cancel := context.WithTimeout(ctx, fetchWait)
	defer cancel()
	r, err := http.NewRequestWithContext(c, "GET", f.near, nil)
	if err != nil {
		return nil, errors.New("the indexer's link isn't right")
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		if ctx.Err() == nil { // else nobody wanted it any more
			s.finder.hush(f.Indexer)
		}
		return nil, errors.New("the indexer doesn't answer")
	}
	defer res.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(res.Body, 64<<20))
	if err != nil {
		if ctx.Err() == nil { // else nobody wanted it any more
			s.finder.hush(f.Indexer)
		}
		return nil, errors.New("the indexer stopped halfway")
	}
	if res.StatusCode != 200 {
		return nil, fmt.Errorf("the indexer answered %d", res.StatusCode)
	}
	doc, err := parseNzb(bytes.NewReader(raw))
	if err != nil || len(doc.Files) == 0 || len(doc.Files[0].Segments) == 0 {
		return nil, errors.New("the indexer sent something else than a download")
	}
	s.news.mu.Lock()
	pool := s.news.pool
	s.news.mu.Unlock()
	if pool != nil {
		if err := pool.probe(doc); err != nil {
			return raw, &weakErr{err}
		}
	}
	return raw, nil
}

// offer is a release's list of articles, or why there is none.
type offer struct {
	raw []byte
	err error
}

func (s *Server) offer(ctx context.Context, f *found) chan offer {
	got := make(chan offer, 1)
	go func() {
		raw, err := s.fetch(ctx, f)
		got <- offer{raw, err}
	}()
	return got
}

// taken says whether something as good is on its way for this title, and which releases Radarr or Sonarr blocked.
func (s *Server) taken(ctx context.Context, t *target, f *found, want *rules) (busy bool, err error) {
	var q struct {
		Records []struct {
			Movie   int          `json:"movieId"`
			Episode int          `json:"episodeId"`
			State   string       `json:"trackedDownloadState"`
			Quality foundQuality `json:"quality"`
		} `json:"records"`
	}
	if err := s.arr(ctx, s.engine(t.Engine), "GET", "queue?pageSize="+strconv.Itoa(importListed), nil, &q); err != nil {
		return false, err
	}
	for _, r := range q.Records {
		if t.Movie == r.Movie && t.Episode == r.Episode && !strings.HasPrefix(r.State, "failed") && want.rank[r.Quality.Quality.ID] >= f.rank {
			return true, nil
		}
	}
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			busy = busy || x.Engine == t.Engine && x.Movie == t.Movie && x.Episode == t.Episode && time.Since(x.At) < 2*time.Minute
		}
	})
	return busy, nil
}

func (s *Server) blocked(ctx context.Context, t *target) (map[string]bool, error) {
	var b struct {
		Records []struct {
			Title  string `json:"sourceTitle"`
			Movie  int    `json:"movieId"`
			Series int    `json:"seriesId"`
		} `json:"records"`
	}
	if err := s.arr(ctx, s.engine(t.Engine), "GET", "blocklist?page=1&pageSize=1000&sortKey=date&sortDirection=descending", nil, &b); err != nil {
		return nil, err
	}
	no := map[string]bool{}
	for _, r := range b.Records {
		if r.Movie == t.Movie && r.Series == t.Series {
			no[jobKey(r.Title)] = true
		}
	}
	s.store.Read(func(d *data) {
		for _, e := range d.Events {
			if e.EventType == "downloadFailed" && !e.Allowed && e.MovieID == t.Movie && e.EpisodeID == t.Episode {
				no[jobKey(e.Release)+e.Data["size"]] = true
			}
		}
	})
	return no, nil
}

// weakErr is about a release that can be downloaded and maybe repaired, but not played before that.
type weakErr struct{ error }

func (w *weakErr) Unwrap() error { return w.error }

// errTaken means something as good is on its way already.
var errTaken = errors.New("something as good is on its way")

// send gives a release to SABnzbd. Without rules it is one that someone picked, and that goes before any objection.
// It may have been fetched ahead. When picky it has to be complete and playable. errLeave means it is Radarr's or Sonarr's to do.
func (s *Server) send(ctx context.Context, t *target, f *found, want *rules, try int, picky bool, ahead chan offer) error {
	if f.unknown || t.Engine == "sonarr" && t.Episode == 0 {
		return errLeave
	}
	off := false
	s.store.Read(func(d *data) { off = d.LeaveDownloads })
	if off && !t.Own {
		return errLeave
	}
	if f.Protocol == "torrent" {
		return s.sendTorrent(ctx, t, f, want, try)
	}
	c, err := s.sab(ctx, t.Engine)
	if err != nil {
		return errLeave
	}
	type fetched struct {
		raw []byte
		err error
		job *newsJob
	}
	if ahead == nil {
		ahead = s.offer(ctx, f)
	}
	got := make(chan fetched, 1)
	go func() {
		o := <-ahead
		raw, err := o.raw, o.err
		if w := (*weakErr)(nil); errors.As(err, &w) && !picky {
			err = nil
		}
		var job *newsJob
		if err == nil && s.canArrive() {
			job = s.news.again(f.as, zipped(raw))
		}
		got <- fetched{raw, err, job}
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
	if picky && x.job != nil {
		select {
		case <-x.job.done:
			if x.job.err != nil && !errors.Is(x.job.err, errNewsAway) {
				return &weakErr{x.job.err}
			}
		case <-time.After(checkWait):
		case <-ctx.Done():
		}
	}
	id, err := c.add(ctx, f.as, x.raw)
	if err != nil {
		log.Printf("error: can't send %s to SABnzbd: %v", f.Title, err)
		return errLeave
	}
	s.sent(t, f, Sent{ID: id, Try: try}, map[string]string{"downloadClient": "SABnzbd", "downloadClientName": "SABnzbd"})
	return nil
}

// objects says what is against sending a release that nobody picked by hand.
func (s *Server) objects(ctx context.Context, t *target, f *found, want *rules) error {
	no, err := s.blocked(ctx, t)
	if err != nil {
		return err
	}
	if no[jobKey(f.Title)] || no[jobKey(f.as)] || no[jobKey(f.as)+strconv.FormatInt(f.Size, 10)] {
		return errors.New("it failed or was blocked before")
	}
	if busy, err := s.taken(ctx, t, f, want); err != nil {
		return err
	} else if busy {
		return errTaken
	}
	return nil
}

// sent writes down what a download client was given.
func (s *Server) sent(t *target, f *found, it Sent, about map[string]string) {
	it.Engine, it.Movie, it.Series, it.Season, it.Episode = t.Engine, t.Movie, t.Series, t.Season, t.Episode
	it.Title, it.Indexer, it.Size, it.Quality, it.At = f.as, f.Indexer, f.Size, f.Quality, time.Now().UTC()
	about["indexer"], about["nzbInfoUrl"], about["size"], about["publishedDate"] = f.Indexer, f.Info, strconv.FormatInt(f.Size, 10), f.Published.UTC().Format(time.RFC3339)
	e := it.event("grabbed", about)
	e.Languages = f.Languages
	if err := s.store.Change(func(d *data) {
		if d.Sent == nil {
			d.Sent = map[string]Sent{}
		}
		d.Sent[it.ID] = it
		d.note(e)
	}); err != nil {
		log.Print("error: can't write down a download: ", err)
	}
	go s.poke(t.Engine)
	go s.untwin(it)
}

// untwin looks whether Radarr or Sonarr took a release for the same title by themselves at the same moment, before they saw
// Plundarr's in their queue. Theirs is cancelled then. What was there before Plundarr's is left alone.
func (s *Server) untwin(it Sent) {
	for _, wait := range []time.Duration{10 * time.Second, 30 * time.Second, time.Minute} {
		time.Sleep(wait)
		c, cancel := context.WithTimeout(context.Background(), 30*time.Second)
		s.dropTwins(c, it)
		cancel()
	}
}

func (s *Server) dropTwins(ctx context.Context, it Sent) {
	e := s.engine(it.Engine)
	var q struct {
		Records []struct {
			ID       int    `json:"id"`
			Movie    int    `json:"movieId"`
			Episode  int    `json:"episodeId"`
			Download string `json:"downloadId"`
			Title    string `json:"title"`
		} `json:"records"`
	}
	if s.arr(ctx, e, "GET", "queue?pageSize="+strconv.Itoa(importListed), nil, &q) != nil {
		return
	}
	about := fmt.Sprintf("history/movie?movieId=%d&eventType=grabbed", it.Movie)
	if it.Engine == "sonarr" {
		about = fmt.Sprintf("history/series?seriesId=%d&eventType=grabbed", it.Series)
	}
	var past []struct {
		At       time.Time `json:"date"`
		Episode  int       `json:"episodeId"`
		Download string    `json:"downloadId"`
		Data     struct {
			How string `json:"releaseSource"`
		} `json:"data"`
	}
	for _, r := range q.Records {
		if r.Movie != it.Movie || r.Episode != it.Episode || r.Download == "" || strings.EqualFold(r.Download, it.ID) {
			continue
		}
		if past == nil && s.arr(ctx, e, "GET", about, nil, &past) != nil {
			return
		}
		whole := 0 // a release with more episodes than this one isn't a twin
		theirs := false
		for _, h := range past {
			if strings.EqualFold(h.Download, r.Download) {
				whole++
				theirs = theirs || h.Data.How == "Rss" && h.At.After(it.At.Add(-2*time.Second))
			}
		}
		if !theirs || whole != 1 {
			continue
		}
		if err := s.arr(ctx, e, "DELETE", fmt.Sprintf("queue/%d?removeFromClient=true&blocklist=false&skipRedownload=true", r.ID), nil, nil); err == nil {
			log.Printf("%s took %s at the same moment as Plundarr took %s, so that one is cancelled", e.Name, r.Title, it.Title)
		}
	}
}

// poke has Radarr or Sonarr look at its download client now instead of within a minute.
func (s *Server) poke(engine string) {
	c, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	time.Sleep(time.Second)
	s.arr(c, s.engine(engine), "POST", "command", map[string]any{"name": "RefreshMonitoredDownloads"}, nil)
}

func (x *Sent) event(kind string, about map[string]string) Event {
	return Event{EventType: kind, Date: time.Now().UTC(), Release: x.Title, DownloadID: x.ID, Quality: x.Quality, MovieID: x.Movie, SeriesID: x.Series, EpisodeID: x.Episode, Data: about}
}

// note keeps an event. Its number is far from Radarr's and Sonarr's own, so that apps don't mix them up.
func (d *data) note(e Event) {
	e.ID = ownEvents + rand.IntN(1_000_000_000)
	d.Events = append(d.Events, e)
	if n := len(d.Events) - eventsKept; n > 0 {
		d.Events = slices.Delete(d.Events, 0, n)
	}
}

// events are Plundarr's own, with the titles they are about.
func (s *Server) events(ctx context.Context, engine string, since time.Time) []Event {
	l := []Event{}
	s.store.Read(func(d *data) {
		for _, e := range d.Events {
			if (engine == "radarr") == (e.MovieID != 0) && e.Date.After(since) {
				l = append(l, e)
			}
		}
	})
	slices.Reverse(l) // newest first
	seen := map[string]json.RawMessage{}
	get := func(p string, id int) json.RawMessage {
		if id == 0 {
			return nil
		}
		p += "/" + strconv.Itoa(id)
		if _, ok := seen[p]; !ok {
			var raw json.RawMessage
			s.arr(ctx, s.engine(engine), "GET", p, nil, &raw)
			seen[p] = raw
		}
		return seen[p]
	}
	for i := range l {
		l[i].Movie, l[i].Series, l[i].Episode = get("movie", l[i].MovieID), get("series", l[i].SeriesID), get("episode", l[i].EpisodeID)
	}
	return l
}

// getDownloads says who sends and saves Usenet downloads: Plundarr, or Radarr and Sonarr.
func (s *Server) getDownloads(w http.ResponseWriter, r *http.Request, _ *Session) {
	off := false
	s.store.Read(func(d *data) { off = d.LeaveDownloads })
	reply(w, http.StatusOK, map[string]any{"own": !off, "possible": s.canArrive()})
}

func (s *Server) saveDownloads(w http.ResponseWriter, r *http.Request, _ *Session) {
	var in struct{ Own bool }
	if !readJSON(w, r, &in) {
		return
	}
	if err := s.store.Change(func(d *data) { d.LeaveDownloads = !in.Own }); err != nil {
		failErr(w, err)
		return
	}
	ok(w)
}

func (s *Server) getEvents(w http.ResponseWriter, r *http.Request) {
	engine := r.URL.Query().Get("engine")
	if engine != "radarr" && engine != "sonarr" {
		fail(w, http.StatusBadRequest, "Say radarr or sonarr.")
		return
	}
	since, _ := time.Parse(time.RFC3339, r.URL.Query().Get("date"))
	reply(w, http.StatusOK, s.events(r.Context(), engine, since))
}

// sentLoop follows what Plundarr sent until it is in the library. Films and shows each have their own loop, because saving
// one can take a few seconds and Radarr or Sonarr would be first with the other.
func (s *Server) sentLoop(ctx context.Context, engine string) {
	said, missing := "", map[string]int{}
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Second):
		}
		var usenet, torrents []Sent
		s.store.Read(func(d *data) {
			for _, x := range d.Sent {
				switch {
				case x.Engine != engine:
				case x.Torrent:
					torrents = append(torrents, x)
				default:
					usenet = append(usenet, x)
				}
			}
		})
		c, cancel := context.WithTimeout(ctx, 5*time.Minute)
		var err error
		if usenet != nil {
			err = s.follow(c, engine, usenet, missing)
		}
		if torrents != nil {
			err = errors.Join(err, s.followTorrents(c, engine, torrents, missing))
		}
		cancel()
		if err != nil && err.Error() != said {
			log.Print("error: can't follow downloads: ", err)
		}
		said = ""
		if err != nil {
			said = err.Error()
			time.Sleep(5 * time.Second)
		}
	}
}

func (s *Server) follow(ctx context.Context, engine string, list []Sent, missing map[string]int) error {
	c, err := s.sab(ctx, engine)
	if errors.Is(err, errLeave) { // SABnzbd was taken away meanwhile
		for _, x := range list {
			s.done(x)
		}
		return nil
	} else if err != nil {
		return err
	}
	over, err := c.slots(ctx, "history")
	if err != nil {
		return err
	}
	var queue []sabSlot
	for _, x := range list {
		n := slices.IndexFunc(over, func(h sabSlot) bool { return h.ID == x.ID })
		if n < 0 {
			if queue == nil {
				if queue, err = c.slots(ctx, "queue"); err != nil {
					return err
				}
				queue = append(queue, sabSlot{})
			}
			if slices.ContainsFunc(queue, func(q sabSlot) bool { return q.ID == x.ID }) {
				missing[x.ID] = 0
			} else if missing[x.ID]++; missing[x.ID] > 20 { // someone removed it, or Radarr or Sonarr saved it
				delete(missing, x.ID)
				s.done(x)
			}
			continue
		}
		switch h := over[n]; {
		case h.Status == "Failed":
			s.failed(ctx, c, x, h.Why)
		case h.Status == "Completed" && h.Storage != "" && !x.Left: // the folder is told a moment later
			at := time.Now()
			if err := s.save(ctx, c, x, h.Storage); err != nil {
				log.Printf("%s saves %s: %v", s.engine(engine).Name, x.Title, err)
				x.Left = true
				s.store.Change(func(d *data) { d.Sent[x.ID] = x })
				go s.poke(engine)
				continue
			}
			log.Printf("Saved %s to the library in %.1f s", x.Title, time.Since(at).Seconds())
			s.done(x)
		}
	}
	return nil
}

func (s *Server) done(x Sent) {
	s.store.Change(func(d *data) { delete(d.Sent, x.ID) })
}

// failed writes down that a download failed and looks for another release, like Radarr and Sonarr do for theirs.
func (s *Server) failed(ctx context.Context, c *sabClient, x Sent, why string) {
	log.Printf("%s failed: %s", x.Title, why)
	s.store.Change(func(d *data) {
		delete(d.Sent, x.ID)
		d.note(x.event("downloadFailed", map[string]string{"message": why, "size": strconv.FormatInt(x.Size, 10), "indexer": x.Indexer, "downloadClient": "SABnzbd"}))
	})
	if err := c.forget(ctx, x.ID); err != nil {
		log.Print("error: can't clean up a failed download: ", err)
	}
	var how struct {
		Again bool `json:"autoRedownloadFailed"`
	}
	if s.arr(ctx, s.engine(x.Engine), "GET", "config/downloadclient", nil, &how) != nil || !how.Again || x.Try >= sendTries {
		return
	}
	go s.another(&target{Engine: x.Engine, Movie: x.Movie, Series: x.Series, Season: x.Season, Episode: x.Episode}, x.Try+1)
}

var (
	nameToken = regexp.MustCompile(`\{[^{}]*\}`)
	seasonTok = regexp.MustCompile(`^(season|episode)(:0+)?$`)
	dashEnd   = regexp.MustCompile(`[- ._]+$`)
)

type naming struct {
	Rename       bool            `json:"renameMovies"`
	RenameShows  bool            `json:"renameEpisodes"`
	Replace      bool            `json:"replaceIllegalCharacters"`
	Colon        json.RawMessage `json:"colonReplacementFormat"`
	Movie        string          `json:"standardMovieFormat"`
	Standard     string          `json:"standardEpisodeFormat"`
	Anime        string          `json:"animeEpisodeFormat"`
	SeasonFolder string          `json:"seasonFolderFormat"`
	Specials     string          `json:"specialsFolderFormat"`
}

// tidy makes a title fit for a file name, the way Radarr and Sonarr do with a "smart" colon.
func (n *naming) tidy(v string) (string, bool) {
	how := strings.Trim(string(n.Colon), `"`)
	if !n.Replace || strings.Contains(v, ":") && how != "smart" && how != "4" {
		return "", false
	}
	v = strings.ReplaceAll(strings.ReplaceAll(v, ": ", " - "), ":", "-")
	return strings.NewReplacer(`\`, "+", "/", "+", "<", "", ">", "", "?", "!", "*", "-", "|", "", `"`, "").Replace(v), true
}

// fill puts values into a name. It is false when the format has something Plundarr doesn't know.
func (n *naming) fill(format string, about map[string]string) (string, bool) {
	ok := true
	out := nameToken.ReplaceAllStringFunc(format, func(t string) string {
		k := strings.ToLower(strings.Trim(t, "{}"))
		if m := seasonTok.FindStringSubmatch(k); m != nil {
			v := about[m[1]]
			for len(v) < len(m[2])-1 {
				v = "0" + v
			}
			ok = ok && about[m[1]] != ""
			return v
		}
		v, known := about[k]
		if !known {
			ok = false
			return ""
		}
		v, fits := n.tidy(v)
		ok = ok && fits
		return v
	})
	out = dashEnd.ReplaceAllString(strings.TrimSpace(single(out)), "")
	return out, ok && out != "" && len(out) < 200
}

// single leaves one of a row of the same dashes, dots, underscores or spaces.
func single(v string) string {
	var b strings.Builder
	last := rune(0)
	for _, c := range v {
		if c != last || !strings.ContainsRune("- ._", c) {
			b.WriteRune(c)
		}
		last = c
	}
	return b.String()
}

type importable struct {
	Path       string             `json:"path"`
	Quality    json.RawMessage    `json:"quality"`
	Languages  json.RawMessage    `json:"languages"`
	Group      string             `json:"releaseGroup"`
	Kind       string             `json:"releaseType"`
	Edition    string             `json:"-"`
	Movie      *arrMedia          `json:"movie"`
	Episodes   []struct{ ID int } `json:"episodes"`
	Rejections []struct {
		Reason string `json:"reason"`
	} `json:"rejections"`
}

func (s *Server) save(ctx context.Context, c *sabClient, x Sent, storage string) error {
	dir, video, err := finished(c.complete, storage)
	if err != nil {
		return err
	}
	if err := s.shelve(ctx, x, dir, video); err != nil {
		return err
	}
	if err := c.forget(ctx, x.ID); err != nil {
		log.Print("error: can't clean up in SABnzbd: ", err)
	}
	leftovers(c.complete, dir)
	return nil
}

// shelve brings a finished video into the library, with the name Radarr or Sonarr would give it, and tells them. Anything out
// of the ordinary is an error, and then they do it. A torrent that is one file has no dir.
func (s *Server) shelve(ctx context.Context, x Sent, dir, video string) error {
	e, client := s.engine(x.Engine), "SABnzbd"
	if x.Torrent {
		client = "qBittorrent"
	}
	var n naming
	var how struct {
		Script  bool   `json:"useScriptImport"`
		Rights  bool   `json:"setPermissionsLinux"`
		Dates   string `json:"fileDate"`
		Links   bool   `json:"copyUsingHardlinks"`
		Bin     string `json:"recycleBin"`
		Unwatch bool   `json:"autoUnmonitorPreviouslyDownloadedMovies"`
		Drop    bool   `json:"autoUnmonitorPreviouslyDownloadedEpisodes"`
		Extra   bool   `json:"importExtraFiles"`
		Endings string `json:"extraFileExtensions"`
	}
	var hands struct {
		Import bool `json:"enableCompletedDownloadHandling"`
	}
	if err := errors.Join(s.arr(ctx, e, "GET", "config/downloadclient", nil, &hands), s.arr(ctx, e, "GET", "config/naming", nil, &n), s.arr(ctx, e, "GET", "config/mediamanagement", nil, &how)); err != nil {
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
	if how.Extra && dir != "" && hasExtra(dir, how.Endings) {
		return errors.New("it comes with subtitles or other files")
	}

	// They look at the file itself and say what they make of it.
	var seen []importable
	q := url.Values{"folder": {cmp.Or(dir, video)}, "filterExistingFiles": {"true"}}
	if err := s.arr(ctx, e, "GET", "manualimport?"+q.Encode(), nil, &seen); err != nil {
		return err
	}
	seen = slices.DeleteFunc(seen, func(i importable) bool { return i.Path != video })
	if len(seen) != 1 {
		return errors.New("it doesn't see the video")
	}
	look := seen[0]
	if len(look.Rejections) > 0 {
		return errors.New(look.Rejections[0].Reason)
	}
	var quality struct {
		Quality struct {
			ID   int
			Name string
		} `json:"quality"`
		Revision struct {
			Version int  `json:"version"`
			Real    int  `json:"real"`
			Repack  bool `json:"isRepack"`
		} `json:"revision"`
	}
	if json.Unmarshal(look.Quality, &quality) != nil || quality.Quality.Name == "" || quality.Quality.Name == "Unknown" {
		return errors.New("its quality isn't clear")
	}
	if x.Torrent && quality.Quality.ID != x.Quality.Quality.ID { // its files can have other names than the release
		return errors.New("the files say another quality than the release")
	}
	if quality.Revision.Version > 1 || quality.Revision.Real > 0 { // these get an extra word in the name
		return errors.New("it is a corrected release")
	}

	// The release's name has to go along, as it decides the score. They only take one with a group in it.
	type toldInfo struct {
		Group   string `json:"releaseGroup"`
		Edition string `json:"edition"`
	}
	var told struct {
		Movie   toldInfo        `json:"parsedMovieInfo"`
		Episode toldInfo        `json:"parsedEpisodeInfo"`
		Formats json.RawMessage `json:"customFormats"`
	}
	if err := s.arr(ctx, e, "GET", "parse?title="+url.QueryEscape(x.Title), nil, &told); err != nil {
		return err
	}
	look.Edition = told.Movie.Edition
	group := told.Movie.Group + told.Episode.Group
	if (group == "" || strings.Contains(x.Title, " ") || !strings.Contains(x.Title, ".")) && string(told.Formats) != "[]" {
		return errors.New("its name wouldn't be kept")
	}

	if x.Torrent {
		look.Group = cmp.Or(group, look.Group)
	}

	about := map[string]string{"quality full": quality.Quality.Name, "quality title": quality.Quality.Name}
	var to, root, rescan, files string
	var id int
	var old *oldFile
	var err error
	if x.Movie != 0 {
		var m struct {
			Title string           `json:"title"`
			Year  int              `json:"year"`
			Path  string           `json:"path"`
			Have  bool             `json:"hasFile"`
			File  struct{ ID int } `json:"movieFile"`
		}
		if err := s.arr(ctx, e, "GET", "movie/"+strconv.Itoa(x.Movie), nil, &m); err != nil {
			return err
		}
		if m.Have {
			if old, err = s.oldFile(ctx, e, "moviefile", "movieId", x.Movie, m.File.ID); err != nil {
				return err
			}
		}
		if !n.Rename || look.Movie == nil || look.Movie.ID != x.Movie || m.Path == "" {
			return errors.New("it holds something else, or files keep their own names")
		}
		about["movie title"], about["release year"] = m.Title, strconv.Itoa(m.Year)
		name, ok := n.fill(n.Movie, about)
		if !ok {
			return errors.New("the name has something in it that Plundarr doesn't know")
		}
		to, root, rescan, files, id = path.Join(m.Path, name+strings.ToLower(path.Ext(video))), path.Dir(path.Clean(m.Path)), "RescanMovie", "moviefile?movieId=", x.Movie
	} else {
		var ep struct {
			Title  string `json:"title"`
			Season int    `json:"seasonNumber"`
			Number int    `json:"episodeNumber"`
			Have   bool   `json:"hasFile"`
			File   int    `json:"episodeFileId"`
		}
		var show struct {
			Title   string `json:"title"`
			Path    string `json:"path"`
			Type    string `json:"seriesType"`
			Folders bool   `json:"seasonFolder"`
		}
		if err := errors.Join(s.arr(ctx, e, "GET", "episode/"+strconv.Itoa(x.Episode), nil, &ep), s.arr(ctx, e, "GET", "series/"+strconv.Itoa(x.Series), nil, &show)); err != nil {
			return err
		}
		if ep.Have {
			if old, err = s.oldFile(ctx, e, "episodefile", "seriesId", x.Series, ep.File); err != nil {
				return err
			}
		}
		if !n.RenameShows || show.Path == "" || show.Type == "daily" || len(look.Episodes) != 1 || look.Episodes[0].ID != x.Episode {
			return errors.New("it holds something else, or files keep their own names")
		}
		if ep.Title == "" || strings.EqualFold(ep.Title, "TBA") {
			return errors.New("the episode has no title yet")
		}
		about["series title"], about["episode title"] = show.Title, strings.TrimRight(ep.Title, " .?")
		about["season"], about["episode"] = strconv.Itoa(ep.Season), strconv.Itoa(ep.Number)
		format, folder := n.Standard, ""
		if show.Type == "anime" {
			format = n.Anime
		}
		name, ok := n.fill(format, about)
		if ok && show.Folders {
			if folder, ok = n.fill(n.SeasonFolder, about); ep.Season == 0 {
				folder, ok = n.fill(n.Specials, about)
			}
		}
		if !ok {
			return errors.New("the name has something in it that Plundarr doesn't know")
		}
		to, root, rescan, files, id = path.Join(show.Path, folder, name+strings.ToLower(path.Ext(video))), path.Dir(path.Clean(show.Path)), "RescanSeries", "episodefile?seriesId=", x.Series
	}
	if _, err := os.Stat(root); err != nil { // the disk may be gone, so it isn't made
		return errors.New("Plundarr can't reach the library's folder")
	}
	if old != nil {
		if how.Bin != "" || how.Unwatch || how.Drop {
			return errors.New("its settings ask for more than replacing the file")
		}
		if err := old.alone(to); err != nil {
			return err
		}
		if x.Torrent && s.watched(ctx, old.Path) { // Radarr and Sonarr can't see it, so it can wait
			return errWatched
		}
	}
	if _, err := os.Lstat(to); err == nil && (old == nil || old.Path != to) {
		return errors.New("there is a file with that name already")
	}
	for _, d := range []string{path.Dir(path.Dir(to)), path.Dir(to)} { // a season's folder is in the show's
		if err := os.Mkdir(d, 0o775); err == nil {
			os.Chmod(d, 0o775) // whatever the system would rather have
		} else if !errors.Is(err, os.ErrExist) {
			return errors.New("Plundarr can't write in the library's folder")
		}
	}
	if old != nil {
		if err := s.replace(ctx, e, old, video, to, x.Torrent); err != nil {
			return err
		}
	} else if x.Torrent {
		if err := os.Link(video, to); err != nil {
			return errors.New("the library can't have the same file as qBittorrent")
		}
	} else if err := os.Rename(video, to); err != nil {
		return errors.New("the file can't be moved in one go")
	}

	// From here on the film is in the library, so nothing may go back to Radarr or Sonarr any more.
	done := x.event("downloadFolderImported", map[string]string{"importedPath": to, "droppedPath": video, "downloadClient": client, "downloadClientName": client, "indexer": x.Indexer, "releaseGroup": look.Group})
	json.Unmarshal(look.Quality, &done.Quality)
	done.Languages = look.Languages
	s.store.Change(func(d *data) { d.note(done) })
	if old != nil && old.Path == to {
		s.toldJellyfin(ctx, s.jellyKey(), to, "Modified")
	} else {
		if old != nil {
			s.toldJellyfin(ctx, s.jellyKey(), old.Path, "Deleted")
		}
		s.toldJellyfin(ctx, s.jellyKey(), to, "Created")
	}
	if err := s.enlist(ctx, e, rescan, files, id, to, x, &look); err != nil {
		log.Printf("error: %s hasn't taken in %s yet: %v", e.Name, x.Title, err)
	}
	return nil
}

// enlist has Radarr or Sonarr take a file into its list, and adds what it can't tell from the new name.
func (s *Server) enlist(ctx context.Context, e *Engine, rescan, files string, id int, to string, x Sent, look *importable) error {
	key := "movieId"
	if x.Movie == 0 {
		key = "seriesId"
	}
	if err := s.arr(ctx, e, "POST", "command", map[string]any{"name": rescan, key: id}, nil); err != nil {
		return err
	}
	for end := time.Now().Add(time.Minute); time.Now().Before(end); time.Sleep(300 * time.Millisecond) {
		var l []map[string]json.RawMessage
		if s.arr(ctx, e, "GET", files+strconv.Itoa(id), nil, &l) != nil {
			continue
		}
		for _, f := range l {
			var at string
			var n int
			if json.Unmarshal(f["path"], &at); at != to {
				continue
			}
			json.Unmarshal(f["id"], &n)
			f["quality"], f["languages"] = look.Quality, look.Languages
			f["sceneName"], _ = json.Marshal(x.Title)
			f["releaseGroup"], _ = json.Marshal(look.Group)
			if x.Movie != 0 {
				f["edition"], _ = json.Marshal(look.Edition)
			} else if look.Kind != "" {
				f["releaseType"], _ = json.Marshal(look.Kind)
			}
			p, _, _ := strings.Cut(files, "?")
			if err := s.arr(ctx, e, "PUT", p+"/"+strconv.Itoa(n), f, nil); err != nil {
				return err
			}
			return s.sameName(ctx, e, key, id, n, x)
		}
	}
	return errors.New("it didn't find the file")
}

// sameName asks Radarr or Sonarr whether they would have named the file differently, and has them do it if so.
func (s *Server) sameName(ctx context.Context, e *Engine, key string, id, file int, x Sent) error {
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
	for _, r := range l {
		if max(r.Movie, r.Episode) == file {
			log.Printf("error: %s names %q %q", e.Name, r.Old, r.New)
			return s.arr(ctx, e, "POST", "command", map[string]any{"name": "RenameFiles", key: id, "files": []int{file}}, nil)
		}
	}
	return nil
}

// finished finds the one video in a finished download.
func finished(complete, storage string) (dir, video string, err error) {
	complete, dir = path.Clean(complete), path.Clean(storage)
	i, err := os.Stat(dir)
	if err != nil {
		return "", "", errors.New("Plundarr can't reach SABnzbd's folder")
	}
	if !i.IsDir() {
		dir = path.Dir(dir)
	}
	if !strings.HasPrefix(dir, complete+"/") {
		return "", "", errors.New("it isn't in a folder of its own")
	}
	video, err = onlyVideo(dir)
	return dir, video, err
}

func onlyVideo(dir string) (string, error) {
	var l []string
	filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
		if err == nil && d.Type().IsRegular() && videoFile.MatchString(p) && !sampleFile.MatchString(strings.TrimPrefix(p, dir)) {
			l = append(l, p)
		}
		return nil
	})
	if len(l) != 1 {
		return "", fmt.Errorf("it holds %d videos", len(l))
	}
	return l[0], nil
}

func hasExtra(dir, endings string) bool {
	found := false
	filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
		for _, x := range strings.Split(endings, ",") {
			x = strings.ToLower(strings.Trim(x, " ."))
			found = found || err == nil && !d.IsDir() && x != "" && strings.HasSuffix(strings.ToLower(p), "."+x)
		}
		return nil
	})
	return found
}

// leftovers removes what remains of a download once its video is saved: posters, checksums and the like.
func leftovers(complete, dir string) {
	if !strings.HasPrefix(path.Clean(dir), path.Clean(complete)+"/") {
		return
	}
	big := false
	filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return nil
		}
		i, err := d.Info()
		big = big || err != nil || i.Size() > 100<<20 || videoFile.MatchString(p) && !sampleFile.MatchString(strings.TrimPrefix(p, dir))
		return nil
	})
	if big {
		log.Printf("Left %s where it is: there is still something big in it", path.Base(dir))
		return
	}
	os.RemoveAll(dir)
}
