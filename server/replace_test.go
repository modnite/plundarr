package main

import (
	"fmt"
	"os"
	"path/filepath"
	"testing"
)

// withOld gives the film a file.
func (a *arrWorld) withOld(t *testing.T, name string) {
	a.old, a.have = a.root+"/movies/Plan 9 (1957)/"+name, true
	os.MkdirAll(filepath.Dir(a.old), 0o755)
	if err := os.WriteFile(a.old, []byte("old"), 0o644); err != nil {
		t.Fatal(err)
	}
}

func (a *arrWorld) files() string {
	l, _ := os.ReadDir(a.root + "/movies/Plan 9 (1957)")
	out := ""
	for _, f := range l {
		raw, _ := os.ReadFile(a.root + "/movies/Plan 9 (1957)/" + f.Name())
		out += f.Name() + "=" + string(raw) + ";"
	}
	return out
}

func TestReplace(t *testing.T) {
	const same, other = "Plan 9 (1957) Bluray-1080p.mkv", "Plan 9 (1957) HDTV-720p.avi"
	for n, name := range []string{same, other, same, other} {
		a, s := newArrWorld(t)
		a.quick = n > 1
		if err := sendOne(t, a, s); err != nil {
			t.Fatal(err)
		}
		dir := a.finish(t)
		a.withOld(t, name)
		follow(s)
		if got := a.files(); got != same+"=film;" {
			t.Error(name, got, a.calls)
		}
		if _, err := os.Stat(dir); err == nil {
			t.Error("the download's folder is still there")
		}
		if got := fmt.Sprint(kinds(s)); got != "[grabbed downloadFolderImported]" {
			t.Error(got)
		}
	}
}

func TestReplaceLeft(t *testing.T) {
	const old = "Plan 9 (1957) HDTV-720p.avi"
	for why, change := range map[string]func(*arrWorld){
		"a recycle bin": func(a *arrWorld) { a.bin = "/bin" },
		"subtitles": func(a *arrWorld) {
			os.WriteFile(filepath.Dir(a.old)+"/Plan 9 (1957) HDTV-720p.en.srt", []byte("s"), 0o644)
		},
		"not better":    func(a *arrWorld) { a.reject = "Not an upgrade for existing movie file" },
		"another place": func(a *arrWorld) { a.old = a.root + "/movies/x.avi"; os.WriteFile(a.old, []byte("old"), 0o644) },
		"not there":     func(a *arrWorld) { os.Remove(a.old) },
	} {
		a, s := newArrWorld(t)
		if err := sendOne(t, a, s); err != nil {
			t.Fatal(err)
		}
		a.finish(t)
		a.withOld(t, old)
		change(a)
		follow(s)
		if a.did("DELETE moviefile/9") {
			t.Error(why, "the old file is gone")
		}
		if _, err := os.Stat(a.video); err != nil {
			t.Error(why, "the new file is gone")
		}
		if got := fmt.Sprint(kinds(s)); got != "[grabbed]" {
			t.Error(why, got)
		}
	}
}

func TestReplaceWaits(t *testing.T) {
	a, s := newArrWorld(t)
	if err := sendTorrentTo(a, s, "torrent"); err != nil {
		t.Fatal(err)
	}
	a.finish(t)
	a.withOld(t, "Plan 9 (1957) HDTV-720p.avi")
	a.qb = fmt.Sprintf(`{"hash":%q,"progress":1,"state":"stalledUP","category":"movies","content_path":%q}`, testHash, a.video)
	s.store.Change(func(d *data) { d.JellyfinKey = "k" })
	a.seen = a.old
	followT(s)
	if a.did("DELETE moviefile/9") || a.files() != "Plan 9 (1957) HDTV-720p.avi=old;" {
		t.Error("taken away from under someone: ", a.files())
	}
	a.seen = "/another"
	s.waits.Clear()
	followT(s)
	if got := a.files(); got != "Plan 9 (1957) Bluray-1080p.mkv=film;" {
		t.Error(got)
	}
	if _, err := os.Stat(a.video); err != nil {
		t.Error("qBittorrent has lost its file")
	}
}
