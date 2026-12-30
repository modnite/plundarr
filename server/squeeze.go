package main

import (
	"compress/gzip"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
)

// The lists the apps ask for are over a megabyte as plain text, and a phone on ordinary Wi-Fi waits for that every time
// it opens. Compressed they are a fifth. Only whole answers with lists or subtitles: pictures and films are compressed already.

var gzips = sync.Pool{New: func() any { z, _ := gzip.NewWriterLevel(io.Discard, gzip.BestSpeed); return z }}

func squeeze(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodPost || !strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
			next.ServeHTTP(w, r)
			return
		}
		s := &squeezed{ResponseWriter: w}
		defer s.close()
		next.ServeHTTP(s, r)
	})
}

func worthPacking(kind string) bool {
	return strings.HasPrefix(kind, "application/json") || strings.HasPrefix(kind, "text/vtt") || strings.HasPrefix(kind, "text/x-ssa")
}

type squeezed struct {
	http.ResponseWriter
	z       *gzip.Writer
	decided bool
}

func (s *squeezed) WriteHeader(code int) {
	if !s.decided && code >= 200 {
		s.decided = true
		h := s.Header()
		n, _ := strconv.Atoi(h.Get("Content-Length"))
		if code == http.StatusOK && n > 1400 && h.Get("Content-Encoding") == "" && worthPacking(h.Get("Content-Type")) {
			h.Del("Content-Length")
			h.Del("Accept-Ranges")
			h.Set("Content-Encoding", "gzip")
			h.Add("Vary", "Accept-Encoding")
			s.z = gzips.Get().(*gzip.Writer)
			s.z.Reset(s.ResponseWriter)
		}
	}
	s.ResponseWriter.WriteHeader(code)
}

func (s *squeezed) Write(b []byte) (int, error) {
	if !s.decided {
		s.WriteHeader(http.StatusOK)
	}
	if s.z != nil {
		return s.z.Write(b)
	}
	return s.ResponseWriter.Write(b)
}

// Flush keeps live updates and films moving; a compressed answer is sent when it is whole.
func (s *squeezed) Flush() {
	if s.z == nil {
		http.NewResponseController(s.ResponseWriter).Flush()
	}
}

// Unwrap lets the proxy reach the connection itself, for WebSockets.
func (s *squeezed) Unwrap() http.ResponseWriter { return s.ResponseWriter }

func (s *squeezed) close() {
	if s.z != nil {
		s.z.Close()
		s.z.Reset(io.Discard)
		gzips.Put(s.z)
		s.z = nil
	}
}
