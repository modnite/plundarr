package main

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"os"
	"path"
	"regexp"
	"slices"
	"strconv"
	"strings"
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
	Started time.Time `json:"started"`
}

const (
	arrivingKeep  = ".plundarr" // Jellyfin skips a folder that is completely empty, and would keep showing what was in it
	arrivingFront = 12 << 20    // how much of the start has to be there before playing
)

var (
	videoFile   = regexp.MustCompile(`(?i)\.(mkv|mp4|m4v|avi|webm|ts|mov|wmv)$`)
	sampleFile  = regexp.MustCompile(`(?i)(^|[/._ -])sample([/._ -]|$)`)
	episodeName = regexp.MustCompile(`(?i)s(\d{1,3})[ ._-]*e(\d{1,4})`)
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
	State    string           `json:"state"` // ready, soon, slow or waiting
	Left     int64            `json:"left"`  // seconds until it is complete, 0 when unknown
	Item     string           `json:"item,omitempty"`

	tmdb, tvdb int
	file       qbFile
	torrent    qbTorrent
}

type arrMedia struct {
	ID      int    `json:"id"`
	Title   string `json:"title"`
	Year    int    `json:"year"`
	TMDB    int    `json:"tmdbId"`
	TVDB    int    `json:"tvdbId"`
	Runtime int    `json:"runtime"`
}

type arrivingRecord struct {
	DownloadID string `json:"downloadId"`
	Protocol   string `json:"protocol"`
	Movie      *arrMedia
	Series     *arrMedia
	Episode    *struct {
		ID            int    `json:"id"`
		SeasonNumber  int    `json:"seasonNumber"`
		EpisodeNumber int    `json:"episodeNumber"`
		Title         string `json:"title"`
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

// arrivingList is every video in Radarr's and Sonarr's queue that qBittorrent is downloading, or only those of one title.
func (s *Server) arrivingList(ctx context.Context, engine string, media int) ([]*arrivingItem, error) {
	q := s.torrentClient()
	if q == nil {
		return nil, nil
	}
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
		for _, r := range page.Records {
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
		return []*arrivingItem{item(m, slices.MaxFunc(videos, func(a, b qbFile) int { return int(min(max(a.Size-b.Size, -1), 1)) }))}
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
		out = append(out, it)
	}
	return out
}

func arrivingState(it *arrivingItem, g *growing) string {
	front, end := g.front()
	need := min(int64(arrivingFront), it.Size)
	left := it.Size - int64(it.Progress*float64(it.Size))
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

// known lets signed-in browsers and devices with a key in, and apps that are linked straight to Radarr or Sonarr: whoever
// has their key can already do everything there.
func (s *Server) known(h http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		key := keyFrom(r)
		_, ok := s.store.DeviceFor(key)
		for _, id := range []string{"radarr", "sonarr"} {
			if e := s.engine(id); !ok && e != nil && e.Addr() != "" {
				own := e.APIKey()
				ok = own != "" && subtle.ConstantTimeCompare([]byte(own), []byte(key)) == 1
			}
		}
		if !ok && s.session(r) == nil {
			fail(w, http.StatusUnauthorized, "Sign in to Plundarr, or use a device key.")
			return
		}
		h(w, r)
	}
}

func (s *Server) arrivingNow(w http.ResponseWriter, r *http.Request) {
	// Plundarr needs a Jellyfin key of its own for this, and only an administrator's sign-in can make one.
	if x := s.session(r); x != nil && s.jellyKey().Token == "" && s.torrentClient() != nil && s.store.Role(x) == RoleAdmin {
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
	reply(w, 200, map[string]any{"on": s.torrentClient() != nil, "items": list})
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
		reply(w, 200, map[string]string{"item": it.Item, "state": it.State})
		return
	}
	if err := s.torrentClient().inOrder(ctx, it.torrent); err != nil {
		failErr(w, err)
		return
	}
	if s.jellyKey().Token == "" {
		fail(w, http.StatusConflict, "An administrator has to open Plundarr in a browser once before this works.")
		return
	}
	token, strm := newKey(), it.strm()
	s.store.Read(func(d *data) {
		for k, old := range d.Arriving { // pressed before, but Jellyfin was slow
			if old.Hash == it.Hash && old.File == it.File {
				token = k
			}
		}
	})
	a := Arriving{Engine: it.Engine, Hash: it.Hash, File: it.File, Name: it.Title, Strm: strm, Started: time.Now().UTC()}
	link := selfURL() + "/plundarr/v1/arriving/stream/" + token + "/" + url.PathEscape(path.Base(it.file.Name))
	if err := os.MkdirAll(path.Dir(strm), 0o755); err != nil {
		failErr(w, errors.New("Plundarr can't write in its folder for arriving downloads"))
		return
	}
	if err := os.WriteFile(strm, []byte(link), 0o644); err != nil {
		failErr(w, errors.New("Plundarr can't write in its folder for arriving downloads"))
		return
	}
	if err := s.store.Change(func(d *data) {
		if d.Arriving == nil {
			d.Arriving = map[string]Arriving{}
		}
		d.Arriving[token] = a
	}); err != nil {
		failErr(w, err)
		return
	}
	x := s.jellyKey()
	s.toldJellyfin(ctx, x, strm, "Created")
	for end := time.Now().Add(25 * time.Second); time.Now().Before(end); {
		if id := s.jellyfinItem(ctx, x, strm); id != "" {
			s.store.Change(func(d *data) { a.Item = id; d.Arriving[token] = a })
			log.Printf("Playing %s while it downloads", it.Title)
			reply(w, 200, map[string]string{"item": id, "state": it.State})
			return
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(700 * time.Millisecond):
		}
	}
	fail(w, http.StatusBadGateway, "Jellyfin hasn't picked it up yet. Try again in a moment.")
}

func (s *Server) toldJellyfin(ctx context.Context, x *Session, file, change string) error {
	return s.jelly(ctx, x, "POST", "/Library/Media/Updated", map[string]any{"Updates": []map[string]string{{"Path": file, "UpdateType": change}}}, nil)
}

func (s *Server) jellyfinItem(ctx context.Context, x *Session, file string) string {
	var got struct {
		Items []struct{ Id, Path string }
	}
	if s.jelly(ctx, x, "GET", "/Items?Recursive=true&Fields=Path&IncludeItemTypes=Movie,Episode&SortBy=DateCreated&SortOrder=Descending&Limit=100", nil, &got) != nil {
		return ""
	}
	for _, i := range got.Items {
		if i.Path == file {
			return i.Id
		}
	}
	return ""
}

// streamArriving serves the file itself. The address holds a random token, because players and Jellyfin can't sign in.
func (s *Server) streamArriving(w http.ResponseWriter, r *http.Request) {
	var a Arriving
	ok := false
	s.store.Read(func(d *data) { a, ok = d.Arriving[r.PathValue("token")] })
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
	g.serve(w, r)
}

func (s *Server) arrivingLoop(ctx context.Context) {
	folders, said := false, ""
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(15 * time.Second):
		}
		c, cancel := context.WithTimeout(ctx, time.Minute)
		if x := s.jellyKey(); !folders && x.Token != "" && s.torrentClient() != nil {
			if err := s.arrivingFolders(c, x); err == nil {
				folders = true
			} else if err.Error() != said {
				said = err.Error()
				log.Print("error: can't prepare playing downloads early: ", said)
			}
		}
		s.tidyArriving(c)
		cancel()
	}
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
		if queued[a.Hash] || time.Since(a.Started) < 30*time.Second || slices.ContainsFunc(playing, func(p struct{ NowPlayingItem *struct{ Id string } }) bool {
			return p.NowPlayingItem != nil && p.NowPlayingItem.Id == a.Item
		}) {
			continue
		}
		if err := removeStrm(a.Strm); err != nil {
			log.Print("error: can't remove a stand-in: ", err)
			continue
		}
		s.toldJellyfin(ctx, x, a.Strm, "Deleted")
		s.store.Change(func(d *data) { delete(d.Arriving, token) })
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
