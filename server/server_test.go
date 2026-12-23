package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
)

const realKey = "real-upstream-key"

func setup(t *testing.T) (*httptest.Server, *Store, *[]*http.Request) {
	t.Helper()
	var seen []*http.Request
	arr := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen = append(seen, r)
		if r.Method != "OPTIONS" && r.Header.Get("X-Api-Key") != realKey {
			w.WriteHeader(401)
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		io.WriteString(w, `{"version":"1.2.3","images":[{"url":"/MediaCover/1/poster.jpg"}]}`)
	}))
	jf := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen = append(seen, r)
		switch r.URL.Path {
		case "/Users/AuthenticateByName":
			var in struct{ Username, Pw string }
			json.NewDecoder(r.Body).Decode(&in)
			if in.Pw != "right" {
				w.WriteHeader(401)
				return
			}
			json.NewEncoder(w).Encode(map[string]any{"AccessToken": "t", "User": map[string]any{"Name": in.Username,
				"Policy": map[string]any{"IsAdministrator": in.Username == "boss"}}})
		case "/redirect":
			w.Header().Set("Location", "/web/")
			w.WriteHeader(302)
		default:
			io.WriteString(w, `{"Version":"12"}`)
		}
	}))
	store, err := OpenStore(filepath.Join(t.TempDir(), "p.json"))
	if err != nil {
		t.Fatal(err)
	}
	s, err := NewServer(store, []*Engine{{ID: "radarr", Name: "Radarr", API: "v3", URL: arr.URL, Key: realKey}, {ID: "jellyfin", Name: "Jellyfin", URL: jf.URL}})
	if err != nil {
		t.Fatal(err)
	}
	front := httptest.NewServer(s)
	t.Cleanup(func() { front.Close(); arr.Close(); jf.Close() })
	return front, store, &seen
}

func do(t *testing.T, method, url, body string, h map[string]string) (*http.Response, string) {
	t.Helper()
	req, _ := http.NewRequest(method, url, strings.NewReader(body))
	for k, v := range h {
		req.Header.Set(k, v)
	}
	res, err := http.DefaultTransport.RoundTrip(req)
	if err != nil {
		t.Fatal(err)
	}
	raw, _ := io.ReadAll(res.Body)
	res.Body.Close()
	return res, string(raw)
}

func TestDeviceKeyIsSwappedForTheRealOne(t *testing.T) {
	front, store, seen := setup(t)
	d, key, _ := store.AddDevice("phone", "boss")
	if len(key) != 32 {
		t.Fatal("the apps expect 32 characters")
	}
	for _, h := range []map[string]string{{"X-Api-Key": key}, {"Authorization": "Bearer " + key}} {
		res, body := do(t, "GET", front.URL+"/radarr/api/v3/movie?x=1", "", h)
		if res.StatusCode != 200 || !strings.Contains(body, `"/radarr/MediaCover/1/`) || strings.Contains(body, realKey) {
			t.Fatal(res.StatusCode, body)
		}
	}
	if res, _ := do(t, "GET", front.URL+"/radarr/api/v3/movie?ApiKey="+key, "", nil); res.StatusCode != 200 {
		t.Fatal(res.StatusCode)
	}
	last := (*seen)[len(*seen)-1]
	if last.URL.Path != "/api/v3/movie" || strings.Contains(last.URL.RawQuery, key) {
		t.Fatal("the device key or prefix reached the server:", last.URL)
	}
	do(t, "GET", front.URL+"/radarr/MediaCover/1/poster.jpg", "", map[string]string{"X-Api-Key": key})
	if p := (*seen)[len(*seen)-1].URL.Path; p != "/api/v3/mediacover/1/poster.jpg" {
		t.Fatal("picture asked from", p)
	}
	store.RemoveDevice(d.ID)
	if res, _ := do(t, "GET", front.URL+"/radarr/api/v3/movie", "", map[string]string{"X-Api-Key": key}); res.StatusCode != 401 {
		t.Fatal("a removed device still works")
	}
}

func TestPrivatePathsAndStrangers(t *testing.T) {
	front, store, seen := setup(t)
	_, key, _ := store.AddDevice("phone", "boss")
	for _, p := range []string{"/api/v3/config/host", "/API/V3/Config/Host/1", "/api/v3/config%2Fhost", "/initialize.json", "/api/v3/system/backup", "/backup/manual/a.zip", "/", "/api/v3/x/%2e%2e/config/host"} {
		if res, _ := do(t, "GET", front.URL+"/radarr"+p, "", map[string]string{"X-Api-Key": key}); res.StatusCode == 200 {
			t.Error("reachable:", p)
		}
	}
	for _, k := range []string{"", "nope", realKey} {
		if res, _ := do(t, "GET", front.URL+"/radarr/api/v3/movie", "", map[string]string{"X-Api-Key": k}); res.StatusCode != 401 {
			t.Error("a stranger got in with", k)
		}
	}
	if len(*seen) != 0 {
		t.Error("a refused request reached the server")
	}
	if res, _ := do(t, "GET", front.URL+"/plundarr/v1/devices", "", map[string]string{"X-Api-Key": key}); res.StatusCode != 401 {
		t.Error("a device key must not manage devices")
	}
}

func TestSignIn(t *testing.T) {
	front, _, _ := setup(t)
	login := func(user, pass string) (*http.Response, string) {
		return do(t, "POST", front.URL+"/plundarr/v1/login", `{"username":"`+user+`","password":"`+pass+`"}`, nil)
	}
	if res, _ := login("guest", "right"); res.StatusCode != 401 {
		t.Fatal("a non-administrator signed in")
	}
	res, body := login("boss", "right")
	if res.StatusCode != 200 {
		t.Fatal(res.StatusCode, body)
	}
	cookie := map[string]string{"Cookie": strings.Split(res.Header.Get("Set-Cookie"), ";")[0]}
	if res, _ := do(t, "GET", front.URL+"/radarr/api/v3/movie", "", cookie); res.StatusCode != 200 {
		t.Fatal("the browser session can't read the library")
	}
	res, body = do(t, "POST", front.URL+"/plundarr/v1/devices", `{"name":"TV"}`, cookie)
	if res.StatusCode != 200 || !strings.Contains(body, `"urlBase":"/radarr"`) || strings.Contains(body, realKey) {
		t.Fatal(res.StatusCode, body)
	}
	cookie["Origin"] = "https://evil.example"
	if res, _ := do(t, "DELETE", front.URL+"/radarr/api/v3/movie/1", "", cookie); res.StatusCode != 401 {
		t.Fatal("another site could use the session")
	}
	for range limitTries {
		login("boss", "wrong")
	}
	if res, _ := login("boss", "right"); res.StatusCode != 429 {
		t.Fatal("no limit on wrong passwords", res.StatusCode)
	}
}

func TestJellyfinPassesThrough(t *testing.T) {
	front, _, seen := setup(t)
	do(t, "GET", front.URL+"/jellyfin/Videos/1/stream?static=true", "", map[string]string{"Range": "bytes=5-", "Authorization": "MediaBrowser Token=x"})
	r := (*seen)[0]
	if r.URL.Path != "/Videos/1/stream" || r.Header.Get("Range") != "bytes=5-" || r.Header.Get("Authorization") != "MediaBrowser Token=x" {
		t.Fatal(r.URL, r.Header)
	}
	if res, _ := do(t, "GET", front.URL+"/jellyfin/redirect", "", nil); res.Header.Get("Location") != "/jellyfin/web/" {
		t.Fatal(res.Header)
	}
}
