package main

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Arriving is a download someone started to watch before it finished. Jellyfin gets a small .strm file that points back
// at Plundarr, so it can play, convert and cast the film like any other. It goes away once the real file is in the library.
type Arriving struct {
	Engine  string    `json:"engine"`
	Hash    string    `json:"hash"`
	File    int       `json:"file"`
	Name    string    `json:"name"`
	Strm    string    `json:"strm"`
	Item    string    `json:"item,omitempty"` // Jellyfin's id for it
	News    string    `json:"news,omitempty"` // the release, when it comes from Usenet
	Started time.Time `json:"started"`
}

const (
	arrivingKeep  = ".plundarr" // Jellyfin skips a folder that is completely empty, and would keep showing what was in it
	arrivingFront = 12 << 20    // how much of the start has to be there before playing
	arrivingQuick = 4 << 20     // the same when all of it comes within minutes

	arrivingLinger = 3 * time.Minute // how long to wait for Jellyfin to find the saved copy
)

var (
	videoFile   = regexp.MustCompile(`(?i)\.(mkv|mp4|m4v|avi|webm|ts|mov|wmv)$`)
	sampleFile  = regexp.MustCompile(`(?i)(^|[/._ -])sample([/._ -]|$)`)
	episodeName = regexp.MustCompile(`(?i)s(\d{1,3})[ ._-]*e(\d{1,4})`)
	artFile     = regexp.MustCompile(`(?i)\.(jpe?g|png|webp|svg|nfo)$`)
	badInName   = regexp.MustCompile(`[<>:"/\\|?*\x00-\x1f]`)
)

func arrivingDir() string { return env("PLUNDARR_ARRIVING", "/data/arriving") }
func selfURL() string {
	return strings.TrimRight(env("PLUNDARR_SELF_URL", "http://plundarr:7575"), "/")
}

type arrivingEpisode struct {
	ID      int    `json:"id"`
	Season  int    `json:"season"`
	Episode int    `json:"episode"`
	Title   string `json:"title"`
}

type arrivingItem struct {
	Hash     string           `json:"hash"`
	File     int              `json:"file"`
	Engine   string           `json:"engine"`
	MediaID  int              `json:"mediaId"`
	Episode  *arrivingEpisode `json:"episode,omitempty"`
	Title    string           `json:"title"`
	Year     int              `json:"year"`
	Size     int64            `json:"size"`
	Progress float64          `json:"progress"`
	Speed    int64            `json:"speed"`
	Seeds    int              `json:"seeds"`
	State    string           `json:"state"`          // ready, soon, slow or waiting
	Left     int64            `json:"left"`           // seconds until it is complete, 0 when unknown
	Step     string           `json:"step,omitempty"` // checking, unpacking or saving, once it is all in
	Item     string           `json:"item,omitempty"`

	tmdb, tvdb int
	file       qbFile
	torrent    qbTorrent
	news       string
	upgrade    bool // there is a file already
	pack       bool // one of several episodes
}

type arrMedia struct {
	ID      int    `json:"id"`
	Title   string `json:"title"`
	Year    int    `json:"year"`
	TMDB    int    `json:"tmdbId"`
	TVDB    int    `json:"tvdbId"`
	Runtime int    `json:"runtime"`
	HasFile bool   `json:"hasFile"`
}

type arrivingRecord struct {
	DownloadID string    `json:"downloadId"`
	Protocol   string    `json:"protocol"`
	Size       float64   `json:"size"`
	SizeLeft   float64   `json:"sizeleft"`
	TimeLeft   string    `json:"timeleft"`
	EventType  string    `json:"eventType"`
	Release    string    `json:"sourceTitle"`
	Date       time.Time `json:"date"`
	Data       struct {
		Path string `json:"importedPath"`
	} `json:"data"`
	Movie   *arrMedia
	Series  *arrMedia
	Episode *struct {
		ID            int    `json:"id"`
		SeasonNumber  int    `json:"seasonNumber"`
		EpisodeNumber int    `json:"episodeNumber"`
		Title         string `json:"title"`
		HasFile       bool   `json:"hasFile"`
	}
}

func (s *Server) torrentClient() *qbit {
	var c *TorrentClient
	s.store.Read(func(d *data) {
		if d.Torrents != nil {
			x := *d.Torrents
			c = &x
		}
	})
	if c == nil {
		u := env("PLUNDARR_QBITTORRENT_URL", "")
		if u == "" {
			return nil
		}
		c = &TorrentClient{URL: u, Username: env("PLUNDARR_QBITTORRENT_USER", ""), Password: env("PLUNDARR_QBITTORRENT_PASSWORD", ""), Key: env("PLUNDARR_QBITTORRENT_KEY", "")}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.qbit == nil || s.qbit.conf != newQbit(*c).conf {
		s.qbit, s.grow = newQbit(*c), map[string]*growing{}
	}
	return s.qbit
}

// canArrive says whether there is a download client Plundarr can read along with.
func (s *Server) canArrive() bool { return s.torrentClient() != nil || s.news.on() }

// arrivingList is every video on its way for Radarr and Sonarr, or only those of one title.
func (s *Server) arrivingList(ctx context.Context, engine string, media int) ([]*arrivingItem, error) {
	var out []*arrivingItem
	if s.torrentClient() != nil {
		list, err := s.arrivingTorrents(ctx, engine, media)
		if err != nil {
			return nil, err
		}
		out = list
	}
	if s.news.on() {
		list, err := s.arrivingNews(ctx, engine, media)
		if err != nil {
			return nil, err
		}
		out = append(out, list...)
	}
	return out, nil
}

// arrivingNews lists what comes from Usenet. A release is in the history at once, but takes several seconds to reach the queue.
func (s *Server) arrivingNews(ctx context.Context, engine string, media int) ([]*arrivingItem, error) {
	var out []*arrivingItem
	started := map[string]Arriving{}
	s.store.Read(func(d *data) {
		for _, a := range d.Arriving {
			started[a.Hash+"/"+strconv.Itoa(a.File)] = a
		}
	})
	for _, id := range []string{"radarr", "sonarr"} {
		e := s.engine(id)
		if e == nil || e.Addr() == "" || engine != "" && engine != id {
			continue
		}
		var past, queue struct{ Records []arrivingRecord }
		if err := s.arr(ctx, e, "GET", "history?pageSize=100&sortKey=date&sortDirection=descending&includeMovie=true&includeSeries=true&includeEpisode=true", nil, &past); err != nil {
			return nil, err
		}
		if err := s.arr(ctx, e, "GET", "queue?pageSize="+strconv.Itoa(importListed)+"&protocol=usenet", nil, &queue); err != nil {
			return nil, err
		}
		// What Plundarr sent itself is in its own history.
		if raw, err := json.Marshal(s.events(ctx, id, time.Now().Add(-6*time.Hour))); err == nil {
			var own []arrivingRecord
			json.Unmarshal(raw, &own)
			past.Records = append(own, past.Records...)
			slices.SortStableFunc(past.Records, func(a, b arrivingRecord) int { return b.Date.Compare(a.Date) })
		}
		waiting := map[string]arrivingRecord{}
		s.store.Read(func(d *data) {
			for _, x := range d.Sent { // Radarr and Sonarr only look into SABnzbd every minute
				if !x.Torrent {
					waiting[x.ID] = arrivingRecord{DownloadID: x.ID}
				}
			}
		})
		for _, r := range queue.Records {
			if r.Protocol == "usenet" {
				waiting[r.DownloadID] = r
			}
		}
		over, by := map[string]bool{}, map[string][]arrivingRecord{}
		saved := map[string][]string{}
		var ids []string
		for _, r := range past.Records { // newest first
			title := r.DownloadID
			if r.Episode != nil {
				title += "/" + strconv.Itoa(r.Episode.ID)
			}
			if r.EventType != "grabbed" {
				over[title] = true
				if r.Data.Path != "" && r.DownloadID != "" {
					saved[r.DownloadID] = append(saved[r.DownloadID], r.Data.Path)
				}
				continue
			}
			if l := saved[r.DownloadID]; l != nil {
				s.news.saved(r.Release, l)
			}
			_, queued := waiting[r.DownloadID]
			if r.DownloadID == "" || over[title] || r.Movie == nil && r.Series == nil || !queued && time.Since(r.Date) > newsFresh {
				continue
			}
			if media != 0 && !(r.Movie != nil && r.Movie.ID == media || r.Series != nil && r.Series.ID == media) {
				continue
			}
			if by[r.DownloadID] == nil {
				ids = append(ids, r.DownloadID)
			}
			by[r.DownloadID] = append(by[r.DownloadID], r)
		}
		for _, d := range ids {
			rec, state := by[d], "waiting"
			j := s.news.job(rec[0].Release)
			files := []qbFile{{Name: "video.mkv", Priority: 1}} // not looked into yet
			switch {
			case j == nil:
				if _, queued := waiting[d]; !queued { // a torrent, or SABnzbd hasn't started on it
					continue
				}
			case j.ready():
				state, files = "ready", nil
				for i, v := range j.videos {
					files = append(files, qbFile{Index: i, Name: v.Name, Size: v.Size, Priority: 1})
				}
			case !j.over():
				state = "soon"
			}
			for _, it := range arrivingVideos(id, rec, files) {
				it.Hash, it.State, it.news = strings.ToLower(d), state, jobKey(rec[0].Release)
				it.pack = len(rec) > 1
				it.Item = started[it.Hash+"/"+strconv.Itoa(it.File)].Item
				if it.Step = s.step(d); it.Step != "" {
					it.Progress, it.Left = 1, 0
				} else if r := waiting[d]; r.Size > 0 {
					it.Progress = min(1, max(0, 1-r.SizeLeft/r.Size))
					if it.Size == 0 {
						it.Size = int64(r.Size)
					}
					if left, ok := timeLeft(r.TimeLeft); ok {
						it.Left = int64(left.Seconds())
					}
				}
				out = append(out, it)
			}
		}
	}
	return out, nil
}

func (s *Server) arrivingTorrents(ctx context.Context, engine string, media int) ([]*arrivingItem, error) {
	q := s.torrentClient()
	var out []*arrivingItem
	started := map[string]Arriving{}
	s.store.Read(func(d *data) {
		for _, a := range d.Arriving {
			started[a.Hash+"/"+strconv.Itoa(a.File)] = a
		}
	})
	for _, id := range []string{"radarr", "sonarr"} {
		e := s.engine(id)
		if e == nil || e.Addr() == "" || engine != "" && engine != id {
			continue
		}
		var page struct{ Records []arrivingRecord }
		if err := s.arr(ctx, e, "GET", "queue?pageSize="+strconv.Itoa(importListed)+"&includeMovie=true&includeSeries=true&includeEpisode=true&protocol=torrent", nil, &page); err != nil {
			return nil, err
		}
		by := map[string][]arrivingRecord{}
		var hashes []string
		for _, r := range s.ownTorrents(ctx, id, page.Records) {
			h := strings.ToLower(r.DownloadID)
			if r.Protocol != "torrent" || h == "" || r.Movie == nil && r.Series == nil {
				continue
			}
			if media != 0 && !(r.Movie != nil && r.Movie.ID == media || r.Series != nil && r.Series.ID == media) {
				continue
			}
			if by[h] == nil {
				hashes = append(hashes, h)
			}
			by[h] = append(by[h], r)
		}
		list, err := q.torrents(ctx, hashes...)
		if err != nil {
			return nil, err
		}
		for _, t := range list {
			t.Hash = strings.ToLower(t.Hash)
			var files []qbFile
			if q.call(ctx, "GET", "torrents/files", url.Values{"hash": {t.Hash}}, &files) != nil {
				continue
			}
			for i := range files {
				if files[i].Index == 0 {
					files[i].Index = i
				}
			}
			for _, it := range arrivingVideos(id, by[t.Hash], files) {
				it.torrent, it.Hash, it.Speed, it.Seeds = t, t.Hash, t.Speed, t.Seeds
				a := started[it.Hash+"/"+strconv.Itoa(it.File)]
				it.Item = a.Item
				if t.Speed > 0 {
					it.Left = (it.Size - int64(it.Progress*float64(it.Size))) / t.Speed
				}
				it.State = "waiting"
				if t.Speed > 0 || t.Progress == 1 {
					it.State = "soon"
				}
				if g, err := s.growing(ctx, q, it.Hash, it.File); err == nil && g.look(ctx) == nil {
					it.State = arrivingState(it, g)
				}
				out = append(out, it)
			}
		}
	}
	return out, nil
}

// arrivingVideos matches the files of one download to the film or the episodes it was grabbed for.
func arrivingVideos(engine string, rec []arrivingRecord, files []qbFile) []*arrivingItem {
	var videos []qbFile
	for _, f := range files {
		if videoFile.MatchString(f.Name) && !sampleFile.MatchString(f.Name) && f.Priority != 0 {
			videos = append(videos, f)
		}
	}
	if len(videos) == 0 || len(rec) == 0 {
		return nil
	}
	item := func(m *arrMedia, f qbFile) *arrivingItem {
		return &arrivingItem{Engine: engine, MediaID: m.ID, Title: m.Title, Year: m.Year, tmdb: m.TMDB, tvdb: m.TVDB, File: f.Index, Size: f.Size, Progress: f.Progress, file: f}
	}
	if m := rec[0].Movie; m != nil {
		it := item(m, slices.MaxFunc(videos, func(a, b qbFile) int { return int(min(max(a.Size-b.Size, -1), 1)) }))
		it.upgrade = m.HasFile
		return []*arrivingItem{it}
	}
	var out []*arrivingItem
	for _, r := range rec {
		if r.Series == nil || r.Episode == nil {
			continue
		}
		at := -1
		for i, f := range videos {
			if m := episodeName.FindStringSubmatch(path.Base(f.Name)); m != nil {
				a, _ := strconv.Atoi(m[1])
				b, _ := strconv.Atoi(m[2])
				if a == r.Episode.SeasonNumber && b == r.Episode.EpisodeNumber {
					at = i
				}
			} else if len(videos) == 1 && len(rec) == 1 {
				at = i
			}
		}
		if at < 0 {
			continue
		}
		it := item(r.Series, videos[at])
		it.Episode = &arrivingEpisode{ID: r.Episode.ID, Season: r.Episode.SeasonNumber, Episode: r.Episode.EpisodeNumber, Title: r.Episode.Title}
		it.upgrade = r.Episode.HasFile
		out = append(out, it)
	}
	return out
}

func arrivingState(it *arrivingItem, g *growing) string {
	state := howFar(it, g)
	if state == "ready" || state == "slow" {
		if bad, sure := g.choppy(); bad {
			return "waiting" // until it is saved, as it is repaired then
		} else if !sure {
			return "soon"
		}
	}
	return state
}

func howFar(it *arrivingItem, g *growing) string {
	front, end := g.front()
	need := min(int64(arrivingFront), it.Size)
	left := it.Size - int64(it.Progress*float64(it.Size))
	if it.Speed > 0 && left/it.Speed < 10*60 {
		need = min(need, arrivingQuick)
	}
	switch {
	case it.Progress >= 1:
		return "ready"
	case front >= need && end && it.Speed > 0:
		// A film is watched over an hour or more, so arriving in half of that keeps well ahead.
		if left/it.Speed > 45*60 {
			return "slow"
		}
		return "ready"
	case it.Speed == 0:
		return "waiting"
	case left/it.Speed > 45*60:
		return "slow"
	}
	return "soon"
}

func (s *Server) growing(ctx context.Context, q *qbit, hash string, file int) (*growing, error) {
	k := hash + "/" + strconv.Itoa(file)
	s.mu.Lock()
	g := s.grow[k]
	s.mu.Unlock()
	if g != nil {
		return g, nil
	}
	g, err := openGrowing(ctx, q, hash, file)
	if err != nil {
		return nil, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.grow) > 200 {
		clear(s.grow)
	}
	s.grow[k] = g
	return g, nil
}

// known lets signed-in browsers and devices with a key in.
func (s *Server) known(h http.HandlerFunc) http.HandlerFunc {
	return s.keyOr(h, "")
}

// hasKey says whether a request comes with a device's key.
func (s *Server) hasKey(r *http.Request) bool {
	_, ok := s.store.DeviceFor(keyFrom(r))
	return ok
}

// orArr also lets in apps at home that are linked straight to Radarr or Sonarr, with the key of one of those. That is
// only for finding the encrypted address, where adopt gives them a key of their own.
func (s *Server) orArr(h http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if s.hasArrKey(r) {
			h(w, r)
			return
		}
		s.known(h)(w, r)
	}
}

func (s *Server) hasArrKey(r *http.Request) (ok bool) {
	key := keyFrom(r)
	for _, id := range []string{"radarr", "sonarr"} {
		if e := s.engine(id); !ok && !outside(r) && e != nil && e.Addr() != "" {
			own := e.APIKey()
			ok = own != "" && subtle.ConstantTimeCompare([]byte(own), []byte(key)) == 1
		}
	}
	return ok
}

// keyOr lets in who has a key, or signed in with one of these roles. An empty role is everyone who signed in.
func (s *Server) keyOr(h http.HandlerFunc, roles ...string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if s.hasKey(r) {
			h(w, r)
			return
		}
		x := s.session(r)
		if x != nil && !slices.Contains(roles, "") && !slices.Contains(roles, s.store.Role(x)) {
			fail(w, http.StatusForbidden, "Your account can't do this.")
			return
		}
		if x == nil {
			fail(w, http.StatusUnauthorized, "Sign in to Plundarr, or use a device key.")
			return
		}
		h(w, r)
	}
}

func (s *Server) arrivingNow(w http.ResponseWriter, r *http.Request) {
	// Plundarr needs a Jellyfin key of its own for this, and only an administrator's sign-in can make one.
	if x := s.session(r); x != nil && s.jellyKey().Token == "" && s.canArrive() && s.store.Role(x) == RoleAdmin {
		if _, err := s.jellyfinKey(r.Context(), x); err != nil {
			log.Print("error: can't make a Jellyfin key: ", err)
		}
	}
	media, _ := strconv.Atoi(r.URL.Query().Get("id"))
	list, err := s.arrivingList(r.Context(), r.URL.Query().Get("engine"), media)
	if err != nil {
		failErr(w, err)
		return
	}
	if list == nil {
		list = []*arrivingItem{}
	}
	reply(w, 200, map[string]any{"on": s.canArrive(), "items": list})
}

// jellyKey is Plundarr's own Jellyfin sign-in, for work that isn't tied to one person.
func (s *Server) jellyKey() *Session {
	x := &Session{}
	s.store.Read(func(d *data) { x.Token = d.JellyfinKey })
	return x
}

func cleanName(v string) string {
	return strings.TrimRight(strings.TrimSpace(badInName.ReplaceAllString(v, "")), ".")
}

func (it *arrivingItem) strm() string {
	name := cleanName(it.Title)
	if it.Year > 0 {
		name += fmt.Sprintf(" (%d)", it.Year)
	}
	if it.Episode != nil {
		return path.Join(arrivingDir(), "shows", fmt.Sprintf("%s [tvdbid-%d]", name, it.tvdb), fmt.Sprintf("Season %02d", it.Episode.Season),
			fmt.Sprintf("%s - S%02dE%02d.strm", name, it.Episode.Season, it.Episode.Episode))
	}
	dir := fmt.Sprintf("%s [tmdbid-%d]", name, it.tmdb)
	return path.Join(arrivingDir(), "movies", dir, dir+".strm")
}

// playArriving starts a download playing before it is complete, and answers with Jellyfin's id for it.
func (s *Server) playArriving(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Hash string
		File int
	}
	if !readJSON(w, r, &in) {
		return
	}
	ctx := r.Context()
	list, err := s.arrivingList(ctx, "", 0)
	if err != nil {
		failErr(w, err)
		return
	}
	i := slices.IndexFunc(list, func(it *arrivingItem) bool { return it.Hash == strings.ToLower(in.Hash) && it.File == in.File })
	if i < 0 {
		fail(w, http.StatusNotFound, "That download isn't in the queue any more. If it just finished, it's in your library.")
		return
	}
	it := list[i]
	if it.Item != "" {
		if it.State == "ready" {
			s.inspect(ctx, it.Item)
		}
		reply(w, 200, map[string]string{"item": it.Item, "state": it.State})
		return
	}
	if it.news != "" && it.State != "ready" {
		fail(w, http.StatusConflict, "This one can't play before it is complete. It won't be long.")
		return
	}
	id, err := s.standIn(ctx, it)
	if err != nil {
		if ctx.Err() == nil {
			failErr(w, err)
		}
		return
	}
	s.inspect(ctx, id)
	log.Printf("Playing %s while it downloads", it.Title)
	reply(w, 200, map[string]string{"item": id, "state": it.State})
}

// standIn puts a download in Jellyfin's library before it is complete, and returns Jellyfin's id for it.
func (s *Server) standIn(ctx context.Context, it *arrivingItem) (string, error) {
	// Written twice, Jellyfin takes it for a changed file and forgets what it knew of it. So the second one waits.
	one, _ := s.adding.LoadOrStore(it.strm(), new(sync.Mutex))
	one.(*sync.Mutex).Lock()
	defer one.(*sync.Mutex).Unlock()
	there, adopt := "", ""
	s.store.Read(func(d *data) {
		for k, old := range d.Arriving {
			if old.File != it.File || old.Strm != it.strm() {
				continue
			}
			if old.Hash == it.Hash {
				there = old.Item
			} else if old.Hash == "" && old.News == it.news { // added before the download client had it
				there, adopt = old.Item, k
			}
		}
	})
	if adopt != "" {
		if err := s.store.Change(func(d *data) {
			if a, ok := d.Arriving[adopt]; ok {
				a.Hash = it.Hash
				d.Arriving[adopt] = a
			}
		}); err != nil {
			return "", err
		}
	}
	if _, err := os.Stat(it.strm()); err == nil && there != "" {
		return there, nil
	}
	return s.addStandIn(ctx, it)
}

// dropEarly takes back a stand-in for a release that wasn't taken.
func (s *Server) dropEarly(it *arrivingItem) {
	gone := false
	s.store.Change(func(d *data) {
		for k, a := range d.Arriving {
			if a.Hash == "" && a.News == it.news && a.Strm == it.strm() {
				gone = true
				delete(d.Arriving, k)
			}
		}
	})
	if gone && removeStrm(it.strm()) == nil {
		s.toldJellyfin(context.Background(), s.jellyKey(), it.strm(), "Deleted")
	}
}

func (s *Server) addStandIn(ctx context.Context, it *arrivingItem) (string, error) {
	name := it.file.Name
	if it.news == "" {
		if err := s.torrentClient().inOrder(ctx, it.torrent); err != nil {
			return "", err
		}
	}
	if s.jellyKey().Token == "" {
		return "", errors.New("An administrator has to open Plundarr in a browser once before this works.")
	}
	token, strm := newKey(), it.strm()
	s.store.Read(func(d *data) {
		for k, old := range d.Arriving { // pressed before, but Jellyfin was slow
			if old.Hash == it.Hash && old.File == it.File {
				token = k
			}
		}
	})
	a := Arriving{Engine: it.Engine, Hash: it.Hash, File: it.File, Name: it.Title, Strm: strm, News: it.news, Started: time.Now().UTC()}
	link := selfURL() + "/plundarr/v1/arriving/stream/" + token + "/" + url.PathEscape(path.Base(name))
	if err := os.MkdirAll(path.Dir(strm), 0o755); err != nil {
		return "", errors.New("Plundarr can't write in its folder for arriving downloads")
	}
	s.describe(ctx, it, strm)
	err := os.WriteFile(strm, []byte(link), 0o644)
	if err != nil { // the sweep can take an empty folder away in between
		os.MkdirAll(path.Dir(strm), 0o755)
		err = os.WriteFile(strm, []byte(link), 0o644)
	}
	if err != nil {
		return "", errors.New("Plundarr can't write in its folder for arriving downloads")
	}
	if err := s.store.Change(func(d *data) {
		if d.Arriving == nil {
			d.Arriving = map[string]Arriving{}
		}
		d.Arriving[token] = a
	}); err != nil {
		return "", err
	}
	s.brief.Store(token, time.Now())
	x, began, found := s.jellyKey(), time.Now(), time.Time{}
	s.toldJellyfin(ctx, x, strm, "Created")
	told := began
	for end := time.Now().Add(25 * time.Second); time.Now().Before(end); {
		id, added := s.jellyfinItem(ctx, x, strm)
		if id != "" && !added && found.IsZero() {
			found = time.Now()
		}
		if id != "" && (added || time.Since(found) > 3*time.Second) {
			if !added {
				log.Printf("Jellyfin didn't read the description of %s", it.Title)
			}
			s.store.Change(func(d *data) { a.Item = id; d.Arriving[token] = a })
			if took := time.Since(began); took > 3*time.Second {
				log.Printf("Jellyfin took %.1f s to add %s", took.Seconds(), it.Title)
			}
			return id, nil
		}
		if id == "" && time.Since(told) > 8*time.Second { // it can miss one while it is busy, but each one is more work for it
			s.toldJellyfin(ctx, x, strm, "Created")
			told = time.Now()
		}
		select {
		case <-ctx.Done():
			return "", ctx.Err()
		case <-time.After(150 * time.Millisecond):
		}
	}
	return "", errors.New("Jellyfin hasn't picked it up yet. Try again in a moment.")
}

// describe puts the title, its ids and its poster beside a stand-in. Without them Jellyfin looks everything up on the
// internet first, which can take ten seconds for a show it hasn't seen in this folder.
func (s *Server) describe(ctx context.Context, it *arrivingItem, strm string) {
	type id struct {
		Type  string `xml:"type,attr"`
		Value int    `xml:",chardata"`
	}
	type info struct {
		XMLName xml.Name
		Title   string `xml:"title"`
		Year    int    `xml:"year,omitempty"`
		Season  int    `xml:"season,omitempty"`
		Episode int    `xml:"episode,omitempty"`
		IDs     []id   `xml:"uniqueid"`
		Lock    bool   `xml:"lockdata"`
	}
	write := func(file, kind string, i info) {
		i.XMLName.Local, i.Lock = kind, true
		if raw, err := xml.Marshal(i); err == nil {
			os.WriteFile(file, append([]byte(xml.Header), raw...), 0o644)
		}
	}
	own, dir := strings.TrimSuffix(strm, ".strm")+".nfo", path.Dir(strm)
	if it.Episode == nil {
		write(own, "movie", info{Title: it.Title, Year: it.Year, IDs: []id{{"tmdb", it.tmdb}}})
	} else {
		write(own, "episodedetails", info{Title: it.Episode.Title, Season: it.Episode.Season, Episode: it.Episode.Episode})
		dir = path.Dir(dir)
		write(path.Join(dir, "tvshow.nfo"), "tvshow", info{Title: it.Title, Year: it.Year, IDs: []id{{"tvdb", it.tvdb}}})
	}
	e := s.engine(it.Engine)
	if e == nil {
		return
	}
	c, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	q, err := http.NewRequestWithContext(c, "GET", e.Addr()+"/api/v3/mediacover/"+strconv.Itoa(it.MediaID)+"/poster-500.jpg", nil)
	if err != nil {
		return
	}
	q.Header.Set("X-Api-Key", e.APIKey())
	res, err := http.DefaultClient.Do(q)
	if err != nil {
		return
	}
	defer res.Body.Close()
	if raw, err := io.ReadAll(io.LimitReader(res.Body, 4<<20)); err == nil && res.StatusCode == 200 && strings.HasPrefix(http.DetectContentType(raw), "image/") {
		os.WriteFile(path.Join(dir, "folder.jpg"), raw, 0o644)
	}
}

func (s *Server) toldJellyfin(ctx context.Context, x *Session, file, change string) error {
	return s.jelly(ctx, x, "POST", "/Library/Media/Updated", map[string]any{"Updates": []map[string]string{{"Path": file, "UpdateType": change}}}, nil)
}

// jellyfinItem finds a file in Jellyfin's library. It is locked once Jellyfin has read what describe wrote. Until then it
// is still being added, and that would undo what Jellyfin finds out about the file meanwhile.
func (s *Server) jellyfinItem(ctx context.Context, x *Session, file string) (id string, added bool) {
	var got struct {
		Items []struct {
			Id, Path string
			LockData bool
		}
	}
	if s.jelly(ctx, x, "GET", "/Items?Recursive=true&Fields=Path,Settings&IncludeItemTypes=Movie,Episode&SortBy=DateCreated&SortOrder=Descending&Limit=100", nil, &got) != nil {
		return "", false
	}
	for _, i := range got.Items {
		if i.Path == file {
			return i.Id, i.LockData
		}
	}
	return "", false
}

// streamArriving serves the file itself. The address holds a random token, because players and Jellyfin can't sign in.
func (s *Server) streamArriving(w http.ResponseWriter, r *http.Request) {
	var a Arriving
	ok := false
	s.store.Read(func(d *data) { a, ok = d.Arriving[r.PathValue("token")] })
	if ok && a.News != "" {
		s.streamNews(w, r, a)
		return
	}
	q := s.torrentClient()
	if !ok || q == nil {
		http.NotFound(w, r)
		return
	}
	g, err := s.growing(r.Context(), q, a.Hash, a.File)
	if err != nil {
		failErr(w, err)
		return
	}
	if f, err := g.open(); err == nil {
		w = s.briefly(w, r, f)
		f.Close()
	}
	if w == nil {
		return
	}
	g.serve(w, r)
}

func (s *Server) streamNews(w http.ResponseWriter, r *http.Request, a Arriving) {
	j := s.news.resume(a.News)
	if j == nil {
		http.NotFound(w, r)
		return
	}
	select {
	case <-j.done:
	case <-r.Context().Done():
		return
	}
	if j.err != nil || a.File < 0 || a.File >= len(j.videos) {
		http.NotFound(w, r)
		return
	}
	if w = s.briefly(w, r, j.videos[a.File]); w != nil {
		j.videos[a.File].serve(w, r)
	}
}

// inspect has Jellyfin find out what is in a file. It keeps the answer.
func (s *Server) inspect(ctx context.Context, item string) {
	once, _ := s.looked.LoadOrStore(item, new(sync.Once))
	once.(*sync.Once).Do(func() { s.inspectNow(ctx, item) }) // who asks meanwhile waits for it
}

func (s *Server) inspectNow(ctx context.Context, item string) {
	x, began := s.jellyKey(), time.Now()
	var users []struct{ Id string }
	if s.jelly(ctx, x, "GET", "/Users", nil, &users) != nil || len(users) == 0 {
		return
	}
	// Jellyfin may still be busy adding the title, and then forgets what it just found.
	n := 0
	for known := false; !known && n < 4 && ctx.Err() == nil; n++ {
		s.jelly(ctx, x, "POST", "/Items/"+item+"/PlaybackInfo?UserId="+users[0].Id, map[string]any{}, nil)
		var got struct {
			Items []struct{ MediaStreams []struct{ Type string } }
		}
		if s.jelly(ctx, x, "GET", "/Items?Fields=MediaStreams&Ids="+item, nil, &got) == nil && len(got.Items) > 0 {
			known = len(got.Items[0].MediaStreams) > 0
		}
	}
	if took := time.Since(began); took > 3*time.Second || n > 1 {
		log.Printf("Jellyfin took %.1f s to look through a download, in %d tries", took.Seconds(), n)
	}
	s.store.Read(func(d *data) {
		for token, a := range d.Arriving {
			if a.Item == item {
				s.brief.Delete(token)
			}
		}
	})
}

// newsLoop opens what SABnzbd starts on, and has Jellyfin know it before anyone presses play.
func (s *Server) newsLoop(ctx context.Context) {
	told := map[*newsJob]time.Time{}
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(250 * time.Millisecond):
		}
		if !s.news.on() {
			continue
		}
		s.news.look()
		due := false
		for _, j := range s.news.fresh() {
			at, seen := told[j]
			if !seen {
				told[j] = time.Time{}
			}
			due = due || !at.Equal(newsTold) && time.Since(at) > time.Second && time.Since(j.seen) < time.Minute
		}
		if !due || s.jellyKey().Token == "" {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 15*time.Second)
		list, _ := s.arrivingNews(c, "", 0)
		for _, j := range s.news.fresh() {
			if !told[j].Equal(newsTold) {
				told[j] = time.Now()
			}
		}
		for _, it := range list {
			j := s.news.job(it.news)
			// A pack is only known once it is open. For the rest, Jellyfin can be told meanwhile.
			if j == nil || told[j].Equal(newsTold) || it.State == "waiting" || it.State == "soon" && it.Episode != nil && it.pack {
				continue
			}
			told[j] = newsTold
			if it.Item == "" && !it.upgrade { // with a file already there, Jellyfin would list the film twice
				go func() {
					c, cancel := context.WithTimeout(ctx, time.Minute)
					defer cancel()
					id, err := s.standIn(c, it)
					if err != nil {
						log.Printf("error: can't show %s early: %v", it.Title, err)
						return
					}
					// Jellyfin looks through a file before its first play, which can take seconds. It may as well do that now.
					select {
					case <-j.done:
					case <-c.Done():
					}
					if j.ready() {
						s.inspect(c, id)
					}
				}()
			}
		}
		cancel()
		for j := range told {
			if time.Since(j.seen) > time.Hour {
				delete(told, j)
			}
		}
	}
}

func (s *Server) arrivingLoop(ctx context.Context) {
	folders, said, swept := false, "", time.Time{}
	for {
		if s.canArrive() && time.Since(swept) > time.Minute {
			sweepArriving()
			swept = time.Now()
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(5 * time.Second):
		}
		c, cancel := context.WithTimeout(ctx, time.Minute)
		if x := s.jellyKey(); !folders && x.Token != "" && s.canArrive() {
			if err := s.arrivingFolders(c, x); err == nil {
				folders = true
			} else if err.Error() != said {
				said = err.Error()
				log.Print("error: can't prepare playing downloads early: ", said)
			}
		}
		if s.watchingNews() {
			s.arrivingNews(c, "", 0) // finds the copy that was saved meanwhile
		}
		s.torrentsAhead(c)
		s.tidyArriving(c)
		s.news.tidy(func(key string) bool {
			used := false
			s.store.Read(func(d *data) {
				for _, a := range d.Arriving {
					used = used || a.News == key
				}
			})
			return used
		})
		cancel()
	}
}

// torrentsAhead has Jellyfin know a torrent that comes in fast before anyone presses play, as newsLoop does for Usenet.
func (s *Server) torrentsAhead(ctx context.Context) {
	mine := map[string]bool{}
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			if x.Torrent && x.Second == nil && time.Since(x.At) < 6*time.Hour { // of two that race, one goes away again
				mine[strings.ToLower(x.ID)] = true
			}
		}
	})
	if len(mine) == 0 || s.torrentClient() == nil || s.jellyKey().Token == "" {
		return
	}
	list, err := s.arrivingTorrents(ctx, "", 0)
	if err != nil {
		return
	}
	for _, it := range list {
		if !mine[it.Hash] || it.upgrade || it.pack || it.State != "ready" && (it.State != "soon" || it.Speed == 0) {
			continue
		}
		id := it.Item
		if id == "" {
			if id, err = s.standIn(ctx, it); err != nil {
				if ctx.Err() == nil {
					log.Printf("error: can't show %s early: %v", it.Title, err)
				}
				return
			}
		}
		if it.State == "ready" {
			s.inspect(ctx, id)
		}
	}
}

func (s *Server) watchingNews() bool {
	is := false
	s.store.Read(func(d *data) {
		for _, a := range d.Arriving {
			is = is || a.News != ""
		}
	})
	return is
}

// tidyArriving removes the stand-ins of downloads that left the queue, but never while someone is watching one.
func (s *Server) tidyArriving(ctx context.Context) {
	have := map[string]Arriving{}
	s.store.Read(func(d *data) {
		for k, a := range d.Arriving {
			have[k] = a
		}
	})
	if len(have) == 0 {
		return
	}
	queued := map[string]bool{}
	s.store.Read(func(d *data) {
		for id := range d.Sent {
			queued[strings.ToLower(id)] = true
		}
	})
	for _, id := range []string{"radarr", "sonarr"} {
		if e := s.engine(id); e != nil && e.Addr() != "" {
			var page struct{ Records []arrivingRecord }
			if s.arr(ctx, e, "GET", "queue?pageSize="+strconv.Itoa(importListed), nil, &page) != nil {
				return
			}
			for _, r := range page.Records {
				queued[strings.ToLower(r.DownloadID)] = true
			}
		}
	}
	x := s.jellyKey()
	var playing []struct{ NowPlayingItem *struct{ Id string } }
	if s.jelly(ctx, x, "GET", "/Sessions", nil, &playing) != nil {
		return
	}
	for token, a := range have {
		j := s.news.job(a.News)
		gone := j != nil && j.over() && !j.ready() // it can't play early after all
		if !gone && (queued[a.Hash] || time.Since(a.Started) < 30*time.Second) || slices.ContainsFunc(playing, func(p struct{ NowPlayingItem *struct{ Id string } }) bool {
			return p.NowPlayingItem != nil && p.NowPlayingItem.Id == a.Item
		}) {
			continue
		}
		if !gone && a.Item != "" {
			// The saved copy takes over where people stopped. Until Jellyfin has found it, the stand-in stays.
			if found, err := s.carryOver(ctx, x, a.Item); err != nil || !found && s.lingers(token) {
				continue
			}
		}
		s.mu.Lock()
		delete(s.linger, token)
		s.mu.Unlock()
		if err := removeStrm(a.Strm); err != nil {
			log.Print("error: can't remove a stand-in: ", err)
			continue
		}
		s.toldJellyfin(ctx, x, a.Strm, "Deleted")
		s.store.Change(func(d *data) { delete(d.Arriving, token) })
	}
}

// lingers is true for a few minutes from the first time it is asked.
func (s *Server) lingers(token string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.linger == nil {
		s.linger = map[string]time.Time{}
	}
	if s.linger[token].IsZero() {
		s.linger[token] = time.Now()
	}
	return time.Since(s.linger[token]) < arrivingLinger
}

type jellyItem struct {
	ID          string            `json:"Id"`
	Type        string            `json:"Type"`
	Path        string            `json:"Path"`
	Series      string            `json:"SeriesName"`
	Season      int               `json:"ParentIndexNumber"`
	Episode     int               `json:"IndexNumber"`
	ProviderIds map[string]string `json:"ProviderIds"`
	UserData    struct {
		Position int64  `json:"PlaybackPositionTicks"`
		Played   bool   `json:"Played"`
		Count    int    `json:"PlayCount"`
		Favorite bool   `json:"IsFavorite"`
		Last     string `json:"LastPlayedDate"`
	} `json:"UserData"`
}

// carryOver gives the saved copy what each person did with the stand-in: where they stopped, or that they watched it.
// It says whether Jellyfin has the saved copy.
func (s *Server) carryOver(ctx context.Context, x *Session, item string) (bool, error) {
	var users []struct{ Id string }
	if err := s.jelly(ctx, x, "GET", "/Users", nil, &users); err != nil {
		return false, err
	}
	to := ""
	for _, u := range users {
		var got struct{ Items []jellyItem }
		if err := s.jelly(ctx, x, "GET", "/Items?ids="+item+"&Fields=ProviderIds,Path&userId="+u.Id, nil, &got); err != nil {
			return false, err
		}
		if len(got.Items) == 0 { // Jellyfin has dropped it, or this person can't see it
			continue
		}
		from := got.Items[0]
		if to == "" {
			q := "/Items?Recursive=true&Fields=ProviderIds,Path&userId=" + u.Id + "&IncludeItemTypes=" + from.Type
			if from.Type == "Episode" {
				q += "&ParentIndexNumber=" + strconv.Itoa(from.Season)
			}
			var all struct{ Items []jellyItem }
			if err := s.jelly(ctx, x, "GET", q, nil, &all); err != nil {
				return false, err
			}
			for _, i := range all.Items {
				if i.Path != "" && !strings.HasPrefix(i.Path, arrivingDir()+"/") && sameTitle(from, i) {
					to = i.ID
				}
			}
			if to == "" {
				return false, nil
			}
		}
		d := from.UserData
		if d.Position == 0 && !d.Played && !d.Favorite {
			continue
		}
		set := map[string]any{"PlaybackPositionTicks": d.Position, "Played": d.Played, "PlayCount": d.Count, "IsFavorite": d.Favorite}
		if d.Last != "" {
			set["LastPlayedDate"] = d.Last
		}
		if err := s.jelly(ctx, x, "POST", "/UserItems/"+to+"/UserData?userId="+u.Id, set, nil); err != nil {
			return false, err
		}
	}
	return to != "", nil
}

func sameTitle(a, b jellyItem) bool {
	if a.Type != b.Type {
		return false
	}
	if a.Type == "Episode" {
		return a.Season == b.Season && a.Episode == b.Episode && a.Series != "" && jobKey(a.Series) == jobKey(b.Series)
	}
	id := a.ProviderIds["Tmdb"]
	return id != "" && id == b.ProviderIds["Tmdb"]
}

// clearArt removes the pictures Jellyfin saves beside a stand-in, once no stand-in is left there.
func clearArt(dir string) {
	files, _ := os.ReadDir(dir)
	if slices.ContainsFunc(files, func(f os.DirEntry) bool { return f.IsDir() || path.Ext(f.Name()) == ".strm" }) {
		return
	}
	for _, f := range files {
		if artFile.MatchString(f.Name()) {
			os.Remove(path.Join(dir, f.Name()))
		}
	}
}

// sweepArriving clears folders without a stand-in. Jellyfin can still be saving pictures when one goes away.
func sweepArriving() {
	for _, kind := range []string{"movies", "shows"} {
		root := path.Join(arrivingDir(), kind)
		var walk func(dir string)
		walk = func(dir string) {
			list, _ := os.ReadDir(dir)
			for _, d := range list {
				if d.IsDir() {
					walk(path.Join(dir, d.Name()))
				}
			}
			if dir != root {
				clearArt(dir)
				os.Remove(dir) // only when it is empty
			}
		}
		walk(root)
	}
}

// removeStrm deletes a stand-in and the folders it leaves empty. It touches nothing outside Plundarr's own folder.
func removeStrm(file string) error {
	root := arrivingDir() + "/"
	if !strings.HasPrefix(path.Clean(file), root) || path.Ext(file) != ".strm" {
		return errors.New("not a stand-in")
	}
	if err := os.Remove(file); err != nil && !os.IsNotExist(err) {
		return err
	}
	clearArt(path.Dir(file))
	for d := path.Dir(file); strings.Count(strings.TrimPrefix(d, root), "/") >= 1; d = path.Dir(d) {
		if os.Remove(d) != nil {
			break
		}
	}
	return nil
}

func (s *Server) arrivingSettings(w http.ResponseWriter, r *http.Request, _ *Session) {
	q := s.torrentClient()
	if q == nil {
		reply(w, 200, map[string]any{"on": false})
		return
	}
	reply(w, 200, map[string]any{"on": true, "url": q.conf.URL, "username": q.conf.Username, "key": q.conf.Key != ""})
}

// saveArriving links qBittorrent and gives Jellyfin the folder with the stand-ins, as part of the libraries it already has.
func (s *Server) saveArriving(w http.ResponseWriter, r *http.Request, x *Session) {
	var in struct {
		TorrentClient
		Off bool `json:"off"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Off {
		if err := s.store.Change(func(d *data) { d.Torrents = nil }); err != nil {
			failErr(w, err)
			return
		}
		ok(w)
		return
	}
	if u, err := url.Parse(in.URL); err != nil || u.Scheme != "http" && u.Scheme != "https" || u.Host == "" {
		fail(w, http.StatusBadRequest, "Use an address such as http://192.168.1.10:8080.")
		return
	}
	if in.Password == "" && in.Key == "" { // left empty to keep the saved one
		s.store.Read(func(d *data) {
			if d.Torrents != nil && d.Torrents.Username == in.Username && strings.TrimRight(in.URL, "/") == strings.TrimRight(d.Torrents.URL, "/") {
				in.Password, in.Key = d.Torrents.Password, d.Torrents.Key
			}
		})
	}
	if err := newQbit(in.TorrentClient).call(r.Context(), "GET", "app/version", nil, nil); err != nil && !strings.Contains(err.Error(), "couldn't be read") {
		failErr(w, err)
		return
	}
	if _, err := s.jellyfinKey(r.Context(), x); err != nil {
		failErr(w, err)
		return
	}
	if err := s.arrivingFolders(r.Context(), x); err != nil {
		failErr(w, err)
		return
	}
	if err := s.store.Change(func(d *data) { c := in.TorrentClient; d.Torrents = &c }); err != nil {
		failErr(w, err)
		return
	}
	ok(w)
}

func (s *Server) arrivingFolders(ctx context.Context, x *Session) error {
	var libs []struct {
		Name, CollectionType, ItemId string
		Locations                    []string
		LibraryOptions               json.RawMessage
	}
	if err := s.jelly(ctx, x, "GET", "/Library/VirtualFolders", nil, &libs); err != nil {
		return err
	}
	added := false
	for kind, sub := range map[string]string{"movies": "movies", "tvshows": "shows"} {
		dir := path.Join(arrivingDir(), sub)
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return errors.New("Plundarr can't write in " + arrivingDir())
		}
		if err := os.WriteFile(path.Join(dir, arrivingKeep), nil, 0o644); err != nil {
			return errors.New("Plundarr can't write in " + dir)
		}
		at := -1
		for i, l := range libs {
			if slices.Contains(l.Locations, dir) {
				at = -1
				break
			}
			if at < 0 && l.CollectionType == kind {
				at = i
			}
		}
		if at < 0 {
			continue
		}
		if err := s.jelly(ctx, x, "POST", "/Library/VirtualFolders/Paths?refreshLibrary=false", map[string]any{"Name": libs[at].Name, "PathInfo": map[string]string{"Path": dir}}, nil); err != nil {
			return err
		}
		added = true
	}
	if added { // until it has scanned a new folder once, Jellyfin ignores news about files in it
		return s.jelly(ctx, x, "POST", "/Library/Refresh", nil, nil)
	}
	return nil
}
