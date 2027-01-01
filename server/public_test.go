package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// from asks as if from another address.
func from(front *httptest.Server, ip, method, target, body string, h map[string]string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, "https://plundarr.example.com"+target, strings.NewReader(body))
	r.RemoteAddr = ip + ":5000"
	for k, v := range h {
		r.Header.Set(k, v)
	}
	w := httptest.NewRecorder()
	front.Config.Handler.ServeHTTP(w, r)
	return w
}

const abroad = "203.0.113.7"

func TestOnlyTheProxyMaySayWhoAsks(t *testing.T) {
	proxies := readProxies("192.168.240.1, 10.1.0.0/16 nonsense")
	for _, x := range []struct{ remote, said, want string }{
		{"203.0.113.7:1", "192.168.1.5", "203.0.113.7"},                // a stranger who says to be at home
		{"192.168.1.9:1", "203.0.113.7", "192.168.1.9"},                // someone at home who isn't the proxy
		{"192.168.240.1:1", "203.0.113.7", "203.0.113.7"},              // through the proxy
		{"192.168.240.1:1", "192.168.1.5, 203.0.113.7", "203.0.113.7"}, // through the proxy, with something made up in front
		{"192.168.240.1:1", "203.0.113.7, 10.1.2.3", "203.0.113.7"},    // through two proxies
		{"192.168.240.1:1", "", "192.168.240.1"},
		{"[::ffff:192.168.240.1]:1", "203.0.113.7", "203.0.113.7"},
	} {
		r := httptest.NewRequest("GET", "/", nil)
		r.RemoteAddr = x.remote
		if x.said != "" {
			r.Header.Set("X-Forwarded-For", x.said)
		}
		if got := callerFrom(r, proxies).String(); got != x.want {
			t.Errorf("%+v gave %s", x, got)
		}
	}
	for ip, want := range map[string]bool{abroad: true, "2001:db8::1": true, "100.64.0.1": true, "192.168.1.5": false, "10.192.1.4": false, "127.0.0.1": false, "::1": false} {
		r := httptest.NewRequest("GET", "/", nil)
		r.RemoteAddr = "[" + ip + "]:1"
		if outside(r) != want {
			t.Error(ip, !want)
		}
	}
	r := httptest.NewRequest("GET", "/", nil)
	if r.RemoteAddr = "odd"; !outside(r) {
		t.Error("an address that can't be read must count as outside")
	}
}

func TestWhatAnswersFromOutside(t *testing.T) {
	front, store, _ := setup(t)
	_, key, _ := store.AddDevice("phone", "boss")
	device, own := map[string]string{"X-Api-Key": key}, map[string]string{"X-Api-Key": realKey}
	token := map[string]string{"Authorization": `MediaBrowser Client="Plundarr", Token="jf-token"`}
	bad := map[string]string{"Authorization": `MediaBrowser Token="jf-nobody"`}
	for _, x := range []struct {
		method, path string
		h            map[string]string
		want         int
	}{
		{"GET", "/", nil, 200},
		{"GET", "/healthz", nil, 200},
		{"GET", "/plundarr/v1/engines", nil, 401},
		{"GET", "/plundarr/v1/backups/x.zip", nil, 401},
		{"POST", "/plundarr/v1/setup/claim", nil, 403},
		{"POST", "/plundarr/v1/devices/code", nil, 401},
		{"GET", "/plundarr/v1/indexers/3/api?apikey=" + key, nil, 403},
		{"GET", "/plundarr/v1/address", device, 200},
		{"GET", "/plundarr/v1/address", own, 401},
		{"GET", "/radarr/api/v3/movie", device, 200},
		{"GET", "/radarr/api/v3/movie", own, 401},
		{"GET", "/radarr/api/v3/movie", nil, 401},
		{"POST", "/radarr/api/v3/movie", device, 200},
		{"POST", "/radarr/api/v3/notification", device, 200},
		{"POST", "/radarr/api/v3/notification", nil, 401},
		{"POST", "/radarr/api/v3/notification", own, 401},
		{"PUT", "/radarr/api/v3/config/mediamanagement", device, 200},
		{"PUT", "/radarr/api/v3/config/host", device, 404},
		{"GET", "/radarr/api/v3/downloadclient", device, 200},
		{"GET", "/jellyfin/System/Info/Public", nil, 200},
		{"GET", "/jellyfin/Items/abc/Images/Primary", nil, 200},
		{"GET", "/jellyfin/web/index.html", nil, 200},
		{"GET", "/jellyfin/web/../Items", nil, 401},
		{"POST", "/jellyfin/Items/abc/Images/Primary", nil, 401},
		{"GET", "/jellyfin/Videos/abc/stream?static=true", nil, 401}, // Jellyfin itself lets anyone have this one
		{"GET", "/jellyfin/emby/Videos/abc/stream", nil, 401},
		{"GET", "/jellyfin/Videos/abc/stream?ApiKey=jf-token", nil, 200},
		{"GET", "/jellyfin/Videos/abc/stream?api_key=jf-nobody", nil, 401},
		{"GET", "/jellyfin/Items", token, 200},
		{"GET", "/jellyfin/Items", bad, 401},
		{"OPTIONS", "/jellyfin/Items", nil, 200},
		{"POST", "/jellyfin/Packages/Installed/x", bad, 401},
		{"POST", "/jellyfin/emby/packages/installed/x", nil, 401},
		{"GET", "/jellyfin/System/Logs", nil, 401},
		{"GET", "/jellyfin/System/Logs", token, 200},
		{"GET", "/jellyfin/Items/a%2F..%2F..%2FSystem%2FInfo/Images/Primary", nil, 400},
	} {
		if w := from(front, abroad, x.method, x.path, "{}", x.h); w.Code != x.want {
			t.Errorf("%s %s: %d, wanted %d (%s)", x.method, x.path, w.Code, x.want, strings.TrimSpace(w.Body.String()))
		}
	}
	if w := from(front, abroad, "GET", "/jellyfin/Users/Public", "", nil); strings.TrimSpace(w.Body.String()) != "[]" {
		t.Error("strangers can see who has an account:", w.Body.String())
	}
	// At home everything is as it was.
	for p, h := range map[string]map[string]string{"/jellyfin/Videos/abc/stream": nil, "/radarr/api/v3/movie": own, "/jellyfin/System/Logs": nil} {
		if w := from(front, "192.168.1.5", "GET", p, "", h); w.Code != 200 {
			t.Error(p, "at home:", w.Code)
		}
	}
}

// Whoever may do something at home may do it from anywhere, and nobody else may.
func TestSettingsWorkFromOutside(t *testing.T) {
	front, _, _ := setup(t)
	in := func(name string) map[string]string {
		w := from(front, abroad, "POST", "/plundarr/v1/login", `{"username":"`+name+`","password":"right"}`, nil)
		if w.Code != 200 {
			t.Fatal(name, "can't sign in:", w.Code, w.Body.String())
		}
		return map[string]string{"Cookie": strings.Split(w.Header().Get("Set-Cookie"), ";")[0]}
	}
	boss, guest := in("boss"), in("guest")
	for _, x := range [][3]string{
		{"GET", "/plundarr/v1/engines", ""},
		{"GET", "/plundarr/v1/logs", ""},
		{"GET", "/plundarr/v1/backups", ""},
		{"GET", "/plundarr/v1/devices", ""},
		{"POST", "/plundarr/v1/devices", `{"name":"Phone"}`},
		{"POST", "/plundarr/v1/devices/code", `{"name":"Phone"}`},
		{"PUT", "/plundarr/v1/roles/abc", `{"role":"watch"}`},
		{"PUT", "/radarr/api/v3/config/naming", "{}"},
		{"POST", "/radarr/api/v3/notification", "{}"},
		{"POST", "/radarr/api/v3/rootfolder", "{}"},
		{"GET", "/radarr/api/v3/filesystem?path=/", ""},
	} {
		if w := from(front, abroad, x[0], x[1], x[2], boss); w.Code != 200 {
			t.Errorf("%s %s as an administrator: %d (%s)", x[0], x[1], w.Code, strings.TrimSpace(w.Body.String()))
		}
		if w := from(front, abroad, x[0], x[1], x[2], guest); w.Code != 403 && w.Code != 404 {
			t.Errorf("%s %s as someone else: %d", x[0], x[1], w.Code)
		}
		if w := from(front, abroad, x[0], x[1], x[2], nil); w.Code != 401 && w.Code != 404 {
			t.Errorf("%s %s without a sign-in: %d", x[0], x[1], w.Code)
		}
	}
	for _, p := range []string{"/jellyfin/Users/New", "/jellyfin/Packages/Installed/x", "/jellyfin/System/Configuration", "/jellyfin/Library/VirtualFolders", "/jellyfin/Auth/Keys"} {
		if w := from(front, abroad, "POST", p, "{}", boss); w.Code != 200 { // Jellyfin itself decides who may
			t.Errorf("%s: %d", p, w.Code)
		}
		if w := from(front, abroad, "POST", p, "{}", nil); w.Code != 401 {
			t.Errorf("%s without a sign-in: %d", p, w.Code)
		}
	}
}

// A phone that is removed can't change anything any more, wherever it is.
func TestRemovedDeviceIsRefusedAtOnce(t *testing.T) {
	front, store, _ := setup(t)
	d, key, _ := store.AddDevice("phone", "boss")
	h := map[string]string{"X-Api-Key": key}
	try := func() int { return from(front, abroad, "POST", "/radarr/api/v3/notification", "{}", h).Code }
	if c := try(); c != 200 {
		t.Fatal("before:", c)
	}
	if ok, err := store.RemoveDevice(d.ID); !ok || err != nil {
		t.Fatal(ok, err)
	}
	if c := try(); c != 401 {
		t.Error("after:", c)
	}
}

// Nobody on the internet can claim a server that isn't set up yet, also when they come in through a proxy.
func TestFirstSetupStaysAtHome(t *testing.T) {
	wizard = "false"
	old := trustedProxies
	trustedProxies = func() []netip.Prefix { return readProxies("192.168.240.1") }
	defer func() { wizard, trustedProxies = "true", old }()
	front, _, _ := setup(t)
	claim := func(ip, said string) int {
		return from(front, ip, "POST", "/plundarr/v1/setup/claim", "", map[string]string{"X-Forwarded-For": said}).Code
	}
	for _, said := range []string{abroad, "192.168.1.5, " + abroad} {
		if c := claim("192.168.240.1", said); c != 403 {
			t.Errorf("%s through the proxy: %d", said, c)
		}
	}
	if c := claim(abroad, "192.168.1.5"); c != 403 {
		t.Error("with a made-up address:", c)
	}
	if c := claim("192.168.240.1", "192.168.1.5"); c != 200 {
		t.Error("from home through the proxy:", c)
	}
}

// Jellyfin keeps guest on four devices at once. Whoever is refused reads why, and gets in by itself once there is a place.
func TestTooManyGuests(t *testing.T) {
	front, _, _ := setup(t)
	defer func() { full = false }()
	sign := func(ip string) *httptest.ResponseRecorder {
		return from(front, ip, "POST", "/plundarr/v1/login", `{"username":"guest","password":"right"}`, nil)
	}
	for _, ip := range []string{abroad, "192.168.1.5"} {
		full = false
		w := sign(ip)
		cookie := map[string]string{"Cookie": strings.Split(w.Header().Get("Set-Cookie"), ";")[0]}
		full = true
		for range 30 { // the password was right, so this is no guessing
			if w := sign(ip); w.Code != 403 || !strings.Contains(w.Body.String(), fullText) {
				t.Fatal("sign-in:", w.Code, w.Body.String())
			}
		}
		front.Config.Handler.(*Server).asked = nil // as if it was asked long ago
		for _, p := range []string{"/plundarr/v1/me", "/jellyfin/Items", "/radarr/api/v3/movie"} {
			if w := from(front, ip, "GET", p, "", cookie); w.Code != 403 || !strings.Contains(w.Body.String(), fullText) {
				t.Errorf("%s: %d %s", p, w.Code, w.Body.String())
			}
		}
		if w := from(front, ip, "GET", "/plundarr/v1/state", "", cookie); !strings.Contains(w.Body.String(), fullText) {
			t.Error("state:", w.Body.String())
		}
		full = false
		if w := from(front, ip, "GET", "/plundarr/v1/me", "", cookie); w.Code != 200 {
			t.Error("with a free place:", w.Code)
		}
	}
	full = true
	for client, want := range map[string]int{"Plundarr": 403, "Jellyfin Web": 401} {
		h := map[string]string{"Authorization": `MediaBrowser Client="` + client + `", Token="jf-guest"`}
		if w := from(front, abroad, "GET", "/jellyfin/Items", "", h); w.Code != want || strings.TrimSpace(w.Body.String()) != fullText {
			t.Errorf("%s: %d %s", client, w.Code, w.Body.String())
		}
	}
}

func TestGuessingFromOutside(t *testing.T) {
	front, _, seen := setup(t)
	apps := func(ip, user, pass string) int {
		return from(front, ip, "POST", "/jellyfin/Users/AuthenticateByName", fmt.Sprintf(`{"Username":%q,"Pw":%q}`, user, pass), nil).Code
	}
	page := func(ip, user, pass string) int {
		return from(front, ip, "POST", "/plundarr/v1/login", fmt.Sprintf(`{"username":%q,"password":%q}`, user, pass), nil).Code
	}
	for i := range 30 { // a right password doesn't count, however often
		if c := apps("203.0.113.1", "guest", "right"); c != 200 {
			t.Fatal(i, c)
		}
	}
	for range limitTries {
		if c := apps(abroad, "boss", "no"); c != 401 {
			t.Fatal(c)
		}
	}
	asked := len(*seen)
	if c := apps(abroad, "Boss", "right"); c != http.StatusTooManyRequests || len(*seen) != asked {
		t.Fatal("still guessing:", c)
	}
	if c := page(abroad, "boss", "right"); c != http.StatusTooManyRequests {
		t.Fatal("the page counts apart from the apps:", c)
	}
	// An account of one's own doesn't give more tries at somebody else's.
	if c := page(abroad, "guest", "right"); c != 200 {
		t.Fatal(c)
	}
	if c := page(abroad, "boss", "no"); c != http.StatusTooManyRequests {
		t.Fatal("the count was cleared:", c)
	}
	// The owner still gets in, from elsewhere and at home.
	if c := page("203.0.113.99", "boss", "right"); c != 200 {
		t.Fatal("locked out elsewhere:", c)
	}
	for i := range 80 { // from many addresses
		page(fmt.Sprintf("198.51.100.%d", i), "boss", "no")
	}
	if c := page("198.51.100.200", "boss", "no"); c != http.StatusTooManyRequests {
		t.Fatal("many addresses can guess on and on:", c)
	}
	if c := page("192.168.1.5", "boss", "right"); c != 200 {
		t.Fatal("strangers locked the owner out at home:", c)
	}
	if w := from(front, abroad, "POST", "/jellyfin/Users/AuthenticateByName", `username=boss`, nil); w.Code != 400 {
		t.Fatal(w.Code)
	}
}

func TestDevicesGetThePublicAddress(t *testing.T) {
	t.Setenv("PLUNDARR_PUBLIC_URL", "https://plundarr.example.com:6881/")
	front, _, _ := setup(t)
	res, _ := do(t, "POST", front.URL+"/plundarr/v1/login", `{"username":"boss","password":"right"}`, nil)
	boss := map[string]string{"Cookie": strings.Split(res.Header.Get("Set-Cookie"), ";")[0]}
	if _, body := do(t, "POST", front.URL+"/plundarr/v1/devices/code", `{"name":"TV"}`, boss); !strings.Contains(body, `"address":"https://plundarr.example.com:6881"`) || strings.Contains(body, "certificate") {
		t.Fatal(body)
	}
	if _, body := do(t, "POST", front.URL+"/plundarr/v1/devices", `{"name":"TV"}`, boss); !strings.Contains(body, `"host":"plundarr.example.com","port":6881`) || !strings.Contains(body, `"useHttps":true`) || strings.Contains(body, "server_trust") {
		t.Fatal(body)
	}
	for bad := range map[string]bool{"http://plundarr.example.com": true, "https://x.example.com/plundarr": true, "plundarr.example.com": true} {
		t.Setenv("PLUNDARR_PUBLIC_URL", bad)
		if publicAddress() != "" {
			t.Error(bad)
		}
	}
}

func TestAppsMoveByThemselves(t *testing.T) {
	t.Setenv("PLUNDARR_PUBLIC_URL", "https://plundarr.example.com")
	front, store, _ := setup(t)
	https := map[string]string{"X-Forwarded-Proto": "https"}
	good := `{"name":"TV","keys":{"radarr":"` + realKey + `","sonarr":"other"}}`
	if w := from(front, abroad, "POST", "/plundarr/v1/adopt", good, https); w.Code != 403 || len(store.Devices()) != 0 {
		t.Fatal("Radarr's key opened something from outside:", w.Code)
	}
	r := httptest.NewRequest("POST", "http://192.168.1.2:7575/plundarr/v1/adopt", strings.NewReader(good))
	r.RemoteAddr = "192.168.1.5:1"
	w := httptest.NewRecorder()
	if front.Config.Handler.ServeHTTP(w, r); w.Code != 403 {
		t.Fatal("a new key went over plain http:", w.Code)
	}
	if w := from(front, "192.168.1.5", "POST", "/plundarr/v1/adopt", `{"keys":{"radarr":"","sonarr":"x"}}`, https); w.Code != 401 {
		t.Fatal(w.Code)
	}
	w = from(front, "192.168.1.5", "POST", "/plundarr/v1/adopt", good, https)
	if b := w.Body.String(); w.Code != 200 || !strings.Contains(b, `"service":"RADARR"`) || strings.Contains(b, "SONARR") || !strings.Contains(b, `"urlBase":"/jellyfin"`) || strings.Contains(b, realKey) {
		t.Fatal(w.Code, b)
	}
}

// A device at home that comes in through the public address shows a code it got at home.
func TestSwapCode(t *testing.T) {
	front, store, _ := setup(t)
	s := front.Config.Handler.(*Server)
	s.engines = append(s.engines, &Engine{ID: "sonarr", Name: "Sonarr", API: "v3", URL: "http://127.0.0.1:1", Key: "sonarrs-key"})
	https := map[string]string{"X-Forwarded-Proto": "https"}
	own := map[string]string{"X-Forwarded-Proto": "https", "X-Api-Key": realKey}
	ask := func(ip string, h map[string]string) string {
		t.Helper()
		var x struct{ Code string }
		w := from(front, ip, "GET", "/plundarr/v1/address", "", h)
		json.Unmarshal(w.Body.Bytes(), &x)
		if w.Code == 200 && w.Header().Get("Cache-Control") != "no-store" {
			t.Error("the answer may be kept")
		}
		return x.Code
	}
	if ask("192.168.1.5", own) != "" {
		t.Error("a code without a public address")
	}
	t.Setenv("PLUNDARR_PUBLIC_URL", "https://plundarr.example.com")
	_, key, _ := store.AddDevice("phone", "boss")
	if ask("192.168.1.5", map[string]string{"X-Api-Key": key}) != "" {
		t.Error("a device with a key of its own gets a code")
	}
	faked := map[string]string{"X-Api-Key": realKey, "X-Forwarded-For": "192.168.1.5", "X-Real-Ip": "192.168.1.5", "Forwarded": "for=192.168.1.5"}
	if w := from(front, abroad, "GET", "/plundarr/v1/address", "", faked); w.Code != 401 || strings.Contains(w.Body.String(), "code") {
		t.Error("someone outside gets a code", w.Code)
	}
	had := len(store.Devices())
	body := func(code, keys string) string { return `{"name":"TV","keys":{` + keys + `},"code":"` + code + `"}` }
	radarr := `"radarr":"` + realKey + `"`
	swap := func(what, code, keys string, h map[string]string, want int) {
		t.Helper()
		if w := from(front, abroad, "POST", "/plundarr/v1/adopt", body(code, keys), h); w.Code != want {
			t.Errorf("%s: %d, not %d", what, w.Code, want)
		}
	}
	swap("keys alone", "", radarr, https, 403)
	for range 2 * limitTries {
		swap("a made-up code", newKey(), radarr, https, 403)
	}
	good := ask("192.168.1.5", own)
	if len(good) < 40 {
		t.Fatal("no code at home")
	}
	if w := from(front, abroad, "POST", "/plundarr/v1/pair", `{"code":"`+good+`"}`, https); w.Code != 410 {
		t.Error("the code links a device without keys", w.Code)
	}
	r := httptest.NewRequest("POST", "http://plundarr.example.com/plundarr/v1/adopt", strings.NewReader(body(good, radarr)))
	r.RemoteAddr = abroad + ":5000"
	w := httptest.NewRecorder()
	if front.Config.Handler.ServeHTTP(w, r); w.Code != 403 {
		t.Error("the code works over plain http", w.Code)
	}
	if len(store.Devices()) != had {
		t.Fatal("something was given out")
	}
	swap("keys and code", good, radarr, https, 200)
	swap("a used code", good, radarr, https, 403)
	old := ask("192.168.1.5", own)
	s.mu.Lock()
	for k, c := range s.swaps {
		c.until = time.Now().Add(-time.Second)
		s.swaps[k] = c
	}
	s.mu.Unlock()
	swap("an old code", old, radarr, https, 403)
	code := ask("192.168.1.5", own)
	swap("a wrong key", code, `"radarr":"x"`, https, 401)
	swap("a code that came with a wrong key", code, radarr, https, 403)
	swap("a code for Radarr with only Sonarr's key", ask("192.168.1.5", own), `"sonarr":"sonarrs-key"`, https, 401)
	if n := len(store.Devices()); n != had+1 {
		t.Error(n-had, "devices added")
	}
	code, won := ask("192.168.1.5", own), atomic.Int32{}
	var wait sync.WaitGroup
	for range 20 {
		wait.Go(func() {
			if s.useSwap(code) != "" {
				won.Add(1)
			}
		})
	}
	if wait.Wait(); won.Load() != 1 {
		t.Error("one code worked", won.Load(), "times")
	}
	for range swapMost + 5 {
		s.addSwap("radarr")
	}
	if len(s.swaps) > swapMost {
		t.Error(len(s.swaps), "codes")
	}
}

func TestFilmsComeStraightFromTheHouse(t *testing.T) {
	front, _, _ := setup(t)
	t.Setenv("PLUNDARR_PUBLIC_URL", "https://plundarr.example.com")
	t.Setenv("PLUNDARR_FILMS_URL", "https://films.example.com:44444")
	const films = "https://films.example.com:44444/jellyfin"
	header := map[string]string{"X-Emby-Token": "jf-token"}
	for _, x := range []struct {
		path string
		h    map[string]string
		code int
		to   string
	}{
		{"/jellyfin/Videos/abc/stream.mkv?static=true&ApiKey=jf-token", nil, 302, films + "/Videos/abc/stream.mkv?static=true&ApiKey=jf-token"},
		{"/jellyfin/Videos/abc/stream?static=true", header, 302, films + "/Videos/abc/stream?static=true&ApiKey=jf-token"},
		{"/jellyfin/videos/abc/master.m3u8?api_key=jf-token", nil, 302, films + "/videos/abc/master.m3u8?api_key=jf-token"},
		{"/jellyfin/videos/abc/hls1/main/0.ts?ApiKey=jf-token", nil, 302, films + "/videos/abc/hls1/main/0.ts?ApiKey=jf-token"},
		{"/jellyfin/emby/Audio/abc/universal", header, 302, films + "/emby/Audio/abc/universal?ApiKey=jf-token"},
		{"/jellyfin/Items/abc/Download", header, 302, films + "/Items/abc/Download?ApiKey=jf-token"},
		{"/jellyfin/Videos/abc/stream?static=true", nil, 401, ""}, // nobody is sent on without a sign-in
		{"/jellyfin/Videos/abc/def/Subtitles/2/0/Stream.vtt", header, 200, ""},
		{"/jellyfin/Items/abc", header, 200, ""},
	} {
		w := from(front, abroad, "GET", x.path, "", x.h)
		if w.Code != x.code || w.Header().Get("Location") != x.to {
			t.Errorf("%s: %d %s", x.path, w.Code, w.Header().Get("Location"))
		}
	}
	at := func(ip, host, path string) int {
		r := httptest.NewRequest("GET", "https://"+host+path, nil)
		r.RemoteAddr = ip + ":5000"
		w := httptest.NewRecorder()
		front.Config.Handler.ServeHTTP(w, r)
		return w.Code
	}
	for p, want := range map[string]int{
		"/jellyfin/Videos/abc/stream?ApiKey=jf-token": 200, "/jellyfin/Videos/abc/stream": 401,
		"/": 404, "/plundarr/v1/state": 404, "/jellyfin/Users/AuthenticateByName": 404,
	} {
		if got := at(abroad, "films.example.com:44444", p); got != want {
			t.Error("at the address for films:", p, got)
		}
	}
	if got := at("192.168.1.5", "plundarr.example.com", "/jellyfin/Videos/abc/stream"); got != 200 {
		t.Error("films at home take a detour:", got)
	}
	if c := from(front, abroad, "GET", "/", "", nil).Header().Get("Content-Security-Policy"); !strings.Contains(c, "media-src 'self' https://films.example.com:44444") || !strings.Contains(c, "connect-src 'self' https://films.example.com:44444") {
		t.Error("the page may not play from there:", c)
	}
}
