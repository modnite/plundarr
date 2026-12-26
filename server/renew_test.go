package main

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

func TestRenewFilm(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	now := time.Date(2026, 6, 1, 12, 0, 0, 0, time.UTC)
	old := raw(`{"title":"A","minimumAvailability":"released","status":"announced","isAvailable":false,"inCinemas":"2026-05-01T00:00:00Z","digitalRelease":"2026-09-01T00:00:00Z","images":[{"coverType":"poster","url":"/MediaCover/1/p.jpg","remoteUrl":"https://x/original/a.jpg"},{"coverType":"clearlogo","url":"/c"}],"path":"/movies/A","monitored":true}`)
	got := fieldsOf(renewFilm(old, nil, now))
	if string(got["status"]) != `"inCinemas"` || string(got["isAvailable"]) != "false" || string(got["releaseDate"]) != `"2026-09-01T00:00:00Z"` {
		t.Error("the day alone:", string(toRaw(got)))
	}
	d := fields{"title": raw(`"A"`), "digitalRelease": raw(`"2026-05-30T00:00:00Z"`), "overview": raw(`"New"`), "images": raw(`[{"coverType":"poster","url":"u","remoteUrl":"https://y/original/b.jpg"}]`)}
	got = fieldsOf(renewFilm(old, d, now))
	if string(got["status"]) != `"released"` || string(got["isAvailable"]) != "true" || got["inCinemas"] != nil || string(got["overview"]) != `"New"` || string(got["path"]) != `"/movies/A"` {
		t.Error("new details:", string(toRaw(got)))
	}
	if x := string(got["images"]); !strings.Contains(x, "b.jpg") || strings.Contains(x, "a.jpg") || !strings.Contains(x, "clearlogo") {
		t.Error("pictures:", x)
	}
	for want, days := range map[string]int{"inCinemas": 89, "released": 91} {
		f := fields{"inCinemas": toRaw(now.AddDate(0, 0, -days)), "minimumAvailability": raw(`"inCinemas"`)}
		if s, ok, _ := outBy(f, now); s != want || !ok {
			t.Error(days, "days after the cinemas:", s, ok)
		}
	}
}

func TestRenewShow(t *testing.T) {
	raw := func(s string) json.RawMessage { return json.RawMessage(s) }
	now := time.Date(2026, 6, 10, 12, 0, 0, 0, time.UTC)
	ep := func(id int, day, name string, file int) json.RawMessage {
		return toRaw(map[string]any{"id": id, "seasonNumber": 1, "episodeNumber": id, "title": name, "airDateUtc": day + "T01:00:00Z", "monitored": true, "episodeFileId": file, "hasFile": file > 0})
	}
	at := func(day string) time.Time { x, _ := time.Parse(time.RFC3339, day+"T01:00:00Z"); return x }
	h := &shelf{At: now.Add(-time.Hour), Titles: map[int]json.RawMessage{3: raw(`{"id":3,"title":"S","tvdbId":5,"status":"continuing","ended":false,"seasons":[{"seasonNumber":1,"monitored":true}],"statistics":{"sizeOnDisk":7}}`)},
		Episodes: map[int]*shelfShow{3: {Mark: 9, List: []json.RawMessage{ep(1, "2026-06-01", "One", 11), ep(2, "2026-06-08", "Two", 0), ep(3, "2026-06-15", "TBA", 0)}}}}
	h.Dates = map[int]*mazeShow{5: {ID: 1, At: now, Dates: map[string]time.Time{"1x1": at("2026-06-03"), "1x2": at("2026-06-08"), "1x3": at("2026-06-22")}, Names: map[string]string{"1x1": "Uno", "1x2": "Two", "1x3": "Three"}, About: &mazeAbout{Status: "Ended"}}}
	n, changed := h.renew(now)
	title := string(n.Titles[3])
	if changed != 1 || !strings.Contains(title, `"episodeCount":2,"episodeFileCount":1,"percentOfEpisodes":50,`) || !strings.Contains(title, `"nextAiring":"2026-06-15T01:00:00Z"`) || !strings.Contains(title, "continuing") {
		t.Error("the counts:", changed, title)
	}
	if again, changed := n.renew(now); changed != 0 {
		t.Error("changed again:", string(again.Titles[3]))
	}
	h.At = now.Add(-7 * time.Hour)
	n, _ = h.renew(now)
	third, first := string(n.Episodes[3].List[2]), string(n.Episodes[3].List[0])
	if !strings.Contains(third, `"Three"`) || !strings.Contains(third, "2026-06-22T") || !strings.Contains(first, `"One"`) || !strings.Contains(first, "2026-06-01T") || n.Episodes[3].Mark != 0 {
		t.Error("the episodes:", first, third)
	}
	if title := string(n.Titles[3]); !strings.Contains(title, `"status":"ended"`) || !strings.Contains(title, `"nextAiring":"2026-06-22T01:00:00Z"`) {
		t.Error("the show:", title)
	}
	if strings.Contains(string(h.Titles[3]), "nextAiring") {
		t.Error("the shelf in use was changed")
	}
}
