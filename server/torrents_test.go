package main

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const (
	testTorrent = "d8:announce5:a://b4:infod6:lengthi4e4:name5:a.mkv12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaaee"
	testHash    = "d0fe46295d2aaa488f69b4a3090dc3ac5fc5286e"
	testMagnet  = "magnet:?xt=urn:btih:" + testHash + "&dn=x"
)

func TestReadTorrent(t *testing.T) {
	x, err := readTorrent([]byte(testTorrent))
	if err != nil || len(x.hash) != 40 {
		t.Fatal(x, err)
	}
	for _, bad := range []string{"", "<html>", "d4:infod6:length", "d4:infod4:name1:aee", "d8:announce5:a://be"} {
		if x, err := readTorrent([]byte(bad)); err == nil {
			t.Errorf("%q is a torrent: %+v", bad, x)
		}
	}
	a, err := readMagnet("magnet:?dn=x&xt=urn:btih:ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")
	if err != nil || a.hash != "00443214c74254b635cf84653a56d7c675be77df" {
		t.Error(a, err)
	}
	if _, err := readMagnet("magnet:?xt=urn:btmh:1220aa"); err == nil {
		t.Error("a magnet without a known number")
	}
}

func sendTorrentTo(a *arrWorld, s *Server, from string) error {
	s.store.Change(func(d *data) { d.Torrents = &TorrentClient{URL: a.URL} })
	f := &found{Title: "Plan 9 1957 1080p BluRay x264-GRP", as: "Plan 9 1957 1080p BluRay x264-GRP", Protocol: "torrent", Indexer: "I", near: a.URL + "/api/v3/" + from, rank: 5, engine: "radarr"}
	f.Quality.Quality.ID = 7
	return s.send(context.Background(), &target{Engine: "radarr", Movie: 4}, f, &rules{rank: map[int]int{}}, 1, true, nil)
}

func followT(s *Server) {
	var l []Sent
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			l = append(l, x)
		}
	})
	if len(l) > 0 {
		s.followTorrents(context.Background(), "radarr", l, map[string]int{})
	}
}

func TestTorrentSaved(t *testing.T) {
	for _, from := range []string{"torrent", "magnet"} {
		a, s := newArrWorld(t)
		if err := sendTorrentTo(a, s, from); err != nil {
			t.Fatal(from, err)
		}
		if !a.did("POST /api/v2/torrents/add") || a.did("POST release/push") {
			t.Error("not sent by Plundarr: ", a.calls)
		}
		followT(s)
		if a.did("GET manualimport") {
			t.Error("saved before it was there")
		}
		a.finish(t)
		a.qb = fmt.Sprintf(`{"hash":%q,"progress":1,"state":"stalledUP","category":"movies","auto_tmm":true,"content_path":%q}`, testHash, a.video)
		followT(s)
		to, err := os.Stat(a.root + "/movies/Plan 9 (1957)/Plan 9 (1957) Bluray-1080p.mkv")
		if err != nil {
			t.Fatal("not in the library: ", err, a.calls)
		}
		if of, err := os.Stat(a.video); err != nil || !os.SameFile(to, of) {
			t.Error("qBittorrent has lost its file: ", err)
		}
		if got := fmt.Sprint(kinds(s)); got != "[grabbed downloadFolderImported]" {
			t.Error(got)
		}
		if !a.did("POST /api/v2/torrents/setCategory  category=movies-imported") || !a.did("POST /api/v2/torrents/setAutoManagement  enable=false") {
			t.Error("Radarr can still see it: ", a.calls)
		}
		// It is shared until qBittorrent has had enough.
		s.shared(context.Background())
		if a.did("POST /api/v2/torrents/delete") {
			t.Error("removed while it is shared")
		}
		a.qb = fmt.Sprintf(`{"hash":%q,"progress":1,"state":"stoppedUP","category":"movies-imported","ratio":2.1,"ratio_limit":-2,"seeding_time_limit":-2}`, testHash)
		s.shared(context.Background())
		s.store.Read(func(d *data) {
			if len(d.Sent)+len(d.Sharing) != 0 || !a.did("POST /api/v2/torrents/delete") {
				t.Error("still there: ", d.Sent, d.Sharing)
			}
		})
	}
}

func TestTorrentLeft(t *testing.T) {
	for why, change := range map[string]func(*arrWorld){
		"a file already":  func(a *arrWorld) { a.have = true },
		"a rejection":     func(a *arrWorld) { a.reject = "Sample" },
		"nothing to read": func(a *arrWorld) { a.qb = strings.Replace(a.qb, "abc.mkv", "gone.mkv", 1) },
	} {
		a, s := newArrWorld(t)
		if err := sendTorrentTo(a, s, "torrent"); err != nil {
			t.Fatal(err)
		}
		a.finish(t)
		a.qb = fmt.Sprintf(`{"hash":%q,"progress":1,"state":"uploading","category":"movies","auto_tmm":true,"content_path":%q}`, testHash, filepath.Dir(a.video))
		if why == "nothing to read" {
			a.qb = strings.Replace(a.qb, "Plan.9", "Plan.8", 1)
		}
		change(a)
		followT(s)
		if got := fmt.Sprint(kinds(s)); got != "[grabbed]" {
			t.Error(why, got)
		}
		last := ""
		for _, c := range a.calls {
			if strings.Contains(c, "torrents/set") {
				last += c + "\n"
			}
		}
		if !strings.HasSuffix(last, "category=movies&hashes="+testHash+"\nPOST /api/v2/torrents/setAutoManagement  enable=true&hashes="+testHash+"\n") {
			t.Errorf("%s: Radarr doesn't get it back: %s", why, last)
		}
		s.store.Read(func(d *data) {
			if len(d.Sent) != 0 {
				t.Error("still following it")
			}
		})
	}
}

func TestTorrentThere(t *testing.T) {
	a, s := newArrWorld(t)
	a.qb = `{"hash":"` + testHash + `","progress":1}`
	if err := sendTorrentTo(a, s, "torrent"); err != errLeave || a.did("POST /api/v2/torrents/add") {
		t.Error("one that is there already is taken over: ", err)
	}
}
