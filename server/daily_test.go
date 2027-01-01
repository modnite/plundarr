package main

import (
	"encoding/json"
	"fmt"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestGuestsGetThreeTitlesADay(t *testing.T) {
	front, store, _ := setup(t)
	boss, _, _ := signIn(t, front, "boss", "right")
	guest, res, _ := signIn(t, front, "guest", "right")
	visit := ""
	for _, c := range res.Cookies() {
		if c.Name == visitCookie {
			visit = visitCookie + "=" + c.Value
		}
		if c.Name == cookieName {
			guest["Cookie"] = cookieName + "=" + c.Value
		}
	}
	guest["Cookie"] += "; " + visit
	ask := func(who map[string]string, p, body string, want int) string {
		t.Helper()
		res, said := do(t, "POST", front.URL+p, body, who)
		if res.StatusCode != want {
			t.Errorf("%s %s: %d, want %d: %s", p, body, res.StatusCode, want, said)
		}
		return said
	}
	movie := func(n int) string { return fmt.Sprintf(`{"tmdbId":%d,"title":"A"}`, n) }
	ask(guest, "/radarr/api/v3/movie", movie(1), 200)
	ask(guest, "/radarr/api/v3/movie", movie(1), 200) // the same one again is not another
	ask(guest, "/radarr/api/v3/movie", movie(2), 200)
	ask(guest, "/radarr/api/v3/command", `{"name":"RefreshMonitoredDownloads"}`, 200)
	ask(guest, "/radarr/api/v3/command", `{"name":"MoviesSearch","movieIds":[7,8]}`, 429) // room for one only
	ask(guest, "/radarr/api/v3/command", `{"name":"MoviesSearch","movieIds":[7]}`, 200)
	ask(guest, "/radarr/api/v3/command", `{"name":"MoviesSearch","movieIds":[7]}`, 200)
	if said := ask(guest, "/radarr/api/v3/movie", movie(3), 429); !strings.Contains(said, "3 titles a day") {
		t.Error(said)
	}
	ask(guest, "/plundarr/v1/get", `{"engine":"radarr","movieId":9}`, 429)
	ask(guest, "/radarr/api/v3/movie", `{}`, 400)
	ask(guest, "/radarr/api/v3/command", `{"name":"MoviesSearch"}`, 400)
	// Signing out and in again changes nothing, another browser is another guest, and others have no limit.
	again := func(cookie string) map[string]string {
		res, _ := do(t, "POST", front.URL+"/plundarr/v1/login", `{"username":"guest","password":"right"}`, map[string]string{"Cookie": cookie})
		for _, c := range res.Cookies() {
			if c.Name == cookieName {
				return map[string]string{"Cookie": cookieName + "=" + c.Value}
			}
		}
		t.Fatal("not signed in")
		return nil
	}
	ask(again(visit), "/radarr/api/v3/movie", movie(3), 429)
	ask(again(""), "/radarr/api/v3/movie", movie(3), 200)
	anna, _, _ := signIn(t, front, "anna", "right")
	for n := range 6 {
		ask(boss, "/radarr/api/v3/movie", movie(n+1), 200)
		ask(anna, "/radarr/api/v3/movie", movie(n+1), 200)
	}
	// An administrator can change the number.
	do(t, "PUT", front.URL+"/plundarr/v1/roles/id-guest", `{"role":"guest","most":4}`, boss)
	ask(guest, "/radarr/api/v3/movie", movie(3), 200)
	ask(guest, "/radarr/api/v3/movie", movie(4), 429)
	store.Change(func(d *data) {
		for _, c := range d.Days {
			c.Day = "2020-01-01"
		}
	})
	ask(guest, "/radarr/api/v3/movie", movie(4), 200)
}

func TestTheCountStartsAgainAtMidnight(t *testing.T) {
	s, err := OpenStore(filepath.Join(t.TempDir(), "p.json"))
	if err != nil {
		t.Fatal(err)
	}
	x, at := &Session{UserID: "g", DeviceID: "phone"}, time.Date(2027, 1, 1, 23, 59, 0, 0, dayZone())
	back, ok := s.reserve(x, 1, at, []string{"radarr 1"})
	if !ok {
		t.Fatal("the first was refused")
	}
	if _, ok := s.reserve(x, 1, at, []string{"sonarr 1"}); ok {
		t.Fatal("a show and a movie are two")
	}
	back()
	if _, ok := s.reserve(x, 1, at, []string{"sonarr 1", "sonarr of 5"}); !ok {
		t.Fatal("what failed still counts")
	}
	if _, ok := s.reserve(x, 1, at, []string{"sonarr of 5"}); !ok {
		t.Fatal("the same show under its other number")
	}
	if _, ok := s.reserve(x, 1, at.Add(2*time.Minute), []string{"radarr 2"}); !ok {
		t.Fatal("a new day didn't help")
	}
}

func TestAnAppGetsAKeyForItsAccount(t *testing.T) {
	front, store, _ := setup(t)
	head := func(token, device string) map[string]string {
		return map[string]string{"Authorization": `MediaBrowser Client="Plundarr", Device="Pixel", DeviceId="` + device + `", Version="2", Token="` + token + `"`}
	}
	link := func(token, device string) string {
		t.Helper()
		res, body := do(t, "POST", front.URL+"/plundarr/v1/link", "{}", head(token, device))
		var got struct {
			Role string
			File struct {
				Servers []struct{ Service, APIKey string }
			}
		}
		if json.Unmarshal([]byte(body), &got); res.StatusCode != 200 || got.Role != "add" || len(got.File.Servers) != 1 || got.File.Servers[0].Service != "RADARR" {
			t.Fatal(res.StatusCode, body)
		}
		if strings.Contains(body, realKey) || strings.Contains(body, token) {
			t.Fatal("it gave away too much")
		}
		return got.File.Servers[0].APIKey
	}
	for _, bad := range []map[string]string{nil, head("jf-nobody", "d"), {"X-Emby-Token": "jf-guest"}} {
		if res, _ := do(t, "POST", front.URL+"/plundarr/v1/link", "{}", bad); res.StatusCode != 401 {
			t.Error("a stranger got a key", res.StatusCode)
		}
	}
	first := link("jf-guest", "phone-1")
	key, other := link("jf-guest", "phone-1"), link("jf-guest", "phone-2")
	try := func(k, method, p, body string, want int) {
		t.Helper()
		if res, said := do(t, method, front.URL+p, body, map[string]string{"X-Api-Key": k}); res.StatusCode != want {
			t.Errorf("%s %s: %d, want %d: %s", method, p, res.StatusCode, want, said)
		}
	}
	try(first, "GET", "/radarr/api/v3/movie", "", 401) // the phone has a newer one
	try(key, "GET", "/radarr/api/v3/movie", "", 200)
	try(key, "DELETE", "/radarr/api/v3/movie/1", "", 403)
	try(key, "GET", "/plundarr/v1/engines", "", 403)
	try(key, "GET", "/plundarr/v1/me", "", 200)
	for n := range 3 {
		try(key, "POST", "/radarr/api/v3/movie", fmt.Sprintf(`{"tmdbId":%d}`, n+1), 200)
	}
	try(key, "POST", "/radarr/api/v3/movie", `{"tmdbId":9}`, 429)
	try(other, "POST", "/radarr/api/v3/movie", `{"tmdbId":9}`, 200)
	if res, _ := do(t, "GET", front.URL+"/radarr/api/v3/movie", "", map[string]string{"Cookie": cookieName + "=" + key}); res.StatusCode != 401 {
		t.Error("an app's key works as a browser's sign-in")
	}
	if x := store.SessionFor(key); x == nil || x.Visitor != "" || x.DeviceID != "phone-1" {
		t.Error("whose key is it?", x)
	}
}
