package main

import (
	"encoding/json"
	"log"
	"net/url"
	"path"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Radarr and Sonarr read every new file before they say that it is there. While the disk is still busy with what was just
// unpacked, that takes a whole season up to half a minute. Until then Plundarr, which put the files there, adds them to the
// answers itself.

const newKept = 2 * time.Minute // if they still don't know a file by then, something is wrong with it

type newFile struct {
	at       time.Time
	path     string
	size     int64
	title    int // the movie's or the show's id
	number   int
	episodes []int
	record   map[string]any
}

type register struct {
	mu   sync.Mutex
	list map[string][]*newFile
	last int
}

func (r *register) add(engine string, title, season int, p *placing, size int64) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.last++
	f := &newFile{at: time.Now(), path: p.to, size: size, title: title, number: ownEvents + r.last}
	f.record = map[string]any{"id": f.number, "path": p.to, "size": size, "dateAdded": f.at.UTC().Format(time.RFC3339), "sceneName": p.name,
		"releaseGroup": p.look.Group, "quality": p.look.Quality, "languages": p.look.Languages, "customFormats": p.look.Formats, "indexerFlags": 0, "qualityCutoffNotMet": false}
	if engine == "radarr" {
		f.record["movieId"], f.record["edition"], f.record["relativePath"] = title, p.look.Edition, path.Base(p.to)
	} else {
		f.record["seriesId"], f.record["seasonNumber"], f.record["releaseType"] = title, season, p.look.Kind
		f.record["relativePath"] = path.Base(path.Dir(p.to)) + "/" + path.Base(p.to)
		for _, ep := range p.look.Episodes {
			f.episodes = append(f.episodes, ep.ID)
		}
	}
	if r.list == nil {
		r.list = map[string][]*newFile{}
	}
	r.list[engine] = append(r.list[engine], f)
}

// known takes out a file that Radarr or Sonarr have by now, and says so when they see something else in it.
func (r *register) known(engine, at string, size int64) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.list[engine] = slices.DeleteFunc(r.list[engine], func(f *newFile) bool {
		if f.path == at && size != 0 && f.size != size {
			log.Printf("error: %s has %d bytes, not %d", path.Base(at), size, f.size)
		}
		return f.path == at
	})
}

func (r *register) of(engine string) []*newFile {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.list[engine] = slices.DeleteFunc(r.list[engine], func(f *newFile) bool { return time.Since(f.at) > newKept })
	return slices.Clone(r.list[engine])
}

// tells says whether new files can change the answer to a question.
func (r *register) tells(engine, what string) bool {
	base, _, _ := strings.Cut(what, "/")
	r.mu.Lock()
	defer r.mu.Unlock()
	return len(r.list[engine]) > 0 && slices.Contains([]string{"movie", "moviefile", "series", "episode", "episodefile"}, base)
}

// addTo adds the new files to an answer. An answer that isn't what it should be stays as it is.
func (r *register) addTo(engine, what string, q url.Values, body []byte) []byte {
	files := r.of(engine)
	base, id, _ := strings.Cut(what, "/")
	if len(files) == 0 {
		return body
	}
	if base == "moviefile" || base == "episodefile" {
		title, _ := strconv.Atoi(q.Get(map[string]string{"moviefile": "movieId", "episodefile": "seriesId"}[base]))
		var l []json.RawMessage
		if id != "" || title == 0 || json.Unmarshal(body, &l) != nil {
			return body
		}
		have := map[string]bool{}
		for _, raw := range l {
			var x struct{ Path string }
			json.Unmarshal(raw, &x)
			have[x.Path] = true
		}
		for _, f := range files {
			if f.title == title && !have[f.path] {
				raw, _ := json.Marshal(f.record)
				l = append(l, raw)
			}
		}
		if out, err := json.Marshal(l); err == nil {
			return out
		}
		return body
	}
	with := id != "" || strings.EqualFold(q.Get("includeEpisodeFile"), "true")
	one := func(raw json.RawMessage) json.RawMessage {
		var x struct{ ID int }
		if json.Unmarshal(raw, &x) != nil {
			return raw
		}
		var m map[string]json.RawMessage
		put := func(m map[string]json.RawMessage, key string, v any) { m[key], _ = json.Marshal(v) }
		for _, f := range files {
			if base == "episode" && !slices.Contains(f.episodes, x.ID) || base != "episode" && f.title != x.ID {
				continue
			}
			if m == nil && json.Unmarshal(raw, &m) != nil {
				return raw
			}
			switch base {
			case "movie":
				put(m, "hasFile", true)
				put(m, "movieFileId", f.number)
				put(m, "movieFile", f.record)
				put(m, "sizeOnDisk", f.size)
			case "episode":
				put(m, "hasFile", true)
				put(m, "episodeFileId", f.number)
				if with {
					put(m, "episodeFile", f.record)
				}
			case "series":
				count(m, f)
				var seasons []map[string]json.RawMessage
				if json.Unmarshal(m["seasons"], &seasons) == nil {
					for _, y := range seasons {
						if string(y["seasonNumber"]) == strconv.Itoa(f.record["seasonNumber"].(int)) {
							count(y, f)
						}
					}
					put(m, "seasons", seasons)
				}
			}
		}
		if m == nil {
			return raw
		}
		if out, err := json.Marshal(m); err == nil {
			return out
		}
		return raw
	}
	if id != "" {
		return one(body)
	}
	var l []json.RawMessage
	if json.Unmarshal(body, &l) != nil {
		return body
	}
	for n := range l {
		l[n] = one(l[n])
	}
	if out, err := json.Marshal(l); err == nil {
		return out
	}
	return body
}

// count adds a file to the numbers of a show or a season.
func count(m map[string]json.RawMessage, f *newFile) {
	var x map[string]json.RawMessage
	var have, total, all int
	var size int64
	if json.Unmarshal(m["statistics"], &x) != nil || x == nil {
		return
	}
	json.Unmarshal(x["episodeFileCount"], &have)
	json.Unmarshal(x["episodeCount"], &total)
	json.Unmarshal(x["totalEpisodeCount"], &all)
	json.Unmarshal(x["sizeOnDisk"], &size)
	have = min(have+len(f.episodes), max(all, have))
	total = max(total, have) // an episode that isn't monitored only counts once it is there
	x["episodeFileCount"], _ = json.Marshal(have)
	x["episodeCount"], _ = json.Marshal(total)
	x["sizeOnDisk"], _ = json.Marshal(size + f.size)
	if total > 0 {
		x["percentOfEpisodes"], _ = json.Marshal(100 * float64(have) / float64(total))
	}
	m["statistics"], _ = json.Marshal(x)
}
