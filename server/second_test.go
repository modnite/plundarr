package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"maps"
	"mime"
	"mime/multipart"
	"net/http"
	"net/url"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

// manyTorrents is a qBittorrent. A torrent is playable once its three pieces are there.
type manyTorrents struct {
	mu   sync.Mutex
	have map[string]*oneTorrent
	gone []string // removed with its files
	deaf bool     // it says yes to removing but doesn't do it
}

type oneTorrent struct {
	category, path string
	pieces         int
	speed          int
}

func (m *manyTorrents) answer(w http.ResponseWriter, r *http.Request, body []byte) {
	m.mu.Lock()
	defer m.mu.Unlock()
	f, _ := url.ParseQuery(string(body))
	switch path := strings.TrimPrefix(r.URL.Path, "/api/v2/torrents/"); path {
	case "add":
		_, p, _ := mime.ParseMediaType(r.Header.Get("Content-Type"))
		form, err := multipart.NewReader(strings.NewReader(string(body)), p["boundary"]).ReadForm(1 << 20)
		if err != nil {
			w.WriteHeader(400)
			return
		}
		v := func(k string) string { return strings.Join(form.Value[k], "") }
		t, _ := readMagnet(v("urls"))
		m.have[t.hash] = &oneTorrent{category: v("category"), path: v("savepath")}
	case "info":
		var l []map[string]any
		for h, t := range m.have {
			if strings.Contains(r.URL.Query().Get("hashes"), h) {
				l = append(l, map[string]any{"hash": h, "category": t.category, "save_path": "/d", "progress": float64(t.pieces) / 4, "dlspeed": t.speed, "state": "downloading"})
			}
		}
		json.NewEncoder(w).Encode(l)
	case "delete":
		if f.Get("deleteFiles") == "true" && !m.deaf {
			m.gone = append(m.gone, f.Get("hashes"))
			delete(m.have, f.Get("hashes"))
		}
	case "setCategory":
		m.have[f.Get("hashes")].category = f.Get("category")
	case "files":
		io.WriteString(w, `[{"index":0,"name":"a.mkv","size":4000,"priority":1,"piece_range":[0,3],"progress":0.5}]`)
	case "properties":
		io.WriteString(w, `{"piece_size":1000}`)
	case "pieceHashes":
		io.WriteString(w, `["a","b","c","d"]`)
	case "pieceStates":
		var st []int
		for n := range 4 {
			st = append(st, 0)
			if t := m.have[r.URL.Query().Get("hash")]; t != nil && n < t.pieces {
				st[n] = 2
			}
		}
		json.NewEncoder(w).Encode(st)
	}
}

func hash(n int) string { return fmt.Sprintf("%040d", n) }

func raceWorld(t *testing.T) (*arrWorld, *Server, *target, []*found) {
	was := secondAfter
	secondAfter = 0
	t.Cleanup(func() { secondAfter = was })
	a, s := newArrWorld(t)
	a.many = &manyTorrents{have: map[string]*oneTorrent{}}
	s.store.Change(func(d *data) { d.Torrents = &TorrentClient{URL: a.URL} })
	var l []*found
	for n := range 5 {
		title := fmt.Sprintf("Plan 9 1957 1080p BluRay x264-G%d", n+1)
		f := &found{Title: title, as: title, Protocol: "torrent", Indexer: "I", Size: 4000, near: "magnet:?xt=urn:btih:" + hash(n+1), rank: 5, engine: "radarr"}
		f.Quality.Quality.ID = 7
		l = append(l, f)
	}
	b := &target{Engine: "radarr", Movie: 4}
	if err := s.send(context.Background(), b, l[0], &rules{rank: map[int]int{}}, 1, true, nil); err != nil {
		t.Fatal(err)
	}
	return a, s, b, l
}

func (m *manyTorrents) names() string {
	m.mu.Lock()
	defer m.mu.Unlock()
	var l []string
	for _, h := range slices.Sorted(maps.Keys(m.have)) {
		l = append(l, strings.TrimLeft(h, "0")+m.have[h].category)
	}
	return strings.Join(l, " ")
}

func followRace(t *testing.T, s *Server, times int) {
	missing := map[string]int{}
	for range times {
		var l []Sent
		s.store.Read(func(d *data) {
			for _, x := range d.Sent {
				l = append(l, x)
			}
		})
		if err := s.followTorrents(context.Background(), "radarr", l, missing); err != nil {
			t.Fatal(err)
		}
		if err := s.dropped(context.Background()); err != nil {
			t.Fatal(err)
		}
		s.mu.Lock()
		clear(s.grow) // so that it looks again at once
		s.mu.Unlock()
	}
}

func TestSecondTorrent(t *testing.T) {
	for name, c := range map[string]struct {
		do          func(*arrWorld, *Server, []*found)
		beside, end string // the torrents in qBittorrent, with their categories
		history     string
	}{
		"the second is quicker": {func(a *arrWorld, s *Server, _ []*found) {
			a.many.have[hash(2)].pieces, a.many.have[hash(2)].speed = 4, 9
		}, "1movies 2", "2movies", "G2"},
		"the first gets going": {func(a *arrWorld, s *Server, _ []*found) {
			a.many.have[hash(1)].pieces, a.many.have[hash(1)].speed = 4, 9
		}, "1movies 2", "1movies", "G1"},
		"both at once": {func(a *arrWorld, s *Server, _ []*found) {
			a.many.have[hash(1)].pieces, a.many.have[hash(2)].pieces = 4, 4
		}, "1movies 2", "1movies", "G1"},
		"neither yet":             {func(*arrWorld, *Server, []*found) {}, "1movies 2", "1movies 2", "G1"},
		"the first was cancelled": {func(a *arrWorld, s *Server, _ []*found) { delete(a.many.have, hash(1)) }, "1movies 2", "", "G1"},
		"the second was removed": {func(a *arrWorld, s *Server, _ []*found) {
			delete(a.many.have, hash(2))
			s.store.Change(func(d *data) { d.Sent[strings.ToUpper(hash(1))].Second.At = time.Now().Add(-time.Minute) })
		}, "1movies 2", "1movies", "G1"},
		"neither for long, the second has more": {func(a *arrWorld, s *Server, _ []*found) {
			a.many.have[hash(2)].pieces = 1
			s.store.Change(func(d *data) { d.Sent[strings.ToUpper(hash(1))].Second.At = time.Now().Add(-time.Hour) })
		}, "1movies 2", "2movies", "G2"},
		"neither for long": {func(a *arrWorld, s *Server, _ []*found) {
			s.store.Change(func(d *data) { d.Sent[strings.ToUpper(hash(1))].Second.At = time.Now().Add(-time.Hour) })
		}, "1movies 2", "1movies", "G1"},
	} {
		a, s, b, l := raceWorld(t)
		l[2].Rejected = true
		s.second(b, l[0], strings.ToUpper(hash(1)), l)
		if got := a.many.names(); got != c.beside {
			t.Errorf("%s: beside: %q", name, got)
			continue
		}
		if p := a.many.have[hash(2)].path; p != "/d/second" {
			t.Errorf("%s: it could write into the first one's files: %q", name, p)
		}
		followRace(t, s, 1)
		c.do(a, s, l)
		followRace(t, s, 8)
		if got := a.many.names(); got != c.end {
			t.Errorf("%s: at the end: %q", name, got)
		}
		s.store.Read(func(d *data) {
			if len(d.Drop) != 0 {
				t.Errorf("%s: still to be removed: %v", name, d.Drop)
			}
			if len(d.Events) != 1 || !strings.HasSuffix(d.Events[0].Release, c.history) {
				t.Errorf("%s: history: %+v", name, d.Events)
			}
			for id, x := range d.Sent {
				if id != x.ID || c.end == "1movies 2" != (x.Second != nil) {
					t.Errorf("%s: %+v", name, x)
				}
			}
		})
	}
}

func TestSecondTorrentNotNeeded(t *testing.T) {
	for name, change := range map[string]func(*arrWorld, *Server, []*found){
		"it goes well":        func(a *arrWorld, _ *Server, _ []*found) { a.many.have[hash(1)].speed = 5 << 20 },
		"it can be played":    func(a *arrWorld, _ *Server, _ []*found) { a.many.have[hash(1)].pieces = 4 },
		"cancelled meanwhile": func(a *arrWorld, _ *Server, _ []*found) { delete(a.many.have, hash(1)) },
		"nothing as good": func(_ *arrWorld, _ *Server, l []*found) {
			l[1].rank, l[2].Rejected, l[3].Protocol, l[4].unknown = 4, true, "usenet", true
		},
		"the same torrent": func(_ *arrWorld, _ *Server, l []*found) {
			for _, f := range l {
				f.near = l[0].near
			}
		},
		"someone's already": func(a *arrWorld, _ *Server, l []*found) {
			for _, f := range l[1:] {
				f.near = l[1].near
			}
			a.many.have[hash(2)] = &oneTorrent{category: "mine"}
		},
	} {
		a, s, b, l := raceWorld(t)
		change(a, s, l)
		before := a.many.names()
		s.second(b, l[0], strings.ToUpper(hash(1)), l)
		if got := a.many.names(); got != before {
			t.Errorf("%s: %q became %q", name, before, got)
		}
		followRace(t, s, 2)
		if len(a.many.gone) != 0 {
			t.Errorf("%s: removed %v", name, a.many.gone)
		}
	}
}

// A torrent that lost stays on the list until it is really gone, and also when the download is forgotten halfway.
func TestDropped(t *testing.T) {
	a, s, b, l := raceWorld(t)
	s.second(b, l[0], strings.ToUpper(hash(1)), l)
	s.store.Read(func(d *data) {
		raw, _ := json.Marshal(d)
		var again data
		if json.Unmarshal(raw, &again) != nil || again.Sent[strings.ToUpper(hash(1))].Second.ID != strings.ToUpper(hash(2)) {
			t.Error("a restart forgets the second torrent")
		}
	})
	s.done(Sent{ID: strings.ToUpper(hash(1))})
	a.many.deaf = true
	s.dropped(context.Background())
	s.store.Read(func(d *data) {
		if len(d.Drop) != 1 {
			t.Error("forgotten although it is still there: ", d.Drop)
		}
	})
	a.many.deaf = false
	followRace(t, s, 2)
	if got := a.many.names(); got != "1movies" || !slices.Equal(a.many.gone, []string{hash(2)}) {
		t.Error(got, a.many.gone)
	}
}

func TestSecondTorrentAtOnce(t *testing.T) {
	a, s, b, l := raceWorld(t)
	secondAfter = time.Hour
	few := 12
	l[0].Seeders, a.many.have[hash(1)].speed = &few, 5<<20
	s.second(b, l[0], strings.ToUpper(hash(1)), l)
	if got := a.many.names(); got != "1movies 2" {
		t.Error(got)
	}
}

func TestStartsSoonerWhenFast(t *testing.T) {
	g := &growing{piece: 1 << 20, states: make([]int, 1000)}
	g.file.Size, g.file.Pieces = 1000<<20, []int64{0, 999}
	for _, n := range []int{0, 1, 2, 3, 999} {
		g.states[n] = 2
	}
	for speed, want := range map[int64]string{10 << 20: "ready", 1 << 20: "soon"} {
		if got := arrivingState(&arrivingItem{Size: g.file.Size, Speed: speed}, g); got != want {
			t.Errorf("at %d bytes a second: %s", speed, got)
		}
	}
}
