package main

import (
	"encoding/json"
	"fmt"
	"slices"
	"testing"
	"time"
)

// Releases don't always number a show the way its own list does.
func TestNumbers(t *testing.T) {
	list := []json.RawMessage{json.RawMessage(`{"id":1,"seasonNumber":0,"episodeNumber":1,"absoluteEpisodeNumber":2}`)}
	for n := 1; n <= 20; n++ { // one long season, that releases call two
		season, no := 1, n
		if n > 10 {
			season, no = 2, n-10
		}
		list = append(list, json.RawMessage(fmt.Sprintf(`{"id":%d,"seasonNumber":1,"episodeNumber":%d,"absoluteEpisodeNumber":%d,"sceneSeasonNumber":%d,"sceneEpisodeNumber":%d}`, 100+n, n, n, season, no)))
	}
	list = append(list, json.RawMessage(`{"id":201,"seasonNumber":2,"episodeNumber":1,"absoluteEpisodeNumber":21}`))
	h := &shelf{At: time.Now(), Formats: json.RawMessage(`[]`), Titles: map[int]json.RawMessage{
		7: json.RawMessage(`{"id":7,"title":"Long Trip","year":2020,"seriesType":"standard","useSceneNumbering":true,"originalLanguage":{"id":8,"name":"Japanese"},"alternateTitles":[{"title":"Long Trip S2","sceneSeasonNumber":2},{"title":"Long Trip","sceneSeasonNumber":2}]}`),
		8: json.RawMessage(`{"id":8,"title":"Torn","year":2020,"seriesType":"standard","useSceneNumbering":true,"originalLanguage":{"id":1,"name":"English"},"alternateTitles":[{"title":"Torn","sceneOrigin":"tvdb","comment":"FLUX / NTb"}]}`),
	}, Episodes: map[int]*shelfShow{7: {List: list}, 8: {List: list}}}
	b := newBook(h, false)
	for name, want := range map[string]string{
		"[SubsPlease] Long Trip - 05 (1080p) [ABCD1234].mkv":     "[105]",
		"[SubsPlease] Long Trip - 02v2 (1080p) [ABCD1234].mkv":   "[102]",
		"[Some-Raws] Long Trip - 21 [BD 1080p HEVC][Dual-Audio]": "[201]",
		"[SubsPlease] Long Trip - 99 (1080p) [ABCD1234].mkv":     "",
		"[SubsPlease] Long Trip S2 - 05 (1080p) [ABCD1234].mkv":  "",
		"[SubsPlease] Long Trip - 05 ~ 07 (1080p) [ABCD1234]":    "",
		"Long.Trip.S02E03.1080p.WEB.H264-GRP":                    "[113]",
		"Long.Trip.S01E12.1080p.WEB.H264-GRP":                    "[112]", // nothing has that number, so it is the show's own
		"Torn.S02E01.1080p.WEB.H264-NTb":                         "[201]",
		"Torn.S01E01.1080p.WEB.H264-GRP":                         "[101]", // the same by either
		"Torn.S02E01.1080p.WEB.H264-GRP":                         "",
	} {
		got := ""
		if p := b.read(name); p != nil {
			ids := []int{}
			for _, e := range p.Episodes {
				ids = append(ids, e.ID)
			}
			got = fmt.Sprint(ids)
		}
		if got != want {
			t.Errorf("%s: %s, not %s", name, got, want)
		}
	}
	if p := b.read("Long.Trip.S02.1080p.WEB.H264-GRP"); p == nil || len(p.Episodes) != 10 || !slices.Contains(p.Episodes, parsedEpisode{120, 1}) {
		t.Errorf("%+v", p)
	}
	if r := readRelease("[SubsPlease] Long Trip - 05v2 (1080p) [ABCD1234].mkv", false); r.Group != "SubsPlease" || r.Version != 2 || r.Running != 5 {
		t.Errorf("%+v", r)
	}
}
