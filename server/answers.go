package main

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"io/fs"
	"log"
	"maps"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// What the apps ask Radarr and Sonarr besides their lists of titles: the queue, files, what their names should be, what is in a
// folder, health, disks and the screens with settings. Plundarr can say all of that itself when one of them isn't there.

// ---- screens with settings

// secretLists are lists of settings with fields, in which there can be keys and passwords.
var secretLists = []string{"downloadclient", "indexer", "importlist", "notification", "metadata", "autotagging"}

const secretShown = "********" // how Radarr and Sonarr write a secret, and what they take for "as it was"

// hide leaves out the keys and passwords. What Radarr and Sonarr show themselves stays, or it would be lost when an app sends it back.
func hide(raw json.RawMessage) json.RawMessage {
	one := func(x fields) {
		var l []fields
		if json.Unmarshal(x["fields"], &l) != nil || l == nil {
			return
		}
		for _, f := range l {
			private := string(f["privacy"])
			if v := string(f["value"]); (private == `"apiKey"` || private == `"password"`) && v != "" && v != "null" && v != `""` {
				f["value"] = toRaw(secretShown)
			}
		}
		x["fields"] = toRaw(l)
	}
	var l []fields
	if json.Unmarshal(raw, &l) == nil && l != nil {
		for _, x := range l {
			one(x)
		}
		return toRaw(l)
	}
	x := fieldsOf(raw)
	if x == nil {
		return raw
	}
	one(x)
	return toRaw(x)
}

// withoutSecrets is for Plundarr's own use, where a hidden key would be taken for a real one.
func withoutSecrets(raw json.RawMessage) json.RawMessage {
	var l []fields
	if json.Unmarshal(raw, &l) != nil {
		return raw
	}
	for _, x := range l {
		var f []fields
		json.Unmarshal(x["fields"], &f)
		x["fields"] = toRaw(slices.DeleteFunc(f, func(f fields) bool {
			return secretField.Match(f["name"]) || f["privacy"] != nil && string(f["privacy"]) != `"normal"`
		}))
	}
	return toRaw(l)
}

// screens are answers that are only shown, or that new settings are made from. They are kept as they were last seen.
var screens = []string{"downloadclient/schema", "indexer/schema", "importlist/schema", "notification/schema", "autotagging/schema", "customformat/schema", "qualityprofile/schema",
	"language", "indexerflag", "tag/detail", "system/status", "system/task", "update", "diskspace", "languageprofile"}

const screensEvery = 6 * time.Hour

type seen struct {
	mu  sync.Mutex
	dir string
	of  map[string]map[string]json.RawMessage
	at  map[string]time.Time
}

func (k *seen) path(id string) string { return filepath.Join(k.dir, "screens-"+id+".json") }

func newSeen(dir string) *seen {
	k := &seen{dir: dir, of: map[string]map[string]json.RawMessage{}, at: map[string]time.Time{}}
	for _, id := range []string{"radarr", "sonarr"} {
		if raw, err := os.ReadFile(k.path(id)); err == nil {
			var m map[string]json.RawMessage
			if json.Unmarshal(raw, &m) == nil {
				k.of[id] = m
			}
		}
	}
	return k
}

func (k *seen) get(id, what string) json.RawMessage {
	k.mu.Lock()
	defer k.mu.Unlock()
	return k.of[id][what]
}

// copyScreens reads them again now and then.
func (s *Server) copyScreens(ctx context.Context, e *Engine) error {
	k := s.seen
	k.mu.Lock()
	fresh, now := time.Since(k.at[e.ID]) < screensEvery, maps.Clone(k.of[e.ID])
	k.mu.Unlock()
	if fresh {
		return nil
	}
	if now == nil {
		now = map[string]json.RawMessage{}
	}
	for _, what := range screens {
		var raw json.RawMessage
		if err := s.arr(ctx, e, "GET", what, nil, &raw); err == nil && len(raw) > 0 {
			now[what] = hide(raw)
		} else if err != nil && codeOf(err) == 0 {
			return err
		} // one of the two may not have it
	}
	raw := toRaw(now)
	if err := os.WriteFile(k.path(e.ID)+".tmp", raw, 0o600); err != nil {
		return err
	}
	k.mu.Lock()
	k.of[e.ID], k.at[e.ID] = now, time.Now()
	k.mu.Unlock()
	return os.Rename(k.path(e.ID)+".tmp", k.path(e.ID))
}

// ---- the queue

// inClient is a download as SABnzbd or qBittorrent has it.
type inClient struct {
	id, title, client, protocol string
	status                      string // as Radarr and Sonarr call it
	why, place                  string
	size, left                  float64
	eta                         time.Duration // less than nothing when nobody knows
	added                       time.Time
	warn                        bool
}

func numberIn(raw json.RawMessage) (n float64) {
	n, _ = strconv.ParseFloat(strings.Trim(string(raw), `"`), 64)
	return n
}

// inClients lists what the download clients have for Radarr or Sonarr.
func (s *Server) inClients(ctx context.Context, e *Engine) (l []inClient, err error) {
	names := map[string]string{}
	if all, err := s.clients(ctx, e.ID); err == nil {
		for _, kind := range []string{"Sabnzbd", "QBittorrent"} {
			if c := bestClient(all, kind); c != nil {
				names[kind] = c.Name
			}
		}
	}
	c, no := s.sab(ctx, e.ID)
	if no == nil {
		queue, err := c.slots(ctx, "queue")
		if err != nil {
			return nil, err
		}
		over, err := c.slots(ctx, "history")
		if err != nil {
			return nil, err
		}
		for n, x := range append(slices.Clip(queue), over...) {
			if cmp.Or(x.Cat, x.Cat2) != c.category {
				continue
			}
			d := inClient{id: x.ID, title: cmp.Or(x.File, x.Name), client: cmp.Or(names["Sabnzbd"], "SABnzbd"), protocol: "usenet", why: x.Why, eta: -1, place: x.Storage}
			if n < len(queue) {
				d.size, d.left = numberIn(x.MB)*(1<<20), numberIn(x.Left)*(1<<20)
				if t, ok := timeLeft(x.Time); ok {
					d.eta = t
				}
				switch x.Status {
				case "Paused":
					d.status, d.eta = "paused", -1
				case "Queued", "Grabbing", "Propagating":
					d.status = "queued"
				default:
					d.status = "downloading"
				}
			} else {
				d.size, d.eta = x.Bytes, 0
				switch x.Status {
				case "Completed":
					d.status = "completed"
				case "Failed":
					d.status = "failed"
				default: // it is repaired or unpacked
					d.status = "downloading"
				}
			}
			l = append(l, d)
		}
	}
	w, none := s.torrentWay(ctx, e.ID)
	if none == nil {
		all, err := w.q.kind(ctx, w.category)
		if err != nil {
			return nil, err
		}
		for _, t := range all {
			d := inClient{id: strings.ToUpper(t.Hash), title: t.Name, client: cmp.Or(names["QBittorrent"], "qBittorrent"), protocol: "torrent", size: t.Size, left: t.Left, eta: -1, place: t.Content}
			if t.Added > 0 {
				d.added = time.Unix(t.Added, 0).UTC()
			}
			if t.ETA > 0 && t.ETA < 8640000 {
				d.eta = time.Duration(t.ETA) * time.Second
			}
			switch {
			case slices.Contains(torrentDone, t.State):
				d.status, d.eta = "completed", 0
			case t.State == "stoppedDL" || t.State == "pausedDL":
				d.status = "paused"
			case t.State == "stalledDL":
				d.status, d.warn, d.why = "warning", true, "The download is stalled with no connections"
			case t.State == "error" || t.State == "missingFiles":
				d.status, d.warn, d.why = "warning", true, "qBittorrent is reporting an error"
			case t.State == "metaDL" || t.State == "forcedMetaDL" || t.State == "queuedDL" || strings.HasPrefix(t.State, "checking"):
				d.status = "queued"
			default:
				d.status = "downloading"
			}
			l = append(l, d)
		}
	}
	if no != nil && none != nil {
		return nil, no
	}
	return l, nil
}

// spanText writes a time the way .NET does.
func spanText(d time.Duration) string {
	n := int(d.Seconds())
	t := fmt.Sprintf("%02d:%02d:%02d", n/3600%24, n/60%60, n%60)
	if n >= 86400 {
		t = strconv.Itoa(n/86400) + "." + t
	}
	return t
}

var noQuality = json.RawMessage(`{"quality":{"id":0,"name":"Unknown","source":"unknown","resolution":0},"revision":{"version":1,"real":0,"isRepack":false}}`)

// queueID is the number of something in the queue. It is the same every time.
func queueID(download string, episode int) int {
	h := fnv.New32a()
	fmt.Fprintf(h, "%s %d", strings.ToUpper(download), episode)
	return int(h.Sum32()&0x3fffffff) + 1
}

// queueItems is the queue of Radarr or Sonarr as Plundarr sees it, with one thing for each episode.
func (s *Server) queueItems(ctx context.Context, e *Engine) ([]fields, error) {
	all, err := s.inClients(ctx, e)
	if err != nil {
		return nil, err
	}
	sent, second := map[string]Sent{}, map[string]bool{}
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			if x.Engine == e.ID {
				sent[strings.ToUpper(x.ID)] = x
			}
			if x.Second != nil {
				second[strings.ToUpper(x.Second.ID)] = true
			}
		}
		for _, id := range d.Drop {
			second[strings.ToUpper(id)] = true
		}
	})
	b := s.bookOf(e.ID)
	h := s.library.of(e.ID)
	out := []fields{}
	for _, x := range all {
		if second[strings.ToUpper(x.id)] {
			continue
		}
		mine, own := sent[strings.ToUpper(x.id)]
		grabs, over := s.grabOf(e.ID, x.id)
		if over && !own {
			continue // it is in the library, and only still shared
		}
		one := fields{"title": toRaw(x.title), "size": toRaw(x.size), "sizeleft": toRaw(x.left), "status": toRaw(x.status), "downloadId": toRaw(x.id), "protocol": toRaw(x.protocol),
			"downloadClient": toRaw(x.client), "downloadClientHasPostImportCategory": toRaw(false), "trackedDownloadStatus": toRaw("ok"), "trackedDownloadState": toRaw("downloading"),
			"statusMessages": toRaw([]any{}), "languages": toRaw([]any{}), "customFormats": toRaw([]any{}), "customFormatScore": toRaw(0), "quality": noQuality}
		if x.eta >= 0 {
			one["timeleft"], one["estimatedCompletionTime"] = toRaw(spanText(x.eta)), toRaw(time.Now().Add(x.eta).UTC().Format(time.RFC3339))
		}
		if !x.added.IsZero() {
			one["added"] = toRaw(x.added.Format(time.RFC3339))
		}
		if x.place != "" {
			one["outputPath"] = toRaw(x.place)
		}
		say := func(state, health, why string) {
			one["trackedDownloadState"], one["trackedDownloadStatus"] = toRaw(state), toRaw(health)
			if why != "" {
				one["statusMessages"] = toRaw([]any{map[string]any{"title": x.title, "messages": []string{why}}})
			}
		}
		switch {
		case x.status == "failed":
			say("failedPending", "error", "")
			one["errorMessage"] = toRaw(x.why)
		case x.status == "completed" && own && !mine.Left:
			say("importPending", "ok", "")
		case x.status == "completed":
			say("importBlocked", "warning", cmp.Or(s.ledger.reason(e.ID, leftSave, x.title, mine.Title), "Plundarr can't be certain what this is"))
		case x.warn:
			say("downloading", "warning", "")
			one["errorMessage"] = toRaw(x.why)
		}
		title, movie, series, episodes := x.title, 0, 0, []int{}
		switch {
		case own:
			title, movie, series, episodes = mine.Title, mine.Movie, mine.Series, mine.episodes()
			one["quality"], one["indexer"] = toRaw(mine.Quality), toRaw(mine.Indexer)
			one["added"] = toRaw(mine.At.Format(time.RFC3339))
		case len(grabs) > 0:
			for _, g := range grabs {
				movie, series = g.Movie, g.Series
				if g.Episode != 0 && !slices.Contains(episodes, g.Episode) {
					episodes = append(episodes, g.Episode)
				}
				f := fieldsOf(g.raw)
				for _, k := range []string{"quality", "languages", "customFormats", "customFormatScore"} {
					if f[k] != nil {
						one[k] = f[k]
					}
				}
				var about struct{ Indexer string }
				json.Unmarshal(f["data"], &about)
				one["indexer"] = toRaw(about.Indexer)
				json.Unmarshal(f["sourceTitle"], &title)
				one["added"] = toRaw(g.At.Format(time.RFC3339))
			}
		}
		one["title"] = toRaw(title)
		if b != nil {
			if p := b.guess(title); p != nil {
				if movie == 0 && series == 0 {
					if p.Movie != nil {
						movie = p.Movie.ID
					}
					if p.Series != nil {
						series = p.Series.ID
						for _, ep := range p.Episodes {
							episodes = append(episodes, ep.ID)
						}
					}
				}
				if i := cmp.Or(p.MovieInfo, p.ShowInfo); i != nil && string(one["quality"]) == string(noQuality) {
					one["quality"] = toRaw(i.Quality)
				}
				if len(grabs) == 0 || own {
					if len(p.Languages) > 0 {
						one["languages"] = p.Languages
					}
					if len(p.Formats) > 0 {
						one["customFormats"], one["customFormatScore"] = p.Formats, toRaw(p.Score)
					}
				}
			}
		}
		if e.ID == "radarr" {
			if movie != 0 {
				one["movieId"] = toRaw(movie)
			}
			one["id"] = toRaw(queueID(x.id, 0))
			out = append(out, one)
			continue
		}
		if len(episodes) == 0 {
			episodes = []int{0}
		}
		for _, id := range episodes {
			f := maps.Clone(one)
			f["id"] = toRaw(queueID(x.id, id))
			if series != 0 {
				f["seriesId"] = toRaw(series)
			}
			if id != 0 {
				f["episodeId"] = toRaw(id)
				if h != nil && h.Episodes[series] != nil {
					for _, raw := range h.Episodes[series].List {
						var ep shelfEpisode
						if json.Unmarshal(raw, &ep) == nil && ep.ID == id {
							f["seasonNumber"], f["episodeHasFile"] = toRaw(ep.Season), toRaw(ep.Have)
						}
					}
				}
			}
			out = append(out, f)
		}
	}
	return out, nil
}

func (l *ledger) reason(engine, what string, titles ...string) string {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, x := range slices.Backward(l.Last) {
		if x.Engine == engine && x.What == what && x.Title != "" && slices.Contains(titles, x.Title) {
			return x.Why
		}
	}
	return ""
}

func (s *Server) queueAnswer(e *Engine, h *shelf, what string, q asked) (any, bool) {
	c, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	items, err := s.queueItems(c, e)
	if err != nil {
		log.Printf("error: can't make up %s's queue: %v", e.Name, err)
		return nil, false
	}
	has := func(f fields, k string) bool { return f[k] != nil }
	id := map[string]string{"radarr": "movieId", "sonarr": "seriesId"}[e.ID]
	if what == "queue/status" {
		n := map[string]any{"totalCount": len(items), "count": 0, "unknownCount": 0, "errors": false, "warnings": false, "unknownErrors": false, "unknownWarnings": false}
		for _, f := range items {
			kind, bad, odd := "count", "errors", "warnings"
			if !has(f, id) {
				kind, bad, odd = "unknownCount", "unknownErrors", "unknownWarnings"
			}
			n[kind] = n[kind].(int) + 1
			n[bad] = n[bad].(bool) || string(f["trackedDownloadStatus"]) == `"error"`
			n[odd] = n[odd].(bool) || string(f["trackedDownloadStatus"]) == `"warning"`
		}
		return n, true
	}
	titles, episodes := q.numbers("movieId", "movieIds", "seriesId", "seriesIds"), q.numbers("episodeIds")
	unknown := what == "queue/details" || q.yes("includeUnknownMovieItems", false) || q.yes("includeUnknownSeriesItems", false)
	l := []json.RawMessage{}
	for _, f := range items {
		number := func(k string) int { n, _ := strconv.Atoi(string(f[k])); return n }
		if !unknown && !has(f, id) || len(titles) > 0 && !slices.Contains(titles, number(id)) || len(episodes) > 0 && !slices.Contains(episodes, number("episodeId")) {
			continue
		}
		l = append(l, toRaw(f))
	}
	with := func(l []json.RawMessage) []json.RawMessage {
		return h.withTitles(l, q.yes("includeMovie", false), q.yes("includeSeries", false), q.yes("includeEpisode", false))
	}
	if what == "queue/details" {
		return with(l), true
	}
	return q.paged(l, "timeleft", false, with), true
}

// ---- files

// filesOf lists the files of a title, with everything Radarr and Sonarr say about them.
func (s *Server) filesOf(e *Engine, h *shelf, id int) []fields {
	out := []fields{}
	b := s.bookOf(e.ID)
	add := func(raw json.RawMessage) {
		f := fieldsOf(raw)
		if f == nil || string(f["id"]) == "0" || slices.ContainsFunc(out, func(o fields) bool { return string(o["id"]) == string(f["id"]) }) {
			return
		}
		if f["customFormats"] == nil && b != nil {
			formats := b.formatsOf(id, f)
			f["customFormats"], f["customFormatScore"] = toRaw(formats), toRaw(b.points(id, formats))
		}
		out = append(out, f)
	}
	if e.ID == "radarr" {
		add(fieldsOf(h.Titles[id])["movieFile"])
		return out
	}
	if h.Episodes[id] != nil {
		for _, raw := range h.Episodes[id].List {
			add(fieldsOf(raw)["episodeFile"])
		}
	}
	slices.SortFunc(out, func(a, b fields) int {
		x, _ := strconv.Atoi(string(a["id"]))
		y, _ := strconv.Atoi(string(b["id"]))
		return cmp.Compare(x, y)
	})
	return out
}

// formatsOf says which formats a file has, by the name it came with.
func (b *book) formatsOf(title int, f fields) []json.RawMessage {
	out := []json.RawMessage{}
	var name, at, first string
	json.Unmarshal(f["sceneName"], &name)
	json.Unmarshal(f["relativePath"], &at)
	json.Unmarshal(f["originalFilePath"], &first)
	if name == "" {
		at = cmp.Or(path.Base(cmp.Or(first, at)), at)
		name = strings.TrimSuffix(at, path.Ext(at))
	}
	for _, x := range b.formats {
		if x.fits(name, f["languages"], b.made[title]) {
			out = append(out, x.raw)
		}
	}
	return out
}

func (h *shelf) titleIDs() []int { return slices.Sorted(maps.Keys(h.Titles)) }

func (s *Server) fileAnswer(e *Engine, h *shelf, what string, q asked) (any, bool) {
	base, id, _ := strings.Cut(what, "/")
	nr, err := strconv.Atoi(id)
	if id != "" && err != nil {
		return nil, false
	}
	titles, ids := q.numbers("movieId", "seriesId"), q.numbers("movieFileIds", "episodeFileIds")
	if id != "" {
		ids = []int{nr}
	}
	if len(titles)+len(ids) == 0 {
		return nil, false
	}
	if len(titles) == 0 {
		for _, t := range h.titleIDs() {
			var x struct {
				File int `json:"movieFileId"`
			}
			if json.Unmarshal(h.Titles[t], &x) == nil && (base == "episodefile" || slices.Contains(ids, x.File)) {
				titles = append(titles, t)
			}
		}
	}
	l := []fields{}
	for _, t := range titles {
		if base == "episodefile" && len(ids) > 0 && !h.holds(t, ids) {
			continue
		}
		for _, f := range s.filesOf(e, h, t) {
			n, _ := strconv.Atoi(string(f["id"]))
			if len(ids) == 0 || slices.Contains(ids, n) {
				l = append(l, f)
			}
		}
	}
	if id == "" {
		return l, true
	}
	if len(l) == 0 {
		return nil, false
	}
	return l[0], true
}

// holds says whether a show has one of these files.
func (h *shelf) holds(show int, files []int) bool {
	if h.Episodes[show] == nil {
		return false
	}
	return slices.ContainsFunc(h.Episodes[show].List, func(raw json.RawMessage) bool {
		var x shelfEpisode
		return json.Unmarshal(raw, &x) == nil && x.File != 0 && slices.Contains(files, x.File)
	})
}

// ---- names

// qualityText is how a quality is written in a file's name.
func qualityText(raw json.RawMessage) string {
	var q struct {
		Quality  struct{ Name string } `json:"quality"`
		Revision struct {
			Version int `json:"version"`
			Real    int `json:"real"`
		} `json:"revision"`
	}
	json.Unmarshal(raw, &q)
	name := q.Quality.Name
	if q.Revision.Version > 1 {
		name += " v" + strconv.Itoa(q.Revision.Version)
	}
	if q.Revision.Real > 0 {
		name += " REAL"
	}
	return name
}

// newName is a file that would have another name if it came in now.
type newName struct {
	Movie    int    `json:"movieId,omitempty"`
	Series   int    `json:"seriesId,omitempty"`
	Season   *int   `json:"seasonNumber,omitempty"`
	Episodes []int  `json:"episodeNumbers,omitempty"`
	File     int    `json:"movieFileId,omitempty"`
	Shows    int    `json:"episodeFileId,omitempty"`
	Old      string `json:"existingPath"`
	New      string `json:"newPath"`

	file fields
	eps  []shelfEpisode
	home string
}

func (r *newName) id() int { return max(r.File, r.Shows) }

// renames says which files of a title have another name than they should. unsure counts those Plundarr can't name.
func (s *Server) renames(e *Engine, h *shelf, id int, season *int) (l []newName, unsure int, err error) {
	var n naming
	if err := json.Unmarshal(h.Also["config/naming"], &n); err != nil {
		return nil, 0, err
	}
	l = []newName{}
	if e.ID == "radarr" && !n.Rename || e.ID == "sonarr" && !n.RenameShows {
		return l, 0, nil
	}
	var show shelfNamed
	var film struct{ Year int }
	if h.Titles[id] == nil {
		return nil, 0, &statusError{code: http.StatusNotFound, msg: "the title isn't in the library"}
	}
	json.Unmarshal(h.Titles[id], &show)
	json.Unmarshal(h.Titles[id], &film)
	var all []shelfEpisode
	if h.Episodes[id] != nil {
		for _, raw := range h.Episodes[id].List {
			var x shelfEpisode
			json.Unmarshal(raw, &x)
			all = append(all, x)
		}
	}
	for _, f := range s.filesOf(e, h, id) {
		var at string
		var nr int
		json.Unmarshal(f["relativePath"], &at)
		json.Unmarshal(f["id"], &nr)
		p := &placing{quality: qualityText(f["quality"])}
		r := newName{Old: at, file: f, home: show.Path}
		name, bad := "", error(nil)
		if e.ID == "radarr" {
			r.Movie, r.File = id, nr
			var ok bool
			if name, ok = n.film(show.Title, film.Year, p); !ok {
				bad = errName
			}
		} else {
			for _, x := range all {
				if x.File == nr {
					r.eps = append(r.eps, x)
				}
			}
			if len(r.eps) == 0 || season != nil && r.eps[0].Season != *season {
				continue
			}
			slices.SortFunc(r.eps, func(a, b shelfEpisode) int { return cmp.Compare(a.Number, b.Number) })
			for _, x := range r.eps {
				r.Episodes = append(r.Episodes, x.Number)
			}
			r.Series, r.Shows, r.Season = id, nr, &r.eps[0].Season
			name, bad = n.episodes(&show, r.eps, p)
		}
		if bad != nil {
			unsure++
			continue
		}
		if r.New = name + path.Ext(at); r.New != r.Old {
			l = append(l, r)
		}
	}
	slices.SortStableFunc(l, func(a, b newName) int {
		if a.Season == nil || b.Season == nil {
			return 0
		}
		return cmp.Or(cmp.Compare(*b.Season, *a.Season), cmp.Compare(b.Episodes[0], a.Episodes[0]))
	})
	return l, unsure, nil
}

func (s *Server) renameAnswer(e *Engine, h *shelf, q asked) (any, bool) {
	var season *int
	if l := q.numbers("seasonNumber"); len(l) > 0 {
		season = &l[0]
	}
	all := []newName{}
	ids := q.numbers("movieId", "seriesId")
	for _, id := range ids {
		l, _, err := s.renames(e, h, id, season)
		if err != nil {
			return nil, false
		}
		all = append(all, l...)
	}
	return all, len(ids) > 0
}

// ---- files that aren't in the library yet

// lookThrough says what the videos in a folder or a download are, for an app in which someone picks them by hand.
func (s *Server) lookThrough(e *Engine, h *shelf, q asked) (any, bool) {
	c, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	place, x := q.one("folder"), Sent{Engine: e.ID}
	if id := q.one("downloadId"); id != "" {
		items, err := s.queueItems(c, e)
		if err != nil {
			return nil, false
		}
		place = ""
		for _, f := range items {
			var r queued
			var at string
			json.Unmarshal(toRaw(f), &r)
			json.Unmarshal(f["outputPath"], &at)
			if !strings.EqualFold(r.Download, id) {
				continue
			}
			place = at
			x.ID, x.Torrent, x.Title, x.Movie, x.Series, x.Season = r.Download, r.Protocol == "torrent", r.Title, r.Movie, r.Series, r.Season
			if r.Episode != 0 {
				x.Group = append(x.Group, r.Episode)
			}
		}
		if place == "" {
			return []any{}, true
		}
	}
	i, err := os.Stat(place)
	if err != nil || !filepath.IsAbs(place) {
		return []any{}, true
	}
	dir, videos := place, []string{}
	if !i.IsDir() {
		dir, videos = path.Dir(place), []string{place}
	} else {
		filepath.WalkDir(place, func(p string, d fs.DirEntry, err error) error {
			if err == nil && d.Type().IsRegular() && (videoFile.MatchString(p) || discFile.MatchString(p)) {
				videos = append(videos, p)
			}
			return nil
		})
	}
	have := map[string]bool{}
	if q.yes("filterExistingFiles", true) {
		for _, id := range h.titleIDs() {
			for _, f := range s.filesAt(h, id) {
				have[f] = true
			}
		}
	}
	b := s.bookOf(e.ID)
	out := []fields{}
	for n, v := range videos {
		if !have[v] && b != nil && n < 500 {
			out = append(out, s.lookAt(c, e, h, b, x, dir, v, len(videos) > 1, n+1))
		}
	}
	return out, true
}

// filesAt is where the files of a title are.
func (s *Server) filesAt(h *shelf, id int) (l []string) {
	at := func(raw json.RawMessage) {
		var f struct{ Path string }
		if json.Unmarshal(raw, &f) == nil && f.Path != "" {
			l = append(l, f.Path)
		}
	}
	at(fieldsOf(h.Titles[id])["movieFile"])
	if h.Episodes[id] != nil {
		for _, raw := range h.Episodes[id].List {
			at(fieldsOf(raw)["episodeFile"])
		}
	}
	return l
}

func (s *Server) lookAt(ctx context.Context, e *Engine, h *shelf, b *book, x Sent, dir, video string, pack bool, nr int) fields {
	name := strings.TrimSuffix(path.Base(video), path.Ext(video))
	size := int64(0)
	if i, err := os.Stat(video); err == nil {
		size = i.Size()
	}
	if x.Title == "" {
		x.Title = name
		if folder := path.Base(dir); !pack && b.guess(name) == nil && b.guess(folder) != nil {
			x.Title = folder
		}
	}
	f := fields{"id": toRaw(nr), "path": toRaw(video), "relativePath": toRaw(strings.TrimPrefix(strings.TrimPrefix(video, dir), "/")), "folderName": toRaw(path.Base(dir)), "name": toRaw(name), "size": toRaw(size),
		"quality": noQuality, "languages": toRaw([]any{}), "customFormats": toRaw([]any{}), "customFormatScore": toRaw(0), "qualityWeight": toRaw(0), "indexerFlags": toRaw(0), "rejections": toRaw([]any{})}
	if x.ID != "" {
		f["downloadId"] = toRaw(x.ID)
	}
	no := func(why string) {
		f["rejections"] = toRaw([]any{map[string]string{"reason": why, "type": "permanent"}})
	}
	if e.ID == "sonarr" {
		f["episodes"] = toRaw([]any{})
	}
	if sampleFile.MatchString(strings.TrimPrefix(video, dir)) {
		no("Sample")
		return f
	}
	look, why := b.judge(x, video, pack, false)
	if look == nil {
		no(strings.ToUpper(why[:1]) + why[1:])
		if p := b.guess(name); p != nil {
			if i := cmp.Or(p.MovieInfo, p.ShowInfo); i != nil {
				f["quality"] = toRaw(i.Quality)
			}
		}
		return f
	}
	f["quality"], f["languages"], f["releaseGroup"] = look.Quality, look.Languages, toRaw(look.Group)
	title := x.Series
	var eps []int
	if look.Movie != nil {
		title = look.Movie.ID
		f["movie"], x.Movie = h.Titles[title], title
	} else {
		for id, show := range h.Episodes {
			var found []json.RawMessage
			for _, raw := range show.List {
				var ep shelfEpisode
				if json.Unmarshal(raw, &ep) == nil && slices.ContainsFunc(look.Episodes, func(i struct{ ID int }) bool { return i.ID == ep.ID }) {
					found, eps = append(found, raw), append(eps, ep.ID)
					x.Season = ep.Season
				}
			}
			if found != nil {
				title = id
				f["series"], f["episodes"], f["seasonNumber"] = h.Titles[id], toRaw(found), toRaw(x.Season)
			}
		}
		x.Series, x.Group, f["releaseType"] = title, eps, toRaw(look.Kind)
	}
	if look.Formats != nil {
		f["customFormats"], f["customFormatScore"] = toRaw(look.Formats), toRaw(b.points(title, look.Formats))
	}
	// Whether it is better than what there is.
	p := &placing{video: video, look: *look}
	for _, old := range s.filesOf(e, h, title) {
		id, _ := strconv.Atoi(string(old["id"]))
		if e.ID == "sonarr" && !slices.ContainsFunc(eps, func(ep int) bool { return h.fileOf(title, ep) == id }) {
			continue
		}
		p.old = &oldFile{ID: id, kind: map[string]string{"radarr": "moviefile", "sonarr": "episodefile"}[e.ID]}
		json.Unmarshal(old["path"], &p.old.Path)
		if why, err := s.improves(ctx, e, x, p); err == nil && why != "" {
			no("Not an upgrade for existing file: " + why)
		}
	}
	return f
}

func (h *shelf) fileOf(show, episode int) int {
	if h.Episodes[show] != nil {
		for _, raw := range h.Episodes[show].List {
			var x shelfEpisode
			if json.Unmarshal(raw, &x) == nil && x.ID == episode {
				return x.File
			}
		}
	}
	return 0
}

// ---- health and disks

type ailment struct {
	Source  string `json:"source"`
	Type    string `json:"type"`
	Message string `json:"message"`
	Wiki    string `json:"wikiUrl"`
}

func (s *Server) ailments(ctx context.Context, e *Engine, h *shelf) []ailment {
	l := []ailment{}
	say := func(source, kind, text string) { l = append(l, ailment{Source: source, Type: kind, Message: text}) }
	if s.away.is(e.ID) {
		say("ServerAwayCheck", "notice", e.Name+" doesn't answer. Plundarr does its work until it is back.")
	}
	reached := false
	if c, err := s.sab(ctx, e.ID); err == nil {
		if _, err := c.slots(ctx, "queue"); err != nil {
			say("DownloadClientCheck", "error", "Unable to communicate with SABnzbd: "+err.Error())
		}
		reached = true
	}
	if w, err := s.torrentWay(ctx, e.ID); err == nil {
		if err := w.q.call(ctx, "GET", "app/version", nil, nil); err != nil {
			say("DownloadClientCheck", "error", "Unable to communicate with qBittorrent: "+err.Error())
		}
		reached = true
	}
	if !reached {
		say("DownloadClientCheck", "warning", "No download client is available")
	}
	var roots []struct{ Path string }
	json.Unmarshal(h.Roots, &roots)
	for _, r := range roots {
		if _, err := os.Stat(r.Path); err != nil {
			say("RootFolderCheck", "error", "Missing root folder: "+r.Path)
		}
	}
	all, err := s.indexers(ctx, e)
	var quiet []string
	for _, i := range all {
		if s.finder.hushed(i.Name) {
			quiet = append(quiet, i.Name)
		}
	}
	if err == nil && len(all) == 0 {
		say("IndexerSearchCheck", "error", "No indexers available with Interactive Search enabled")
	} else if len(quiet) > 0 {
		say("IndexerStatusCheck", "warning", "Indexers unavailable due to failures: "+strings.Join(quiet, ", "))
	}
	return l
}

// disks says how much space there is. Which disks is known from Radarr and Sonarr, how full they are is looked up.
func (s *Server) disks(e *Engine) (any, bool) {
	var l []fields
	if json.Unmarshal(s.seen.get(e.ID, "diskspace"), &l) != nil || l == nil {
		return nil, false
	}
	for _, d := range l {
		var at string
		var total uint64
		json.Unmarshal(d["path"], &at)
		json.Unmarshal(d["totalSpace"], &total)
		for _, p := range []string{at, configDir(), "/data"} { // another container can have the same disk somewhere else
			var x syscall.Statfs_t
			if syscall.Statfs(p, &x) == nil && uint64(x.Blocks)*uint64(x.Bsize) == total {
				d["freeSpace"] = toRaw(uint64(x.Bavail) * uint64(x.Bsize))
				break
			}
		}
	}
	return l, true
}

// ---- all of it

// answer is what Plundarr says itself to a question for Radarr or Sonarr that isn't about their lists.
func (s *Server) answer(e *Engine, h *shelf, what string, values url.Values) (any, bool) {
	q := asked(values)
	base, _, _ := strings.Cut(what, "/")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	switch {
	case what == "history" || what == "history/since" || what == "history/movie" || what == "history/series" || what == "blocklist" || what == "blocklist/movie":
		return s.pastAnswer(e, h, what, q)
	case what == "queue" || what == "queue/details" || what == "queue/status":
		return s.queueAnswer(e, h, what, q)
	case base == "moviefile" && e.ID == "radarr" || base == "episodefile" && e.ID == "sonarr":
		return s.fileAnswer(e, h, what, q)
	case what == "rename":
		return s.renameAnswer(e, h, q)
	case what == "manualimport":
		return s.lookThrough(e, h, q)
	case what == "health":
		return s.ailments(ctx, e, h), true
	case what == "diskspace":
		return s.disks(e)
	case what == "command" || strings.HasPrefix(what, "command/"):
		return s.orders.answer(what)
	case what == "log":
		l := []json.RawMessage{}
		for n, x := range logs.Lines() {
			if v := q.one("level"); v == "" || strings.EqualFold(v, "all") || strings.EqualFold(v, x.Level) {
				l = append(l, toRaw(map[string]any{"id": n + 1, "time": x.Time, "level": x.Level, "logger": "Plundarr", "message": x.Message}))
			}
		}
		return q.paged(l, "time", true, nil), true
	case what == "parse":
		b := s.bookOf(e.ID)
		if b == nil {
			return nil, false
		}
		out := map[string]any{"title": q.one("title"), "id": 0}
		if p := b.guess(q.one("title")); p != nil {
			f := fieldsOf(toRaw(p))
			if p.Movie != nil {
				f["movie"] = h.Titles[p.Movie.ID]
			}
			if p.Series != nil {
				f["series"] = h.Titles[p.Series.ID]
			}
			for k, v := range f {
				out[k] = v
			}
		}
		return out, true
	case what == "alttitle" && e.ID == "radarr":
		l := []json.RawMessage{}
		for _, id := range q.numbers("movieId") {
			var more []json.RawMessage
			json.Unmarshal(fieldsOf(h.Titles[id])["alternateTitles"], &more)
			l = append(l, more...)
		}
		return l, true
	case slices.Contains(screens, what):
		raw := s.seen.get(e.ID, what)
		return raw, raw != nil
	}
	return nil, false
}

// askArr has Radarr or Sonarr answer or do something, and when that one isn't there Plundarr does.
func (s *Server) askArr(ctx context.Context, e *Engine, method, p string, body, out any) error {
	what, query, _ := strings.Cut(p, "?")
	if id, ok := strings.CutPrefix(what, "command/"); ok && method == http.MethodGet {
		if n, _ := strconv.Atoi(id); n >= ownEvents { // Plundarr was given that one
			v, ok := s.orders.answer(what)
			if !ok {
				return &statusError{code: http.StatusNotFound, msg: "that was too long ago"}
			}
			return json.Unmarshal(toRaw(v), out)
		}
	}
	if method == http.MethodGet {
		var raw json.RawMessage
		if err := s.know(ctx, e, p, &raw); err != nil {
			base, id, _ := strings.Cut(what, "/")
			if n, bad := strconv.Atoi(id); bad == nil && (base == "movie" || base == "series") && s.away.is(e.ID) {
				if h := s.library.of(e.ID); h != nil && h.Titles[n] == nil {
					return &statusError{code: http.StatusNotFound, msg: "it isn't in the library"}
				}
			}
			return err
		}
		if out == nil {
			return nil
		}
		return json.Unmarshal(raw, out)
	}
	err := errors.New(e.Name + " didn't answer")
	if !s.away.is(e.ID) {
		if err = s.arr(ctx, e, method, p, body, out); err == nil || !s.gone(ctx, e, err) {
			return err
		}
	}
	var raw json.RawMessage
	if body != nil {
		raw = toRaw(body)
	}
	q, _ := url.ParseQuery(query)
	v, code, ok := s.act(ctx, e, method, what, q, raw)
	switch {
	case !ok:
		return err
	case code >= 300:
		return &statusError{code: code, msg: problem(toRaw(v), code)}
	case out != nil:
		return json.Unmarshal(toRaw(v), out)
	}
	return nil
}

// spareAct lets Plundarr do what an app asked of Radarr or Sonarr when that one doesn't answer. It leaves the request as it was.
func (s *Server) spareAct(e *Engine, what string, r *http.Request, did *bool) (*http.Request, error) {
	var body []byte
	if r.Body != nil {
		var b bytes.Buffer
		if _, err := b.ReadFrom(http.MaxBytesReader(nil, r.Body, 8<<20)); err != nil {
			return r, err
		}
		body = b.Bytes()
		r.Body, r.ContentLength = readAgain(body), int64(len(body))
	}
	method, q, asking := r.Method, r.URL.Query(), r.Context()
	return r.WithContext(context.WithValue(asking, spareKey{}, func(w http.ResponseWriter) bool {
		if asking.Err() != nil {
			return false // whoever asked is gone
		}
		c, cancel := context.WithTimeout(context.Background(), 30*time.Second)
		defer cancel()
		v, code, ok := s.act(c, e, method, what, q, body)
		if ok {
			*did = true
			w.Header().Set("X-Plundarr-Copy", time.Now().UTC().Format(time.RFC3339))
			reply(w, code, v)
		}
		return ok
	})), nil
}
