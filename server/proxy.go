package main

import (
	"bytes"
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
// host settings hold the real API key, so they stay private.
func arrAllowed(e *Engine, p string) bool {
	low := strings.ToLower(p)
	if strings.HasPrefix(low, "/mediacover/") || strings.HasPrefix(low, "/signalr/") || low == "/ping" {
		return true
	}
	rest, ok := strings.CutPrefix(low, "/api/"+e.API+"/")
	if !ok {
		return false
	}
	for _, private := range []string{"config/host", "system/backup", "filesystem", "log/file"} {
		if rest == private || strings.HasPrefix(rest, private+"/") {
			return false
		}
	}
	return true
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

func dropCookie(h http.Header, name string) {
	req := http.Request{Header: http.Header{"Cookie": h["Cookie"]}}
	all := req.Cookies()
	h.Del("Cookie")
	req.Header = h
	for _, c := range all {
		if c.Name != name {
			req.AddCookie(c)
		}
	}
}

// proxyFor passes requests under /<id>/ to the server with the prefix removed.
func proxyFor(e *Engine) (http.Handler, error) {
	target, err := url.Parse(e.URL)
	if err != nil {
		return nil, err
	}
	prefix := "/" + e.ID
	return &httputil.ReverseProxy{
		Transport:     transport,
		FlushInterval: -1, // video and live updates must not wait in a buffer
		Rewrite: func(p *httputil.ProxyRequest) {
			p.Out.URL.Path = strings.TrimPrefix(p.In.URL.Path, prefix)
			p.Out.URL.RawPath = strings.TrimPrefix(p.In.URL.RawPath, prefix)
			// The plain picture path wants a browser sign-in; the same picture under the API takes the key.
			if e.API != "" && strings.HasPrefix(strings.ToLower(p.Out.URL.Path), "/mediacover/") {
				p.Out.URL.Path, p.Out.URL.RawPath = "/api/"+e.API+"/mediacover/"+p.Out.URL.Path[len("/mediacover/"):], ""
			}
			p.SetURL(target)
			p.SetXForwarded()
			dropCookie(p.Out.Header, cookieName)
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
			if loc := strings.TrimPrefix(r.Header.Get("Location"), e.URL); strings.HasPrefix(loc, "/") && !strings.HasPrefix(loc, "//") {
				r.Header.Set("Location", prefix+loc)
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
			http.Error(w, e.Name+" didn't answer.", http.StatusBadGateway)
		},
	}, nil
}
