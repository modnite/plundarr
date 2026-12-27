package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"net/url"
	"sync/atomic"
	"testing"
	"time"
)

// A question that goes wrong is left to Prowlarr, and so is the indexer for a while. The switch leaves everything to Prowlarr.
func TestDirect(t *testing.T) {
	broken := false
	var asked url.Values
	w := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if asked = r.URL.Query(); broken {
			w.WriteHeader(503)
			return
		}
		w.Write([]byte(`<rss><channel><item><title>A</title></item></channel></rss>`))
	}))
	defer w.Close()
	_, s := newArrWorld(t)
	x, err := newSource(11, "N", "Newznab", `{"baseUrl":"`+w.URL+`","apiPath":"/api","apiKey":"k","capabilities":{"movieSearchParams":["q","imdbId"]}}`, nil)
	if err != nil || x.caps.movie != ",q,imdbid," {
		t.Fatal(err, x)
	}
	s.sources = newSources()
	s.sources.list[11], s.sources.at = x, time.Now()
	near, q := "http://prowlarr:9696/11", url.Values{"t": {"movie"}, "q": {"a"}}
	var l []feedItem
	if from, err := s.direct(context.Background(), near, q, &l); from != x || err != nil || len(l) != 1 || asked.Get("apikey") != "k" || asked.Get("t") != "search" {
		t.Error(from, err, l, asked)
	}
	s.store.Change(func(d *data) { d.LeaveIndexers = true })
	if s.source(near) != nil {
		t.Error("the switch does nothing")
	}
	s.store.Change(func(d *data) { d.LeaveIndexers = false })
	t.Setenv("PLUNDARR_INDEXERS", "prowlarr")
	if s.source(near) != nil {
		t.Error("the setting does nothing")
	}
	t.Setenv("PLUNDARR_INDEXERS", "")
	broken = true
	if from, _ := s.direct(context.Background(), near, q, &l); from != nil {
		t.Error("Prowlarr isn't asked after a failure")
	}
	if s.source(near) != nil {
		t.Error("asked again right after a failure")
	}
	if s.source("http://prowlarr:9696/12") != nil {
		t.Error("an indexer that isn't there")
	}
	// Someone who stops waiting isn't the indexer's fault.
	s.sources.rests = map[int]time.Time{}
	c, stop := context.WithCancel(context.Background())
	stop()
	if from, err := s.direct(c, near, q, &l); from != x || err == nil || s.source(near) == nil {
		t.Error("a cancelled question counts as a failure")
	}
}

// A connection that fails is tried again, and only an indexer that stays away is left to Prowlarr.
func TestDirectAgain(t *testing.T) {
	var fail atomic.Int32
	w := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if fail.Add(-1) >= 0 {
			c, _, _ := w.(http.Hijacker).Hijack()
			c.Close()
			return
		}
		w.Write([]byte(`<rss><channel><item><title>A</title></item></channel></rss>`))
	}))
	defer w.Close()
	_, s := newArrWorld(t)
	x, _ := newSource(11, "N", "Newznab", `{"baseUrl":"`+w.URL+`","apiPath":"/api","apiKey":"k"}`, nil)
	s.sources = newSources()
	s.sources.list[11], s.sources.at = x, time.Now()
	near, q := "http://prowlarr:9696/11", url.Values{"t": {"tvsearch"}, "q": {"a"}}
	var l []feedItem
	fail.Store(1)
	if from, err := s.direct(context.Background(), near, q, &l); from != x || err != nil || len(l) != 1 {
		t.Error("one failed connection is the end of it:", err)
	}
	fail.Store(1 << 20)
	for n := 1; n <= 3; n++ {
		if from, err := s.direct(context.Background(), near, q, &l); err == nil || (from == nil) != (n == 3) {
			t.Error(n, from, err)
		}
	}
	if s.source(near) != nil {
		t.Error("it isn't left to Prowlarr")
	}
}
