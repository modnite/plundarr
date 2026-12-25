package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestNewReleases(t *testing.T) {
	now := time.Now()
	items := []string{"The.Show.S01E02.1080p.WEB-GRP", "The.Show.S01E01.1080p.WEB-GRP", "The.Show.S02.1080p.WEB-GRP", "Quiet.Show.S01E01.1080p.WEB-GRP", "Other.S01E01.1080p.WEB-GRP", "The.Show.S01E02.CAM-GRP", "The.Show.S01.1080p.WEB-GRP", "The.Show.S03.1080p.WEB-GRP"}
	parsed, pushed, searched, answers := 0, "", 0, false
	pages := []string{}
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		ep := func(id, n int, have bool) string {
			return fmt.Sprintf(`{"id":%d,"seriesId":1,"seasonNumber":1,"episodeNumber":%d,"title":"E","hasFile":%v,"monitored":true,"runtime":30}`, id, n, have)
		}
		switch p := strings.TrimPrefix(r.URL.Path, "/api/v3/"); p {
		case "/9/api":
			if q.Get("t") == "caps" {
				fmt.Fprint(w, `<caps/>`)
				return
			}
			if q.Has("q") && !answers {
				fmt.Fprint(w, `<rss><channel/></rss>`)
				return
			}
			pages = append(pages, q.Get("offset"))
			fmt.Fprint(w, `<rss><channel>`)
			for n, x := range items {
				fmt.Fprintf(w, `<item><title>%s</title><guid>%s%s</guid><link>http://x/%d</link><size>300000000</size><pubDate>%s</pubDate></item>`, x, x, q.Get("offset"), n, now.Add(-time.Hour).Format(time.RFC1123Z))
			}
			fmt.Fprint(w, `</channel></rss>`)
		case "series":
			fmt.Fprint(w, `[{"id":1,"title":"The Show","monitored":true},{"id":2,"title":"Quiet Show","monitored":false}]`)
		case "series/1":
			fmt.Fprint(w, `{"title":"The Show","monitored":true,"runtime":30,"qualityProfileId":1}`)
		case "episode/11":
			fmt.Fprint(w, ep(11, 1, true))
		case "episode/12":
			fmt.Fprint(w, ep(12, 2, false))
		case "episode/21", "episode/31":
			fmt.Fprint(w, ep(21, 1, false))
		case "episode":
			on := `"seasonNumber":2,"monitored":true,"runtime":30,"airDateUtc":"2020-01-01T00:00:00Z"`
			switch q.Get("seasonNumber") {
			case "1":
				fmt.Fprint(w, "["+ep(11, 1, true)+","+ep(12, 2, false)+"]")
			case "2":
				fmt.Fprintf(w, `[{"id":21,%s},{"id":22,%s}]`, on, on)
			case "3": // the last one is still to come
				fmt.Fprintf(w, `[{"id":31,%s},{"id":32,"monitored":true,"runtime":30,"airDateUtc":"2120-01-01T00:00:00Z"}]`, on)
			}
		case "indexer":
			fmt.Fprintf(w, `[{"id":3,"name":"N (Prowlarr)","protocol":"usenet","enableRss":true,"enableInteractiveSearch":true,"fields":[{"name":"baseUrl","value":"http://%s/9/"}]},{"id":4,"name":"Off (Prowlarr)","protocol":"usenet","fields":[{"name":"baseUrl","value":"http://%s/8/"}]}]`, r.Host, r.Host)
		case "qualityprofile/1":
			fmt.Fprint(w, `{"items":[{"quality":{"id":3,"name":"WEB"},"allowed":true}],"cutoff":3}`)
		case "delayprofile", "qualitydefinition":
			fmt.Fprint(w, `[]`)
		case "config/indexer":
			fmt.Fprint(w, `{"maximumSize":1000}`)
		case "parse":
			parsed++
			name, id, quality := q.Get("title"), 1, `{"quality":{"id":3,"name":"WEB"}}`
			if strings.HasPrefix(name, "Quiet") {
				id = 2
			}
			if strings.Contains(name, "CAM") {
				quality = `{"quality":{"id":9,"name":"CAM"}}`
			}
			eps, full := `{"id":12,"seasonNumber":1}`, false
			if strings.Contains(name, "E01") {
				eps = `{"id":11,"seasonNumber":1}`
			} else if strings.Contains(name, "S02.") {
				eps, full = `{"id":21,"seasonNumber":2},{"id":22,"seasonNumber":2}`, true
			} else if strings.Contains(name, "S03.") {
				eps, full = `{"id":31,"seasonNumber":3},{"id":32,"seasonNumber":3}`, true
			} else if strings.Contains(name, "S01.") {
				eps, full = `{"id":11,"seasonNumber":1},{"id":12,"seasonNumber":1}`, true
			}
			fmt.Fprintf(w, `{"series":{"id":%d},"episodes":[%s],"parsedEpisodeInfo":{"quality":%s,"fullSeason":%v}}`, id, eps, quality, full)
		case "release/push":
			var in struct{ Title string }
			json.NewDecoder(r.Body).Decode(&in)
			pushed += in.Title
			fmt.Fprint(w, `[{"approved":true}]`)
		case "command":
			searched++
			fmt.Fprint(w, `{}`)
		default:
			w.WriteHeader(404)
		}
	}))
	defer web.Close()
	_, s := newArrWorld(t)
	s.engines = []*Engine{{ID: "sonarr", Name: "Sonarr", API: "v3", URL: web.URL, Key: "k"}, {ID: "prowlarr", Name: "Prowlarr", API: "v1", URL: web.URL, Key: "k"}}
	e := s.engine("sonarr")
	l, err := s.spot(context.Background(), e)
	if err != nil || len(l) != 6 {
		t.Fatal(err, l)
	}
	for _, x := range l {
		ok := x.f.Title == items[0] || x.f.Title == items[2]
		if ok == x.f.Rejected || x.pack == strings.Contains(x.f.Title, "E0") {
			t.Error(x.f.Title, x.pack, x.f.Rejections)
		}
	}
	if parsed != 7 {
		t.Error("names that can't match are read too:", parsed)
	}
	// The second round reads nothing again, and goes back no further than the first.
	parsed, pages = 0, nil
	if err := s.watchOnce(context.Background(), e); err != nil {
		t.Fatal(err)
	}
	if parsed != 0 || len(pages) != 1 {
		t.Error(parsed, pages)
	}
	if pushed != items[2] || searched != 1 {
		t.Error("offered", pushed, "searched", searched)
	}
	s.watchOnce(context.Background(), e)
	if pushed != items[2] || searched != 1 {
		t.Error("the same release counts twice")
	}
	// After a break it reads back, but not forever.
	pages = nil
	s.watcher.at["sonarr"] = now.Add(-24 * time.Hour)
	s.spot(context.Background(), e)
	if len(pages) != watchPages {
		t.Error(pages)
	}
	// One that was slow before still counts when it answers quickly now.
	answers = true
	s.finder.hush("N (Prowlarr)")
	if l, err := s.find(context.Background(), &target{Engine: "sonarr", Episode: 12}, false); err != nil || len(l) == 0 || s.finder.hushed("N (Prowlarr)") {
		t.Error(err, len(l))
	}
	if plain("The Café & Bar: 2") != "cafeandbar2" {
		t.Error(plain("The Café & Bar: 2"))
	}
}
