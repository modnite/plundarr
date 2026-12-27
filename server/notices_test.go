package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestNotices(t *testing.T) {
	dir := t.TempDir()
	if got := string(addNotices(dir, "sonarr", []byte(`[]`))); got != `[]` {
		t.Error("without a file:", got)
	}
	file := filepath.Join(dir, "notices.json")
	os.WriteFile(file, []byte(`[{"engine":"sonarr","message":"Our Show: unclear"},{"engine":"radarr","message":"Our Film"}]`), 0o600)
	got := string(addNotices(dir, "sonarr", []byte(`[{"source":"UpdateCheck","type":"ok"}]`)))
	if !strings.HasPrefix(got, `[{"source":"UpdateCheck","type":"ok"},{`) || !strings.Contains(got, "Our Show: unclear") || strings.Contains(got, "Our Film") {
		t.Error(got)
	}
	other := filepath.Join(dir, "notices-jellyfin.json")
	os.WriteFile(other, []byte(`[{"engine":"sonarr","source":"JellyfinFixCheck","message":"A fix"}]`), 0o600)
	got = string(addNotices(dir, "sonarr", []byte(`[]`)))
	if !strings.Contains(got, "Our Show: unclear") || !strings.Contains(got, `"A fix","source":"JellyfinFixCheck"`) || strings.Count(got, "IndexerLanguageCheck") != 1 {
		t.Error("two files:", got)
	}
	os.Mkdir(filepath.Join(dir, "notices"), 0o700)
	os.WriteFile(filepath.Join(dir, "notices", "x.json"), []byte(`[{"engine":"sonarr","message":"From the folder"}]`), 0o600)
	if got := string(addNotices(dir, "sonarr", []byte(`[]`))); !strings.Contains(got, "From the folder") {
		t.Error("the folder isn't read:", got)
	}
	os.RemoveAll(filepath.Join(dir, "notices"))
	os.WriteFile(file, []byte(`{broken`), 0o600)
	if got := string(addNotices(dir, "sonarr", []byte(`[]`))); !strings.Contains(got, "A fix") {
		t.Error("one broken file hides the other:", got)
	}
	os.Remove(other)
	if got := string(addNotices(dir, "sonarr", []byte(`[]`))); got != `[]` {
		t.Error("with a broken file:", got)
	}
}

func TestRefusals(t *testing.T) {
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.store.Change(func(d *data) {
		d.note(Event{EventType: "grabbed", MovieID: 4, Release: "Wrong.Language"}, Event{EventType: "grabbed", MovieID: 5, Release: "Fine"})
	})
	var id int
	s.store.Read(func(d *data) { id = d.Events[len(d.Events)-2].ID })
	os.WriteFile(filepath.Join(dir, "refused.json"), []byte(fmt.Sprintf(`[{"engine":"radarr","id":%d}]`, id)), 0o600)
	if n := s.refusals(dir, false); n != 1 {
		t.Fatal(n)
	}
	var failed []string
	s.store.Read(func(d *data) {
		for _, e := range d.Events {
			if e.EventType == "downloadFailed" {
				failed = append(failed, e.Release)
			}
		}
	})
	if len(failed) != 1 || failed[0] != "Wrong.Language" {
		t.Error(failed)
	}
	if n := s.refusals(dir, false); n != 0 {
		t.Error("read twice")
	}
}
