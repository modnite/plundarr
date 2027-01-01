package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"embed"
	"encoding/hex"
	"encoding/json"
	"io/fs"
	"log"
	"mime"
	"net/http"
	"os"
	"path"
	"strings"
	"sync"
	"time"
)

//go:embed web
var embedded embed.FS

// The page only runs its own files, one of them WebAssembly (libass, for styled subtitles). Pictures may come from TMDB and TheTVDB, and the Cast button needs Google's script.
const policy = "default-src 'self'; script-src 'self' 'wasm-unsafe-eval' https://www.gstatic.com; style-src 'self' 'unsafe-inline'; img-src 'self' https: data: blob:; " +
	"media-src 'self' blob:; worker-src 'self' blob:; connect-src 'self' ws: wss:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"

type webFile struct {
	raw, zip  []byte
	kind, tag string
}

func loadWeb(files fs.FS) map[string]webFile {
	out := map[string]webFile{}
	fs.WalkDir(files, ".", func(p string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return err
		}
		raw, err := fs.ReadFile(files, p)
		if err != nil {
			return err
		}
		sum := sha256.Sum256(raw)
		f := webFile{raw: raw, kind: mime.TypeByExtension(path.Ext(p)), tag: `"` + hex.EncodeToString(sum[:8]) + `"`}
		switch path.Ext(p) {
		case ".js":
			f.kind = "text/javascript; charset=utf-8"
		case ".css":
			f.kind = "text/css; charset=utf-8"
		case ".html":
			f.kind = "text/html; charset=utf-8"
		case ".woff2":
			f.kind = "font/woff2"
		case ".png":
			f.kind = "image/png"
		case ".svg":
			f.kind = "image/svg+xml"
		case ".wasm":
			f.kind = "application/wasm"
		case ".webmanifest":
			f.kind = "application/manifest+json"
		}
		if strings.HasPrefix(f.kind, "text/") || f.kind == "image/svg+xml" || f.kind == "application/wasm" {
			var b bytes.Buffer
			z, _ := gzip.NewWriterLevel(&b, gzip.BestCompression)
			z.Write(raw)
			z.Close()
			f.zip = b.Bytes()
		}
		out["/"+p] = f
		return nil
	})
	return out
}

// webFiles serves the app. PLUNDARR_WEB points at a folder on disk instead, for working on it.
func webFiles() http.Handler {
	inside, _ := fs.Sub(embedded, "web")
	files := loadWeb(inside)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		list := files
		if dir := os.Getenv("PLUNDARR_WEB"); dir != "" {
			list = loadWeb(os.DirFS(dir))
		}
		p := r.URL.Path
		if p == "/" {
			p = "/index.html"
		}
		f, found := list[p]
		if !found {
			http.NotFound(w, r)
			return
		}
		h := w.Header()
		h.Set("Content-Type", f.kind)
		h.Set("ETag", f.tag)
		h.Set("Cache-Control", "no-cache")
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("Vary", "Accept-Encoding")
		if p == "/index.html" {
			own := policy
			if a := filmAddress(); a != "" { // the player is sent on to it
				own = strings.NewReplacer("media-src 'self'", "media-src 'self' "+a, "connect-src 'self'", "connect-src 'self' "+a).Replace(own)
			}
			h.Set("Content-Security-Policy", own)
			h.Set("X-Frame-Options", "DENY")
		}
		if r.Header.Get("If-None-Match") == f.tag {
			w.WriteHeader(http.StatusNotModified)
			return
		}
		if f.zip != nil && strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
			h.Set("Content-Encoding", "gzip")
			w.Write(f.zip)
			return
		}
		w.Write(f.raw)
	})
}

// ---- Plundarr's own log, kept in memory for the Logs page

type logLine struct {
	Time    time.Time `json:"time"`
	Level   string    `json:"level"`
	Message string    `json:"message"`
}

type logBook struct {
	mu   sync.Mutex
	list []logLine
}

var logs logBook

func (b *logBook) Write(p []byte) (int, error) {
	os.Stderr.Write(append([]byte(time.Now().Format("2006/01/02 15:04:05 ")), p...))
	text, level := strings.TrimSpace(string(p)), "info"
	for _, word := range []string{"error:", "warning:"} {
		if rest, found := strings.CutPrefix(text, word+" "); found {
			text, level = rest, strings.TrimSuffix(word, ":")
		}
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	b.list = append(b.list, logLine{time.Now().UTC(), level, text})
	if len(b.list) > 500 {
		b.list = b.list[len(b.list)-500:]
	}
	return len(p), nil
}

func (b *logBook) Lines() []logLine {
	b.mu.Lock()
	defer b.mu.Unlock()
	return append([]logLine{}, b.list...)
}

func init() {
	log.SetFlags(0)
	log.SetOutput(&logs)
}

// ---- newer versions of Plundarr and Jellyfin (the other servers report their own)

type latest struct {
	mu   sync.Mutex
	at   time.Time
	seen map[string]string
}

var newest latest

func (s *Server) updates(w http.ResponseWriter, r *http.Request, _ *Session) {
	newest.mu.Lock()
	defer newest.mu.Unlock()
	if time.Since(newest.at) > 6*time.Hour || r.URL.Query().Get("fresh") != "" && time.Since(newest.at) > time.Minute {
		newest.at, newest.seen = time.Now(), map[string]string{}
		ctx, stop := context.WithTimeout(r.Context(), 10*time.Second)
		defer stop()
		for id, u := range map[string]string{"plundarr": "https://api.github.com/repos/modnite/plundarr/releases?per_page=30", "jellyfin": "https://api.github.com/repos/jellyfin/jellyfin/releases?per_page=10"} {
			req, _ := http.NewRequestWithContext(ctx, "GET", u, nil)
			res, err := s.client.Do(req)
			if err != nil {
				continue
			}
			var list []struct {
				Tag        string `json:"tag_name"`
				Prerelease bool   `json:"prerelease"`
			}
			json.NewDecoder(res.Body).Decode(&list)
			res.Body.Close()
			for _, x := range list {
				tag := x.Tag
				if id == "plundarr" {
					var server bool
					if tag, server = strings.CutPrefix(tag, "server-"); !server {
						continue
					}
				}
				if !x.Prerelease {
					newest.seen[id] = strings.TrimPrefix(tag, "v")
					break
				}
			}
		}
	}
	reply(w, 200, newest.seen)
}
