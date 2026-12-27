package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// A picture as the website asks Radarr or Sonarr for it: 401/poster-250.jpg.
var pictureName = regexp.MustCompile(`^(\d+)/([a-z]+)(?:-(\d+))?\.(?:jpg|png)$`)

// Where pictures may come from. The copy names the address, so nothing else is ever asked for.
var pictureHosts = map[string]bool{"image.tmdb.org": true, "artworks.thetvdb.com": true, "static.tvmaze.com": true}

// pictureFrom gives the addresses of a title's picture at about the size that was asked for, the best one first.
func pictureFrom(raw json.RawMessage, kind, size string) []string {
	var t struct {
		Images []struct {
			Kind string `json:"coverType"`
			From string `json:"remoteUrl"`
		} `json:"images"`
	}
	if json.Unmarshal(raw, &t) != nil {
		return nil
	}
	for _, i := range t.Images {
		u, err := url.Parse(i.From)
		if !strings.EqualFold(i.Kind, kind) || err != nil || u.Scheme != "https" || !pictureHosts[u.Host] {
			continue
		}
		whole := u.String()
		n, _ := strconv.Atoi(size)
		if n == 0 {
			return []string{whole}
		}
		if u.Host == "image.tmdb.org" {
			wide := "w342"
			switch {
			case kind == "fanart" && n > 200, kind == "poster" && n > 500:
				wide = "w780"
			case kind == "poster" && n > 250:
				wide = "w500"
			case kind == "fanart":
				wide = "w300"
			}
			return []string{strings.Replace(whole, "/t/p/original/", "/t/p/"+wide+"/", 1)}
		}
		if at := strings.LastIndexByte(whole, '.'); u.Host == "artworks.thetvdb.com" && strings.Contains(u.Path, "/v4/") && at > 0 {
			return []string{whole[:at] + "_t" + whole[at:], whole}
		}
		return []string{whole}
	}
	return nil
}

// pictureIn gives the name of the picture an address asks for, or nothing.
func pictureIn(e *Engine, p string) string {
	low := strings.ToLower(p)
	for _, start := range []string{"/" + e.ID + "/mediacover/", "/" + e.ID + "/api/" + e.API + "/mediacover/"} {
		if name, ok := strings.CutPrefix(low, start); ok {
			return name
		}
	}
	return ""
}

// picture shows a title's poster or background from where Radarr or Sonarr got it, while that one doesn't answer.
func (s *Server) picture(e *Engine, name string, w http.ResponseWriter) bool {
	m, h := pictureName.FindStringSubmatch(strings.ToLower(name)), s.library.of(e.ID)
	if m == nil || h == nil {
		return false
	}
	h = s.soons.onto(e.ID, h)
	id, _ := strconv.Atoi(m[1])
	c, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	for _, from := range pictureFrom(h.Titles[id], m[2], m[3]) {
		b, kind := s.fetchPicture(c, from)
		if b == nil {
			continue
		}
		w.Header().Set("Content-Type", kind)
		w.Header().Set("Content-Length", strconv.Itoa(len(b)))
		w.Header().Set("Cache-Control", "private, max-age=86400")
		_, _ = io.Copy(w, bytes.NewReader(b))
		return true
	}
	return false
}

func (s *Server) fetchPicture(c context.Context, from string) ([]byte, string) {
	r, err := http.NewRequestWithContext(c, http.MethodGet, from, nil)
	if err != nil {
		return nil, ""
	}
	a, err := s.pictures.Do(r)
	if err != nil {
		return nil, ""
	}
	defer a.Body.Close()
	kind := a.Header.Get("Content-Type")
	if a.StatusCode != http.StatusOK || kind != "image/jpeg" && kind != "image/png" && kind != "image/webp" {
		return nil, ""
	}
	b, err := io.ReadAll(io.LimitReader(a.Body, 8<<20+1))
	if err != nil || len(b) > 8<<20 {
		return nil, ""
	}
	return b, kind
}
