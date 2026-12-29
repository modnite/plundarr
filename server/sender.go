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
	Group   []int        `json:"episodeIds,omitempty"` // when it holds more than one, and then Episode is 0
	Whole   bool         `json:"wholeSeason,omitempty"`
	Title   string       `json:"title"`
	Indexer string       `json:"indexer"`
	Size    int64        `json:"size"`
	Quality foundQuality `json:"quality"`
	Try     int          `json:"try"`
	Picked  bool         `json:"picked,omitempty"` // by someone, from the list
	At      time.Time    `json:"at"`
	Left    bool         `json:"left,omitempty"` // to Radarr or Sonarr
	Torrent bool         `json:"torrent,omitempty"`
	Second  *Second      `json:"second,omitempty"` // a torrent beside it, until one of them can be played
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
	sendTries  = 8               // releases for one title that may fail in a row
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
	Name     string `json:"name"`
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
	err = s.know(ctx, s.engine(engine), "downloadclient", &l)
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
	Loading int    `json:"download_time"` // seconds
	Working int    `json:"postproc_time"` // for repairing and unpacking

	File  string          `json:"filename"` // in the queue
	Name  string          `json:"name"`     // in the history
	Cat   string          `json:"cat"`
	Cat2  string          `json:"category"`
	MB    json.RawMessage `json:"mb"`
	Left  json.RawMessage `json:"mbleft"`
	Time  string          `json:"timeleft"`
	Bytes float64         `json:"bytes"`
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

// drop takes a download out of SABnzbd with its files, wherever it is by now.
func (c *sabClient) drop(ctx context.Context, id string) error {
	var got any
	err := c.call(ctx, url.Values{"mode": {"queue"}, "name": {"delete"}, "del_files": {"1"}, "value": {id}}, nil, "", &got)
	return cmp.Or(err, c.forget(ctx, id))
}

// fetch gets a release's list of articles from the indexer.
func (s *Server) fetch(ctx context.Context, f *found) ([]byte, error) {
	if s.finder.isGone(f) {
		return nil, errNewsGone
	}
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
		if err := pool.probe(doc); errors.Is(err, errNewsGone) {
			s.finder.markGone(f)
			return nil, err
		} else if err != nil {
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
			Download string       `json:"downloadId"`
			Movie    int          `json:"movieId"`
			Episode  int          `json:"episodeId"`
			State    string       `json:"trackedDownloadState"`
			Quality  foundQuality `json:"quality"`
		} `json:"records"`
	}
	if err := s.know(ctx, s.engine(t.Engine), "queue?pageSize="+strconv.Itoa(importListed), &q); err != nil {
		return false, err
	}
	over := map[string]bool{} // Radarr and Sonarr list a download for up to a minute after it failed here
	s.store.Read(func(d *data) {
		for _, e := range d.Events {
			if e.EventType == "downloadFailed" && e.DownloadID != "" {
				over[strings.ToLower(e.DownloadID)] = true
			}
		}
	})
	for _, r := range q.Records {
		if !over[strings.ToLower(r.Download)] && t.Movie == r.Movie && t.about(r.Episode) && !strings.HasPrefix(r.State, "failed") && want.rank[r.Quality.Quality.ID] >= f.rank {
			return true, nil
		}
	}
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			busy = busy || x.Engine == t.Engine && x.Movie == t.Movie && slices.ContainsFunc(x.episodes(), t.about) && time.Since(x.At) < 2*time.Minute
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
	if err := s.know(ctx, s.engine(t.Engine), "blocklist?page=1&pageSize=1000&sortKey=date&sortDirection=descending", &b); err != nil {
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
			if e.EventType == "downloadFailed" && !e.Allowed && e.MovieID == t.Movie && t.about(e.EpisodeID) {
				no[jobKey(e.Release)+e.Data["size"]] = true
			}
		}
	})
	return no, nil
}

// weakErr is about a release that can be downloaded and maybe repaired, but not played before that.
type weakErr struct{ error }

func (w *weakErr) Unwrap() error { return w.error }

// packedErr is about a release that is fine but has to be unpacked after it was downloaded.
type packedErr struct{ raw []byte }

func (*packedErr) Error() string { return "it is packed in an archive" }

// packedNzb says whether most of a release is in archives.
func packedNzb(raw []byte) bool {
	doc, err := parseNzb(bytes.NewReader(raw))
	if err != nil {
		return false
	}
	var packed, rest int64
	for _, f := range doc.Files {
		size := int64(0)
		for _, x := range f.Segments {
			size += x.Bytes
		}
		switch {
		case packedName.MatchString(f.Subject):
			packed += size
		case !repairName.MatchString(f.Subject):
			rest += size
		}
	}
	return packed > rest
}

var (
	packedName = regexp.MustCompile(`(?i)\.(rar|r\d\d|7z|zip|7z\.\d+|zip\.\d+)(?:["\s]|&quot;|$)`)
	repairName = regexp.MustCompile(`(?i)\.par2`)
)

// errTaken means something as good is on its way already.
var errTaken = errors.New("something as good is on its way")

// send gives a release to SABnzbd. Without rules it is one that someone picked, and that goes before any objection.
// It may have been fetched ahead. When picky it has to be complete and playable. errLeave means it is Radarr's or Sonarr's to do.
func (s *Server) send(ctx context.Context, t *target, f *found, want *rules, try int, picky bool, ahead chan offer) error {
	if f.unknown || t.Engine == "sonarr" && len(f.eps) == 0 {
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
	if f.choosy && packedNzb(x.raw) {
		return &packedErr{x.raw}
	}
	id, err := c.add(ctx, f.as, x.raw)
	if err != nil {
		log.Printf("error: can't send %s to SABnzbd: %v", f.Title, err)
		return errLeave
	}
	s.sent(t, f, Sent{ID: id, Try: try, Picked: t.picked}, map[string]string{"downloadClient": "SABnzbd", "downloadClientName": "SABnzbd"})
	return nil
}

// objects says what is against sending a release that nobody picked by hand.
func (s *Server) objects(ctx context.Context, t *target, f *found, want *rules) error {
	no, err := s.blocked(ctx, t)
	if err != nil {
		return err
	}
	if refused(no, f) {
		return errors.New("it failed or was blocked before")
	}
	if busy, err := s.taken(ctx, t, f, want); err != nil {
		return err
	} else if busy {
		return errTaken
	}
	return nil
}

func refused(no map[string]bool, f *found) bool {
	return no[jobKey(f.Title)] || no[jobKey(f.as)] || no[jobKey(f.as)+strconv.FormatInt(f.Size, 10)]
}

// sentAs fills in what a download is.
func sentAs(t *target, f *found, it Sent) Sent {
	it.Engine, it.Movie, it.Series, it.Season = t.Engine, t.Movie, t.Series, t.Season
	if len(f.eps) == 1 {
		it.Episode = f.eps[0]
	} else {
		it.Group, it.Whole = f.eps, f.whole
	}
	it.Title, it.Indexer, it.Size, it.Quality, it.At = f.as, f.Indexer, f.Size, f.Quality, time.Now().UTC()
	return it
}

func grabAbout(f *found, about map[string]string) map[string]string {
	about["indexer"], about["nzbInfoUrl"], about["size"], about["publishedDate"] = f.Indexer, f.Info, strconv.FormatInt(f.Size, 10), f.Published.UTC().Format(time.RFC3339)
	return about
}

// sent writes down what a download client was given.
func (s *Server) sent(t *target, f *found, it Sent, about map[string]string) {
	it, about = sentAs(t, f, it), grabAbout(f, about)
	s.ledger.own(t.Engine, "downloads started")
	events := it.events("grabbed", about)
	for n := range events {
		events[n].Languages = f.Languages
	}
	if err := s.store.Change(func(d *data) {
		if d.Sent == nil {
			d.Sent = map[string]Sent{}
		}
		d.Sent[it.ID] = it
		d.note(events...)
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
	if s.know(ctx, e, "queue?pageSize="+strconv.Itoa(importListed), &q) != nil {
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
		if r.Movie != it.Movie || !slices.Contains(it.episodes(), r.Episode) || r.Download == "" || strings.EqualFold(r.Download, it.ID) {
			continue
		}
		if past == nil && s.arr(ctx, e, "GET", about, nil, &past) != nil {
			return
		}
		theirs, more := false, false // one with other episodes in it isn't a twin
		for _, h := range past {
			if strings.EqualFold(h.Download, r.Download) {
				more = more || !slices.Contains(it.episodes(), h.Episode)
				theirs = theirs || h.Data.How == "Rss" && h.At.After(it.At.Add(-2*time.Second))
			}
		}
		if !theirs || more {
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

// events are one for each episode.
func (x *Sent) events(kind string, about map[string]string) (l []Event) {
	for _, id := range x.episodes() {
		e := x.event(kind, about)
		e.EpisodeID = id
		l = append(l, e)
	}
	return l
}

func (x *Sent) episodes() []int {
	if x.Group != nil {
		return x.Group
	}
	return []int{x.Episode}
}

// note keeps an event. Its number is far from Radarr's and Sonarr's own, so that apps don't mix them up.
func (d *data) note(l ...Event) {
	for _, e := range l {
		e.ID = ownEvents + rand.IntN(1_000_000_000)
		d.Events = append(d.Events, e)
	}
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
			s.know(ctx, s.engine(engine), p, &raw)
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
	said, missing, wait := "", map[string]int{}, time.Second
	others, looked := map[string]int{}, time.Time{}
	early, asked := engine != "radarr", time.Time{}
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		wait = time.Second
		if !early && time.Since(asked) > time.Minute {
			c, cancel := context.WithTimeout(ctx, 20*time.Second)
			early, asked = s.unpackEarly(c), time.Now()
			cancel()
		}
		var usenet, torrents []Sent
		s.store.Read(func(d *data) {
			for _, x := range d.Sent {
				switch {
				case x.Engine != engine:
				case x.Torrent:
					torrents = append(torrents, x)
					if x.Second != nil {
						wait = secondLook
					}
				default:
					usenet = append(usenet, x)
				}
			}
		})
		c, cancel := context.WithTimeout(ctx, 5*time.Minute)
		var err error
		if time.Since(looked) > 2*time.Second {
			s.followOthers(c, engine, others)
			looked = time.Now()
		}
		if usenet != nil {
			err = s.follow(c, engine, usenet, missing)
		}
		if torrents != nil {
			err = errors.Join(err, s.followTorrents(c, engine, torrents, missing))
		}
		if engine == "radarr" { // one of the two loops is enough
			err = errors.Join(err, s.dropped(c))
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
		h := over[n]
		s.steps.Store(strings.ToUpper(x.ID), sabStep(h.Status))
		switch {
		case h.Status == "Failed":
			s.failed(ctx, c, x, h.Why)
		case h.Status == "Completed" && h.Storage != "" && !x.Left: // the folder is told a moment later
			at := time.Now()
			if err := s.save(ctx, c, x, h.Storage); err != nil {
				log.Printf("%s saves %s: %v", s.engine(engine).Name, x.Title, err)
				s.ledger.left(engine, leftSave, x.Title, err.Error())
				x.Left = true
				s.store.Change(func(d *data) { d.Sent[x.ID] = x })
				go s.poke(engine)
				continue
			}
			log.Printf("Saved %s to the library in %.1f s. SABnzbd took %d s to download and %d s to repair and unpack it", x.Title, time.Since(at).Seconds(), h.Loading, h.Working)
			s.ledger.own(engine, "saved")
			s.done(x)
		}
	}
	return nil
}

// sabStep is what SABnzbd is doing with a download that is in.
func sabStep(status string) string {
	switch status {
	case "Failed":
		return ""
	case "Completed", "Moving", "Running":
		return "saving"
	case "Extracting":
		return "unpacking"
	}
	return "checking"
}

func (s *Server) step(id string) string {
	v, _ := s.steps.Load(strings.ToUpper(id))
	x, _ := v.(string)
	return x
}

// withSteps says in a queue of Radarr or Sonarr what happens to downloads that are in. They call it downloading until
// it is all over, so it would stand at 100% for minutes.
func (s *Server) withSteps(body []byte) []byte {
	busy := false
	s.steps.Range(func(any, any) bool { busy = true; return false })
	if !busy {
		return body
	}
	var page fields
	var l []fields
	if json.Unmarshal(body, &l) != nil {
		if json.Unmarshal(body, &page) != nil || json.Unmarshal(page["records"], &l) != nil {
			return body
		}
	}
	changed := false
	for _, x := range l {
		var id, state string
		json.Unmarshal(x["downloadId"], &id)
		json.Unmarshal(x["trackedDownloadState"], &state)
		if step := s.step(id); step != "" && state == "downloading" {
			x["step"] = toRaw(step)
			changed = true
		}
	}
	if !changed {
		return body
	}
	if page == nil {
		return toRaw(l)
	}
	page["records"] = toRaw(l)
	return toRaw(page)
}

// followOthers watches the downloads that Radarr or Sonarr sent themselves. Those two only look into SABnzbd every minute,
// so they are told when one is in.
func (s *Server) followOthers(ctx context.Context, engine string, going map[string]int) {
	if len(going) == 0 && !s.news.busy() {
		return
	}
	c, err := s.sab(ctx, engine)
	if err != nil {
		clear(going)
		return
	}
	queue, err := c.slots(ctx, "queue")
	if err != nil {
		return
	}
	over, err := c.slots(ctx, "history")
	if err != nil {
		return
	}
	mine := map[string]bool{}
	s.store.Read(func(d *data) {
		for id := range d.Sent {
			mine[id] = true
		}
	})
	for id := range going {
		if mine[id] {
			delete(going, id)
		} else if going[id]++; going[id] > 5 { // someone removed it
			delete(going, id)
			s.steps.Delete(strings.ToUpper(id))
		}
	}
	for _, x := range queue {
		if cmp.Or(x.Cat, x.Cat2) == c.category && !mine[x.ID] {
			going[x.ID] = 0
		}
	}
	for _, x := range over {
		if cmp.Or(x.Cat, x.Cat2) != c.category || mine[x.ID] {
			continue
		}
		_, was := going[x.ID]
		switch k := strings.ToUpper(x.ID); x.Status {
		case "Completed":
			if was && x.Storage != "" {
				delete(going, x.ID)
				s.steps.Store(k, sabStep(x.Status))
				time.AfterFunc(2*time.Minute, func() { s.steps.Delete(k) })
				go s.poke(engine)
			}
		case "Failed":
			if was {
				delete(going, x.ID)
				s.steps.Delete(k)
				go s.poke(engine)
			}
		default:
			going[x.ID] = 0
			s.steps.Store(k, sabStep(x.Status))
		}
	}
}

// unpackEarly has SABnzbd unpack an archive while it comes in, instead of after. It is only said once, so that whoever
// turns it off again keeps it off.
func (s *Server) unpackEarly(ctx context.Context) (over bool) {
	s.store.Read(func(d *data) { over = d.UnpackSet || d.LeaveDownloads })
	if over || env("PLUNDARR_UNPACK", "") == "leave" {
		return true
	}
	c, err := s.sab(ctx, "radarr")
	if err != nil {
		return false
	}
	var got struct {
		Config struct{ Misc map[string]any }
	}
	if c.call(ctx, url.Values{"mode": {"set_config"}, "section": {"misc"}, "keyword": {"direct_unpack"}, "value": {"1"}}, nil, "", &got) != nil || got.Config.Misc == nil {
		return false
	}
	log.Print("SABnzbd now unpacks archives while they come in. Its own setting is called Direct Unpack")
	s.store.Change(func(d *data) { d.UnpackSet = true })
	return true
}

func (s *Server) done(x Sent) {
	s.steps.Delete(strings.ToUpper(x.ID))
	s.store.Change(func(d *data) {
		if now := d.Sent[x.ID]; now.Second != nil {
			d.Drop = append(d.Drop, now.Second.ID)
		}
		delete(d.Sent, x.ID)
	})
}

// failed writes down that a download failed and looks for another release, like Radarr and Sonarr do for theirs.
func (s *Server) failed(ctx context.Context, c *sabClient, x Sent, why string) {
	log.Printf("%s failed: %s", x.Title, why)
	s.store.Change(func(d *data) {
		delete(d.Sent, x.ID)
		d.note(x.events("downloadFailed", map[string]string{"message": why, "size": strconv.FormatInt(x.Size, 10), "indexer": x.Indexer, "downloadClient": "SABnzbd"})...)
	})
	if err := c.forget(ctx, x.ID); err != nil {
		log.Print("error: can't clean up a failed download: ", err)
	}
	var how struct {
		Again  bool  `json:"autoRedownloadFailed"`
		Picked *bool `json:"autoRedownloadFailedFromInteractiveSearch"`
	}
	if s.know(ctx, s.engine(x.Engine), "config/downloadclient", &how) != nil || !how.Again || x.Picked && how.Picked != nil && !*how.Picked || x.Try >= sendTries {
		return
	}
	ids := x.episodes()
	if x.Whole { // as a whole again
		ids = []int{0}
	}
	go func() {
		for _, id := range ids {
			s.another(&target{Engine: x.Engine, Movie: x.Movie, Series: x.Series, Season: x.Season, Episode: id}, x.Try+1)
		}
	}()
}

var (
	nameToken = regexp.MustCompile(`\{[^{}]*\}`)
	seasonTok = regexp.MustCompile(`^(season|episode)(:0+)?$`)
	dashEnd   = regexp.MustCompile(`[- ._]+$`)
)

type naming struct {
	Rename       bool            `json:"renameMovies"`
	RenameShows  bool            `json:"renameEpisodes"`
	Several      int             `json:"multiEpisodeStyle"`
	Replace      bool            `json:"replaceIllegalCharacters"`
	Colon        json.RawMessage `json:"colonReplacementFormat"`
	Movie        string          `json:"standardMovieFormat"`
	Standard     string          `json:"standardEpisodeFormat"`
	Anime        string          `json:"animeEpisodeFormat"`
	Daily        string          `json:"dailyEpisodeFormat"`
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
	Formats    []json.RawMessage  `json:"customFormats"`
	Edition    string             `json:"-"`
	Movie      *arrMedia          `json:"movie"`
	Episodes   []struct{ ID int } `json:"episodes"`
	Rejections []struct {
		Reason string `json:"reason"`
	} `json:"rejections"`
}

func (s *Server) save(ctx context.Context, c *sabClient, x Sent, storage string) error {
	dir, videos, err := finished(c.complete, storage)
	if err != nil {
		return err
	}
	if err := s.shelve(ctx, x, dir, videos); err != nil {
		return err
	}
	if err := c.forget(ctx, x.ID); err != nil {
		log.Print("error: can't clean up in SABnzbd: ", err)
	}
	leftovers(c.complete, dir)
	return nil
}

// finished finds the videos in a finished download.
func finished(complete, storage string) (dir string, videos []string, err error) {
	complete, dir = path.Clean(complete), path.Clean(storage)
	i, err := os.Stat(dir)
	if err != nil {
		return "", nil, errors.New("Plundarr can't reach SABnzbd's folder")
	}
	if !i.IsDir() {
		dir = path.Dir(dir)
	}
	if !strings.HasPrefix(dir, complete+"/") {
		return "", nil, errors.New("it isn't in a folder of its own")
	}
	videos, err = videosIn(dir)
	return dir, videos, err
}

func videosIn(dir string) (l []string, err error) {
	filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
		if err == nil && d.Type().IsRegular() && videoFile.MatchString(p) && !sampleFile.MatchString(strings.TrimPrefix(p, dir)) {
			l = append(l, p)
		}
		return nil
	})
	if len(l) == 0 {
		return nil, errors.New("it holds no video")
	}
	return l, nil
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
