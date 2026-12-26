package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"maps"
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

// While Radarr or Sonarr doesn't answer, downloads go on: what Plundarr needs to know comes from the copy, finished files are
// put in the library under the same names, and the server hears of them when it is back.

const (
	awayFor    = 20 * time.Second // after that it is tried again
	newEpisode = 1_700_000_000    // an episode that Sonarr doesn't have yet has a number from here on
)

// alsoKept are the settings that aren't lists of titles, which searching and saving go by.
var alsoKept = []string{"downloadclient", "indexer", "qualitydefinition", "delayprofile", "config/naming", "config/mediamanagement", "config/downloadclient", "config/indexer", "config/importlist", "importlist"}

func alsoOf(engine string) []string {
	if engine == "radarr" {
		return append([]string{"collection", "exclusions"}, alsoKept...)
	}
	return append([]string{"importlistexclusion"}, alsoKept...)
}

type awayList struct {
	mu   sync.Mutex
	till map[string]time.Time
}

func (a *awayList) is(engine string) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	return time.Now().Before(a.till[engine])
}

func (a *awayList) set(engine string, away bool) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.till == nil {
		a.till = map[string]time.Time{}
	}
	if a.till[engine] = (time.Time{}); away {
		a.till[engine] = time.Now().Add(awayFor)
	}
}

// gone says whether a server really isn't there. One that is only slow still has the last word.
func (s *Server) gone(ctx context.Context, e *Engine, err error) bool {
	if n := codeOf(err); err == nil || n != 0 && n != http.StatusBadGateway && n != http.StatusServiceUnavailable || ctx.Err() != nil {
		return false
	}
	if s.away.is(e.ID) {
		return true
	}
	c, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	away := s.arr(c, e, "GET", "system/status", nil, nil) != nil && ctx.Err() == nil
	s.away.set(e.ID, away)
	return away
}

// know reads something from Radarr or Sonarr, or from the copy when that one isn't there.
func (s *Server) know(ctx context.Context, e *Engine, p string, out any) error {
	var err error
	if e == nil || !s.away.is(e.ID) {
		if err = s.arr(ctx, e, "GET", p, nil, out); err == nil || e == nil || !s.gone(ctx, e, err) {
			return err
		}
	}
	if raw := s.spare(e, p); raw != nil {
		return json.Unmarshal(raw, out)
	}
	if err == nil {
		err = errors.New(e.Name + " didn't answer")
	}
	return err
}

// spare is what the copy says to a question.
func (s *Server) spare(e *Engine, p string) json.RawMessage {
	h := s.library.of(e.ID)
	if h == nil {
		return nil
	}
	what, query, _ := strings.Cut(p, "?")
	base, id, _ := strings.Cut(what, "/")
	nr, _ := strconv.Atoi(id)
	switch {
	case nr >= soonTitle && nr < soonEpisode:
		return nil // it isn't in the library yet
	case base == "queue" || base == "blocklist":
		return json.RawMessage(`{"records":[],"totalRecords":0}`)
	case base == "history":
		return json.RawMessage(`[]`)
	case slices.Contains(alsoKept, what):
		return h.Also[what]
	case base == "moviefile" || base == "episodefile":
		return h.fileNamed(nr)
	}
	q, err := url.ParseQuery(query)
	if err != nil {
		return nil
	}
	k := &kept{head: http.Header{}, code: http.StatusOK}
	if !s.fromCopy(e, what, q, k) || k.code != http.StatusOK {
		return nil
	}
	return k.body.Bytes()
}

// fileNamed is what the copy has about a file.
func (h *shelf) fileNamed(id int) json.RawMessage {
	of := func(raw json.RawMessage, field string) json.RawMessage {
		var f struct{ ID int }
		if x := fieldsOf(raw)[field]; id != 0 && json.Unmarshal(x, &f) == nil && f.ID == id {
			return x
		}
		return nil
	}
	for _, raw := range h.Titles {
		if x := of(raw, "movieFile"); x != nil {
			return x
		}
	}
	for _, show := range h.Episodes {
		for _, raw := range show.List {
			if x := of(raw, "episodeFile"); x != nil {
				return x
			}
		}
	}
	return nil
}

var secretField = re(`key|pass|cookie|token|secret|user`)

// keepAlso copies the settings that searching and saving go by, without anything secret.
func (s *Server) keepAlso(ctx context.Context, e *Engine, old map[string]json.RawMessage) map[string]json.RawMessage {
	out := map[string]json.RawMessage{}
	for _, what := range alsoOf(e.ID) {
		var raw json.RawMessage
		if s.arr(ctx, e, "GET", what, nil, &raw) != nil {
			if old[what] != nil {
				out[what] = old[what]
			}
			continue
		}
		var l []fields
		if json.Unmarshal(raw, &l) == nil && (what == "indexer" || what == "downloadclient" || what == "importlist") {
			for _, x := range l {
				var f []fields
				json.Unmarshal(x["fields"], &f)
				x["fields"] = toRaw(slices.DeleteFunc(f, func(f fields) bool {
					return secretField.Match(f["name"]) || f["privacy"] != nil && string(f["privacy"]) != `"normal"`
				}))
			}
			raw = toRaw(l)
		}
		out[what] = raw
	}
	return out
}

// ---- files

const takeIn = "TAKE IN" // no app can send this

// takenFile is a file that is in the library while Radarr or Sonarr doesn't know of it.
type takenFile struct {
	To      string     `json:"to"`
	Name    string     `json:"name"`
	Look    importable `json:"look"`
	Edition string     `json:"edition,omitempty"`
	Size    int64      `json:"size"`
	Score   int        `json:"score"`
	ID      int        `json:"id"`
}

type taken struct {
	Sent  Sent        `json:"sent"`
	Files []takenFile `json:"files"`
}

func (s *Server) takenOf(e *Engine, x Sent, l []*placing) taken {
	t := taken{Sent: x}
	first := newNumber + int(time.Now().UnixMilli()%199_000_000)
	b := s.bookOf(e.ID)
	for n, p := range l {
		i, err := os.Lstat(p.to)
		if err != nil || p.done {
			continue
		}
		f := takenFile{To: p.to, Name: p.name, Look: p.look, Edition: p.look.Edition, Size: i.Size(), ID: first + n}
		f.Score = b.points(max(x.Movie, x.Series), p.look.Formats)
		t.Files = append(t.Files, f)
	}
	return t
}

// points are what a title's profile gives for formats.
func (b *book) points(title int, formats []json.RawMessage) (n int) {
	if b == nil {
		return 0
	}
	var t struct {
		Profile int `json:"qualityProfileId"`
	}
	json.Unmarshal(b.of.Titles[title], &t)
	for _, raw := range formats {
		var f struct{ ID int }
		json.Unmarshal(raw, &f)
		n += b.scores[t.Profile][f.ID]
	}
	return n
}

// record is what Radarr and Sonarr say about a file.
func (f *takenFile) record(x Sent, folder string) fields {
	formats := f.Look.Formats
	if formats == nil {
		formats = []json.RawMessage{}
	}
	out := fields{"id": toRaw(f.ID), "path": toRaw(f.To), "relativePath": toRaw(strings.TrimPrefix(strings.TrimPrefix(f.To, folder), "/")), "size": toRaw(f.Size),
		"dateAdded": toRaw(time.Now().UTC().Format(time.RFC3339)), "releaseGroup": toRaw(f.Look.Group), "languages": f.Look.Languages, "quality": f.Look.Quality,
		"customFormats": toRaw(formats), "customFormatScore": toRaw(f.Score), "qualityCutoffNotMet": toRaw(false)}
	if f.Name != "" {
		out["sceneName"] = toRaw(f.Name)
	}
	if x.Movie != 0 {
		out["movieId"], out["edition"] = toRaw(x.Movie), toRaw(f.Edition)
	} else {
		out["seriesId"], out["seasonNumber"], out["releaseType"] = toRaw(x.Series), toRaw(x.Season), toRaw(f.Look.Kind)
	}
	return out
}

// takeFiles puts files in the lists. It is only called on a shelf of one's own.
func (h *shelf) takeFiles(t *taken) error {
	x := t.Sent
	title := fieldsOf(h.Titles[max(x.Movie, x.Series)])
	if title == nil {
		return errors.New("the title isn't in the library")
	}
	var folder string
	json.Unmarshal(title["path"], &folder)
	if x.Movie != 0 {
		if len(t.Files) == 0 {
			return nil
		}
		f := t.Files[0]
		title["movieFile"], title["hasFile"], title["movieFileId"], title["sizeOnDisk"] = toRaw(f.record(x, folder)), toRaw(true), toRaw(f.ID), toRaw(f.Size)
		h.Titles[x.Movie] = toRaw(title)
		return nil
	}
	show := h.Episodes[x.Series]
	if show == nil {
		return errors.New("its episodes aren't in the copy")
	}
	var old []int
	for _, raw := range show.List {
		var e shelfEpisode
		if json.Unmarshal(raw, &e) == nil && e.File != 0 && slices.ContainsFunc(t.Files, func(f takenFile) bool {
			return slices.ContainsFunc(f.Look.Episodes, func(i struct{ ID int }) bool { return i.ID == e.ID })
		}) {
			old = append(old, e.File)
		}
	}
	h.fileless(old)
	list := slices.Clone(h.Episodes[x.Series].List)
	count, size := map[int]int{}, map[int]int{}
	for _, f := range t.Files {
		record, first := toRaw(f.record(x, folder)), true
		for i, raw := range list {
			var e shelfEpisode
			if json.Unmarshal(raw, &e) != nil || !slices.ContainsFunc(f.Look.Episodes, func(i struct{ ID int }) bool { return i.ID == e.ID }) {
				continue
			}
			y := fieldsOf(raw)
			y["episodeFile"], y["hasFile"], y["episodeFileId"] = record, toRaw(true), toRaw(f.ID)
			list[i] = toRaw(y)
			if count[e.Season]++; first {
				size[e.Season] += int(f.Size)
			}
			first = false
		}
	}
	y := *h.Episodes[x.Series]
	y.List, y.Mark = list, 0
	h.Episodes[x.Series] = &y
	h.Titles[x.Series] = recount(h.Titles[x.Series], count, size)
	return nil
}

// recount changes how many files a show and its seasons have, and how large they are.
func recount(raw json.RawMessage, count, size map[int]int) json.RawMessage {
	t := fieldsOf(raw)
	if t == nil {
		return raw
	}
	more := func(raw json.RawMessage, n, size int) json.RawMessage {
		f := fieldsOf(raw)
		if f == nil {
			return raw
		}
		var have, all, bytes int
		json.Unmarshal(f["episodeFileCount"], &have)
		json.Unmarshal(f["episodeCount"], &all)
		json.Unmarshal(f["sizeOnDisk"], &bytes)
		have = max(0, have+n)
		f["episodeFileCount"], f["sizeOnDisk"] = toRaw(have), toRaw(max(0, bytes+size))
		if all > 0 {
			f["percentOfEpisodes"] = toRaw(float64(have) * 100 / float64(all))
		}
		return toRaw(f)
	}
	var l []fields
	json.Unmarshal(t["seasons"], &l)
	for _, one := range l {
		n, _ := strconv.Atoi(string(one["seasonNumber"]))
		if one["statistics"] != nil && (count[n] != 0 || size[n] != 0) {
			one["statistics"] = more(one["statistics"], count[n], size[n])
		}
	}
	if l != nil {
		t["seasons"] = toRaw(l)
	}
	if t["statistics"] != nil {
		files, bytes := 0, 0
		for _, n := range count {
			files += n
		}
		for _, b := range size {
			bytes += b
		}
		t["statistics"] = more(t["statistics"], files, bytes)
	}
	return toRaw(t)
}

// takeAlone puts files in the copy because Radarr or Sonarr isn't there, and keeps for it that they came.
func (s *Server) takeAlone(e *Engine, x Sent, l []*placing) error {
	t := s.takenOf(e, x, l)
	if len(t.Files) == 0 {
		return nil
	}
	_, err := s.keepChange(e, change{At: time.Now().UTC(), Engine: e.ID, Method: takeIn, What: "files", Body: toRaw(t)})
	if err == nil {
		s.ledger.own(e.ID, "taken in alone")
	}
	return err
}

// tellTaken has Radarr or Sonarr take in the files that came while it was away.
func (s *Server) tellTaken(ctx context.Context, e *Engine, t *taken) error {
	x := t.Sent
	rescan, files, id := "RescanSeries", "episodefile?seriesId=", x.Series
	if x.Movie != 0 {
		rescan, files, id = "RescanMovie", "moviefile?movieId=", x.Movie
	}
	t.Files = slices.DeleteFunc(t.Files, func(f takenFile) bool { // a better one may have come since
		_, err := os.Lstat(f.To)
		return errors.Is(err, os.ErrNotExist)
	})
	if len(t.Files) == 0 {
		return nil
	}
	var l []*placing
	for _, f := range t.Files {
		p := &placing{to: f.To, name: f.Name, look: f.Look}
		p.look.Edition = f.Edition
		l = append(l, p)
	}
	return s.enlist(ctx, e, rescan, files, id, x, l)
}

// checkTaken compares what Plundarr would have put in the lists for a file with what Radarr or Sonarr have.
func (s *Server) checkTaken(ctx context.Context, e *Engine, t *taken) {
	kind := "episodefile?seriesId="
	if t.Sent.Movie != 0 {
		kind = "moviefile?movieId="
	}
	var have []fields
	if s.arr(ctx, e, "GET", kind+strconv.Itoa(max(t.Sent.Movie, t.Sent.Series)), nil, &have) != nil {
		return
	}
	var title struct{ Path string }
	if h := s.library.of(e.ID); h != nil {
		json.Unmarshal(h.Titles[max(t.Sent.Movie, t.Sent.Series)], &title)
	}
	for _, f := range t.Files {
		why := ""
		mine := f.record(t.Sent, title.Path)
		n := slices.IndexFunc(have, func(o fields) bool { return sameJSON(o["path"], mine["path"]) })
		if n < 0 {
			why = "it isn't in the list"
		} else {
			for _, k := range []string{"relativePath", "size", "releaseGroup", "languages", "sceneName", "edition", "seasonNumber", "releaseType", "customFormatScore"} {
				if mine[k] != nil && have[n][k] != nil && !sameJSON(mine[k], have[n][k]) {
					why += " " + k
				}
			}
			var a, b foundQuality
			json.Unmarshal(mine["quality"], &a)
			json.Unmarshal(have[n]["quality"], &b)
			if a.Quality.ID != b.Quality.ID {
				why += " quality"
			}
			if why != "" {
				why = "other" + why
			}
		}
		if why != "" {
			log.Printf("%s has %s in its list in another way than Plundarr would: %s", e.Name, path.Base(f.To), why)
			s.ledger.left(e.ID, leftSave, t.Sent.Title, why)
		} else {
			s.ledger.own(e.ID, "files in the list, checked")
		}
	}
}

// improves says whether a file may take the place of the one there is, as Radarr and Sonarr decide it.
func (s *Server) improves(ctx context.Context, e *Engine, x Sent, p *placing) (string, error) {
	t := &target{Engine: e.ID, Movie: x.Movie, Series: x.Series, Season: x.Season, Episode: x.Episode, group: x.Group}
	if err := s.aim(ctx, e, t); err != nil {
		return "", err
	}
	want, err := s.rules(ctx, e, t.profile)
	if err != nil {
		return "", err
	}
	b := s.bookOf(e.ID)
	if b == nil {
		return "", errors.New("the copy is too old")
	}
	var q foundQuality
	json.Unmarshal(p.look.Quality, &q)
	rank, score := want.order[q.Quality.ID], b.points(max(x.Movie, x.Series), p.look.Formats)
	var was struct {
		Quality foundQuality      `json:"quality"`
		Formats []json.RawMessage `json:"customFormats"`
		Scene   string            `json:"sceneName"`

		Languages json.RawMessage `json:"languages"`
	}
	if err := s.know(ctx, e, fmt.Sprintf("%s/%d", p.old.kind, p.old.ID), &was); err != nil {
		return "", err
	}
	if was.Formats == nil {
		name := strings.TrimSuffix(path.Base(p.old.Path), path.Ext(p.old.Path))
		if was.Scene != "" {
			name = was.Scene
		}
		for _, f := range b.formats {
			if f.fits(name, was.Languages, b.made[max(x.Movie, x.Series)]) {
				was.Formats = append(was.Formats, f.raw)
			}
		}
	}
	had, points := want.order[was.Quality.Quality.ID], b.points(max(x.Movie, x.Series), was.Formats)
	if rank < had || rank == had && score < points {
		return "it isn't better than the file there is", nil
	}
	return "", nil
}

func (s *Server) improve(ctx context.Context, e *Engine, x Sent, l []*placing) (string, error) {
	for _, p := range l {
		if p.old == nil {
			continue
		}
		if why, err := s.improves(ctx, e, x, p); err != nil || why != "" {
			return why, err
		}
	}
	return "", nil
}

// checkVerdict compares that with what Radarr or Sonarr said. Refusing for another reason says nothing about it.
func (s *Server) checkVerdict(e *Engine, x Sent, why string, theirs error) {
	if theirs != nil && !strings.Contains(theirs.Error(), "pgrade") {
		return
	}
	if (theirs == nil) == (why == "") {
		s.ledger.own(e.ID, "replacing a file, checked")
		return
	}
	said := "it may replace the file"
	if theirs != nil {
		said = theirs.Error()
	}
	log.Printf("%s says of %s: %s. Plundarr would say: %s", e.Name, x.Title, said, cmp.Or(why, "it may replace the file"))
	s.ledger.left(e.ID, leftSave, x.Title, "whether it is better: "+said)
}

// ---- episodes

func aheadID(show int, n epNumber) int {
	if show <= 0 || show >= 2000 || n.Season > 99 || n.Number > 999 {
		return 0
	}
	return newEpisode + show*100_000 + n.Season*1000 + n.Number
}

func aheadOf(id int) (show int, n epNumber, ok bool) {
	if id -= newEpisode; id <= 0 || id >= newNumber-newEpisode {
		return 0, n, false
	}
	return id / 100_000, epNumber{id % 100_000 / 1000, id % 1000}, true
}

// grow adds the episodes that Sonarr would have by now, as it isn't there to do so.
func (h *shelf) grow() (*shelf, int) {
	n, added := *h, 0
	n.Titles, n.Episodes = maps.Clone(h.Titles), maps.Clone(h.Episodes)
	for id, ahead := range h.Foreseen {
		show, title := n.Episodes[id], fieldsOf(n.Titles[id])
		if show == nil || title == nil {
			continue
		}
		y := *show
		y.List, y.Mark = slices.Clone(show.List), 0 // read again when Sonarr is back
		own := map[epNumber]bool{}
		for _, raw := range show.List {
			var e shelfEpisode
			json.Unmarshal(raw, &e)
			own[epNumber{e.Season, e.Number}] = true
		}
		for k, f := range ahead {
			var at epNumber
			fmt.Sscanf(k, "%dx%d", &at.Season, &at.Number)
			nr := aheadID(id, at)
			if own[at] || nr == 0 {
				continue
			}
			on, seasons := follows(title, at.Season)
			title["seasons"] = seasons
			y.List = append(y.List, toRaw(map[string]any{"id": nr, "seriesId": id, "tvdbId": 0, "episodeFileId": 0, "seasonNumber": at.Season, "episodeNumber": at.Number, "title": f.Name,
				"airDate": f.Date.Format(time.DateOnly), "airDateUtc": f.Date.UTC().Format(time.RFC3339), "runtime": 0, "hasFile": false, "monitored": on, "unverifiedSceneNumbering": false}))
			added++
		}
		n.Episodes[id], n.Titles[id] = &y, toRaw(title)
	}
	return &n, added
}

// follows says whether a new episode is followed. A season that wasn't there yet comes along when new ones are followed.
func follows(title fields, season int) (bool, json.RawMessage) {
	var l []fields
	json.Unmarshal(title["seasons"], &l)
	on := string(title["monitorNewItems"]) != `"none"`
	if n := slices.IndexFunc(l, func(f fields) bool { return string(f["seasonNumber"]) == strconv.Itoa(season) }); n >= 0 {
		return string(l[n]["monitored"]) == "true", title["seasons"]
	}
	return on, toRaw(append(l, fields{"seasonNumber": toRaw(season), "monitored": toRaw(on)}))
}

// growWhileAway does that for the copy in use.
func (s *Server) growWhileAway() {
	s.library.mu.Lock()
	h := s.library.shelf["sonarr"]
	added := 0
	if h != nil {
		var n *shelf
		if n, added = h.grow(); added > 0 {
			s.library.shelf["sonarr"] = n
		}
	}
	s.library.mu.Unlock()
	if added > 0 {
		log.Printf("Sonarr doesn't answer, so Plundarr added %d new episodes itself", added)
		if err := s.library.save("sonarr"); err != nil {
			log.Print("error: can't save the copy of the lists: ", err)
		}
	}
}

// settle gives what was done for such episodes the numbers they have in Sonarr.
func (s *Server) settle(h *shelf) {
	is := func(id int) int {
		show, at, ok := aheadOf(id)
		if !ok || h.Episodes[show] == nil {
			return id
		}
		for _, raw := range h.Episodes[show].List {
			var e shelfEpisode
			if json.Unmarshal(raw, &e) == nil && e.Season == at.Season && e.Number == at.Number {
				return e.ID
			}
		}
		return id
	}
	needs := false
	s.store.Read(func(d *data) {
		ahead := func(id int) bool { _, _, ok := aheadOf(id); return ok }
		for _, x := range d.Sent {
			needs = needs || x.Engine == "sonarr" && (ahead(x.Episode) || slices.ContainsFunc(x.Group, ahead))
		}
		for _, x := range d.Events {
			needs = needs || x.SeriesID != 0 && ahead(x.EpisodeID)
		}
	})
	if !needs {
		return
	}
	s.store.Change(func(d *data) {
		for i, x := range d.Sent {
			if x.Engine == "sonarr" {
				x.Episode, x.Group = is(x.Episode), slices.Clone(x.Group)
				for k, id := range x.Group {
					x.Group[k] = is(id)
				}
				d.Sent[i] = x
			}
		}
		for i := range d.Events {
			if d.Events[i].SeriesID != 0 {
				d.Events[i].EpisodeID = is(d.Events[i].EpisodeID)
			}
		}
	})
}

var aheadNumber = regexp.MustCompile(`\b1[78]\d{8}\b`)

// realNumbers gives a waiting change the numbers that Sonarr has for episodes that were new to it.
func (s *Server) realNumbers(ctx context.Context, e *Engine, raw json.RawMessage) (json.RawMessage, error) {
	lists := map[int][]shelfEpisode{}
	var err error
	out := aheadNumber.ReplaceAllStringFunc(string(raw), func(was string) string {
		id, _ := strconv.Atoi(was)
		show, at, ok := aheadOf(id)
		if !ok || err != nil {
			return was
		}
		if lists[show] == nil {
			var l []shelfEpisode
			if err = s.arr(ctx, e, "GET", "episode?seriesId="+strconv.Itoa(show), nil, &l); err != nil {
				return was
			}
			lists[show] = l
		}
		for _, x := range lists[show] {
			if x.Season == at.Season && x.Number == at.Number {
				return strconv.Itoa(x.ID)
			}
		}
		return "0" // Sonarr doesn't have it, and passes over this
	})
	return json.RawMessage(out), err
}
