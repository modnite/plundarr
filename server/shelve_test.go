package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path"
	"path/filepath"
	"strings"
	"testing"
)

func TestSeveralNumbers(t *testing.T) {
	const format = "{Series Title} - S{season:00}E{episode:00} - {Episode Title}"
	two, three := []shelfEpisode{{Number: 1}, {Number: 2}}, []shelfEpisode{{Number: 9}, {Number: 10}, {Number: 11}}
	for style, want := range map[int][2]string{0: {"E01-02", "E09-10-11"}, 2: {"E01E02", "E09E10E11"}, 3: {"E01-E02", "E09-E10-E11"}, 4: {"E01-02", "E09-11"}, 5: {"E01-E02", "E09-E11"}} {
		for n, eps := range [][]shelfEpisode{two, three} {
			got, ok := (&naming{Several: style}).several(format, eps)
			if !ok || got != "{Series Title} - S{season:00}"+want[n]+" - {Episode Title}" {
				t.Error(style, got)
			}
		}
	}
	if _, ok := (&naming{Several: 5}).several(format, []shelfEpisode{{Number: 1}, {Number: 3}}); ok {
		t.Error("a range that says too much")
	}
	if _, ok := (&naming{Several: 1}).several(format, two); ok {
		t.Error("guessed a way of writing it")
	}
	for want, titles := range map[string][]string{"Pilot": {"Pilot (1)", "Pilot (2)"}, "A + B": {"A", "B."}, "Storm": {"Storm, Part 1", "Storm, Part 2"}} {
		var l []shelfEpisode
		for _, x := range titles {
			l = append(l, shelfEpisode{Title: x})
		}
		if got := episodeTitles(l); strings.TrimRight(got, ",") != want {
			t.Errorf("%q, not %q", got, want)
		}
	}
}

// showWorld is a Sonarr and a SABnzbd with a show of three episodes.
type showWorld struct {
	*httptest.Server
	root, dir string
	seen      map[string]string // which episodes it sees in a file
	formats   string
	slot      string
	old       string // the file of the second episode
	told      map[string]string
	calls     []string
}

func newShowWorld(t *testing.T) (*showWorld, *Server) {
	a, s := newArrWorld(t)
	b := &showWorld{root: a.root, seen: map[string]string{}, formats: "[]", told: map[string]string{}}
	b.dir = b.root + "/complete/The.Show.S01.1080p.WEB-GRP"
	b.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p, q := strings.TrimPrefix(r.URL.Path, "/api/v3/"), r.URL.Query()
		body, _ := io.ReadAll(r.Body)
		if r.Method != "GET" {
			b.calls = append(b.calls, r.Method+" "+p+" "+string(body))
		}
		switch {
		case p == "/api" && q.Get("mode") == "history":
			fmt.Fprintf(w, `{"history":{"slots":[%s]}}`, b.slot)
		case p == "/api":
			io.WriteString(w, `{"status":true,"nzo_ids":["nzo1"],"queue":{"slots":[]}}`)
		case p == "downloadclient":
			fmt.Fprintf(w, `[{"implementation":"Sabnzbd","enable":true,"removeCompletedDownloads":true,"priority":1,"fields":[{"name":"host","value":"127.0.0.1"},{"name":"port","value":%s},{"name":"tvCategory","value":"tv"}]}]`, r.Host[strings.LastIndex(r.Host, ":")+1:])
		case p == "nzb":
			io.WriteString(w, testNzb)
		case p == "queue", p == "blocklist":
			io.WriteString(w, `{"records":[]}`)
		case p == "config/naming":
			io.WriteString(w, `{"renameEpisodes":true,"replaceIllegalCharacters":true,"colonReplacementFormat":4,"multiEpisodeStyle":5,"standardEpisodeFormat":"{Series Title} - S{season:00}E{episode:00} - {Episode Title} {Quality Full}","seasonFolderFormat":"Season {season}"}`)
		case p == "config/mediamanagement":
			io.WriteString(w, `{"fileDate":"none","copyUsingHardlinks":true}`)
		case p == "config/downloadclient":
			io.WriteString(w, `{"enableCompletedDownloadHandling":true}`)
		case p == "parse":
			io.WriteString(w, `{"parsedEpisodeInfo":{"releaseGroup":"GRP","fullSeason":true},"customFormats":[{"id":1}]}`)
		case p == "series/3":
			fmt.Fprintf(w, `{"title":"The Show","path":%q,"seriesType":"standard","seasonFolder":true}`, b.root+"/shows/The Show")
		case p == "episode":
			var l []string
			for n := 1; n < 4; n++ {
				l = append(l, fmt.Sprintf(`{"id":%d,"title":"Part of %d","seasonNumber":1,"episodeNumber":%d,"hasFile":%v,"episodeFileId":%d}`, 30+n, n, n, n == 2 && b.old != "", map[bool]int{true: 9}[n == 2 && b.old != ""]))
			}
			fmt.Fprint(w, "["+strings.Join(l, ",")+"]")
		case p == "manualimport":
			var l []string
			for f, eps := range b.seen {
				version := 1
				if strings.Contains(f, "PROPER") {
					version = 2
				}
				l = append(l, fmt.Sprintf(`{"path":%q,"quality":{"quality":{"id":3,"name":"WEBDL-1080p"},"revision":{"version":%d}},"languages":[{"id":1}],"releaseGroup":"GRP","releaseType":"seasonPack","customFormats":%s,"episodes":[%s],"rejections":[]}`, b.dir+"/"+f, version, b.formats, eps))
			}
			fmt.Fprint(w, "["+strings.Join(l, ",")+"]")
		case p == "episodefile/9" && r.Method == "DELETE":
			os.Remove(b.old)
		case p == "episodefile/9":
			fmt.Fprintf(w, `{"id":9,"path":%q}`, b.old)
		case p == "episodefile/bulk":
			var l []struct{ Path, SceneName string }
			json.Unmarshal(body, &l)
			for _, f := range l {
				b.told[path.Base(f.Path)] = f.SceneName
			}
		case p == "episodefile":
			var l []string
			found, _ := filepath.Glob(b.root + "/shows/The Show/Season 1/*.mkv")
			for n, f := range found {
				l = append(l, fmt.Sprintf(`{"id":%d,"path":%q}`, 70+n, f))
			}
			fmt.Fprint(w, "["+strings.Join(l, ",")+"]")
		default:
			io.WriteString(w, "[]")
		}
	}))
	t.Cleanup(b.Close)
	os.Mkdir(b.root+"/shows", 0o755)
	s.engines = []*Engine{{ID: "sonarr", Name: "Sonarr", API: "v3", URL: b.URL, Key: realKey}}
	const name = "The.Show.S01.1080p.WEB-GRP"
	f := &found{Title: name, as: name, Protocol: "usenet", near: b.URL + "/api/v3/nzb", engine: "sonarr", eps: []int{31, 32, 33}, whole: true}
	f.Quality.Revision = []byte(`{"version": 1, "real": 0, "isRepack": false}`)
	if err := s.send(context.Background(), &target{Engine: "sonarr", Series: 3, Season: 1}, f, nil, 1, false, nil); err != nil {
		t.Fatal(err)
	}
	return b, s
}

func (b *showWorld) finish(s *Server, files map[string]string) {
	os.MkdirAll(b.dir, 0o755)
	b.seen = files
	for f := range files {
		os.WriteFile(b.dir+"/"+f, []byte(f), 0o644)
	}
	b.slot = fmt.Sprintf(`{"nzo_id":"nzo1","status":"Completed","storage":%q}`, b.dir)
	var l []Sent
	s.store.Read(func(d *data) {
		for _, x := range d.Sent {
			l = append(l, x)
		}
	})
	s.follow(context.Background(), "sonarr", l, map[string]int{})
}

func (b *showWorld) library() string {
	l, _ := os.ReadDir(b.root + "/shows/The Show/Season 1")
	var out []string
	for _, f := range l {
		raw, _ := os.ReadFile(b.root + "/shows/The Show/Season 1/" + f.Name())
		out = append(out, f.Name()+"="+string(raw))
	}
	return strings.Join(out, ";")
}

func TestSeason(t *testing.T) {
	b, s := newShowWorld(t)
	b.old = b.root + "/shows/The Show/Season 1/old.avi"
	os.MkdirAll(path.Dir(b.old), 0o755)
	os.WriteFile(b.old, []byte("old"), 0o644)
	b.finish(s, map[string]string{"The.Show.S01E01.WEB-GRP.mkv": `{"id":31}`, "The.Show.S01E02.PROPER.WEB-GRP.mkv": `{"id":32}`, "c 3.mkv": `{"id":33}`})
	want := "The Show - S01E01 - Part of 1 WEBDL-1080p.mkv=The.Show.S01E01.WEB-GRP.mkv;The Show - S01E02 - Part of 2 WEBDL-1080p Proper.mkv=The.Show.S01E02.PROPER.WEB-GRP.mkv;The Show - S01E03 - Part of 3 WEBDL-1080p.mkv=c 3.mkv"
	if got := b.library(); got != want {
		t.Error(got)
	}
	if got := fmt.Sprint(kinds(s)); got != "[grabbed grabbed grabbed downloadFolderImported downloadFolderImported downloadFolderImported]" {
		t.Error(got)
	}
	if len(b.told) != 3 || b.told["The Show - S01E01 - Part of 1 WEBDL-1080p.mkv"] != "The.Show.S01E01.WEB-GRP" || b.told["The Show - S01E03 - Part of 3 WEBDL-1080p.mkv"] != "" {
		t.Error(b.told)
	}
	if l := s.register.of("sonarr"); len(l) != 0 {
		t.Error("files that Sonarr has by now are still added to its answers:", len(l))
	}
	// What was found stays as it was when the files turn out to be something else. Otherwise nothing can be written down any more.
	if err := s.store.Change(func(*data) {}); err != nil {
		t.Error(err)
	}
	if _, err := os.Stat(b.dir); err == nil {
		t.Error("the download's folder is still there")
	}
}

func TestSeasonInFewerFiles(t *testing.T) {
	b, s := newShowWorld(t)
	b.finish(s, map[string]string{"a.b.mkv": `{"id":32},{"id":31}`, "c.d.mkv": `{"id":33}`})
	if got := b.library(); got != "The Show - S01E01-E02 - Part of 1 + Part of 2 WEBDL-1080p.mkv=a.b.mkv;The Show - S01E03 - Part of 3 WEBDL-1080p.mkv=c.d.mkv" {
		t.Error(got)
	}
}

func TestSeasonLeft(t *testing.T) {
	good := func() map[string]string {
		return map[string]string{"a.b.mkv": `{"id":31}`, "b.c.mkv": `{"id":32}`, "c.d.mkv": `{"id":33}`}
	}
	for why, change := range map[string]func(*showWorld, map[string]string){
		"one is missing":          func(b *showWorld, m map[string]string) { delete(m, "b.c.mkv") },
		"one is there twice":      func(b *showWorld, m map[string]string) { m["d.e.mkv"] = `{"id":31}` },
		"something else in it":    func(b *showWorld, m map[string]string) { m["d.e.mkv"] = `{"id":99}` },
		"nothing known about one": func(b *showWorld, m map[string]string) { m["b.c.mkv"] = "" },
		"a score that would be lost": func(b *showWorld, m map[string]string) {
			b.formats = `[{"id":1}]`
			delete(m, "a.b.mkv")
			m["a b.mkv"] = `{"id":31}`
		},
	} {
		b, s := newShowWorld(t)
		m := good()
		change(b, m)
		b.finish(s, m)
		if got := b.library(); got != "" {
			t.Error(why, got)
		}
		if l, _ := os.ReadDir(b.dir); len(l) != len(m) {
			t.Error(why, "files are gone")
		}
		s.store.Read(func(d *data) {
			if !d.Sent["nzo1"].Left {
				t.Error(why, "Sonarr doesn't get it")
			}
		})
	}
}
