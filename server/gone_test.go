package main

import (
	"context"
	"encoding/xml"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestHowMuchIsMissing(t *testing.T) {
	for name, c := range map[string]struct {
		keep func(i int) bool
		want error
	}{
		"complete":    {func(int) bool { return true }, nil},
		"taken down":  {func(int) bool { return false }, errNewsGone},
		"half is out": {func(i int) bool { return i%2 == 0 }, errNewsGone},
	} {
		f := newFakeNews(t)
		doc := &nzbDoc{Files: []nzbFile{f.post("film.mkv", make([]byte, 400_000), 1_000)}}
		for i, s := range doc.Files[0].Segments {
			if !c.keep(i) {
				delete(f.articles, "<"+s.ID+">")
			}
		}
		if err := newNewsPool([]newsServer{f.server}, 8).probe(doc); !errors.Is(err, c.want) || c.want == nil && err != nil {
			t.Errorf("%s: %v", name, err)
		}
	}
	// A little can be repaired, whether the few it asks for show it or not.
	f := newFakeNews(t)
	doc := &nzbDoc{Files: []nzbFile{f.post("film.mkv", make([]byte, 400_000), 1_000)}}
	for i, s := range doc.Files[0].Segments {
		if i%50 == 0 {
			delete(f.articles, "<"+s.ID+">")
		}
	}
	p, gone := newNewsPool([]newsServer{f.server}, 8), 0
	for range 20 {
		if errors.Is(p.probe(doc), errNewsGone) {
			gone++
		}
	}
	if gone > 1 {
		t.Error("2 percent missing was called gone ", gone, " times of 20")
	}
}

// goneWorld has releases on Usenet, of which those named "gone" were taken down, and torrents.
func goneWorld(t *testing.T, quick, all string) (*arrWorld, *Server) {
	a, s := newArrWorld(t)
	news := newFakeNews(t)
	a.many = &manyTorrents{have: map[string]*oneTorrent{}}
	s.store.Change(func(d *data) { d.Torrents = &TorrentClient{URL: a.URL} })
	os.WriteFile(filepath.Join(a.root, "sabnzbd.ini"), fmt.Appendf(nil, "[misc]\napi_key = sabkey\ndownload_dir = %s/incomplete\ncomplete_dir = %s/complete\n[servers]\n[[one]]\nhost = %s\nport = %s\nusername = u\npassword = \"p#1\"\nconnections = 8\nenable = 1\n",
		a.root, a.root, news.server.Host, news.server.Port), 0o600)
	lists := map[string][]byte{}
	at := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.Write(lists[r.URL.Path[1:]]) }))
	t.Cleanup(at.Close)
	made := map[string]*found{}
	parse := func(names string) (l []*found) {
		for _, name := range strings.Fields(names) {
			if made[name] == nil {
				title := "Plan.9.1957.1080p.BluRay.x264-" + name
				f := &found{GUID: name, Title: title, as: title, Protocol: "usenet", Indexer: "I", Size: int64(4000 + len(made)), near: at.URL + "/" + name, rank: 5, engine: "radarr"}
				f.Quality.Quality.ID = 7
				if strings.HasPrefix(name, "torrent") {
					f.Protocol, f.near = "torrent", "magnet:?xt=urn:btih:"+hash(len(made)+1)
				} else {
					film := append([]byte("\x1a\x45\xdf\xa3"), make([]byte, 60_000)...)
					doc := struct {
						XMLName xml.Name `xml:"nzb"`
						nzbDoc
					}{nzbDoc: nzbDoc{Files: []nzbFile{news.post(name+".mkv", film, 1_000)}}}
					var b strings.Builder
					fmt.Fprintf(&b, `<nzb><file subject="&quot;%s.mkv&quot; yEnc (1/1)"><segments>`, name)
					for _, x := range doc.Files[0].Segments {
						fmt.Fprintf(&b, `<segment bytes="1000" number="%d">%s</segment>`, x.Number, x.ID)
						if strings.HasPrefix(name, "gone") {
							delete(news.articles, "<"+x.ID+">")
						}
					}
					lists[name] = []byte(b.String() + "</segments></file></nzb>")
				}
				made[name] = f
			}
			l = append(l, made[name])
		}
		return l
	}
	now, later := parse(quick), parse(all)
	s.finder.look = func(_ context.Context, t *target, quick bool) ([]*found, error) {
		t.title, t.want = "Plan 9", &rules{rank: map[int]int{7: 5}}
		if quick {
			return now, nil
		}
		return later, nil
	}
	return a, s
}

func TestGoneFromUsenet(t *testing.T) {
	for name, c := range map[string]struct{ quick, all, want string }{
		"the next one on Usenet is there": {"gone1 gone2 good3", "gone1 gone2 good3 torrent1", "good3"},
		"a torrent instead":               {"gone1 gone2 gone3 gone4 gone5 good6", "gone1 torrent1", "torrent1"},
		"few releases":                    {"gone1", "gone1 torrent1", "torrent1"},
		"Usenet after all":                {"gone1 gone2 gone3 gone4 good5", "gone1", "good5"},
		"more than it looks at together":  {"gone1 gone2 gone3 gone4 gone5 gone6 gone7 gone8 gone9 gone10 good11", "", "good11"},
		"nothing":                         {"gone1 gone2", "gone1 gone2 gone3", ""},
	} {
		t.Run(name, func(t *testing.T) {
			a, s := goneWorld(t, c.quick, c.all)
			got, err := s.get(context.Background(), &target{Engine: "radarr", Movie: 4, waited: true}, 1)
			if err != nil {
				t.Fatal(err)
			}
			if title, _ := got["title"].(string); !strings.HasSuffix(title, c.want) || c.want == "" && title != "" {
				t.Errorf("took %v", got)
			}
			if a.did("POST command") && strings.Contains(strings.Join(a.calls, " "), "MoviesSearch") {
				t.Error("Radarr was asked to look, and it would take what is gone")
			}
			if c.want == "" && (got["result"] != "searching" || got["found"] != 0) {
				t.Error(got)
			}
		})
	}
}

// A failed download stays in Radarr's own queue for up to a minute. That mustn't look like one that is still coming in.
func TestNextAfterFailed(t *testing.T) {
	a, s := goneWorld(t, "good1 good2", "good1 good2")
	b := &target{Engine: "radarr", Movie: 4}
	if got, err := s.get(context.Background(), b, 1); err != nil || got["result"] != "grabbed" {
		t.Fatal(got, err)
	}
	a.queue = `{"movieId":4,"downloadId":"nzo1","trackedDownloadState":"downloading","quality":{"quality":{"id":7}}}`
	a.slot = `{"nzo_id":"nzo1","status":"Failed","fail_message":"gone"}`
	follow(s)
	got, err := s.get(context.Background(), b, 2)
	if title, _ := got["title"].(string); err != nil || !strings.HasSuffix(title, "good2") {
		t.Fatal(got, err)
	}
	a.queue = strings.ReplaceAll(a.queue, "nzo1", "other")
	s.store.Change(func(d *data) { clear(d.Sent) })
	if got, err := s.get(context.Background(), b, 1); err != nil || got["result"] == "grabbed" {
		t.Error("one that is still coming in was passed over: ", got, err)
	}
}

func TestPickGone(t *testing.T) {
	_, s := goneWorld(t, "gone1 good2", "gone1 good2")
	l, _ := s.finder.look(context.Background(), &target{}, true)
	s.finder.known["radarr gone1"] = l[0]
	w := httptest.NewRecorder()
	s.postRelease(w, httptest.NewRequest("POST", "/", strings.NewReader(`{"engine":"radarr","movieId":4,"guid":"gone1"}`)))
	if w.Code != 200 || !strings.Contains(w.Body.String(), "good2") || !strings.Contains(w.Body.String(), "instead") {
		t.Error(w.Code, w.Body.String())
	}
	if !s.finder.isGone(l[0]) || s.finder.isGone(l[1]) {
		t.Error("it doesn't remember which one is gone")
	}
}
