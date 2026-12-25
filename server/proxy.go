package main

import (
	"bytes"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"net/http/httputil"
	"net/url"
	"path"
	"strconv"
	"strings"
	"time"
)

var transport = &http.Transport{
	MaxIdleConns:          100,
	MaxIdleConnsPerHost:   32,
	IdleConnTimeout:       90 * time.Second,
	ResponseHeaderTimeout: 4 * time.Minute, // a release search asks every indexer and can take minutes
}

// arrAllowed says which paths of Radarr, Sonarr and Prowlarr are reachable. Their own web pages, backups and
// host settings hold the real API key, so they stay private. Looking through folders is for the settings page only.
func arrAllowed(e *Engine, p string, admin bool) bool {
	low := strings.ToLower(p)
	if strings.HasPrefix(low, "/mediacover/") || strings.HasPrefix(low, "/signalr/") || low == "/ping" {
		return true
	}
	rest, ok := strings.CutPrefix(low, "/api/"+e.API+"/")
	if !ok {
		return false
	}
	if admin && rest == "filesystem" {
		return true
	}
	for _, private := range []string{"config/host", "system/backup", "filesystem", "log/file"} {
		if rest == private || strings.HasPrefix(rest, private+"/") {
			return false
		}
	}
	return true
}

// What someone who isn't an administrator may read and, with the "add" role, start.
var (
	readable = []string{"movie", "series", "episode", "episodefile", "moviefile", "queue", "calendar", "qualityprofile", "rootfolder",
		"collection", "tag", "mediacover", "credit", "system/status", "alttitle", "languageprofile", "command"}
	searches = []string{"MoviesSearch", "SeriesSearch", "SeasonSearch", "EpisodeSearch", "RefreshMonitoredDownloads"}
)

func roleAllows(role string, e *Engine, r *http.Request, p string) bool {
	if role == RoleAdmin {
		return true
	}
	if e.ID != "radarr" && e.ID != "sonarr" {
		return false
	}
	low := strings.ToLower(p)
	if strings.HasPrefix(low, "/mediacover/") || low == "/ping" {
		return r.Method == http.MethodGet
	}
	rest := strings.TrimRight(strings.TrimPrefix(low, "/api/"+e.API+"/"), "/")
	if r.Method == http.MethodGet || r.Method == http.MethodHead {
		for _, x := range readable {
			if rest == x || strings.HasPrefix(rest, x+"/") {
				return true
			}
		}
		return false
	}
	if role != RoleAdd || r.Method != http.MethodPost {
		return false
	}
	if rest == "movie" || rest == "series" {
		return true
	}
	if rest != "command" {
		return false
	}
	raw, err := io.ReadAll(io.LimitReader(r.Body, 1<<16))
	if err != nil {
		return false
	}
	r.Body = io.NopCloser(bytes.NewReader(raw))
	var in struct{ Name string }
	json.Unmarshal(raw, &in)
	for _, x := range searches {
		if in.Name == x {
			return true
		}
	}
	return false
}

// keyFrom reads the device key wherever the apps put it.
func keyFrom(r *http.Request) string {
	if k := r.Header.Get("X-Api-Key"); k != "" {
		return k
	}
	for name, v := range r.URL.Query() {
		if strings.EqualFold(name, "apikey") || strings.EqualFold(name, "access_token") {
			return v[0]
		}
	}
	return strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
}

// ownJellyfinKey says whether a request already carries a Jellyfin sign-in, as every app's does.
func ownJellyfinKey(r *http.Request) bool {
	for _, h := range []string{"Authorization", "X-Emby-Authorization"} {
		if strings.Contains(r.Header.Get(h), "Token=") {
			return true
		}
	}
	if r.Header.Get("X-Emby-Token") != "" || r.Header.Get("X-MediaBrowser-Token") != "" {
		return true
	}
	for name := range r.URL.Query() {
		if strings.EqualFold(name, "apikey") || strings.EqualFold(name, "api_key") {
			return true
		}
	}
	return false
}

func jellyfinAuth(x *Session) string {
	clean := func(s string) string {
		return strings.Map(func(c rune) rune {
			if c == '"' || c == ',' || c < 32 || c > 126 {
				return -1
			}
			return c
		}, s)
	}
	h := `MediaBrowser Client="Plundarr", Device="` + clean(x.Agent) + `", DeviceId="` + clean(x.DeviceID) + `", Version="` + clean(version) + `"`
	if x.Token != "" {
		h += `, Token="` + clean(x.Token) + `"`
	}
	return h
}

func dropCookie(h http.Header, names ...string) {
	req := http.Request{Header: http.Header{"Cookie": h["Cookie"]}}
	all := req.Cookies()
	h.Del("Cookie")
	req.Header = h
next:
	for _, c := range all {
		for _, n := range names {
			if c.Name == n {
				continue next
			}
		}
		req.AddCookie(c)
	}
}

// proxyFor passes requests under /<id>/ to the server with the prefix removed. The address is looked up each time, so it can change.
func proxyFor(e *Engine) http.Handler {
	prefix := "/" + e.ID
	return &httputil.ReverseProxy{
		Transport:     transport,
		FlushInterval: -1, // video and live updates must not wait in a buffer
		Rewrite: func(p *httputil.ProxyRequest) {
			target, err := url.Parse(e.Addr())
			if err != nil {
				target = &url.URL{}
			}
			p.Out.URL.Path = strings.TrimPrefix(p.In.URL.Path, prefix)
			p.Out.URL.RawPath = strings.TrimPrefix(p.In.URL.RawPath, prefix)
			// The plain picture path wants a browser sign-in; the same picture under the API takes the key.
			if e.API != "" && strings.HasPrefix(strings.ToLower(p.Out.URL.Path), "/mediacover/") {
				p.Out.URL.Path, p.Out.URL.RawPath = "/api/"+e.API+"/mediacover/"+p.Out.URL.Path[len("/mediacover/"):], ""
			}
			p.SetURL(target)
			p.SetXForwarded()
			dropCookie(p.Out.Header, cookieName, setupCookie)
			if e.API == "" {
				return
			}
			q := p.Out.URL.Query()
			signalr := strings.HasPrefix(strings.ToLower(p.In.URL.Path), prefix+"/signalr/")
			for name := range q {
				if strings.EqualFold(name, "apikey") || strings.EqualFold(name, "access_token") {
					q.Del(name)
				}
			}
			if signalr {
				q.Set("access_token", e.APIKey())
			}
			p.Out.URL.RawQuery = q.Encode()
			p.Out.Header.Del("Authorization")
			p.Out.Header.Del("X-Api-Key")
			if p.In.Method != http.MethodOptions {
				p.Out.Header.Set("X-Api-Key", e.APIKey())
			}
			p.Out.Header.Del("Accept-Encoding") // bodies are edited below
		},
		ModifyResponse: func(r *http.Response) error {
			if loc := strings.TrimPrefix(r.Header.Get("Location"), e.Addr()); strings.HasPrefix(loc, "/") && !strings.HasPrefix(loc, "//") {
				r.Header.Set("Location", prefix+loc)
			}
			if e.API != "" && r.StatusCode == 200 && strings.HasPrefix(r.Header.Get("Content-Type"), "image/") {
				r.Header.Set("Cache-Control", "private, max-age=604800")
			}
			if e.API == "" || !strings.HasPrefix(r.Header.Get("Content-Type"), "application/json") {
				return nil
			}
			// Picture addresses are returned from the root; the apps expect them to carry the server's path.
			body, err := io.ReadAll(r.Body)
			r.Body.Close()
			if err != nil {
				return err
			}
			body = bytes.ReplaceAll(body, []byte(`"/MediaCover/`), []byte(`"`+prefix+`/MediaCover/`))
			r.Body = io.NopCloser(bytes.NewReader(body))
			r.ContentLength = int64(len(body))
			r.Header.Set("Content-Length", strconv.Itoa(len(body)))
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			if r.Context().Err() == nil {
				log.Printf("%s %s: %v", e.Name, path.Clean(r.URL.Path), err)
			}
			if spare, ok := r.Context().Value(spareKey{}).(func(http.ResponseWriter) bool); ok && spare(w) {
				return
			}
			fail(w, http.StatusBadGateway, e.Name+" didn't answer.")
		},
	}
}
