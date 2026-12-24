package main

import (
	"bytes"
	"crypto/rand"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"testing"
	"time"
)

func TestByteRange(t *testing.T) {
	for _, c := range []struct {
		in       string
		from, to int64
		part, ok bool
	}{{"", 0, 99, false, true}, {"bytes=0-", 0, 99, true, true}, {"bytes=10-19", 10, 19, true, true}, {"bytes=-5", 95, 99, true, true}, {"bytes=90-500", 90, 99, true, true},
		{"bytes=100-", 100, 99, true, false}, {"bytes=9-2", 0, 0, false, false}, {"bytes=x-", 0, 0, false, false}, {"bytes=0-1,5-6", 0, 99, false, true}} {
		if f, to, p, ok := byteRange(c.in, 100); f != c.from || to != c.to || p != c.part || ok != c.ok {
			t.Error(c.in, f, to, p, ok)
		}
	}
}

func TestArrivingVideos(t *testing.T) {
	var rec []arrivingRecord
	json.Unmarshal([]byte(`[{"series":{"id":7,"title":"Show"},"episode":{"id":1,"seasonNumber":2,"episodeNumber":1}},{"series":{"id":7,"title":"Show"},"episode":{"id":2,"seasonNumber":2,"episodeNumber":2}}]`), &rec)
	files := []qbFile{{Index: 0, Name: "Show/show.s02e02.mkv", Size: 5, Priority: 1}, {Index: 1, Name: "Show/Sample/show.s02e01.sample.mkv", Size: 1, Priority: 1}, {Index: 2, Name: "Show/Show.S02.E01.mkv", Size: 5, Priority: 1}, {Index: 3, Name: "Show/info.nfo", Size: 1, Priority: 1}}
	got := arrivingVideos("sonarr", rec, files)
	if len(got) != 2 || got[0].File != 2 || got[1].File != 0 {
		t.Fatalf("%+v", got)
	}
	rec = nil
	json.Unmarshal([]byte(`[{"movie":{"id":3,"title":"Film: Two?","year":1999,"tmdbId":5}}]`), &rec)
	got = arrivingVideos("radarr", rec, []qbFile{{Index: 0, Name: "a.mkv", Size: 5, Priority: 1}, {Index: 1, Name: "b.mkv", Size: 9, Priority: 1}})
	if len(got) != 1 || got[0].File != 1 || got[0].strm() != "/data/arriving/movies/Film Two (1999) [tmdbid-5]/Film Two (1999) [tmdbid-5].strm" {
		t.Fatalf("%+v %s", got[0], got[0].strm())
	}
}

func TestRemoveStrmStaysInItsFolder(t *testing.T) {
	root := t.TempDir()
	t.Setenv("PLUNDARR_ARRIVING", root)
	f := filepath.Join(root, "shows", "Show", "Season 01", "x.strm")
	os.MkdirAll(filepath.Dir(f), 0o755)
	os.WriteFile(f, nil, 0o644)
	os.WriteFile(filepath.Join(root, "shows", arrivingKeep), nil, 0o644)
	if err := removeStrm(f); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(root, "shows", "Show")); !os.IsNotExist(err) {
		t.Fatal("left a folder behind")
	}
	if _, err := os.Stat(filepath.Join(root, "shows", arrivingKeep)); err != nil {
		t.Fatal("removed too much")
	}
	for _, bad := range []string{"/data/movies/x.strm", root + "/../x.strm", root + "/movies/x.mkv"} {
		if removeStrm(bad) == nil {
			t.Fatal("accepted", bad)
		}
	}
}

// A file whose start is written but wrong at first, and whose middle arrives late, must still be read back exactly.
func TestGrowingFileIsReadExactly(t *testing.T) {
	dir := t.TempDir()
	const piece, before = 1000, 1500 // the file starts in the middle of the second piece
	want := make([]byte, 7300)
	rand.Read(want)
	whole := append(make([]byte, before), want...)
	var sums []string
	for i := 0; i < len(whole); i += piece {
		h := sha1.Sum(whole[i:min(i+piece, len(whole))])
		sums = append(sums, hex.EncodeToString(h[:]))
	}
	var mu sync.Mutex
	states := []int{2, 2, 2, 2, 0, 0, 0, 0, 2}
	name := filepath.Join(dir, "film.mkv")
	early := append([]byte{}, want...)
	copy(early[1500:2500], make([]byte, 1000)) // reported as arrived, but not on the disk yet
	copy(early[2500:6500], make([]byte, 4000))
	os.WriteFile(name+".!qB", early, 0o644)
	logins := 0
	qb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/api/v2/auth/login" {
			logins++
			http.SetCookie(w, &http.Cookie{Name: "SID", Value: "1", Path: "/"})
			io.WriteString(w, "Ok.")
			return
		}
		if _, err := r.Cookie("SID"); err != nil {
			w.WriteHeader(403)
			return
		}
		mu.Lock()
		defer mu.Unlock()
		switch r.URL.Path {
		case "/api/v2/torrents/files":
			io.WriteString(w, `[{"index":0,"name":"a.nfo","size":1500,"piece_range":[0,1]},{"index":1,"name":"film.mkv","size":7300,"piece_range":[1,8]}]`)
		case "/api/v2/torrents/properties":
			io.WriteString(w, `{"piece_size":1000}`)
		case "/api/v2/torrents/pieceHashes":
			json.NewEncoder(w).Encode(sums)
		case "/api/v2/torrents/pieceStates":
			json.NewEncoder(w).Encode(states)
		case "/api/v2/torrents/info":
			json.NewEncoder(w).Encode([]map[string]any{{"hash": "h", "download_path": dir}})
		}
	}))
	defer qb.Close()
	g, err := openGrowing(t.Context(), newQbit(TorrentClient{URL: qb.URL}), "h", 1)
	if err != nil || g.offset != before {
		t.Fatal(err, g)
	}
	if n, end := g.front(); n != 2500 || !end {
		t.Fatal(n, end)
	}
	front := httptest.NewServer(http.HandlerFunc(g.serve))
	defer front.Close()
	go func() {
		time.Sleep(1500 * time.Millisecond)
		f, _ := os.OpenFile(name+".!qB", os.O_WRONLY, 0)
		f.WriteAt(want, 0)
		f.Close()
		time.Sleep(time.Second)
		mu.Lock()
		for i := range states {
			states[i] = 2
		}
		mu.Unlock()
	}()
	for _, r := range []string{"", "bytes=1200-6999"} {
		req, _ := http.NewRequest("GET", front.URL, nil)
		if r != "" {
			req.Header.Set("Range", r)
		}
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		got, err := io.ReadAll(res.Body)
		part := want
		if r != "" {
			part = want[1200:7000]
		}
		if err != nil || !bytes.Equal(got, part) || res.Header.Get("Content-Length") != strconv.Itoa(len(part)) {
			t.Fatal(r, err, len(got), res.Status)
		}
	}
	// The same torrent can be removed and started again, so what was there before doesn't count.
	mu.Lock()
	states[5] = 0
	mu.Unlock()
	time.Sleep(pieceLook)
	f, _ := os.Open(name + ".!qB")
	defer f.Close()
	if g.look(t.Context()); g.ready(f, 5) || !g.ready(f, 4) {
		t.Fatal("trusted a piece that is gone")
	}
	if logins != 1 {
		t.Fatal("signed in", logins, "times")
	}
}
