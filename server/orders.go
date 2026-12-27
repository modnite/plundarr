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
	"net/http"
	"net/url"
	"os"
	"path"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// What the apps have Radarr and Sonarr do besides changing their lists: search, take things out of the queue, block releases, put
// files in the library or give them their right names. When one of them isn't there, Plundarr does it.

func readAgain(b []byte) io.ReadCloser { return io.NopCloser(bytes.NewReader(b)) }

// order is something that was asked for, in the shape of their commands.
type order struct {
	ID       int             `json:"id"`
	Name     string          `json:"name"`
	Full     string          `json:"commandName"`
	Message  string          `json:"message,omitempty"`
	Body     json.RawMessage `json:"body"`
	Priority string          `json:"priority"`
	Status   string          `json:"status"`
	Result   string          `json:"result"`
	Queued   time.Time       `json:"queued"`
	Started  time.Time       `json:"started"`
	Ended    *time.Time      `json:"ended,omitempty"`
	Trigger  string          `json:"trigger"`
	Changed  time.Time       `json:"stateChangeTime"`
	Sends    bool            `json:"sendUpdatesToClient"`
	Updates  bool            `json:"updateScheduledTask"`
}

const ordersKept = 50

type orders struct {
	mu   sync.Mutex
	next int
	list []*order
}

func (o *orders) answer(what string) (any, bool) {
	o.mu.Lock()
	defer o.mu.Unlock()
	if what == "command" {
		l := []order{}
		for _, x := range o.list {
			l = append(l, *x)
		}
		return l, true
	}
	id, _ := strconv.Atoi(strings.TrimPrefix(what, "command/"))
	for _, x := range o.list {
		if x.ID == id {
			return *x, true
		}
	}
	return nil, false
}

// start does something while the app looks how far it is.
func (o *orders) start(name string, body json.RawMessage, do func(context.Context) (string, error)) order {
	now := time.Now().UTC()
	o.mu.Lock()
	o.next++
	x := &order{ID: ownEvents + int(now.Unix()%1_000_000)*100 + o.next%100, Name: name, Full: name, Body: body, Priority: "normal", Status: "started", Result: "unknown", Queued: now, Started: now, Trigger: "manual", Changed: now, Sends: true}
	o.list = append(o.list, x)
	if n := len(o.list) - ordersKept; n > 0 {
		o.list = slices.Delete(o.list, 0, n)
	}
	first := *x
	o.mu.Unlock()
	go func() {
		c, cancel := context.WithTimeout(context.Background(), 30*time.Minute)
		defer cancel()
		said, err := do(c)
		end := time.Now().UTC()
		o.mu.Lock()
		defer o.mu.Unlock()
		x.Status, x.Result, x.Message, x.Ended, x.Changed = "completed", "successful", said, &end, end
		if err != nil {
			x.Status, x.Result, x.Message = "failed", "unsuccessful", err.Error()
			log.Printf("error: %s: %v", name, err)
		}
	}()
	return first
}

// act does what was asked of Radarr or Sonarr. It is false when Plundarr can't.
func (s *Server) act(ctx context.Context, e *Engine, method, what string, values url.Values, body json.RawMessage) (answer any, code int, ok bool) {
	q := asked(values)
	h := s.library.of(e.ID)
	if h == nil {
		return nil, 0, false
	}
	base, id, _ := strings.Cut(what, "/")
	nr, _ := strconv.Atoi(id)
	done := func(err error) (any, int, bool) {
		if err == nil {
			return map[string]any{}, http.StatusOK, true
		}
		if n := codeOf(err); n != 0 {
			return map[string]string{"message": cmp.Or(err.Error(), "It isn't there.")}, n, true
		}
		return map[string]string{"message": err.Error()}, http.StatusConflict, true
	}
	var in struct {
		IDs []int `json:"ids"`
	}
	json.Unmarshal(body, &in)
	if nr != 0 {
		in.IDs = []int{nr}
	}
	if c := (change{At: time.Now().UTC(), Engine: e.ID, Method: method, What: what, Query: values.Encode(), Body: body}); c.known() {
		v, err := s.keepChange(e, c)
		if err != nil {
			return done(err)
		}
		return v, c.done(), true
	}
	switch {
	case method == http.MethodDelete && base == "queue":
		err := s.dropQueued(ctx, e, in.IDs, q.yes("removeFromClient", true), q.yes("blocklist", false), !q.yes("skipRedownload", false))
		if errors.Is(err, errNotOurs) { // Plundarr can't see the download clients
			log.Printf("error: can't take something out of %s's queue: %v", e.Name, err)
			return nil, 0, false
		}
		return done(err)
	case method == http.MethodDelete && base == "blocklist":
		s.allowOwn(in.IDs)
		if err := s.past.unblocked(e.ID, func(i int) bool { return slices.Contains(in.IDs, i) }); err != nil {
			return done(err)
		}
		theirs := slices.DeleteFunc(slices.Clone(in.IDs), func(i int) bool { return i >= ownEvents })
		if len(theirs) == 0 {
			return done(nil)
		}
		return done(s.changes.add(change{At: time.Now().UTC(), Engine: e.ID, Method: method, What: "blocklist/bulk", Body: toRaw(map[string]any{"ids": theirs})}))
	case method == http.MethodPost && strings.HasPrefix(what, "history/failed/"):
		n, _ := strconv.Atoi(what[len("history/failed/"):])
		return done(s.markFailed(e, n))
	case method == http.MethodPost && what == "manualimport":
		return s.lookAgain(e, h, body), http.StatusAccepted, true
	case method == http.MethodPost && (what == "downloadclient/test" || what == "downloadclient/testall"):
		return s.testClients(ctx, e, h, what == "downloadclient/testall", body)
	case method == http.MethodPost && what == "command":
		x, err := s.order(e, h, body)
		if errors.Is(err, errNotOurs) {
			return nil, 0, false
		} else if err != nil {
			return done(err)
		}
		return x, http.StatusCreated, true
	}
	return nil, 0, false
}

// ---- the queue

// dropQueued takes downloads out of the queue. Something with more episodes goes as a whole, as with Sonarr.
func (s *Server) dropQueued(ctx context.Context, e *Engine, ids []int, remove, block, again bool) error {
	items, err := s.queueItems(ctx, e)
	if err != nil {
		return fmt.Errorf("%w: %w", errNotOurs, err)
	}
	groups := map[string][]queued{}
	whole := map[string]fields{}
	for _, f := range items {
		var r queued
		if json.Unmarshal(toRaw(f), &r) == nil && r.Download != "" {
			groups[r.Download], whole[r.Download] = append(groups[r.Download], r), f
		}
	}
	found := false
	for id, g := range groups {
		if !slices.ContainsFunc(g, func(r queued) bool { return slices.Contains(ids, r.ID) }) {
			continue
		}
		found = true
		if remove {
			if g[0].Protocol == "torrent" {
				err = s.torrentClient().call(ctx, "POST", "torrents/delete", url.Values{"hashes": {strings.ToLower(id)}, "deleteFiles": {"true"}}, nil)
			} else if c, no := s.sab(ctx, e.ID); no != nil {
				err = no
			} else {
				err = c.drop(ctx, id)
			}
			if err != nil {
				return err
			}
		}
		mine := false
		s.store.Read(func(d *data) {
			mine = slices.ContainsFunc(d.Events, func(x Event) bool { return x.EventType == "grabbed" && strings.EqualFold(x.DownloadID, id) })
		})
		for _, x := range s.sentAll(e.ID) {
			if strings.EqualFold(x.ID, id) {
				s.done(x)
			}
		}
		log.Printf("Took %s out of the queue, as %s doesn't answer. Blocked: %v", g[0].Title, e.Name, block)
		if block && mine {
			s.blockOwn(e.ID, func(x *Event) bool { return strings.EqualFold(x.DownloadID, id) }, again)
			continue
		}
		kind, about := "downloadIgnored", map[string]string{"message": "Taken out of the queue"}
		if block {
			kind, about = "downloadFailed", map[string]string{"message": "Marked as failed", "size": string(whole[id]["size"]), "downloadClient": g[0].client(whole[id])}
			var from string
			json.Unmarshal(whole[id]["indexer"], &from)
			about["indexer"] = from
		}
		var l []Event
		for _, r := range g {
			var quality foundQuality
			json.Unmarshal(whole[id]["quality"], &quality)
			if r.Movie == 0 && r.Series == 0 {
				continue
			}
			l = append(l, Event{EventType: kind, Date: time.Now().UTC(), Release: r.Title, DownloadID: id, Quality: quality, Languages: whole[id]["languages"], MovieID: r.Movie, SeriesID: r.Series, EpisodeID: r.Episode, Data: about})
		}
		s.store.Change(func(d *data) { d.note(l...) })
		if block && again {
			for _, x := range l {
				go s.another(&target{Engine: e.ID, Movie: x.MovieID, Series: x.SeriesID, Episode: x.EpisodeID}, 1)
			}
		}
	}
	if !found {
		return &statusError{code: http.StatusNotFound, msg: "That isn't in the queue any more."}
	}
	return nil
}

func (r *queued) client(f fields) (name string) {
	json.Unmarshal(f["downloadClient"], &name)
	return name
}

func (s *Server) sentAll(engine string) (l []Sent) {
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			if x.Engine == engine {
				l = append(l, x)
			}
		}
	})
	return l
}

// markFailed blocks a release that was got before, and looks for another one.
func (s *Server) markFailed(e *Engine, id int) error {
	p := s.past.get(e.ID)
	if p == nil || p.events[id] == nil {
		return &statusError{code: http.StatusNotFound, msg: "That isn't in the history."}
	}
	x := Event{}
	json.Unmarshal(p.events[id].raw, &x)
	var about struct{ Size, Indexer string }
	json.Unmarshal(fieldsOf(p.events[id].raw)["data"], &about)
	x.EventType, x.Date = "downloadFailed", time.Now().UTC()
	x.Data = map[string]string{"message": "Marked as failed", "size": about.Size, "indexer": about.Indexer}
	s.store.Change(func(d *data) { d.note(x) })
	go s.another(&target{Engine: e.ID, Movie: x.MovieID, Series: x.SeriesID, Episode: x.EpisodeID}, 1)
	return nil
}

// ---- settings

// testClients tries the download clients the way Plundarr uses them.
func (s *Server) testClients(ctx context.Context, e *Engine, h *shelf, all bool, body json.RawMessage) (any, int, bool) {
	try := func(kind string) (err error, known bool) {
		switch kind {
		case "Sabnzbd":
			c, err := s.sab(ctx, e.ID)
			if err == nil {
				_, err = c.slots(ctx, "queue")
			}
			return err, true
		case "QBittorrent":
			q := s.torrentClient()
			if q == nil {
				return errors.New("Plundarr doesn't know qBittorrent's address"), true
			}
			return q.call(ctx, "GET", "app/version", nil, nil), true
		}
		return nil, false
	}
	if !all {
		var one arrClient
		json.Unmarshal(body, &one)
		err, known := try(one.Kind)
		if !known {
			return nil, 0, false
		} else if err != nil {
			return []any{map[string]any{"propertyName": "", "errorMessage": err.Error(), "severity": "error"}}, http.StatusBadRequest, true
		}
		return map[string]any{}, http.StatusOK, true
	}
	var l []struct {
		ID int `json:"id"`
		arrClient
	}
	json.Unmarshal(h.Also["downloadclient"], &l)
	out, code := []any{}, http.StatusOK
	for _, x := range l {
		if !x.On {
			continue
		}
		bad := []any{}
		if err, known := try(x.Kind); known && err != nil {
			bad, code = append(bad, map[string]any{"propertyName": "", "errorMessage": err.Error(), "severity": "error"}), http.StatusBadRequest
		}
		out = append(out, map[string]any{"id": x.ID, "isValid": len(bad) == 0, "validationFailures": bad})
	}
	return out, code, true
}

// ---- files

// picked is a file someone says something about.
type picked struct {
	Path      string          `json:"path"`
	Folder    string          `json:"folderName"`
	Movie     int             `json:"movieId"`
	Series    int             `json:"seriesId"`
	Episodes  []int           `json:"episodeIds"`
	Quality   json.RawMessage `json:"quality"`
	Languages json.RawMessage `json:"languages"`
	Group     string          `json:"releaseGroup"`
	Kind      string          `json:"releaseType"`
	Download  string          `json:"downloadId"`
}

// lookAgain fills in what follows from what someone picked for files.
func (s *Server) lookAgain(e *Engine, h *shelf, body json.RawMessage) any {
	var l []fields
	json.Unmarshal(body, &l)
	b := s.bookOf(e.ID)
	for _, f := range l {
		var p picked
		json.Unmarshal(toRaw(f), &p)
		title := max(p.Movie, p.Series)
		if t := h.Titles[title]; t != nil {
			f[map[string]string{"radarr": "movie", "sonarr": "series"}[e.ID]] = t
		}
		if h.Episodes[p.Series] != nil {
			eps := []json.RawMessage{}
			for _, raw := range h.Episodes[p.Series].List {
				var x shelfEpisode
				if json.Unmarshal(raw, &x) == nil && slices.Contains(p.Episodes, x.ID) {
					eps = append(eps, raw)
					f["seasonNumber"] = toRaw(x.Season)
				}
			}
			f["episodes"] = toRaw(eps)
		}
		if b != nil {
			formats := b.formatsOf(title, fields{"relativePath": toRaw(p.Path), "languages": p.Languages})
			f["customFormats"], f["customFormatScore"] = toRaw(formats), toRaw(b.points(title, formats))
		}
		f["rejections"] = toRaw([]any{})
	}
	return l
}

// placeRules are the settings that putting files in the library goes by.
func (s *Server) placeRules(h *shelf) (n naming, how mediaRules, err error) {
	err = errors.Join(json.Unmarshal(h.Also["config/naming"], &n), json.Unmarshal(h.Also["config/mediamanagement"], &how))
	if err == nil && (how.Script || how.Rights || how.Dates != "none") {
		err = errors.New("the settings ask for more than moving a file")
	}
	return n, how, err
}

// bringPicked puts files in the library as what someone said they are.
func (s *Server) bringPicked(ctx context.Context, e *Engine, h *shelf, files []picked, mode string) error {
	n, how, err := s.placeRules(h)
	if err != nil {
		return err
	}
	b := s.bookOf(e.ID)
	if b == nil {
		return errors.New("the copy of the lists is too old")
	}
	items, err := s.queueItems(ctx, e)
	if err != nil {
		items = nil
	}
	type bunch struct {
		x   Sent
		dir string
		l   []*placing
	}
	bunches := map[string]*bunch{}
	var order []string
	for _, f := range files {
		if i, err := os.Stat(f.Path); err != nil || !i.Mode().IsRegular() || !videoFile.MatchString(f.Path) {
			return fmt.Errorf("%s isn't there, or isn't a video", path.Base(f.Path))
		}
		x := Sent{Engine: e.ID, Movie: f.Movie, Series: f.Series, ID: f.Download, Title: strings.TrimSuffix(path.Base(f.Path), path.Ext(f.Path)), At: time.Now().UTC()}
		for _, it := range items {
			var r queued
			if json.Unmarshal(toRaw(it), &r) == nil && f.Download != "" && strings.EqualFold(r.Download, f.Download) {
				x.Torrent, x.Title = r.Protocol == "torrent", r.Title
				json.Unmarshal(it["indexer"], &x.Indexer)
			}
		}
		if f.Series != 0 && h.Episodes[f.Series] != nil {
			for _, raw := range h.Episodes[f.Series].List {
				var ep shelfEpisode
				if json.Unmarshal(raw, &ep) == nil && slices.Contains(f.Episodes, ep.ID) {
					x.Season = ep.Season
				}
			}
		}
		if f.Movie == 0 && (f.Series == 0 || len(f.Episodes) == 0) {
			return fmt.Errorf("say what %s is", path.Base(f.Path))
		}
		p := &placing{video: f.Path, quality: qualityText(f.Quality), look: importable{Path: f.Path, Quality: f.Quality, Languages: f.Languages, Group: f.Group, Kind: f.Kind}}
		if p.quality == "" || p.quality == "Unknown" {
			return fmt.Errorf("say what quality %s has", path.Base(f.Path))
		}
		if f.Movie != 0 {
			p.look.Movie = &arrMedia{ID: f.Movie}
			p.look.Edition, _ = editionOf(x.Title)
		}
		for _, id := range f.Episodes {
			p.look.Episodes = append(p.look.Episodes, struct{ ID int }{id})
		}
		own := strings.TrimSuffix(path.Base(f.Path), path.Ext(f.Path))
		for _, name := range []string{own, x.Title} { // a season's name says nothing about one episode
			if f.Group != "" && sceneName(name) && (name == own || len(files) == 1) {
				p.name = name
			}
		}
		at := fields{"relativePath": toRaw(path.Base(f.Path)), "languages": f.Languages}
		if p.name != "" {
			at["sceneName"] = toRaw(p.name)
		}
		p.look.Formats = b.formatsOf(max(f.Movie, f.Series), at)
		k := fmt.Sprint(x.ID, x.Movie, x.Series, x.Season, path.Dir(f.Path))
		if bunches[k] == nil {
			bunches[k], order = &bunch{x: x, dir: path.Dir(f.Path)}, append(order, k)
		}
		bunches[k].l = append(bunches[k].l, p)
		bunches[k].x.Group = append(bunches[k].x.Group, f.Episodes...)
	}
	var wrong error
	for _, k := range order {
		g := bunches[k]
		stays := g.x.Torrent || mode == "copy"
		if stays && !how.Links {
			wrong = errors.Join(wrong, errors.New("the settings ask for a copy"))
			continue
		}
		var root string
		var err error
		if g.x.Movie != 0 {
			if g.x.Group = nil; len(g.l) != 1 {
				err = errors.New("a film is one file")
			} else {
				root, err = s.nameFilm(ctx, e, &n, g.x, g.l[0])
			}
		} else {
			root, err = s.nameEpisodes(ctx, e, &n, g.x, g.l, how.Titles == "never")
		}
		if err == nil {
			as := g.x
			as.Torrent = stays
			err = s.settleIn(ctx, e, as, g.l, root, "", &how)
		}
		if err != nil {
			wrong = errors.Join(wrong, fmt.Errorf("%s: %w", g.x.Title, err))
			continue
		}
		log.Printf("Put %d files of %s in the library, as someone picked them", len(g.l), g.x.Title)
		if g.x.ID != "" {
			s.finishPicked(ctx, e, g.x, g.dir)
		}
	}
	return wrong
}

// finishPicked clears up after a download that was put in the library by hand.
func (s *Server) finishPicked(ctx context.Context, e *Engine, x Sent, dir string) {
	for _, y := range s.sentAll(e.ID) {
		if strings.EqualFold(y.ID, x.ID) {
			s.done(y)
		}
	}
	if x.Torrent {
		w, err := s.torrentWay(ctx, e.ID)
		if err != nil {
			return
		}
		l, err := w.q.torrents(ctx, x.ID)
		if err != nil || len(l) == 0 || w.q.file(ctx, l[0], w.category+importedTail) != nil {
			return
		}
		s.store.Change(func(d *data) {
			if !slices.Contains(d.Sharing, l[0].Hash) {
				d.Sharing = append(d.Sharing, l[0].Hash)
			}
		})
		return
	}
	c, err := s.sab(ctx, e.ID)
	if err != nil {
		return
	}
	if rest, err := videosIn(dir); err == nil && len(rest) > 0 {
		return // there is more in it
	}
	if c.forget(ctx, x.ID) == nil {
		leftovers(c.complete, dir)
	}
}

// renameNow gives files of a title the names they should have. Without numbers it does all of them.
func (s *Server) renameNow(ctx context.Context, e *Engine, id int, files []int) (int, error) {
	h := s.library.of(e.ID)
	_, how, err := s.placeRules(h)
	if err != nil {
		return 0, err
	}
	if how.Unwatch || how.Drop {
		return 0, errors.New("the settings stop following what loses its file")
	}
	l, _, err := s.renames(e, h, id, nil)
	if err != nil {
		return 0, err
	}
	count := 0
	var wrong error
	for _, r := range l {
		if files != nil && !slices.Contains(files, r.id()) {
			continue
		}
		from, to := path.Join(r.home, r.Old), path.Join(r.home, r.New)
		if err := s.moveNamed(ctx, from, to); err != nil {
			wrong = errors.Join(wrong, fmt.Errorf("%s: %w", path.Base(r.Old), err))
			continue
		}
		count++
		x := Sent{Engine: e.ID, Movie: r.Movie, Series: r.Series}
		p := &placing{video: from, to: to, look: importable{Path: to, Quality: r.file["quality"], Languages: r.file["languages"]}}
		json.Unmarshal(r.file["sceneName"], &p.name)
		json.Unmarshal(r.file["releaseGroup"], &p.look.Group)
		json.Unmarshal(r.file["edition"], &p.look.Edition)
		json.Unmarshal(r.file["releaseType"], &p.look.Kind)
		json.Unmarshal(r.file["customFormats"], &p.look.Formats)
		if r.Season != nil {
			x.Season = *r.Season
		}
		for _, ep := range r.eps {
			p.look.Episodes = append(p.look.Episodes, struct{ ID int }{ep.ID})
			x.Group = append(x.Group, ep.ID)
		}
		x.Title = cmp.Or(p.name, path.Base(to))
		if err := s.takeAlone(e, x, []*placing{p}); err != nil {
			wrong = errors.Join(wrong, err)
		}
		s.toldJellyfin(ctx, s.jellyKey(), from, "Deleted")
		s.toldJellyfin(ctx, s.jellyKey(), to, "Created")
		log.Printf("Gave %s its right name: %s", path.Base(from), path.Base(to))
	}
	return count, wrong
}

// moveNamed gives a file another name in the library, with the subtitles beside it.
func (s *Server) moveNamed(ctx context.Context, from, to string) error {
	if i, err := os.Lstat(from); err != nil || !i.Mode().IsRegular() {
		return errors.New("the file isn't where it should be")
	}
	if _, err := os.Lstat(to); err == nil {
		return errors.New("there is a file with that name already")
	}
	if s.watched(ctx, from) {
		return errors.New("someone is watching it")
	}
	if err := os.Mkdir(path.Dir(to), 0o775); err == nil {
		os.Chmod(path.Dir(to), 0o775)
	} else if !errors.Is(err, os.ErrExist) {
		return errors.New("Plundarr can't write in the library's folder")
	}
	if err := os.Rename(from, to); err != nil {
		return errors.New("it can't be moved")
	}
	alongside(from, to)
	return nil
}

// alongside gives the subtitles beside a file its new name.
func alongside(from, to string) {
	l, _ := os.ReadDir(path.Dir(from))
	was, is := strings.TrimSuffix(path.Base(from), path.Ext(from)), strings.TrimSuffix(to, path.Ext(to))
	for _, x := range l {
		if tail, ok := strings.CutPrefix(x.Name(), was+"."); ok && subtitleFile.MatchString(x.Name()) {
			if _, err := os.Lstat(is + "." + tail); err != nil {
				os.Rename(path.Join(path.Dir(from), x.Name()), is+"."+tail)
			}
		}
	}
}

// goneFiles takes files off the copy that aren't on the disk any more.
func (s *Server) goneFiles(e *Engine, ids []int) (int, error) {
	h := s.library.of(e.ID)
	var gone []int
	for _, id := range ids {
		var title struct{ Path string }
		json.Unmarshal(h.Titles[id], &title)
		if _, err := os.Stat(path.Dir(path.Clean(title.Path))); title.Path == "" || err != nil {
			continue // the disk may be gone
		}
		for _, f := range s.filesOf(e, h, id) {
			var at string
			var nr int
			json.Unmarshal(f["path"], &at)
			json.Unmarshal(f["id"], &nr)
			if _, err := os.Lstat(at); path.IsAbs(at) && errors.Is(err, os.ErrNotExist) {
				gone = append(gone, nr)
			}
		}
	}
	if len(gone) == 0 {
		return 0, nil
	}
	s.library.mu.Lock()
	n := *s.library.shelf[e.ID]
	n.Titles, n.Episodes = cloned(n.Titles), cloned(n.Episodes)
	n.fileless(gone)
	s.library.shelf[e.ID] = &n
	s.library.mu.Unlock()
	return len(gone), s.library.save(e.ID)
}

func cloned[K comparable, V any](m map[K]V) map[K]V {
	if m == nil {
		return nil
	}
	out := make(map[K]V, len(m))
	for k, v := range m {
		out[k] = v
	}
	return out
}

// ---- commands

const searchPause = 2 * time.Second // between searches that nobody waits for

// order starts what an app asked for by name.
func (s *Server) order(e *Engine, h *shelf, body json.RawMessage) (order, error) {
	var in struct {
		Name     string   `json:"name"`
		Movie    int      `json:"movieId"`
		Movies   []int    `json:"movieIds"`
		Series   int      `json:"seriesId"`
		Shows    []int    `json:"seriesIds"`
		Season   int      `json:"seasonNumber"`
		Episodes []int    `json:"episodeIds"`
		Files    []picked `json:"-"`
		Mode     string   `json:"importMode"`
	}
	if json.Unmarshal(body, &in) != nil || in.Name == "" {
		return order{}, errors.New("say what to do")
	}
	var numbers struct {
		Files []int `json:"files"`
	}
	json.Unmarshal(fieldsOf(body)["files"], &numbers.Files)
	json.Unmarshal(fieldsOf(body)["files"], &in.Files)
	titles := slices.Concat(in.Movies, in.Shows)
	if one := max(in.Movie, in.Series); one != 0 && !slices.Contains(titles, one) {
		titles = append(titles, one)
	}
	run := func(do func(context.Context) (string, error)) (order, error) {
		return s.orders.start(in.Name, body, do), nil
	}
	nothing := func(context.Context) (string, error) { return "", nil }
	search := func(l []*target) (order, error) {
		return run(func(ctx context.Context) (string, error) {
			for n, t := range l {
				if n > 0 {
					select {
					case <-ctx.Done():
						return "", ctx.Err()
					case <-time.After(searchPause):
					}
				}
				s.another(t, 1)
			}
			return fmt.Sprintf("Looked for %d titles", len(l)), nil
		})
	}
	of := func(items []*shelfItem) (l []*target) {
		for _, x := range items {
			t := &target{Engine: e.ID, Movie: x.ID}
			if x.show != nil {
				t = &target{Engine: e.ID, Series: x.show.ID, Season: x.Season, Episode: x.ID}
			}
			l = append(l, t)
		}
		return l
	}
	later := func() error {
		return s.changes.add(change{At: time.Now().UTC(), Engine: e.ID, Method: http.MethodPost, What: "command", Body: body})
	}
	film := e.ID == "radarr"
	switch in.Name {
	case "MoviesSearch":
		var l []*target
		for _, id := range titles {
			l = append(l, &target{Engine: e.ID, Movie: id})
		}
		return search(l)
	case "EpisodeSearch":
		var l []*target
		for _, x := range h.items() {
			if x.show != nil && slices.Contains(in.Episodes, x.ID) {
				l = append(l, of([]*shelfItem{x})...)
			}
		}
		return search(l)
	case "SeasonSearch":
		return search([]*target{{Engine: e.ID, Series: in.Series, Season: in.Season}})
	case "SeriesSearch":
		return search(of(slices.DeleteFunc(h.missing(true, time.Now()), func(x *shelfItem) bool { return x.show == nil || !slices.Contains(titles, x.show.ID) })))
	case "MissingMoviesSearch", "MissingEpisodeSearch":
		return search(of(h.missing(true, time.Now())))
	case "CutoffUnmetMoviesSearch", "CutoffUnmetEpisodeSearch":
		return search(of(h.cutoff(true)))
	case "RefreshMonitoredDownloads", "CheckForFinishedDownload", "ProcessMonitoredDownloads", "RssSync", "CheckHealth", "MessagingCleanup", "Housekeeping":
		return run(nothing) // Plundarr does that all the time
	case "RefreshMovie", "RefreshSeries", "RescanMovie", "RescanSeries", "RescanFolders", "RefreshCollections", "ImportListSync":
		if len(titles) == 0 && strings.HasPrefix(in.Name, "Re") {
			titles = h.titleIDs()
		}
		if err := later(); err != nil {
			return order{}, err
		}
		return run(func(context.Context) (string, error) {
			if strings.HasPrefix(in.Name, "Import") {
				return "", nil
			}
			n, err := s.goneFiles(e, titles)
			return fmt.Sprintf("%d files are gone", n), err
		})
	case "RenameFiles":
		return run(func(ctx context.Context) (string, error) {
			n, err := s.renameNow(ctx, e, max(in.Movie, in.Series), append([]int{}, numbers.Files...))
			return fmt.Sprintf("%d files have another name", n), err
		})
	case "RenameMovie", "RenameSeries":
		return run(func(ctx context.Context) (string, error) {
			all, wrong := 0, error(nil)
			for _, id := range titles {
				n, err := s.renameNow(ctx, e, id, nil)
				all, wrong = all+n, errors.Join(wrong, err)
			}
			return fmt.Sprintf("%d files have another name", all), wrong
		})
	case "ManualImport":
		if len(in.Files) == 0 || film != (in.Files[0].Movie != 0) {
			return order{}, errors.New("say which files, and what they are")
		}
		return run(func(ctx context.Context) (string, error) { return "", s.bringPicked(ctx, e, h, in.Files, in.Mode) })
	case "ClearBlocklist":
		s.store.Change(func(d *data) {
			for i, x := range d.Events {
				if (x.MovieID != 0) == film && x.EventType == "downloadFailed" {
					d.Events[i].Allowed = true
				}
			}
		})
		if err := s.past.unblocked(e.ID, func(int) bool { return true }); err != nil {
			return order{}, err
		}
		if err := later(); err != nil {
			return order{}, err
		}
		return run(nothing)
	}
	return order{}, errNotOurs
}
