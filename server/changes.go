package main

import (
	"bytes"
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
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Plundarr knows what a change to a title, an episode, a profile or a tag does. While Radarr and Sonarr are there they make
// the change, and Plundarr checks that it would have come to the same. When one doesn't answer, Plundarr makes the change in
// its copy of the lists and has it made there too as soon as that one is back.

// change is something an app asked of Radarr or Sonarr.
type change struct {
	At     time.Time       `json:"at"`
	Engine string          `json:"engine"`
	Method string          `json:"method"`
	What   string          `json:"what"` // such as movie/12
	Query  string          `json:"query,omitempty"`
	Body   json.RawMessage `json:"body,omitempty"`
	New    int             `json:"new,omitempty"` // the number of something new until Radarr or Sonarr gives it one
}

const newNumber = 1_900_000_000

// settings are the lists that aren't titles, by how Radarr and Sonarr call one of them.
func (h *shelf) settings(kind string) *json.RawMessage {
	switch kind {
	case "qualityprofile":
		return &h.Profiles
	case "tag":
		return &h.Tags
	case "customformat":
		return &h.Formats
	case "rootfolder":
		return &h.Roots
	}
	if h.Also[kind] != nil && (slices.Contains(alsoLists, kind) || strings.HasPrefix(kind, "config/")) {
		raw := h.Also[kind]
		return &raw
	}
	return nil
}

// put changes a setting that isn't one of the shelf's own fields.
func (h *shelf) put(kind string, raw json.RawMessage) {
	if h.Also[kind] != nil {
		h.Also = maps.Clone(h.Also)
		h.Also[kind] = raw
	}
}

// configOf leaves out the number that settings without a list have as well.
func configOf(what string) string {
	l := strings.Split(what, "/")
	return strings.Join(l[:min(2, len(l))], "/")
}

func (c *change) kind() (kind, id string) {
	if strings.HasPrefix(c.What, "config/") {
		return configOf(c.What), ""
	}
	kind, id, _ = strings.Cut(c.What, "/")
	return kind, id
}

type fields = map[string]json.RawMessage

var errNotOurs = errors.New("not a change Plundarr knows")

// changes are those that Radarr or Sonarr still has to hear of.
type changes struct {
	mu      sync.Mutex
	telling sync.Mutex
	path    string
	list    []change
	count   map[string]int // of the changes that came in, by engine
}

// another says that a change came in, and how many there were.
func (l *changes) another(engine string) int {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.count == nil {
		l.count = map[string]int{}
	}
	l.count[engine]++
	return l.count[engine]
}

// crossed says whether others came in since, so that a difference can be theirs.
func (l *changes) crossed(engine string, n int) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.count[engine] != n
}

const uncheckable = "changes too close together to check"

func newChanges(dir string) *changes {
	l := &changes{path: filepath.Join(dir, "changes.json")}
	if raw, err := os.ReadFile(l.path); err == nil && json.Unmarshal(raw, &l.list) != nil {
		log.Print("error: the changes that wait for Radarr or Sonarr can't be read")
	}
	return l
}

func (l *changes) of(engine string) []change {
	l.mu.Lock()
	defer l.mu.Unlock()
	return slices.DeleteFunc(slices.Clone(l.list), func(c change) bool { return c.Engine != engine })
}

func (l *changes) set(next []change) error {
	raw, err := json.Marshal(next)
	if err == nil {
		if err = os.WriteFile(l.path+".tmp", raw, 0o600); err == nil {
			err = os.Rename(l.path+".tmp", l.path)
		}
	}
	if err == nil {
		l.list = next
	}
	return err
}

func (l *changes) add(c change) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.set(append(slices.Clone(l.list), c))
}

// took removes the oldest one of an engine. What it made has another number now, also in the changes after it.
func (l *changes) took(engine string, was, is int) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	n := slices.IndexFunc(l.list, func(c change) bool { return c.Engine == engine })
	if n < 0 {
		return nil
	}
	next := slices.Delete(slices.Clone(l.list), n, n+1)
	if is != 0 {
		for i, c := range next {
			if c.Engine == engine {
				next[i].What = strings.ReplaceAll(c.What, strconv.Itoa(was), strconv.Itoa(is))
				next[i].Body = bytes.ReplaceAll(c.Body, []byte(strconv.Itoa(was)), []byte(strconv.Itoa(is)))
			}
		}
	}
	return l.set(next)
}

func toRaw(v any) json.RawMessage { raw, _ := json.Marshal(v); return raw }

func fieldsOf(raw json.RawMessage) fields {
	var f fields
	json.Unmarshal(raw, &f)
	return f
}

// known says whether a request is a change Plundarr can make itself.
func (c *change) known() bool {
	kind, id, _ := strings.Cut(c.What, "/")
	_, err := strconv.Atoi(id)
	one := err == nil
	put, del := c.Method == http.MethodPut, c.Method == http.MethodDelete
	titles := map[string]string{"radarr": "movie", "sonarr": "series"}[c.Engine]
	switch kind {
	case "downloadclient", "indexer", "importlist", "notification", "releaseprofile", "remotepathmapping", "autotagging", "metadata":
		return (one || id == "bulk") && (put || del) || id == "" && c.Method == http.MethodPost
	case "collection":
		return c.Engine == "radarr" && one && put
	case "qualitydefinition":
		return put && (one || id == "update")
	case "delayprofile":
		return put && one
	case "config":
		return put && slices.Contains(alsoKept, configOf(c.What))
	case map[string]string{"radarr": "exclusions", "sonarr": "importlistexclusion"}[c.Engine]:
		return one && del || id == "" && c.Method == http.MethodPost
	case titles:
		return (one || id == "editor") && (put || del)
	case "episode":
		return c.Engine == "sonarr" && put && (one || id == "monitor")
	case "qualityprofile", "tag", "customformat", "rootfolder":
		return one && (put && kind != "rootfolder" || del) || id == "" && c.Method == http.MethodPost
	case map[string]string{"radarr": "moviefile", "sonarr": "episodefile"}[c.Engine]:
		return del && (one || id == "bulk") || put && (one || id == "editor" || id == "bulk")
	}
	return false
}

// apply makes a change in a copy of the lists. The answer is what Radarr or Sonarr would say. The shelf itself stays as it is,
// because others may be reading it.
func (h *shelf) apply(c change) (*shelf, any, error) {
	if !c.known() && c.Method != takeIn {
		return nil, nil, errNotOurs
	}
	n := *h
	n.Titles = maps.Clone(h.Titles)
	if h.Episodes != nil {
		n.Episodes = maps.Clone(h.Episodes)
	}
	if c.Method == takeIn {
		var t taken
		if err := json.Unmarshal(c.Body, &t); err != nil {
			return nil, nil, err
		}
		return &n, map[string]any{}, n.takeFiles(&t)
	}
	kind, id := c.kind()
	nr, _ := strconv.Atoi(id)
	body := fieldsOf(c.Body)
	if id == "update" {
		return n.sizes(kind, c.Body)
	}
	if c.Method == http.MethodPut && (kind == "moviefile" || kind == "episodefile") {
		return n.refile(c)
	}
	if c.Method == http.MethodPut && body == nil {
		return nil, nil, errors.New("it can't be read")
	}
	switch kind {
	case "movie", "series":
		ids := []int{nr}
		if id == "editor" {
			ids = nil
			json.Unmarshal(body[map[string]string{"movie": "movieIds", "series": "seriesIds"}[kind]], &ids)
		}
		var done []json.RawMessage
		for _, i := range ids {
			old := fieldsOf(n.Titles[i])
			if old == nil {
				return nil, nil, &statusError{code: http.StatusNotFound}
			}
			if c.Method == http.MethodDelete {
				delete(n.Titles, i)
				delete(n.Episodes, i)
				continue
			}
			if id == "editor" {
				edit(old, body)
			} else if err := n.replace(i, old, body); err != nil {
				return nil, nil, err
			}
			n.Titles[i] = toRaw(old)
			done = append(done, n.Titles[i])
		}
		if c.Method == http.MethodDelete {
			return &n, map[string]any{}, nil
		}
		if id != "editor" {
			return &n, done[0], nil
		}
		return &n, done, nil
	case "episode":
		ids := []int{nr}
		if id == "monitor" {
			ids = nil
			json.Unmarshal(body["episodeIds"], &ids)
		}
		done := n.follow(func(e *shelfItem) bool { return slices.Contains(ids, e.ID) }, string(body["monitored"]) == "true")
		if len(done) == 0 {
			return nil, nil, &statusError{code: http.StatusNotFound}
		}
		if id != "monitor" {
			return &n, done[0], nil
		}
		return &n, done, nil
	}
	if kind == "moviefile" || kind == "episodefile" {
		if len(n.fileless(h.files(c))) == 0 {
			return nil, nil, &statusError{code: http.StatusNotFound}
		}
		return &n, map[string]any{}, nil
	}
	list := n.settings(kind)
	if list == nil {
		return nil, nil, errNotOurs
	}
	defer func() {
		if id != "bulk" {
			n.put(kind, *list)
		}
	}()
	if strings.HasPrefix(kind, "config/") {
		*list = toRaw(over(fieldsOf(*list), body))
		return &n, *list, nil
	}
	var l []json.RawMessage
	json.Unmarshal(*list, &l)
	if id == "bulk" {
		return n.bulk(kind, l, c.Method == http.MethodDelete, body)
	}
	if slices.Contains(secretLists, kind) {
		body = fieldsOf(hide(toRaw(body)))
	}
	if c.Method == http.MethodPost {
		if body == nil || string(toRaw(body)) == "null" {
			return nil, nil, errors.New("it can't be read")
		}
		same := map[string]string{"tag": "label", "rootfolder": "path"}[kind]
		for _, raw := range l {
			if same != "" && strings.EqualFold(string(fieldsOf(raw)[same]), string(body[same])) {
				return &n, raw, nil
			}
		}
		body["id"] = toRaw(c.New)
		*list = toRaw(append(slices.Clone(l), toRaw(body)))
		if kind == "customformat" {
			n.scoring(func(items []fields) []fields {
				return append([]fields{{"format": body["id"], "name": body["name"], "score": toRaw(0)}}, items...)
			})
		}
		return &n, toRaw(body), nil
	}
	at := slices.IndexFunc(l, func(raw json.RawMessage) bool {
		var x struct{ ID int }
		return json.Unmarshal(raw, &x) == nil && x.ID == nr
	})
	if at < 0 {
		return nil, nil, &statusError{code: http.StatusNotFound}
	}
	if c.Method == http.MethodDelete {
		if kind == "customformat" {
			n.scoring(func(items []fields) []fields {
				return slices.DeleteFunc(items, func(f fields) bool { return string(f["format"]) == strconv.Itoa(nr) })
			})
		}
		for _, raw := range n.Titles {
			var x struct {
				Profile int   `json:"qualityProfileId"`
				Tags    []int `json:"tags"`
			}
			if json.Unmarshal(raw, &x) == nil && (kind == "qualityprofile" && x.Profile == nr || kind == "tag" && slices.Contains(x.Tags, nr)) {
				return nil, nil, errors.New("it is in use")
			}
		}
		*list = toRaw(slices.Delete(slices.Clone(l), at, at+1))
		return &n, map[string]any{}, nil
	}
	if body["id"] = toRaw(nr); slices.Contains(alsoLists, kind) {
		body = over(fieldsOf(l[at]), body)
	}
	l = slices.Clone(l)
	l[at] = toRaw(body)
	*list = toRaw(l)
	return &n, l[at], nil
}

// bulk changes several settings of a kind at once, or removes them.
func (h *shelf) bulk(kind string, l []json.RawMessage, remove bool, body fields) (*shelf, any, error) {
	var ids []int
	json.Unmarshal(body["ids"], &ids)
	next, done := []json.RawMessage{}, []json.RawMessage{}
	for _, raw := range l {
		var x struct{ ID int }
		if json.Unmarshal(raw, &x) == nil && slices.Contains(ids, x.ID) {
			if remove {
				continue
			}
			f := fieldsOf(raw)
			for k, v := range body {
				if string(v) != "null" && !slices.Contains([]string{"ids", "id", "tags", "applyTags"}, k) {
					f[k] = v
				}
			}
			edit(f, fields{"tags": body["tags"], "applyTags": body["applyTags"]})
			raw = toRaw(f)
			done = append(done, raw)
		}
		next = append(next, raw)
	}
	h.put(kind, toRaw(next))
	if remove {
		return h, map[string]any{}, nil
	}
	return h, done, nil
}

// over gives what something is after a change that may not name everything.
func over(old, now fields) fields {
	out := maps.Clone(old)
	maps.Copy(out, now)
	return out
}

// sizes changes several quality sizes at once.
func (h *shelf) sizes(kind string, body json.RawMessage) (*shelf, any, error) {
	var now, l []fields
	list := h.settings(kind)
	if list == nil {
		return nil, nil, errNotOurs
	}
	if err := json.Unmarshal(body, &now); err != nil {
		return nil, nil, err
	}
	json.Unmarshal(*list, &l)
	for i, old := range l {
		for _, x := range now {
			if sameJSON(old["id"], x["id"]) {
				l[i] = over(old, x)
			}
		}
	}
	h.put(kind, toRaw(l))
	return h, l, nil
}

// What someone can choose for a title. The rest is about the title itself, and an app may have an older version of that.
var chosen = []string{"monitored", "qualityProfileId", "minimumAvailability", "path", "tags", "seasonFolder", "seriesType", "monitorNewItems", "seasons"}

// replace is a change of one title. Following a season or not does the same with its episodes, but only when it wasn't so yet.
func (h *shelf) replace(id int, old, body fields) error {
	type season struct {
		Number int  `json:"seasonNumber"`
		On     bool `json:"monitored"`
	}
	var was, is []season
	json.Unmarshal(old["seasons"], &was)
	json.Unmarshal(body["seasons"], &is)
	for _, k := range chosen {
		if v, ok := body[k]; ok && k != "seasons" {
			old[k] = v
		}
	}
	if old["folderName"] != nil && body["path"] != nil {
		old["folderName"] = body["path"]
	}
	if body["seasons"] == nil {
		return nil
	}
	var all []fields
	if json.Unmarshal(old["seasons"], &all) != nil {
		return errors.New("its seasons can't be read")
	}
	for i, w := range was {
		for _, n := range is {
			if n.Number == w.Number && n.On != w.On {
				all[i]["monitored"] = toRaw(n.On)
				h.follow(func(e *shelfItem) bool { return e.Series == id && e.Season == n.Number }, n.On)
			}
		}
	}
	old["seasons"] = toRaw(all)
	return nil
}

// edit is a change of several titles at once.
func edit(old, body fields) {
	for _, k := range []string{"monitored", "qualityProfileId", "minimumAvailability", "seasonFolder", "seriesType", "monitorNewItems"} {
		if v := body[k]; v != nil && string(v) != "null" {
			old[k] = v
		}
	}
	var root, at string
	json.Unmarshal(body["rootFolderPath"], &root)
	json.Unmarshal(old["path"], &at)
	if root = strings.TrimRight(root, "/"); root != "" && at != "" && path.Dir(at) != root {
		old["path"] = toRaw(root + "/" + path.Base(at))
		if old["folderName"] != nil {
			old["folderName"] = old["path"]
		}
		if old["rootFolderPath"] != nil {
			old["rootFolderPath"] = body["rootFolderPath"]
		}
	}
	if body["tags"] == nil || string(body["tags"]) == "null" {
		return
	}
	var tags, given []int
	var how string
	json.Unmarshal(old["tags"], &tags)
	json.Unmarshal(body["tags"], &given)
	json.Unmarshal(body["applyTags"], &how)
	switch how {
	case "remove":
		tags = slices.DeleteFunc(tags, func(t int) bool { return slices.Contains(given, t) })
	case "replace":
		tags = given
	default:
		tags = append(tags, given...)
	}
	slices.Sort(tags)
	if tags = slices.Compact(tags); tags == nil {
		tags = []int{}
	}
	old["tags"] = toRaw(tags)
}

// follow turns following on or off for episodes, and gives them back.
func (h *shelf) follow(which func(*shelfItem) bool, on bool) (done []json.RawMessage) {
	for id, show := range h.Episodes {
		var list []json.RawMessage
		for i, raw := range show.List {
			var e shelfItem
			if json.Unmarshal(raw, &e) != nil || !which(&e) {
				continue
			}
			if list == nil {
				list = slices.Clone(show.List)
			}
			f := fieldsOf(raw)
			f["monitored"] = toRaw(on)
			list[i] = toRaw(f)
			done = append(done, list[i])
		}
		if list != nil {
			x := *show
			x.List, x.Mark = list, 0 // read again next time
			h.Episodes[id] = &x
		}
	}
	return done
}

// scoring changes in every profile which formats it has points for.
func (h *shelf) scoring(change func([]fields) []fields) {
	var l []fields
	json.Unmarshal(h.Profiles, &l)
	for _, p := range l {
		var items []fields
		json.Unmarshal(p["formatItems"], &items)
		p["formatItems"] = toRaw(change(items))
	}
	h.Profiles = toRaw(l)
}

// files are the numbers of the files a change removes.
func (h *shelf) files(c change) (ids []int) {
	kind, id, _ := strings.Cut(c.What, "/")
	if nr, err := strconv.Atoi(id); err == nil {
		return []int{nr}
	}
	var l []struct{ ID int }
	if json.Unmarshal(c.Body, &l) == nil {
		for _, x := range l {
			ids = append(ids, x.ID)
		}
		return ids
	}
	json.Unmarshal(fieldsOf(c.Body)[map[string]string{"moviefile": "movieFileIds", "episodefile": "episodeFileIds"}[kind]], &ids)
	return ids
}

// fileless takes files off the titles that have them, and says which titles those are.
func (h *shelf) fileless(files []int) (ids []int) {
	if h.Episodes == nil {
		for id, raw := range h.Titles {
			var m struct {
				File struct{ ID int } `json:"movieFile"`
			}
			if json.Unmarshal(raw, &m) != nil || m.File.ID == 0 || !slices.Contains(files, m.File.ID) {
				continue
			}
			f := fieldsOf(raw)
			delete(f, "movieFile")
			f["hasFile"], f["movieFileId"], f["sizeOnDisk"] = toRaw(false), toRaw(0), toRaw(0)
			h.Titles[id] = toRaw(f)
			ids = append(ids, id)
		}
		return ids
	}
	for id, show := range h.Episodes {
		var list []json.RawMessage
		count, size, sized := map[int]int{}, map[int]int{}, map[int]bool{}
		for i, raw := range show.List {
			var e struct {
				Season int `json:"seasonNumber"`
				FileID int `json:"episodeFileId"`
				File   struct {
					Size int `json:"size"`
				} `json:"episodeFile"`
			}
			if json.Unmarshal(raw, &e) != nil || e.FileID == 0 || !slices.Contains(files, e.FileID) {
				continue
			}
			if list == nil {
				list = slices.Clone(show.List)
			}
			f := fieldsOf(raw)
			delete(f, "episodeFile")
			f["hasFile"], f["episodeFileId"] = toRaw(false), toRaw(0)
			list[i] = toRaw(f)
			if sized[e.FileID] { // one file with two episodes
				e.File.Size = 0
			}
			sized[e.FileID] = true
			count[e.Season]--
			size[e.Season] -= e.File.Size
		}
		if list == nil {
			continue
		}
		x := *show
		x.List, x.Mark = list, 0 // read again next time
		h.Episodes[id] = &x
		h.Titles[id] = recount(h.Titles[id], count, size)
		ids = append(ids, id)
	}
	return ids
}

// refile changes what is said about files. It is only called on a shelf of one's own.
func (h *shelf) refile(c change) (*shelf, any, error) {
	_, id, _ := strings.Cut(c.What, "/")
	now := map[int]fields{}
	var l []fields
	if json.Unmarshal(c.Body, &l) == nil {
		for _, f := range l {
			n, _ := strconv.Atoi(string(f["id"]))
			now[n] = f
		}
	} else {
		for _, n := range h.files(c) {
			now[n] = fieldsOf(c.Body)
		}
	}
	done := map[int]json.RawMessage{}
	in := func(raw json.RawMessage, key string) json.RawMessage {
		all := fieldsOf(raw)
		f := fieldsOf(all[key])
		n, _ := strconv.Atoi(string(f["id"]))
		if n == 0 || now[n] == nil {
			return nil
		}
		for _, k := range []string{"quality", "languages", "releaseGroup", "sceneName", "edition", "indexerFlags", "releaseType"} {
			if v := now[n][k]; v != nil && string(v) != "null" {
				f[k] = v
			}
		}
		delete(f, "customFormats") // they are worked out again
		delete(f, "customFormatScore")
		all[key], done[n] = toRaw(f), toRaw(f)
		return toRaw(all)
	}
	for id, raw := range h.Titles {
		if x := in(raw, "movieFile"); x != nil {
			h.Titles[id] = x
		}
	}
	for id, show := range h.Episodes {
		var list []json.RawMessage
		for i, raw := range show.List {
			if x := in(raw, "episodeFile"); x != nil {
				if list == nil {
					list = slices.Clone(show.List)
				}
				list[i] = x
			}
		}
		if list != nil {
			x := *show
			x.List, x.Mark = list, 0
			h.Episodes[id] = &x
		}
	}
	if len(done) == 0 {
		return nil, nil, &statusError{code: http.StatusNotFound}
	}
	if n, err := strconv.Atoi(id); err == nil {
		return h, done[n], nil
	}
	out := []json.RawMessage{}
	for _, n := range slices.Sorted(maps.Keys(done)) {
		out = append(out, done[n])
	}
	return h, out, nil
}

// touched are the titles a change is about.
func (h *shelf) touched(c change) (ids []int) {
	kind, id, _ := strings.Cut(c.What, "/")
	body := fieldsOf(c.Body)
	nr, err := strconv.Atoi(id)
	switch kind {
	case "movie", "series":
		if err == nil {
			return []int{nr}
		}
		json.Unmarshal(body[map[string]string{"movie": "movieIds", "series": "seriesIds"}[kind]], &ids)
	case "moviefile", "episodefile":
		n := *h
		n.Titles, n.Episodes = maps.Clone(h.Titles), maps.Clone(h.Episodes)
		return n.fileless(h.files(c))
	case "episode":
		eps := []int{nr}
		if err != nil {
			json.Unmarshal(body["episodeIds"], &eps)
		}
		for show, x := range h.Episodes {
			for _, raw := range x.List {
				var e shelfItem
				if json.Unmarshal(raw, &e) == nil && slices.Contains(eps, e.ID) {
					ids = append(ids, show)
					break
				}
			}
		}
	}
	return ids
}

// unlike says in what the choices for a title differ between two copies.
func unlike(a, b *shelf, id int) []string {
	x, y := fieldsOf(a.Titles[id]), fieldsOf(b.Titles[id])
	if (x == nil) != (y == nil) {
		return []string{"whether it is there"}
	}
	var out []string
	for _, k := range chosen {
		if k == "seasons" {
			on := func(raw json.RawMessage) string {
				var l []struct {
					N  int  `json:"seasonNumber"`
					On bool `json:"monitored"`
				}
				json.Unmarshal(raw, &l)
				return fmt.Sprint(l)
			}
			if on(x[k]) != on(y[k]) {
				out = append(out, k)
			}
		} else if !sameJSON(x[k], y[k]) {
			out = append(out, k)
		}
	}
	has := func(raw json.RawMessage) (f struct{ HasFile bool }) { json.Unmarshal(raw, &f); return }
	if has(a.Titles[id]) != has(b.Titles[id]) {
		out = append(out, "its file")
	}
	on := func(h *shelf) map[int][2]bool {
		m := map[int][2]bool{}
		if h.Episodes[id] != nil {
			for _, raw := range h.Episodes[id].List {
				var e shelfItem
				if json.Unmarshal(raw, &e) == nil {
					m[e.ID] = [2]bool{e.On, e.Have}
				}
			}
		}
		return m
	}
	if !maps.Equal(on(a), on(b)) {
		out = append(out, "episodes")
	}
	return out
}

func sameJSON(a, b json.RawMessage) bool {
	var x, y any
	json.Unmarshal(a, &x)
	json.Unmarshal(b, &y)
	return bytes.Equal(toRaw(x), toRaw(y))
}

// keepChange makes a change in the copy because Radarr or Sonarr didn't answer. It says what to tell the app.
func (s *Server) keepChange(e *Engine, c change) (any, error) {
	l := s.library
	answer, err := func() (any, error) {
		l.mu.Lock()
		defer l.mu.Unlock()
		h := l.shelf[e.ID]
		if h == nil {
			return nil, errNotOurs
		}
		if c.Method == http.MethodPost {
			c.New = newNumber + int(time.Now().UnixMilli()%200_000_000)
		}
		next, answer, err := h.apply(c)
		if err == nil {
			err = s.changes.add(c)
		}
		if err == nil {
			l.shelf[e.ID] = next
		}
		return answer, err
	}()
	if err != nil {
		return nil, err
	}
	if err := l.save(e.ID); err != nil {
		log.Print("error: can't save the copy of the lists: ", err)
	}
	log.Printf("%s doesn't answer, so Plundarr keeps a change for it: %s %s", e.Name, c.Method, c.What)
	return answer, nil
}

// tellChanges has the changes made that Radarr or Sonarr missed, oldest first.
func (s *Server) tellChanges(ctx context.Context, e *Engine) error {
	s.changes.telling.Lock()
	defer s.changes.telling.Unlock()
	if len(s.changes.of(e.ID)) == 0 {
		return nil
	}
	err := s.tellMore(ctx, e)
	s.library.mu.Lock() // the copy has numbers that only Plundarr gave out
	if h := s.library.shelf[e.ID]; h != nil {
		n := *h
		n.RootsAt = time.Time{}
		s.library.shelf[e.ID] = &n
	}
	s.library.mu.Unlock()
	return err
}

func (s *Server) tellMore(ctx context.Context, e *Engine) error {
	for _, c := range s.changes.of(e.ID) {
		if c.Method == takeIn {
			var t taken
			if json.Unmarshal(c.Body, &t) == nil {
				if err := s.tellTaken(ctx, e, &t); err != nil && codeOf(err) == 0 && s.gone(ctx, e, err) {
					return fmt.Errorf("can't tell it of a file yet: %w", err)
				} else if err != nil {
					log.Printf("error: %s hasn't taken in %s: %v", e.Name, t.Sent.Title, err)
					s.ledger.left(e.ID, leftSave, t.Sent.Title, "it came while "+e.Name+" was away: "+err.Error())
				} else {
					log.Printf("%s knows of %s now, which came while it was away", e.Name, t.Sent.Title)
					s.checkTaken(ctx, e, &t)
				}
			}
			if err := s.changes.took(e.ID, 0, 0); err != nil {
				return err
			}
			continue
		}
		if e.ID == "sonarr" {
			var err error
			if c.Body, err = s.realNumbers(ctx, e, c.Body); err != nil {
				return err
			}
			if kind, id, _ := strings.Cut(c.What, "/"); kind == "episode" {
				raw, err := s.realNumbers(ctx, e, json.RawMessage(id))
				if err != nil {
					return err
				}
				c.What = kind + "/" + string(raw)
			}
		}
		body := any(c.Body)
		if len(c.Body) == 0 {
			body = nil
		}
		p := c.What
		if kind, _ := c.kind(); slices.Contains(secretLists, kind) && c.Method != http.MethodDelete && !strings.Contains(c.Query, "forceSave") {
			c.Query = strings.Trim(c.Query+"&forceSave=true", "&") // it was told to be saved already
		}
		if c.Query != "" {
			p += "?" + c.Query
		}
		if kind, id, _ := strings.Cut(c.What, "/"); c.Method == http.MethodPut && id != "editor" && (kind == "movie" || kind == "series") {
			// What the app sent is as old as the change; only what someone chose is taken from it.
			var now json.RawMessage
			err := s.arr(ctx, e, "GET", c.What, nil, &now)
			if err == nil {
				f, b := fieldsOf(now), fieldsOf(c.Body)
				one := shelf{}
				one.replace(0, f, b)
				body = f
			} else if codeOf(err) != http.StatusNotFound {
				return err
			}
		}
		var made struct{ ID int }
		var out any
		if c.New != 0 {
			out = &made
		}
		if err := s.arr(ctx, e, c.Method, p, body, out); err != nil {
			if n := codeOf(err); n < 400 || n >= 500 || n == http.StatusUnauthorized {
				return fmt.Errorf("can't make a change it missed yet: %w", err)
			}
			if c.Method != http.MethodDelete || codeOf(err) != http.StatusNotFound {
				log.Printf("error: %s refuses a change it missed, %s %s: %v", e.Name, c.Method, c.What, err)
				s.ledger.left(e.ID, leftSetting, c.Method+" "+c.What, "refused: "+err.Error())
			}
		} else {
			log.Printf("%s made a change it missed: %s %s", e.Name, c.Method, c.What)
		}
		if err := s.changes.took(e.ID, c.New, made.ID); err != nil {
			return err
		}
		if made.ID != 0 { // what follows may be about it
			return s.tellMore(ctx, e)
		}
	}
	return nil
}

// checkChange looks whether Plundarr would have come to the same as Radarr or Sonarr.
func (s *Server) checkChange(e *Engine, c change, before *shelf, nth int) {
	if before == nil {
		return
	}
	ids := before.touched(c)
	mine, _, err := before.apply(c)
	kind, _ := c.kind()
	if errors.Is(err, errNotOurs) {
		return
	}
	if before.settings(kind) != nil {
		s.checkSetting(e, c, kind, mine, err, nth)
		return
	}
	if len(ids) == 0 {
		return
	}
	what := func(id int) string {
		var t struct{ Title string }
		json.Unmarshal(before.Titles[id], &t)
		return t.Title
	}
	if err != nil {
		s.ledger.left(e.ID, leftSetting, what(ids[0]), "Plundarr: "+err.Error())
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	differ := map[int][]string{}
	for try := range 2 { // Sonarr sometimes says it's done a little before it shows
		time.Sleep(changeSettles + time.Duration(try)*5*changeSettles)
		for _, id := range ids {
			if err := s.copyOne(ctx, e, id, true); codeOf(err) == http.StatusNotFound {
				s.library.forget(e.ID, id)
			} else if err != nil {
				return // it says nothing about the change
			}
		}
		clear(differ)
		now := s.library.of(e.ID)
		for _, id := range ids {
			if d := unlike(mine, now, id); len(d) > 0 {
				differ[id] = d
			}
		}
		if len(differ) == 0 {
			break
		}
	}
	for _, id := range ids {
		if d := differ[id]; len(d) > 0 && s.changes.crossed(e.ID, nth) {
			s.ledger.own(e.ID, uncheckable)
		} else if len(d) > 0 {
			log.Printf("%s made something else of a change to %s than Plundarr: %s", e.Name, what(id), strings.Join(d, ", "))
			s.ledger.left(e.ID, leftSetting, what(id), c.Method+" "+c.What+": other "+strings.Join(d, ", "))
		} else {
			s.ledger.own(e.ID, "changes checked")
		}
	}
}

// checkSetting does so for profiles, formats, tags and folders, and renews those in the copy.
func (s *Server) checkSetting(e *Engine, c change, kind string, mine *shelf, wrong error, nth int) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	time.Sleep(changeSettles)
	fresh := map[string]json.RawMessage{kind: nil}
	if kind == "customformat" {
		fresh["qualityprofile"] = nil
	}
	for k := range fresh {
		var raw json.RawMessage
		if s.arr(ctx, e, "GET", k, nil, &raw) != nil {
			return
		}
		if slices.Contains(secretLists, k) {
			raw = hide(raw)
		}
		fresh[k] = raw
	}
	why := ""
	if wrong != nil {
		why = "Plundarr: " + wrong.Error()
	}
	l := s.library
	l.mu.Lock()
	n := *l.shelf[e.ID]
	for k, raw := range fresh {
		if wrong == nil && !alike(*mine.settings(k), raw) {
			why = "other " + k
		}
		if p := n.settings(k); p != nil {
			*p = raw
		}
		n.put(k, raw)
	}
	l.shelf[e.ID] = &n
	l.mu.Unlock()
	if why == "" {
		s.ledger.own(e.ID, "changes checked")
		return
	}
	if s.changes.crossed(e.ID, nth) {
		s.ledger.own(e.ID, uncheckable)
		return
	}
	log.Printf("%s made something else of %s %s than Plundarr: %s", e.Name, c.Method, c.What, why)
	s.ledger.left(e.ID, leftSetting, c.Method+" "+c.What, why)
}

// alike compares two lists of settings by what they are called, whatever number a new one has. The space on a disk changes by itself.
func alike(a, b json.RawMessage) bool {
	list := func(raw json.RawMessage) []string {
		var l []fields
		if json.Unmarshal(raw, &l) != nil {
			l = []fields{fieldsOf(raw)}
		}
		out := []string{}
		for _, f := range l {
			delete(f, "id")
			delete(f, "freeSpace")
			delete(f, "unmappedFolders")
			delete(f, "accessible")
			delete(f, "totalSpace")
			delete(f, "missingMovies")
			delete(f, "presets")
			delete(f, "message")
			var own []fields
			if json.Unmarshal(f["fields"], &own) == nil && own != nil { // only what they are set to
				set := map[string]json.RawMessage{}
				for _, x := range own {
					var name string
					json.Unmarshal(x["name"], &name)
					if v := string(x["value"]); v != "" && v != "null" && v != `""` && v != "[]" {
						set[name] = x["value"]
					}
				}
				f["fields"] = toRaw(set)
			}
			var items []fields
			if json.Unmarshal(f["formatItems"], &items) == nil && items != nil {
				for _, i := range items {
					delete(i, "format")
				}
				slices.SortFunc(items, func(a, b fields) int { return bytes.Compare(a["name"], b["name"]) })
				f["formatItems"] = toRaw(items)
			}
			var v any
			json.Unmarshal(toRaw(f), &v)
			out = append(out, string(toRaw(v)))
		}
		slices.Sort(out)
		return out
	}
	return slices.Equal(list(a), list(b))
}

var changeSettles = 2 * time.Second

func (l *library) forget(engine string, id int) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if h := l.shelf[engine]; h != nil && h.Titles[id] != nil {
		n := *h
		n.Titles, n.Episodes = maps.Clone(h.Titles), maps.Clone(h.Episodes)
		delete(n.Titles, id)
		delete(n.Episodes, id)
		l.shelf[engine] = &n
	}
}

// changing passes a change on, and sees to the copy.
func (s *Server) changing(e *Engine, c change, next http.Handler, w http.ResponseWriter, r *http.Request) {
	if kind, id, _ := strings.Cut(c.What, "/"); c.Method == http.MethodDelete && (kind == "movie" || kind == "series") {
		if nr, _ := strconv.Atoi(id); nr >= soonTitle && nr < soonEpisode { // it was never handed over
			for _, x := range s.soons.of(e.ID) {
				if x.id() == nr {
					s.soons.change(&x, false)
				}
			}
			reply(w, http.StatusOK, map[string]any{})
			return
		}
	}
	if len(s.changes.of(e.ID)) > 0 { // the older ones first, or they would undo this one
		ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
		err := s.tellChanges(ctx, e)
		if err == nil {
			err = s.copyLibrary(ctx, e)
		}
		cancel()
		if err != nil {
			if answer, err := s.keepChange(e, c); err == nil {
				reply(w, c.done(), answer)
				return
			}
		}
	}
	nth := s.changes.another(e.ID)
	before := s.library.of(e.ID)
	asked, kept := r.Context(), false
	r = r.WithContext(context.WithValue(asked, spareKey{}, func(w http.ResponseWriter) bool {
		if asked.Err() != nil {
			return false // whoever asked is gone
		}
		answer, err := s.keepChange(e, c)
		if err != nil {
			if !errors.Is(err, errNotOurs) {
				log.Printf("error: can't keep a change for %s: %v", e.Name, err)
			}
			return false
		}
		kept = true
		reply(w, c.done(), answer)
		return true
	}))
	k := &codeKeeper{ResponseWriter: w, code: http.StatusOK}
	next.ServeHTTP(k, r)
	if !kept && k.code < 300 {
		go s.checkChange(e, c, before, nth)
	}
}

// done is how they say that a change was made.
func (c *change) done() int {
	switch c.Method {
	case http.MethodPut:
		return http.StatusAccepted
	case http.MethodPost:
		return http.StatusCreated
	}
	return http.StatusOK
}

type codeKeeper struct {
	http.ResponseWriter
	code int
}

func (k *codeKeeper) WriteHeader(code int) { k.code = code; k.ResponseWriter.WriteHeader(code) }

func queryOf(u *url.URL) string {
	q := u.Query()
	q.Del("apikey")
	return q.Encode()
}
