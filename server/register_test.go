package main

import (
	"encoding/json"
	"net/url"
	"strings"
	"testing"
)

func TestRegister(t *testing.T) {
	var r register
	p := &placing{to: "/shows/A/Season 1/A - S01E02.mkv", name: "A.S01E02-GRP", look: importable{Quality: json.RawMessage(`{"quality":{"id":3}}`), Languages: json.RawMessage(`[{"id":1}]`), Group: "GRP", Kind: "multiEpisode"}}
	p.look.Episodes = []struct{ ID int }{{12}, {13}}
	if r.tells("sonarr", "series") {
		t.Error("there is nothing to tell")
	}
	r.add("sonarr", 1, 1, p, 500)
	ask := func(engine, what, query, body string) string {
		q, _ := url.ParseQuery(query)
		return string(r.addTo(engine, what, q, []byte(body)))
	}
	show := `{"id":1,"seasons":[{"seasonNumber":0},{"seasonNumber":1,"statistics":{"episodeFileCount":1,"episodeCount":4,"totalEpisodeCount":4,"sizeOnDisk":100,"percentOfEpisodes":25}}],"statistics":{"episodeFileCount":1,"episodeCount":4,"totalEpisodeCount":4,"sizeOnDisk":100}}`
	var l []struct {
		ID         int
		Statistics struct {
			EpisodeFileCount, SizeOnDisk int
			PercentOfEpisodes            float64
		}
		Seasons []struct {
			Statistics struct{ EpisodeFileCount int }
		}
	}
	if got := ask("sonarr", "series", "", "["+show+`,{"id":2,"statistics":{"episodeFileCount":0}}]`); json.Unmarshal([]byte(got), &l) != nil || len(l) != 2 || l[0].Statistics.EpisodeFileCount != 3 || l[0].Statistics.SizeOnDisk != 600 || l[0].Statistics.PercentOfEpisodes != 75 || l[0].Seasons[1].Statistics.EpisodeFileCount != 3 || l[1].Statistics.EpisodeFileCount != 0 {
		t.Error(got)
	}
	got := ask("sonarr", "episode", "seriesId=1&includeEpisodeFile=true", `[{"id":11,"hasFile":false},{"id":12,"hasFile":false},{"id":13,"hasFile":false}]`)
	if strings.Count(got, `"hasFile":true`) != 2 || strings.Count(got, `"path":"/shows/A/Season 1/A - S01E02.mkv"`) != 2 || !strings.Contains(got, `"releaseType":"multiEpisode"`) {
		t.Error(got)
	}
	if got := ask("sonarr", "episode", "seriesId=1", `[{"id":12,"hasFile":false}]`); !strings.Contains(got, `"hasFile":true`) || strings.Contains(got, "episodeFile\"") {
		t.Error(got)
	}
	if got := ask("sonarr", "episodefile", "seriesId=1", `[{"id":5,"path":"/x"}]`); strings.Count(got, `"path"`) != 2 || !strings.Contains(got, `"relativePath":"Season 1/A - S01E02.mkv"`) {
		t.Error(got)
	}
	for _, c := range [][3]string{{"episodefile", "seriesId=2", `[{"id":5}]`}, {"episodefile", "", `[]`}, {"series", "", `{"message":"down"}`}, {"series/2", "", `{"id":2}`}, {"episode", "", "no json"}} {
		if got := ask("sonarr", c[0], c[1], c[2]); got != c[2] {
			t.Error(c, got)
		}
	}
	r.known("sonarr", p.to, 500)
	if r.tells("sonarr", "series") {
		t.Error("Sonarr has it by now")
	}
	r.add("radarr", 4, 0, &placing{to: "/films/F/F.mkv", look: importable{Quality: json.RawMessage(`{}`), Languages: json.RawMessage(`[]`)}}, 9)
	if got := ask("radarr", "movie", "", `[{"id":3,"hasFile":false},{"id":4,"hasFile":false}]`); strings.Count(got, `"hasFile":true`) != 1 || !strings.Contains(got, `"movieFile":{`) {
		t.Error(got)
	}
}
