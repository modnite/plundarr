package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"
)

// about is what jellyfin-watch may know of the Jellyfin that runs here, to tell whether a fix matters to it. Plundarr asks Jellyfin, so
// jellyfin-watch needs no key. It holds counts and names of programs only: no titles, files, people, addresses or messages from the log.
type about struct {
	At       time.Time       `json:"at"`
	Version  string          `json:"version"`
	Accounts map[string]int  `json:"accounts"` // all, admins, limited, remote
	Apps     map[string]int  `json:"apps"`     // seen in the last 90 days, with how many devices
	Plugins  []string        `json:"plugins"`
	Kinds    map[string]int  `json:"kinds"` // what the libraries hold: movies, tvshows, music, mixed...
	Has      map[string]int  `json:"has"`   // playlists, collections, tuners, trickplay...
	On       map[string]bool `json:"on"`    // settings
	Hardware string          `json:"hardware"`
	Files    int             `json:"files"`
	Formats  map[string]int  `json:"formats"`  // "video hevc", "audio eac3", "subtitle ass", "range DOVI", "container mkv" with how many files
	Converts map[string]int  `json:"converts"` // what ffmpeg was asked to do in the last two weeks, with how many times
	Errors   []logged        `json:"errors"`   // of the last week
	Missing  []string        `json:"missing"`  // what couldn't be asked
}

type logged struct {
	Kind  string   `json:"kind"`  // the type of the error
	Place []string `json:"place"` // Jellyfin's own code that it went through, the innermost first
	Times int      `json:"times"`
	Last  string   `json:"last"`
}

var (
	logHead  = regexp.MustCompile(`^\[(\d{4}-\d\d-\d\d) [^\]]*\] \[(\w+)\] \[\d+\] ([\w.]+):`)
	logKind  = regexp.MustCompile(`^(?: ---> )?((?:[A-Z]\w*\.)*[A-Z]\w*(?:Exception|Error))\b`)
	logPlace = regexp.MustCompile("^   at ((?:Emby|Jellyfin|MediaBrowser)\\.[\\w.<>`+\\[\\],]+)\\(")
	logAsync = regexp.MustCompile(`<(\w+)>[\w|]*`)
	ffWord   = regexp.MustCompile(`(?:[^\s"]|"[^"]*")+`)
)

// tidyPlace makes "A.B.<Do>d__5.MoveNext" into "A.B.Do".
func tidyPlace(s string) string {
	s = strings.TrimSuffix(strings.ReplaceAll(s, "+", "."), ".MoveNext")
	if i := strings.IndexAny(s, "[`"); i > 0 {
		s = s[:i]
	}
	return logAsync.ReplaceAllString(s, "$1")
}

// readErrors takes the errors out of Jellyfin's log: which type, and where in its code. The messages stay behind, since they name files.
func readErrors(r io.Reader, into map[string]*logged) {
	b := bufio.NewScanner(r)
	b.Buffer(make([]byte, 64<<10), 4<<20)
	day, from, on := "", "", false
	var kind string
	var place []string
	end := func() {
		if on && (len(place) > 0 || from != "") {
			if len(place) == 0 {
				place = []string{from}
			}
			key := kind + " " + strings.Join(place, " ")
			if len(place) > 12 {
				place = place[:12]
			}
			if into[key] == nil {
				into[key] = &logged{Kind: kind, Place: place}
			}
			into[key].Times++
			into[key].Last = max(into[key].Last, day)
		}
		on, kind, place = false, "", nil
	}
	for b.Scan() {
		l := b.Text()
		if m := logHead.FindStringSubmatch(l); m != nil {
			end()
			day, from, on = m[1], "", m[2] == "ERR" || m[2] == "FTL"
			if strings.HasPrefix(m[3], "Emby.") || strings.HasPrefix(m[3], "Jellyfin.") || strings.HasPrefix(m[3], "MediaBrowser.") {
				from = m[3]
			}
		} else if !on {
			continue
		} else if m := logKind.FindStringSubmatch(l); m != nil {
			kind = m[1][strings.LastIndex(m[1], ".")+1:]
		} else if m := logPlace.FindStringSubmatch(l); m != nil {
			if p := tidyPlace(m[1]); len(place) == 0 || place[len(place)-1] != p {
				place = append(place, p)
			}
		}
	}
	end()
}

// readConversion takes from ffmpeg's log what was done, without the name of the file.
func readConversion(name string, r io.Reader, into map[string]int) {
	b := bufio.NewReader(io.LimitReader(r, 1<<20))
	for {
		l, err := b.ReadString('\n')
		if strings.Contains(l, " -i ") && !strings.HasPrefix(l, "{") {
			w := ffWord.FindAllString(l, -1)
			said := map[string]bool{strings.ToLower(strings.SplitN(strings.TrimPrefix(name, "FFmpeg."), "-", 2)[0]): true}
			for i, x := range w[:len(w)-1] {
				next := strings.Trim(w[i+1], `"`)
				switch {
				case strings.HasPrefix(x, "-codec:v"), strings.HasPrefix(x, "-c:v"):
					said["video to "+next] = true
				case strings.HasPrefix(x, "-codec:a"), strings.HasPrefix(x, "-c:a"):
					said["audio to "+next] = true
				case x == "-hwaccel":
					said["hardware "+next] = true
				case x == "-f":
					said["as "+next] = true
				case x == "-ss":
					said["from the middle"] = true
				case x == "-vf", x == "-filter_complex":
					for _, f := range []string{"tonemap", "subtitles", "overlay", "scale", "yadif", "bwdif"} {
						if strings.Contains(next, f) {
							said["filter "+f] = true
						}
					}
				}
			}
			for k := range said {
				into[k]++
			}
			return
		}
		if err != nil {
			return
		}
	}
}

func (s *Server) jellyfinLog(ctx context.Context, x *Session, name string, read func(io.Reader)) error {
	e := s.engine("jellyfin")
	q, err := http.NewRequestWithContext(ctx, "GET", e.Addr()+"/System/Logs/Log?name="+url.QueryEscape(name), nil)
	if err != nil {
		return err
	}
	q.Header.Set("Authorization", jellyfinAuth(x))
	r, err := s.slow.Do(q)
	if err != nil {
		return errors.New("Jellyfin didn't answer")
	}
	defer r.Body.Close()
	if r.StatusCode != 200 {
		return fmt.Errorf("Jellyfin answered %d", r.StatusCode)
	}
	read(io.LimitReader(r.Body, 64<<20))
	return nil
}

// jellyfinAbout asks Jellyfin everything. What fails is named in Missing, so that not knowing is never taken for no.
func (s *Server) jellyfinAbout(ctx context.Context, x *Session, now time.Time) (*about, error) {
	a := &about{At: now, Accounts: map[string]int{}, Apps: map[string]int{}, Plugins: []string{}, Kinds: map[string]int{}, Has: map[string]int{}, On: map[string]bool{}, Formats: map[string]int{}, Converts: map[string]int{}, Errors: []logged{}, Missing: []string{}}
	var info struct{ Version string }
	if err := s.jelly(ctx, x, "GET", "/System/Info", nil, &info); err != nil {
		return nil, err
	}
	a.Version = info.Version
	ask := func(what, p string, out any, then func()) {
		if err := s.jelly(ctx, x, "GET", p, nil, out); err != nil {
			a.Missing = append(a.Missing, what)
			return
		}
		then()
	}
	var people []struct {
		Policy struct {
			IsAdministrator, IsDisabled, EnableAllFolders, EnableRemoteAccess bool
			MaxParentalRating                                                 *int
			BlockUnratedItems, BlockedTags, AllowedTags, AccessSchedules      []any
			EnableLiveTvAccess                                                bool
		}
	}
	ask("accounts", "/Users", &people, func() {
		for _, u := range people {
			if p := u.Policy; !p.IsDisabled {
				a.Accounts["all"]++
				if p.IsAdministrator {
					a.Accounts["admins"]++
				} else if !p.EnableAllFolders || p.MaxParentalRating != nil || len(p.BlockUnratedItems)+len(p.BlockedTags)+len(p.AllowedTags)+len(p.AccessSchedules) > 0 {
					a.Accounts["limited"]++
				}
				if p.EnableRemoteAccess {
					a.Accounts["remote"]++
				}
			}
		}
	})
	var devices struct {
		Items []struct {
			AppName          string
			DateLastActivity time.Time
		}
	}
	ask("apps", "/Devices", &devices, func() {
		for _, d := range devices.Items {
			if d.AppName != "" && now.Sub(d.DateLastActivity) < 90*24*time.Hour {
				a.Apps[d.AppName]++
			}
		}
	})
	var plugins []struct{ Name, Status string }
	ask("plugins", "/Plugins", &plugins, func() {
		for _, p := range plugins {
			if p.Status == "" || p.Status == "Active" || p.Status == "Restart" {
				a.Plugins = append(a.Plugins, p.Name)
			}
		}
		sort.Strings(a.Plugins)
	})
	var folders []struct {
		CollectionType string
		LibraryOptions map[string]any
	}
	ask("libraries", "/Library/VirtualFolders", &folders, func() {
		for _, f := range folders {
			if f.CollectionType == "" {
				f.CollectionType = "mixed"
			}
			a.Kinds[f.CollectionType]++
			for k, v := range f.LibraryOptions {
				if on, ok := v.(bool); ok {
					a.On["library "+k] = a.On["library "+k] || on
				}
				if l, ok := v.([]any); ok && k == "MetadataSavers" {
					a.On["library "+k] = a.On["library "+k] || len(l) > 0
				}
			}
		}
	})
	settings := func(what, p string) map[string]any {
		var c map[string]any
		ask(what, p, &c, func() {
			for k, v := range c {
				if on, ok := v.(bool); ok {
					a.On[k] = on
				}
			}
		})
		return c
	}
	settings("settings", "/System/Configuration")
	if network := settings("network settings", "/System/Configuration/network"); network != nil {
		l, _ := network["KnownProxies"].([]any)
		a.Has["proxies"] = len(l)
	}
	a.Hardware, _ = settings("conversion settings", "/System/Configuration/encoding")["HardwareAccelerationType"].(string)
	var tv struct {
		TunerHosts, ListingProviders []any
	}
	ask("tuners", "/System/Configuration/livetv", &tv, func() { a.Has["tuners"] = len(tv.TunerHosts) })
	for what, kind := range map[string]string{"playlists": "Playlist", "collections": "BoxSet", "songs": "Audio", "books": "Book,AudioBook", "photos": "Photo"} {
		var n struct{ TotalRecordCount int }
		ask(what, "/Items?Recursive=true&Limit=0&EnableTotalRecordCount=true&IncludeItemTypes="+kind, &n, func() { a.Has[what] = n.TotalRecordCount })
	}
	if err := s.jellyfinFormats(ctx, x, a); err != nil {
		a.Files, a.Formats, a.Missing = 0, map[string]int{}, append(a.Missing, "formats")
	} else if _, err := os.Stat(arrivingDir()); err == nil {
		// They come and go with every download that is watched before it is finished. There may be none just now.
		a.Formats["container strm"] = max(a.Formats["container strm"], 1)
	}
	var logs []struct {
		Name         string
		DateModified time.Time
	}
	ask("log", "/System/Logs", &logs, func() {
		found, ff := map[string]*logged{}, 0
		sort.Slice(logs, func(i, j int) bool { return logs[i].DateModified.After(logs[j].DateModified) })
		for _, l := range logs {
			var err error
			age := now.Sub(l.DateModified)
			switch {
			case strings.HasPrefix(l.Name, "log_") && age < 7*24*time.Hour:
				err = s.jellyfinLog(ctx, x, l.Name, func(r io.Reader) { readErrors(r, found) })
			case strings.HasPrefix(l.Name, "FFmpeg.") && age < 14*24*time.Hour && ff < 100:
				ff++
				err = s.jellyfinLog(ctx, x, l.Name, func(r io.Reader) { readConversion(l.Name, r, a.Converts) })
			}
			if err != nil {
				a.Missing = append(a.Missing, "log")
				break
			}
		}
		for _, e := range found {
			a.Errors = append(a.Errors, *e)
		}
		sort.Slice(a.Errors, func(i, j int) bool {
			x, y := a.Errors[i], a.Errors[j]
			return x.Times > y.Times || x.Times == y.Times && strings.Join(x.Place, " ") < strings.Join(y.Place, " ")
		})
		a.Errors = a.Errors[:min(len(a.Errors), 300)]
	})
	return a, nil
}

func (s *Server) jellyfinFormats(ctx context.Context, x *Session, a *about) error {
	for start := 0; ; start += 200 {
		var page struct {
			TotalRecordCount int
			Items            []struct {
				Container, Path string
				MediaStreams    []struct {
					Type, Codec, VideoRangeType string
					IsExternal, IsInterlaced    bool
					BitDepth                    int
				}
			}
		}
		if err := s.jelly(ctx, x, "GET", fmt.Sprintf("/Items?Recursive=true&IncludeItemTypes=Movie,Episode,Video&Fields=MediaStreams,Path&EnableImages=false&EnableUserData=false&SortBy=DateCreated&StartIndex=%d&Limit=200", start), nil, &page); err != nil {
			return err
		}
		for _, i := range page.Items {
			a.Files++
			has := map[string]bool{}
			for _, c := range strings.Split(i.Container, ",") {
				has["container "+strings.ToLower(c)] = c != ""
			}
			has["container strm"] = strings.HasSuffix(strings.ToLower(i.Path), ".strm")
			for _, m := range i.MediaStreams {
				t := strings.ToLower(m.Type)
				has[t+" "+strings.ToLower(m.Codec)] = m.Codec != ""
				if t == "video" {
					has["range "+m.VideoRangeType] = m.VideoRangeType != "" && m.VideoRangeType != "Unknown"
					has["video interlaced"] = has["video interlaced"] || m.IsInterlaced
					has["video 10 bit"] = has["video 10 bit"] || m.BitDepth > 8
				}
				if t == "subtitle" {
					has["subtitle external"] = has["subtitle external"] || m.IsExternal
				}
			}
			for k, yes := range has {
				if yes {
					a.Formats[k]++
				}
			}
		}
		if len(page.Items) == 0 || start+200 >= page.TotalRecordCount {
			return nil
		}
		// There is no hurry, and someone may be watching.
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(500 * time.Millisecond):
		}
	}
}

// anyoneWatching says whether Jellyfin is playing anything.
func (s *Server) anyoneWatching(ctx context.Context, x *Session) bool {
	var l []struct{ NowPlayingItem *struct{} }
	if s.jelly(ctx, x, "GET", "/Sessions", nil, &l) != nil {
		return true
	}
	for _, p := range l {
		if p.NowPlayingItem != nil {
			return true
		}
	}
	return false
}

// aboutLoop writes notices/jellyfin.json once a day, for as long as the folder notices is there. It waits while someone is watching, for
// two days at most.
func (s *Server) aboutLoop(ctx context.Context) {
	file := filepath.Join(filepath.Dir(s.store.path), "notices", "jellyfin.json")
	began := time.Now()
	for wait := time.Minute; ; wait = 20 * time.Minute {
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
		if _, err := os.Stat(filepath.Dir(file)); err != nil {
			continue
		}
		var old about
		if raw, err := os.ReadFile(file); err == nil {
			json.Unmarshal(raw, &old)
		}
		if old.At.IsZero() {
			old.At = began // the first time is no reason to be in the way either
		}
		x, age := s.jellyKey(), time.Since(old.At)
		if x.Token == "" || age < 24*time.Hour && old.Version != "" || age < 72*time.Hour && s.anyoneWatching(ctx, x) {
			continue
		}
		a, err := s.jellyfinAbout(ctx, x, time.Now().UTC())
		if err != nil {
			log.Print("warning: can't look at Jellyfin for jellyfin-watch: ", err)
			continue
		}
		raw, _ := json.MarshalIndent(a, "", " ")
		if err = os.WriteFile(file+".new", raw, 0o644); err == nil {
			err = os.Rename(file+".new", file)
		}
		if err != nil {
			log.Print("error: can't write what jellyfin-watch needs: ", err)
		}
	}
}
