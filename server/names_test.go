package main

import (
	"encoding/json"
	"fmt"
	"testing"
	"time"
)

func TestReadRelease(t *testing.T) {
	for name, want := range map[string]string{
		"Some.Film.2021.1080p.BluRay.x265-GRP":             "Some Film|2021|-1 []|Bluray-1080p|1|GRP",
		"Some Film (2021) UNRATED 2160p WEB-DL DDP5.1-GRP": "Some Film|2021|-1 []|WEBDL-2160p|1|GRP",
		"2012.2009.720p.WEBRip.x264-GRP":                   "2012|2009|-1 []|WEBRip-720p|1|GRP",
		"Some.Film.2021.PROPER.1080p.UHD.BluRay.x265-GRP":  "Some Film|2021|-1 []|Bluray-1080p|2|GRP",
		"Some.Film.2021.2160p.UHD.BluRay.REMUX.HEVC-GRP":   "Some Film|2021|-1 []|Remux-2160p|1|GRP",
		"Some.Film.2021.CAM.x264-GRP":                      "Some Film|2021|-1 []|CAM|1|GRP",
	} {
		r := readRelease(name, true)
		if got := fmt.Sprintf("%s|%d|%d %v|%s|%d|%s", r.Title, r.Year, r.Season, r.Episodes, r.Quality.Quality.Name, r.Version, r.Group); got != want || r.Odd {
			t.Errorf("%s: %s, not %s", name, got, want)
		}
	}
	for name, want := range map[string]string{
		"The.Show.S01E02.1080p.WEB.h264-GRP":           "The Show|1 [2] false|WEBDL-1080p|1",
		"The.Show.S01E02E03.720p.HDTV.x264-GRP":        "The Show|1 [2 3] false|HDTV-720p|1",
		"The Show 2x05 720p WEB-DL-GRP":                "The Show|2 [5] false|WEBDL-720p|1",
		"The.Show.S03.1080p.BluRay.x265-GRP":           "The Show|3 [] true|Bluray-1080p|1",
		"The.Show.S01E02.REPACK.1080p.WEBRip.x265-GRP": "The Show|1 [2] false|WEBRip-1080p|2",
	} {
		r := readRelease(name, false)
		if got := fmt.Sprintf("%s|%d %v %v|%s|%d", r.Title, r.Season, r.Episodes, r.Whole, r.Quality.Quality.Name, r.Version); got != want || r.Odd {
			t.Errorf("%s: %s, not %s", name, got, want)
		}
	}
	// These are for Sonarr.
	for _, name := range []string{"The Show S2 17 [1080p HEVC]", "The.Show.2024.07.08.720p.WEB.h264-GRP", "The.Show.S03.Special.A.Talk.720p.HDTV.x264-GRP", "The Show - 11 (S01E11) 1080p WEB-DL", "The.Show.S01-S03.1080p.BluRay-GRP", "The Show 101 1080p WEB-DL"} {
		if r := readRelease(name, false); !r.Odd {
			t.Errorf("%s is taken for %+v", name, r)
		}
	}
}

func TestBook(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	formats := `[{"id":5,"name":"HEVC","specifications":[{"implementation":"ReleaseTitleSpecification","fields":[{"name":"value","value":"(?i)\\bx265\\b"}]}]}]`
	h := &shelf{At: time.Now(), Formats: raw(formats), Profiles: raw(`[{"id":1,"formatItems":[{"format":5,"score":25}]}]`),
		Titles: map[int]json.RawMessage{
			1: raw(`{"id":1,"title":"Some Film","year":2021,"qualityProfileId":1,"originalLanguage":{"id":1,"name":"English"},"alternateTitles":[{"title":"Other Name"}]}`),
			2: raw(`{"id":2,"title":"Twin","year":2001,"originalLanguage":{"id":1,"name":"English"}}`),
			3: raw(`{"id":3,"title":"Twin","year":2011,"originalLanguage":{"id":1,"name":"English"}}`)}}
	b := newBook(h, true)
	p := b.read("Other.Name.2021.1080p.BluRay.x265-GRP")
	if p == nil || p.Movie.ID != 1 || p.Score != 25 || string(p.Formats) != `[{"id":5,"name":"HEVC"}]` {
		t.Errorf("%+v", p)
	}
	for _, name := range []string{"Some.Film.2020.1080p.BluRay.x265-GRP", "Twin.2001.1080p.BluRay.x265-GRP", "Some.Film.2021.FRENCH.1080p.BluRay.x265-GRP", "Some.Film.2021.1080p.BluRay.AVC-GRP",
		"Unheard.Of.2021.1080p.BluRay.x265-GRP", "[Sub] Some Film 2021 1080p BluRay x265", "Some.Film.2021.BluRay.x265-GRP", "Some.Film.2021.1080p.HDTV.WEBRip.x265-GRP"} {
		if p := b.read(name); p != nil {
			t.Errorf("%s isn't left to Radarr: %+v", name, p)
		}
	}
	show := &shelf{At: time.Now(), Formats: raw(`[]`), Titles: map[int]json.RawMessage{7: raw(`{"id":7,"title":"The Show","year":2020,"seriesType":"standard","originalLanguage":{"id":1}}`), 8: raw(`{"id":8,"title":"Scene","seriesType":"standard","useSceneNumbering":true,"originalLanguage":{"id":1}}`)},
		Episodes: map[int]*shelfShow{7: {List: []json.RawMessage{raw(`{"id":71,"seasonNumber":1,"episodeNumber":1}`), raw(`{"id":72,"seasonNumber":1,"episodeNumber":2}`)}}, 8: {List: []json.RawMessage{raw(`{"id":81,"seasonNumber":1,"episodeNumber":1}`)}}}}
	b = newBook(show, false)
	if p := b.read("The.Show.S01E02.1080p.WEB-DL.x264-GRP"); p == nil || len(p.Episodes) != 1 || p.Episodes[0].ID != 72 {
		t.Errorf("%+v", p)
	}
	if p := b.read("The.Show.S01.1080p.WEB-DL.x264-GRP"); p == nil || len(p.Episodes) != 2 || !p.ShowInfo.FullSeason {
		t.Errorf("%+v", p)
	}
	for _, name := range []string{"The.Show.S01E09.1080p.WEB-DL.x264-GRP", "Scene.S01E01.1080p.WEB-DL.x264-GRP"} {
		if b.read(name) != nil {
			t.Error(name)
		}
	}
	// A kind of format that doesn't go by the name leaves everything to them.
	h.Formats = raw(`[{"id":5,"name":"Size","specifications":[{"implementation":"SizeSpecification","fields":[]}]}]`)
	if newBook(h, true).read("Some.Film.2021.1080p.BluRay.x265-GRP") != nil {
		t.Error("formats that can't be judged are passed over")
	}
}
