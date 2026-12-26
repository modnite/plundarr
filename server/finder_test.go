package main

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"slices"
	"testing"
	"time"
)

func quality(id, height int) (q foundQuality) {
	q.Quality.ID, q.Quality.Resolution, q.Quality.Name = id, height, "Q"
	return
}

func TestQuestions(t *testing.T) {
	news, film := &indexer{Protocol: "usenet"}, &target{Engine: "radarr", title: "Plan 9 from Outer Space", year: 1957, imdb: "tt0052077", tmdb: 10513}
	c := caps{movie: ",q,imdbid,", tv: ",q,season,ep,tvdbid,"}
	l := questions(film, news, c)
	if len(l) != 2 || l[0].Get("imdbid") == "" || l[0].Has("q") || !l[1].Has("q") {
		t.Errorf("a Usenet indexer is asked by id and by name, got %v", l)
	}
	if l := questions(film, &indexer{Protocol: "torrent"}, c); len(l) != 1 || !l[0].Has("q") {
		t.Errorf("a torrent site is asked by name only, got %v", l)
	}
	show := &target{Engine: "sonarr", title: "Archer (2009)", Season: 1, Episode: 5, number: 2, asSeason: 1, as: 2, tvdb: 110381}
	if l := questions(show, news, c); l[0].Get("tvdbid") != "110381" || l[0].Get("season") != "1" || l[0].Get("ep") != "2" {
		t.Errorf("an episode is asked by id, season and number, got %v", l)
	}
	anime := &target{Engine: "sonarr", title: "Frieren: Beyond Journey's End", Season: 1, Episode: 5, number: 33, asSeason: 2, as: 5, fans: "Sousou no Frieren"}
	if l := questions(anime, &indexer{Protocol: "torrent"}, c); len(l) != 2 || l[0].Get("season") != "2" || l[0].Get("ep") != "5" || l[1].Get("q") != "Sousou no Frieren 05" {
		t.Errorf("an anime is asked the way fansubs write it too, got %v", l)
	}
}

func TestNewFound(t *testing.T) {
	r := &feedItem{GUID: "g", Title: "A.Film.2020", Link: "http://prowlarr:9696/5/download?apikey=k&link=x"}
	f := newFound(r, &indexer{Name: "N", ID: 3, Protocol: "usenet"}, "http://prowlarr:9696/5", "http://box:1234/prowlarr/5", 0)
	if f == nil || f.near != r.Link || f.link != "http://box:1234/prowlarr/5/download?apikey=k&link=x" {
		t.Errorf("the link is written as Radarr reaches it: %+v", f)
	}
	if newFound(&feedItem{Title: "No link"}, &indexer{}, "", "", 0) != nil {
		t.Error("a post without a link is no use")
	}
}

func TestWeigh(t *testing.T) {
	want := &rules{rank: map[int]int{1: 1, 7: 2}, size: map[int][2]float64{7: {2, 20}}, upgrades: true, cutoff: 2, minScore: 0}
	say := func(f *found, about target) bool {
		about.runtime = 100
		weigh(f, &about, want)
		return !f.Rejected
	}
	gb := int64(1 << 30)
	if !say(&found{Quality: quality(7, 1080), Size: gb}, target{}) {
		t.Error("a good release is taken")
	}
	if say(&found{Quality: quality(9, 480), Size: gb}, target{}) || say(&found{Quality: quality(7, 1080), Size: 9 * gb}, target{}) || say(&found{Quality: quality(7, 1080), Size: gb / 10}, target{}) || say(&found{Quality: quality(7, 1080), Size: gb, Score: -5}, target{}) {
		t.Error("unwanted quality, size or score is turned down")
	}
	if say(&found{Quality: quality(7, 1080), Size: gb, Score: 9}, target{files: []hadFile{{1, 0}, {7, 0}}}) {
		t.Error("a file that is good enough stays")
	}
	if !say(&found{Quality: quality(7, 1080), Size: gb}, target{files: []hadFile{{1, 0}}}) {
		t.Error("a worse file is replaced")
	}
	want.upgrades = false
	if say(&found{Quality: quality(7, 1080), Size: gb}, target{files: []hadFile{{1, 0}}}) {
		t.Error("no upgrades when they are off")
	}
}

func TestOrder(t *testing.T) {
	few, many := 3, 4000
	l := []*found{
		{Title: "rejected", Rejected: true, rank: 9},
		{Title: "small screen", rank: 1, Protocol: "usenet", Quality: quality(1, 720)},
		{Title: "few seeds", rank: 2, Protocol: "torrent", Seeders: &few, Quality: quality(7, 1080)},
		{Title: "usenet", rank: 2, Protocol: "usenet", Quality: quality(7, 1080)},
		{Title: "many seeds", rank: 3, Protocol: "torrent", Seeders: &many, Quality: quality(9, 1080)},
	}
	want := &rules{usenet: true}
	names := func() (n []string) {
		for _, f := range l {
			n = append(n, f.Title)
		}
		return
	}
	slices.SortStableFunc(l, func(a, b *found) int { return better(a, b, want) })
	if n := names(); !slices.Equal(n, []string{"many seeds", "usenet", "few seeds", "small screen", "rejected"}) {
		t.Errorf("order: %v", n)
	}
	usenetFirst(l)
	if n := names(); !slices.Equal(n, []string{"usenet", "many seeds", "few seeds", "small screen", "rejected"}) {
		t.Errorf("as sharp from Usenet goes first: %v", n)
	}
	l = []*found{{Title: "sharp", Protocol: "torrent", Quality: quality(9, 2160)}, {Title: "usenet", Protocol: "usenet", Quality: quality(7, 1080)}}
	usenetFirst(l)
	if l[0].Title != "sharp" {
		t.Error("a sharper torrent stays first")
	}
}

func TestRename(t *testing.T) {
	film := &target{Engine: "radarr", title: "Plan 9 from Outer Space", year: 1957}
	if n := rename("Plan.9.From.Outer.Space.1959.1080p.BluRay.H264.AAC", film, 1959); n != "Plan.9.from.Outer.Space.1957.1080p.BluRay.H264.AAC" {
		t.Error(n)
	}
	show := &target{Engine: "sonarr", title: "Grey's Anatomy"}
	if n := rename("Greys.Anatomie.S02E03.720p", show, 0); n != "Greys.Anatomy.S02E03.720p" {
		t.Error(n)
	}
}

func TestWatch(t *testing.T) {
	var got []string
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		b, _ := io.ReadAll(r.Body)
		got = append(got, r.Method+" "+r.URL.Path+" "+string(b))
		w.Write([]byte("[]"))
	}))
	defer up.Close()
	s := &Server{engines: []*Engine{{ID: "sonarr", API: "v3", URL: up.URL}, {ID: "radarr", API: "v3", URL: up.URL}}, client: up.Client(), slow: up.Client()}
	s.watch(context.Background(), &target{Engine: "radarr", Movie: 4})()
	s.watch(context.Background(), &target{Engine: "sonarr", Series: 5, Season: 1, showOff: true})()
	if len(got) != 0 {
		t.Fatalf("nothing had to change, but: %q", got)
	}
	undo := s.watch(context.Background(), &target{Engine: "sonarr", Series: 5, Episode: 6, off: true, showOff: true})
	on := []string{`PUT /api/v3/series/editor {"monitored":true,"seriesIds":[5]}`, `PUT /api/v3/episode/monitor {"episodeIds":[6],"monitored":true}`}
	if !slices.Equal(got, on) {
		t.Fatalf("on: %q", got)
	}
	got = nil
	undo()
	off := []string{`PUT /api/v3/series/editor {"monitored":false,"seriesIds":[5]}`, `PUT /api/v3/episode/monitor {"episodeIds":[6],"monitored":false}`}
	if !slices.Equal(got, off) {
		t.Fatalf("off: %q", got)
	}
}

func TestGrabbed(t *testing.T) {
	now := time.Now().UTC()
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, `[{"date":%q,"episodeId":6},{"date":%q,"episodeId":7}]`, now.Format(time.RFC3339), now.Add(-time.Hour).Format(time.RFC3339))
	}))
	defer up.Close()
	s := &Server{engines: []*Engine{{ID: "sonarr", API: "v3", URL: up.URL}}, client: up.Client(), slow: up.Client()}
	for ep, want := range map[int]bool{6: true, 7: false, 8: false} {
		if got := s.grabbed(context.Background(), &target{Engine: "sonarr", Series: 5, Season: 1, Episode: ep}, now.Add(-5*time.Second)); got != want {
			t.Errorf("episode %d: %v", ep, got)
		}
	}
}
