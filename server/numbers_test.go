package main

import (
	"encoding/json"
	"fmt"
	"testing"
	"time"
)

type season struct{ number, episodes, year int }

func listOf(name string, seasons ...season) map[epNumber]epFact {
	out, n := map[epNumber]epFact{}, 0
	for _, s := range seasons {
		for i := range s.episodes {
			n++
			out[epNumber{s.number, i + 1}] = epFact{fmt.Sprintf(name, n), time.Date(s.year, 1, 2+7*i, 1, 0, 0, 0, time.UTC)}
		}
	}
	return out
}

func TestRenumber(t *testing.T) {
	for name, c := range map[string]struct {
		own, maze map[epNumber]epFact
		same      int
		ahead     string
	}{
		"the same":              {listOf("E%d", season{1, 5, 2001}), listOf("E%d", season{1, 5, 2001}), 5, "map[]"},
		"seasons counted along": {listOf("E%d", season{7, 4, 2001}, season{8, 4, 2003}), listOf("E%d", season{7, 4, 2001}, season{11, 4, 2003}, season{12, 2, 2004}), 8, "map[{9 1}:E9 {9 2}:E10]"},
		"one season is two": {
			map[epNumber]epFact{{1, 1}: {"A", day(1)}, {1, 2}: {"B", day(8)}, {1, 3}: {"C", day(90)}, {1, 4}: {"D", day(97)}, {2, 1}: {"E", day(400)}},
			map[epNumber]epFact{{1, 1}: {"A", day(1)}, {1, 2}: {"B", day(8)}, {2, 1}: {"C", day(90)}, {2, 2}: {"D", day(97)}, {3, 1}: {"E", day(400)}, {3, 2}: {"F", day(407)}, {4, 1}: {"G", day(800)}}, 5, "map[{2 2}:F {3 1}:G]"},
		"names in another language": {listOf("E%d", season{1, 3, 2001}), listOf("Folge %d", season{1, 5, 2001}), 3, "map[{1 4}:Folge 4 {1 5}:Folge 5]"},
		"only planned":              {listOf("E%d", season{1, 1, 2001}), map[epNumber]epFact{{1, 1}: {"E1", day(1)}, {1, 2}: {"TBA", time.Time{}}}, 1, "map[]"},
		"nothing in common":         {listOf("E%d", season{1, 3, 2001}), listOf("X%d", season{4, 3, 2010}), 0, "map[]"},
		"all on one day":            {oneDay(1, 5), oneDay(1, 7), 5, "map[{1 6}:N6 {1 7}:N7]"},
	} {
		same, ahead := renumber(c.own, c.maze)
		names := map[epNumber]string{}
		for n, f := range ahead {
			names[n] = f.Name
		}
		if len(same) != c.same || fmt.Sprint(names) != c.ahead {
			t.Errorf("%s: %d the same, new: %v", name, len(same), names)
		}
	}
}

func day(n int) time.Time { return time.Date(2001, 1, n, 1, 0, 0, 0, time.UTC) }

func oneDay(s, n int) map[epNumber]epFact {
	out := map[epNumber]epFact{}
	for i := range n {
		out[epNumber{s, i + 1}] = epFact{fmt.Sprintf("N%d", i+1), day(1)}
	}
	return out
}

func TestForesee(t *testing.T) {
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.library, s.ledger = newLibrary(dir), newLedger(dir)
	ep := func(n int, name string, at time.Time) json.RawMessage {
		return json.RawMessage(fmt.Sprintf(`{"seasonNumber":1,"episodeNumber":%d,"title":%q,"airDateUtc":%q,"monitored":true}`, n, name, at.Format(time.RFC3339)))
	}
	m := &mazeShow{ID: 7, Names: map[string]string{}, Dates: map[string]time.Time{}}
	for i := range 4 {
		k := fmt.Sprintf("1x%d", i+1)
		m.Names[k], m.Dates[k] = fmt.Sprintf("N%d", i+1), day(1+7*i)
	}
	x := &shelfShow{List: []json.RawMessage{ep(1, "N1", day(1)), ep(2, "N2", day(8))}}
	h := &shelf{Titles: map[int]json.RawMessage{3: json.RawMessage(`{"title":"The Show","tvdbId":9,"status":"continuing"}`)}, Episodes: map[int]*shelfShow{3: x}, Dates: map[int]*mazeShow{9: m}}
	s.library.shelf["sonarr"] = h
	s.foresee()
	if len(h.Foreseen[3]) != 2 || h.Foreseen[3]["1x3"].Name != "N3" {
		t.Fatal(h.Foreseen)
	}
	first := h.Foreseen[3]["1x4"].At
	x.List = append(x.List, ep(3, "N3", day(15)))
	s.foresee()
	if h.Foreseen[3]["1x4"].At != first || len(h.Foreseen[3]) != 1 {
		t.Error("it forgets when it knew: ", h.Foreseen)
	}
	x.List = append(x.List, ep(4, "Something else", day(200)))
	s.foresee()
	d := s.ledger.day("sonarr")
	if d.Own["episodes numbered ahead"] != 1 || d.Left[leftNumber] != 1 || len(h.Foreseen) != 0 {
		t.Errorf("%+v %v", d, h.Foreseen)
	}
	// The count outlives a restart, and the same thing counts once a day.
	s.ledger.left("sonarr", leftNumber, "The Show S01E04", "again")
	s.ledger.save()
	again := newLedger(dir)
	if again.today("sonarr") != "did itself: episodes numbered ahead 1; left: numbering an episode 1" || len(again.Last) != 1 || again.Since != s.ledger.Since {
		t.Error(again.today("sonarr"), again.Last)
	}
}
