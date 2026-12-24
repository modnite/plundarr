package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"
)

func TestTimeLeft(t *testing.T) {
	for in, want := range map[string]time.Duration{"00:00:00": 0, "00:02:30": 150 * time.Second, "1.02:00:00": 26 * time.Hour, "00:00:05.1234567": 5*time.Second + 123456700} {
		if got, ok := timeLeft(in); !ok || got != want {
			t.Error(in, got, ok)
		}
	}
	for _, in := range []string{"", "soon", "x.01:00:00"} {
		if _, ok := timeLeft(in); ok {
			t.Error("accepted", in)
		}
	}
}

func TestNudgeAfter(t *testing.T) {
	dl := func(proto, left string) queueItem {
		return queueItem{Status: "downloading", State: "downloading", Health: "ok", Protocol: proto, TimeLeft: left}
	}
	for _, c := range []struct {
		name string
		in   []queueItem
		want time.Duration
	}{
		{"empty", nil, 0},
		{"usenet", []queueItem{dl("usenet", "00:20:00")}, importLook},
		{"torrent far off", []queueItem{dl("torrent", "03:00:00")}, importSlow},
		{"torrent nearly done", []queueItem{dl("torrent", "03:00:00"), dl("torrent", "00:01:00")}, importLook},
		{"torrent without peers", []queueItem{dl("torrent", "")}, 0},
		{"waiting in line", []queueItem{{Status: "queued", State: "downloading", Health: "ok", Protocol: "usenet"}}, 0},
		{"finished", []queueItem{{Status: "completed", State: "importPending", Health: "ok"}}, importLook},
		{"needs a person", []queueItem{{Status: "completed", State: "importPending", Health: "warning"}, {Status: "completed", State: "importBlocked", Health: "ok"}}, 0},
	} {
		if got := nudgeAfter(c.in); got != c.want {
			t.Errorf("%s: %v, want %v", c.name, got, c.want)
		}
	}
}

func TestNudgeAndQuickLibrary(t *testing.T) {
	commands, queue := 0, `{"records":[{"status":"downloading","trackedDownloadState":"downloading","trackedDownloadStatus":"ok","protocol":"usenet"}]}`
	conf, saves := map[string]any{"LibraryMonitorDelay": 60, "LibraryUpdateDuration": 45, "Other": "kept"}, 0
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.Method + r.URL.Path {
		case "GET/api/v3/queue":
			io.WriteString(w, queue)
		case "POST/api/v3/command":
			commands++
			io.WriteString(w, `{}`)
		case "GET/System/Configuration":
			json.NewEncoder(w).Encode(conf)
		case "POST/System/Configuration":
			saves++
			json.NewDecoder(r.Body).Decode(&conf)
			w.WriteHeader(204)
		}
	}))
	defer up.Close()
	store, _ := OpenStore(filepath.Join(t.TempDir(), "p.json"))
	s, _ := NewServer(store, []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: up.URL, Key: realKey}, {ID: "jellyfin", Name: "Jellyfin", URL: up.URL}})
	ctx, e := context.Background(), s.engine("radarr")
	last := s.nudge(ctx, e, time.Time{})
	if last = s.nudge(ctx, e, last); commands != 1 {
		t.Fatal("nudged too often:", commands)
	}
	if s.nudge(ctx, e, last.Add(-importLook)); commands != 2 {
		t.Fatal("not nudged when due:", commands)
	}
	queue = `{"records":[]}`
	if s.nudge(ctx, e, time.Time{}); commands != 2 {
		t.Fatal("nudged with nothing to do")
	}
	for range 2 {
		if err := s.quickLibrary(ctx, &Session{Token: "x"}); err != nil {
			t.Fatal(err)
		}
	}
	if saves != 1 || number(conf["LibraryMonitorDelay"]) != 1 || number(conf["LibraryUpdateDuration"]) != 45 || conf["Other"] != "kept" {
		t.Fatal(saves, conf)
	}
}
