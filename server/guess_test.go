package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

// Names that are left to Radarr and Sonarr are read by Plundarr too, to compare, and because they may not be there.
func TestGuess(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	lang := `"originalLanguage":{"id":1,"name":"English"}`
	films := &shelf{At: time.Now(), Formats: raw(`[]`), Profiles: raw(`[]`), Titles: map[int]json.RawMessage{
		1: raw(`{"id":1,"title":"Megamind","year":2010,` + lang + `}`), 2: raw(`{"id":2,"title":"2012","year":2009,` + lang + `}`)}}
	shows := &shelf{At: time.Now(), Formats: raw(`[]`), Profiles: raw(`[]`), Titles: map[int]json.RawMessage{
		3: raw(`{"id":3,"title":"Futurama","year":1999,"seriesType":"standard",` + lang + `}`), 4: raw(`{"id":4,"title":"Frieren: Beyond Journey's End","year":2023,"seriesType":"anime",` + lang + `,"alternateTitles":[{"title":"Sousou no Frieren"}]}`)},
		Episodes: map[int]*shelfShow{}}
	for id := 3; id <= 4; id++ {
		x := &shelfShow{}
		for n := range 40 {
			x.List = append(x.List, raw(fmt.Sprintf(`{"id":%d,"seasonNumber":%d,"episodeNumber":%d,"absoluteEpisodeNumber":%d}`, id*100+n+1, n/28+1, n%28+1, n+1)))
		}
		shows.Episodes[id] = x
	}
	for name, want := range map[string]string{
		"Мегамозг / Megamind (2010) BDRip 720p":                                    "1 [] Bluray-720p",
		"Megamind 2011 1080p WEB-DL H264-GRP":                                      "1 [] WEBDL-1080p",
		"Megamind 2010 1080p BluRay EN/FR x264-GRP":                                "1 [] Bluray-1080p",
		"Megamind.2010.COMPLETE.BLURAY-GRP":                                        "1 [] BR-DISK",
		"Megamind 2016 1080p WEB-DL H264-GRP":                                      "",
		"Another Film 2010 1080p WEB-DL H264-GRP":                                  "",
		"Futurama (1999) S02 (1080p DSNP WEB-DL x265 GRP)":                         "3 12 WEBDL-1080p",
		"[SubsPlease] Sousou no Frieren - 06 (1080p)":                              "4 [406] HDTV-1080p",
		"Sousou no Frieren 30 [720p][ABCD1234]":                                    "4 [430] HDTV-720p",
		"[SubsPlease] Sousou no Frieren S2 - 03 (480p)":                            "4 [431] SDTV",
		"Sousou no Frieren 2nd Season  03 [720p CR WEB DL AVC AAC]":                "4 [431] WEBDL-720p",
		"Frieren Beyond Journeys End S01E06 v2 1080p WEB-DL x264-GRP":              "4 [406] WEBDL-1080p",
		"Futurama Seasons 1-7":                                                     "",
		"[YE] Sousou no Frieren - 01-28 END (BS4 1280x720 x265)":                   "",
		"[GRP] Sousou no Frieren | Frieren Beyond Journeys End S02 [BD1080p x265]": "4 12 Bluray-1080p",
	} {
		b := newBook(shows, false)
		if want == "" || want[0] < '3' {
			b = newBook(films, true)
			if want == "" && b.guess(name) == nil {
				b = newBook(shows, false)
			}
		}
		p, got := b.guess(name), ""
		if p != nil && p.Movie != nil {
			got = fmt.Sprint(p.Movie.ID, " [] ", p.MovieInfo.Quality.Quality.Name)
		} else if p != nil {
			var eps []int
			for _, e := range p.Episodes {
				eps = append(eps, e.ID)
			}
			got = fmt.Sprint(p.Series.ID, " ", eps, " ", p.ShowInfo.Quality.Quality.Name)
			if len(eps) > 2 {
				got = fmt.Sprint(p.Series.ID, " ", len(eps), " ", p.ShowInfo.Quality.Quality.Name)
			}
		}
		if got != want {
			t.Errorf("%s: %q, not %q", name, got, want)
		}
	}

	// In use: the answer of Sonarr counts and is compared; without one, Plundarr's own does.
	answer, away := `{"parsedEpisodeInfo":{"quality":{"quality":{"id":9,"name":"HDTV-1080p"}}},"series":{"id":4},"episodes":[{"id":406,"seasonNumber":1}]}`, false
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if away {
			panic(http.ErrAbortHandler)
		}
		w.Write([]byte(answer))
	}))
	defer web.Close()
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.library, s.ledger = newLibrary(dir), newLedger(dir)
	s.library.shelf["sonarr"] = shows
	e := &Engine{ID: "sonarr", Name: "Sonarr", API: "v3", URL: web.URL, Key: "k"}
	ask := func(name string) (int, string) {
		p, err := s.parse(t.Context(), e, name)
		if err != nil {
			return 0, s.ledger.today("sonarr")
		}
		return p.Series.ID, s.ledger.today("sonarr")
	}
	name := "[SubsPlease].Sousou.no.Frieren.S1.-.06.(1080p)"
	if id, said := ask(name); id != 4 || said != "did itself: names read, checked 1; left: nothing" {
		t.Error(id, said)
	}
	answer = `{"parsedEpisodeInfo":{"quality":{"quality":{"id":9,"name":"HDTV-1080p"}}},"series":{"id":4},"episodes":[{"id":407,"seasonNumber":1}]}`
	if id, said := ask(name); id != 4 || said != "did itself: names read, checked 1; left: reading a name 1" {
		t.Error(id, said, s.ledger.Last)
	}
	away = true
	if id, said := ask(name); id != 4 || said != "did itself: names read 1, names read, checked 1; left: reading a name 1" {
		t.Error(id, said)
	}
	if id, _ := ask("Futurama Seasons 1-7"); id != 0 {
		t.Error("read without anyone knowing it")
	}
}

func TestCheckLook(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	_, s := newArrWorld(t)
	s.ledger = newLedger(t.TempDir())
	e := &Engine{ID: "radarr", Name: "Radarr"}
	b := newBook(&shelf{At: time.Now(), Formats: raw(`[]`), Profiles: raw(`[]`), Titles: map[int]json.RawMessage{1: raw(`{"id":1,"title":"Megamind","year":2010,"originalLanguage":{"id":1,"name":"English"}}`)}}, true)
	is := func(id int, quality, format string) importable {
		return importable{Path: "a.mkv", Movie: &arrMedia{ID: id}, Quality: raw(`{"quality":{"id":1,"name":"` + quality + `"}}`), Formats: []json.RawMessage{raw(format)}}
	}
	base := is(1, "Bluray-720p", `{"id":3}`)
	for _, c := range []struct {
		o    importable
		same bool
	}{{is(1, "Bluray-720p", `{"id":3,"name":"x"}`), true}, {is(2, "Bluray-720p", `{"id":3}`), false}, {is(1, "WEBDL-720p", `{"id":3}`), false}, {is(1, "Bluray-720p", `{"id":4}`), false}} {
		if why := base.unlike(&c.o); (why == "") != c.same {
			t.Error(why, c)
		}
	}
	// A file that can't be opened counts as left, with both reasons.
	s.checkLook(e, b, Sent{Title: "Megamind (2010) [720p] [YTS]"}, []string{"a.mkv"}, []importable{base}, "its group isn't clear")
	if l := s.ledger.Last; len(l) != 1 || l[0].Why[:22] != "its group isn't clear;" {
		t.Error(l)
	}
}
