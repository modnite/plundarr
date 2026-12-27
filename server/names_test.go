package main

import (
	"encoding/json"
	"fmt"
	"slices"
	"strings"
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
	for _, name := range []string{"Some.Film.2020.1080p.BluRay.x265-GRP", "Twin.2001.1080p.BluRay.x265-GRP", "Some.Film.2021.1080p.BluRay.AVC-GRP", "Some_Film_2021_FRENCH_1080p_BluRay_x265-GRP", "Some.Film.2021.PT-BR.1080p.BluRay.x265-GRP",
		"Unheard.Of.2021.1080p.BluRay.x265-GRP", "[Sub] Some Film 2021 1080p BluRay x265"} {
		if p := b.read(name); p != nil {
			t.Errorf("%s isn't left to Radarr: %+v", name, p)
		}
	}
	if p := b.guess("Twin.2011.REPACK.UHD.BluRay.2160p.DDP.7.1.DV.HDR.x265-GRP"); p == nil || p.Movie.ID != 3 {
		t.Errorf("%+v", p)
	}
	if p := b.guess("Twin.2005.1080p.BluRay.x265-GRP"); p != nil {
		t.Errorf("%+v", p)
	}
	if p := b.read("Some.Film.2021.FRENCH.1080p.BluRay.x265-GRP"); p == nil || string(p.Languages) != `[{"id":2,"name":"French"}]` {
		t.Errorf("%+v", p)
	}
	// A title that has the word a format looks for.
	h.Titles[4] = raw(`{"id":4,"title":"The x265 Story","year":2012,"qualityProfileId":1,"originalLanguage":{"id":1,"name":"English"}}`)
	if p := newBook(h, true).read("The.x265.Story.2012.1080p.BluRay.x264-GRP"); p == nil || p.Score != 0 {
		t.Errorf("%+v", p)
	}
	show := &shelf{At: time.Now(), Formats: raw(`[]`), Titles: map[int]json.RawMessage{7: raw(`{"id":7,"title":"The Show","year":2020,"seriesType":"standard","originalLanguage":{"id":1}}`), 9: raw(`{"id":9,"title":"Heroes 97","year":2024,"seriesType":"standard","originalLanguage":{"id":1},"alternateTitles":[{"title":"Heroes Again"}]}`), 8: raw(`{"id":8,"title":"Scene","seriesType":"standard","useSceneNumbering":true,"originalLanguage":{"id":1}}`)},
		Episodes: map[int]*shelfShow{7: {List: []json.RawMessage{raw(`{"id":71,"seasonNumber":1,"episodeNumber":1}`), raw(`{"id":72,"seasonNumber":1,"episodeNumber":2}`)}}, 9: {List: []json.RawMessage{raw(`{"id":91,"seasonNumber":1,"episodeNumber":4}`)}}, 8: {List: []json.RawMessage{raw(`{"id":81,"seasonNumber":1,"episodeNumber":1}`)}}}}
	b = newBook(show, false)
	if p := b.read("The.Show.S01E02.1080p.WEB-DL.x264-GRP"); p == nil || len(p.Episodes) != 1 || p.Episodes[0].ID != 72 {
		t.Errorf("%+v", p)
	}
	if p := b.read("The.Show.S01.1080p.WEB-DL.x264-GRP"); p == nil || len(p.Episodes) != 2 || !p.ShowInfo.FullSeason {
		t.Errorf("%+v", p)
	}
	for _, name := range []string{"Heroes.97.S01E04.1080p.WEB.H264-GRP", "Heroes.97.2024.S01E04.1080p.WEB.H264-GRP", "Heroes Again S01E04 XviD-GRP"} {
		if p := b.read(name); p == nil || p.Series.ID != 9 {
			t.Errorf("%s: %+v", name, p)
		}
	}
	for _, name := range []string{"Heroes.Again.2024.S01E04.1080p.WEB.H264-GRP", "Heroes.97.2020.S01E04.1080p.WEB.H264-GRP", "The.Show.S01E09.1080p.WEB-DL.x264-GRP"} {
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

// The rule on cdsrv: English, or what a Japanese or Korean show and a foreign film were made in.
func TestLanguageFormats(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	rule := func(value int, negate bool) string {
		return fmt.Sprintf(`{"implementation":"LanguageSpecification","negate":%t,"required":true,"fields":[{"name":"value","value":%d},{"name":"exceptLanguage","value":false}]}`, negate, value)
	}
	formats := func(l ...string) json.RawMessage {
		for i := range l {
			l[i] = fmt.Sprintf(`{"id":%d,"name":"%d","specifications":[%s]}`, i+1, i+1, l[i])
		}
		return raw("[" + strings.Join(l, ",") + "]")
	}
	profile := raw(`[{"id":1,"formatItems":[{"format":1,"score":-10000},{"format":2,"score":10000},{"format":3,"score":10000},{"format":4,"score":25}]}]`)
	hevc := `{"implementation":"ReleaseTitleSpecification","fields":[{"name":"value","value":"x265"}]}`
	english := rule(1, true)
	one := func(id int, title string, language int) json.RawMessage {
		return raw(fmt.Sprintf(`{"id":%d,"title":%q,"year":2011,"qualityProfileId":1,"seriesType":"standard","originalLanguage":{"id":%d,"name":"x"}}`, id, title, language))
	}
	episode := &shelfShow{List: []json.RawMessage{raw(`{"id":1,"seasonNumber":1,"episodeNumber":2}`)}}
	shows := &shelf{At: time.Now(), Profiles: profile, Titles: map[int]json.RawMessage{1: one(1, "Our Show", 1), 2: one(2, "Demon School", 8), 3: one(3, "Sweet House", 21), 4: one(4, "Le Voleur", 2)},
		Episodes: map[int]*shelfShow{1: episode, 2: episode, 3: episode, 4: episode},
		Formats:  formats(english, rule(-2, false)+","+rule(8, false)+","+english, rule(-2, false)+","+rule(21, false)+","+english, hevc)}
	films := &shelf{At: time.Now(), Profiles: profile, Titles: map[int]json.RawMessage{1: one(1, "Our Film", 1), 2: one(2, "Laberinto", 3)},
		Formats: formats(english, rule(-2, false)+","+english)}
	for _, x := range []struct {
		of    *shelf
		name  string
		score int
	}{
		{shows, "Our.Show.S01E02.Der.Fall.German.DVDRip.XviD-GRP", -10000},
		{shows, "Our.Show.S01E02.ITA.DLMux.x265-GRP", -9975},
		{shows, "Our.Show.S01E02.1080p.WEB-DL.x265-GRP", 25},
		{shows, "Our.Show.S01E02.ITA.ENG.1080p.WEB-DL.x264-GRP", 0},
		{shows, "Our.Show.S01E02.Japanese.1080p.WEB-DL.x264-GRP", -10000},
		{shows, "Demon.School.S01E02.1080p.WEB-DL.x264-GRP", 0},
		{shows, "Demon.School.S01E02.English.1080p.WEB-DL.x264-GRP", 0},
		{shows, "Demon.School.S01E02.FRENCH.1080p.WEB-DL.x264-GRP", -10000},
		{shows, "Sweet.House.S01E02.KOREAN.1080p.WEB-DL.x264-GRP", 0},
		{shows, "Le.Voleur.S01E02.FRENCH.1080p.WEB-DL.x264-GRP", -10000},
		{shows, "Le.Voleur.S01E02.ENGLISH.1080p.WEB-DL.x264-GRP", 0},
		{films, "Our.Film.2011.FRENCH.1080p.BluRay.x264-GRP", -10000},
		{films, "Our.Film.2011.1080p.BluRay.x264-GRP", 0},
		{films, "Laberinto.2011.1080p.BluRay.x264-GRP", 0},
		{films, "Laberinto.2011.FRENCH.1080p.BluRay.x264-GRP", -10000},
	} {
		if p := newBook(x.of, x.of == films).read(x.name); p == nil || p.Score != x.score {
			t.Errorf("%s: %+v", x.name, p)
		}
	}
}

func TestReadQuality(t *testing.T) {
	for name, want := range map[string][2]string{ // in Radarr's words and in Sonarr's
		"X.720p.WEB.HEVC.x265-GRP":    {"WEBDL-720p", "WEBDL-720p"},
		"X.1080p.[WEB].x265-GRP":      {"WEBDL-1080p", "WEBDL-1080p"},
		"X.1080p.WEB-Rip.x264-GRP":    {"WEBDL-1080p", "WEBDL-1080p"},
		"X.720p.WEB-Rip.x264-GRP":     {"WEBRip-720p", "WEBDL-720p"},
		"X.1080p.BluRay.AVC-GRP":      {"BR-DISK", "Bluray-1080p"},
		"X.1080p.BluRay.HEVC-GRP":     {"Bluray-1080p", "Bluray-1080p"},
		"X.UHD.BluRay.1080p.x265-GRP": {"Bluray-1080p", "Bluray-1080p"},
		"X.4K.WEB-DL.x265-GRP":        {"WEBDL-480p", "WEBDL-480p"},
		"X.BluRay.REMUX.x265-GRP":     {"Remux-1080p", "Bluray-1080p Remux"},
		"X.720p.BRRip.XviD-GRP":       {"Bluray-720p", "Bluray-720p"},
		"X.720p.BluRay.XviD-GRP":      {"Bluray-480p", "Bluray-480p"},
		"X.576p.BDRip.x264-GRP":       {"Bluray-576p", "Bluray-480p"},
		"X.1080p.HDCAM.x264-GRP":      {"CAM", "HDTV-1080p"},
		"X.NTSC.x265-GRP":             {"Unknown", "DVD"},
		"X.DVD9-GRP":                  {"DVD-R", "Unknown"},
		"X.2160p.PDTV.x264-GRP":       {"SDTV", "SDTV"},
		"X.HDTV.MPEG-2-GRP":           {"Raw-HD", "Raw-HD"},
		"X.x264-GRP":                  {"SDTV", "SDTV"},
		"X-GRP":                       {"Unknown", "Unknown"},
	} {
		for n, film := range []bool{true, false} {
			if q, _ := readQuality(name, film); q.Quality.Name != want[n] {
				t.Errorf("%s (film %v): %s, not %s", name, film, q.Quality.Name, want[n])
			}
		}
	}
}

func TestReadLanguages(t *testing.T) {
	own := json.RawMessage(`{"id":8,"name":"Japanese"}`)
	for name, want := range map[string]string{
		".1080p.BluRay-GRP":             "Japanese",
		".MULTi.1080p.BluRay-GRP":       "Japanese",
		".ITA.ENG.1080p.BluRay-GRP":     "English Italian",
		".German.DL.1080p.BluRay-GRP":   "German Japanese",
		".German.1080p.WEB-DL.x264-GRP": "German",
		".GERMAN.WEB-DL.x264-GRP":       "German",
		".PL.1080p.BluRay-GRP":          "Polish",
		".pl.1080p.BluRay-GRP":          "Japanese",
		".PL.SUBS.1080p.BluRay-GRP":     "Japanese",
		".HebDub.1080p.BluRay-GRP":      "Hebrew",
		".TRUEFRENCH.1080p.BluRay-GRP":  "French",
	} {
		raw, _ := readLanguages(name, true, own)
		var l []struct{ Name string }
		json.Unmarshal(raw, &l)
		var got []string
		for _, x := range l {
			got = append(got, x.Name)
		}
		slices.Sort(got)
		if s := strings.Join(got, " "); s != want {
			t.Errorf("%s: %s, not %s", name, s, want)
		}
	}
}
