package main

import (
	"encoding/json"
	"encoding/pem"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

const realKey = "real-upstream-key"

var full bool // whether the fake Jellyfin has as many guests online as it may

const fullText = "guest is already online on 4 devices, the most at once. Try again in a few minutes."

func tooMany(w http.ResponseWriter) {
	w.Header().Set(limitHeader, "1")
	w.WriteHeader(403)
	io.WriteString(w, fullText)
}

var wizard = "true" // whether the fake Jellyfin has been set up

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
			if full && in.Username == "guest" {
				tooMany(w)
				return
			}
			json.NewEncoder(w).Encode(map[string]any{"AccessToken": map[bool]string{true: "jf-token", false: "jf-" + in.Username}[in.Username == "boss"], "User": map[string]any{"Id": "id-" + in.Username, "Name": in.Username,
				"Policy": map[string]any{"IsAdministrator": in.Username == "boss"}}})
		case "/Users/Me":
			if full && strings.Contains(r.Header.Get("Authorization"), "jf-guest") {
				tooMany(w)
				return
			}
			name := "boss"
			if strings.Contains(r.Header.Get("Authorization"), "jf-nobody") {
				w.WriteHeader(401)
				return
			}
			if a := r.Header.Get("Authorization"); strings.Contains(a, "jf-guest") {
				name = "guest"
			}
			json.NewEncoder(w).Encode(map[string]any{"Name": name, "Policy": map[string]any{"IsAdministrator": name == "boss"}})
		case "/System/Info/Public":
			io.WriteString(w, `{"Version":"12","StartupWizardCompleted":`+wizard+`}`)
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

// An app linked straight to Radarr has only Radarr's key: enough to watch what arrives, not for anything else here.
func TestArrivingTakesRadarrsOwnKey(t *testing.T) {
	front, _, _ := setup(t)
	for key, want := range map[string]int{realKey: 200, "": 401, realKey + "x": 401, realKey[1:]: 401} {
		if res, _ := do(t, "GET", front.URL+"/plundarr/v1/arriving?engine=radarr&id=1", "", map[string]string{"X-Api-Key": key}); res.StatusCode != want {
			t.Fatal(len(key), res.StatusCode, "wanted", want)
		}
	}
	if res, _ := do(t, "GET", front.URL+"/plundarr/v1/devices", "", map[string]string{"X-Api-Key": realKey}); res.StatusCode != 401 {
		t.Fatal("Radarr's key opened more than it should", res.StatusCode)
	}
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
	for _, k := range []string{"", "nope", realKey + "x", realKey[1:]} {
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

// Programs beside Plundarr, such as the language keeper, come with Radarr's own key. It opens Radarr's address and nothing else.
func TestRadarrsOwnKeyOnItsAddress(t *testing.T) {
	front, _, _ := setup(t)
	own := map[string]string{"X-Api-Key": realKey}
	if res, _ := do(t, "GET", front.URL+"/radarr/api/v3/movie", "", own); res.StatusCode != 200 {
		t.Error("its own key was refused:", res.StatusCode)
	}
	for _, p := range []string{"/radarr/api/v3/config/host", "/radarr/api/v3/system/backup", "/radarr/initialize.json", "/radarr/api/v3/movie?apikey=" + realKey,
		"/plundarr/v1/devices", "/plundarr/v1/indexers", "/plundarr/v1/users"} {
		with := own
		if strings.Contains(p, "apikey") {
			with = nil
		}
		if res, _ := do(t, "GET", front.URL+p, "", with); res.StatusCode == 200 {
			t.Error("reachable with Radarr's key:", p)
		}
	}
	r := httptest.NewRequest("GET", "/", nil)
	r.RemoteAddr = "192.168.1.5:1"
	r.Header.Set("X-Api-Key", realKey)
	for id, want := range map[string]bool{"radarr": true, "sonarr": true, "prowlarr": false, "jellyfin": false} {
		if itsOwnKey(&Engine{ID: id, Key: realKey}, r) != want {
			t.Error(id, "should be", want)
		}
	}
	if itsOwnKey(&Engine{ID: "sonarr", Key: "another"}, r) || itsOwnKey(&Engine{ID: "sonarr"}, r) {
		t.Error("Radarr's key opened Sonarr")
	}
}

func signIn(t *testing.T, front *httptest.Server, user, pass string) (map[string]string, *http.Response, string) {
	t.Helper()
	res, body := do(t, "POST", front.URL+"/plundarr/v1/login", `{"username":"`+user+`","password":"`+pass+`"}`, nil)
	return map[string]string{"Cookie": strings.Split(res.Header.Get("Set-Cookie"), ";")[0]}, res, body
}

func TestSignIn(t *testing.T) {
	front, store, seen := setup(t)
	cookie, res, body := signIn(t, front, "boss", "right")
	if res.StatusCode != 200 || !strings.Contains(body, `"role":"admin"`) {
		t.Fatal(res.StatusCode, body)
	}
	if strings.Contains(body, "jf-token") {
		t.Fatal("the page was given the Jellyfin sign-in")
	}
	if raw, _ := json.Marshal(store.d); strings.Contains(string(raw), "jf-token") {
		t.Fatal("the Jellyfin sign-in is saved in the open")
	}
	if res, _ := do(t, "GET", front.URL+"/radarr/api/v3/movie", "", cookie); res.StatusCode != 200 {
		t.Fatal("the browser session can't read the library")
	}
	do(t, "GET", front.URL+"/jellyfin/Items", "", cookie)
	if a := (*seen)[len(*seen)-1].Header.Get("Authorization"); !strings.Contains(a, `Token="jf-token"`) {
		t.Fatal("Jellyfin wasn't told who is asking:", a)
	}
	if c := (*seen)[len(*seen)-1].Header.Get("Cookie"); c != "" {
		t.Fatal("the cookie reached Jellyfin")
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
		signIn(t, front, "boss", "wrong")
	}
	if _, res, _ := signIn(t, front, "boss", "right"); res.StatusCode != 429 {
		t.Fatal("no limit on wrong passwords", res.StatusCode)
	}
}

func TestRoles(t *testing.T) {
	front, _, _ := setup(t)
	boss, _, _ := signIn(t, front, "boss", "right")
	guest, _, body := signIn(t, front, "guest", "right")
	if !strings.Contains(body, `"role":"watch"`) {
		t.Fatal(body)
	}
	try := func(who map[string]string, method, p, body string, want int) {
		t.Helper()
		if res, _ := do(t, method, front.URL+p, body, who); res.StatusCode != want {
			t.Errorf("%s %s: %d, want %d", method, p, res.StatusCode, want)
		}
	}
	try(guest, "GET", "/radarr/api/v3/movie", "", 200)
	try(guest, "GET", "/radarr/api/v3/config/ui", "", 403)
	try(guest, "GET", "/radarr/api/v3/notification", "", 403)
	try(guest, "GET", "/radarr/api/v3/moviefoo", "", 403)
	try(guest, "POST", "/radarr/api/v3/movie", "{}", 403)
	try(guest, "GET", "/plundarr/v1/engines", "", 403)
	try(guest, "PUT", "/plundarr/v1/roles/id-guest", `{"role":"add"}`, 403)
	try(boss, "PUT", "/plundarr/v1/roles/id-guest", `{"role":"admin"}`, 400)
	try(boss, "PUT", "/plundarr/v1/roles/id-guest", `{"role":"add"}`, 200)
	try(guest, "POST", "/radarr/api/v3/movie", "{}", 200)
	try(guest, "DELETE", "/radarr/api/v3/movie/1", "", 403)
	try(guest, "POST", "/radarr/api/v3/command", `{"name":"MoviesSearch"}`, 200)
	try(guest, "POST", "/radarr/api/v3/command", `{"name":"Backup"}`, 403)
	try(boss, "GET", "/radarr/api/v3/filesystem", "", 200)
	try(guest, "GET", "/radarr/api/v3/filesystem", "", 404)
	try(boss, "GET", "/radarr/api/v3/config/host", "", 404)
	try(boss, "PUT", "/plundarr/v1/roles/id-guest", `{"role":"","signOut":true}`, 200)
	try(guest, "GET", "/radarr/api/v3/movie", "", 401)
	try(boss, "GET", "/radarr/api/v3/movie", "", 200)
}

func TestPairingCodeWorksOnce(t *testing.T) {
	front, store, _ := setup(t)
	boss, _, _ := signIn(t, front, "boss", "right")
	_, body := do(t, "POST", front.URL+"/plundarr/v1/devices/code", `{"name":"Phone"}`, boss)
	var c struct{ Code string }
	json.Unmarshal([]byte(body), &c)
	pair := func(code string) (*http.Response, string) {
		return do(t, "POST", front.URL+"/plundarr/v1/pair", `{"code":"`+code+`"}`, nil)
	}
	if res, _ := pair("nope"); res.StatusCode != 410 {
		t.Fatal("a made-up code worked")
	}
	if res, body := pair(c.Code); res.StatusCode != 200 || !strings.Contains(body, `"plundarr-backup"`) || len(store.Devices()) != 1 {
		t.Fatal(res.StatusCode, body)
	}
	if res, _ := pair(c.Code); res.StatusCode != 410 {
		t.Fatal("a code worked twice")
	}
}

func TestPrivateCertificateGoesWithTheCode(t *testing.T) {
	front, _, _ := setup(t)
	boss, _, _ := signIn(t, front, "boss", "right")
	file := filepath.Join(t.TempDir(), "ca.crt")
	os.WriteFile(file, pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: []byte("secret")}), 0o600)
	add, _ := os.OpenFile(file, os.O_APPEND|os.O_WRONLY, 0)
	pem.Encode(add, &pem.Block{Type: "CERTIFICATE", Bytes: []byte("cert")})
	add.Close()
	ask := func(proto string) string {
		_, body := do(t, "POST", front.URL+"/plundarr/v1/devices/code", `{"name":"Phone"}`, map[string]string{"Cookie": boss["Cookie"], "X-Forwarded-Proto": proto})
		return body
	}
	if strings.Contains(ask("https"), "certificate") {
		t.Fatal("a fingerprint without a certificate")
	}
	t.Setenv("PLUNDARR_CA", file)
	if !strings.Contains(ask("https"), `"certificate"`) || strings.Contains(ask("http"), `"certificate"`) {
		t.Fatal("the fingerprint belongs in https codes only")
	}
	res, body := do(t, "GET", front.URL+"/plundarr/v1/certificate", "", nil)
	if res.StatusCode != 200 || !strings.Contains(body, "BEGIN CERTIFICATE") || strings.Contains(body, "PRIVATE") {
		t.Fatal(res.StatusCode, body)
	}
}

func TestSetupIsOnlyOpenBeforeThereIsAnOwner(t *testing.T) {
	front, _, _ := setup(t)
	if res, _ := do(t, "POST", front.URL+"/plundarr/v1/setup/claim", "", nil); res.StatusCode != 409 {
		t.Fatal("setup was open on a finished server", res.StatusCode)
	}
	if res, _ := do(t, "GET", front.URL+"/jellyfin/Startup/User", "", nil); res.StatusCode != 404 {
		t.Fatal("Jellyfin's own setup is reachable")
	}
	wizard = "false"
	defer func() { wizard = "true" }()
	front, _, _ = setup(t)
	res, _ := do(t, "POST", front.URL+"/plundarr/v1/setup/claim", "", nil)
	if res.StatusCode != 200 {
		t.Fatal(res.StatusCode)
	}
	mine := map[string]string{"Cookie": strings.Split(res.Header.Get("Set-Cookie"), ";")[0]}
	if res, _ := do(t, "POST", front.URL+"/plundarr/v1/setup/claim", "", nil); res.StatusCode != 409 {
		t.Fatal("two browsers could set it up")
	}
	if res, _ := do(t, "GET", front.URL+"/plundarr/v1/engines", "", mine); res.StatusCode != 200 {
		t.Fatal(res.StatusCode)
	}
	do(t, "POST", front.URL+"/plundarr/v1/setup/finish", "", mine)
	if res, _ := do(t, "GET", front.URL+"/plundarr/v1/engines", "", mine); res.StatusCode != 401 {
		t.Fatal("setup stayed open", res.StatusCode)
	}
}

func TestAddresses(t *testing.T) {
	for in, want := range map[address]string{
		{Host: "radarr", Port: 7878}:                             "http://radarr:7878",
		{Host: "https://tv.example.com/sonarr/"}:                 "https://tv.example.com/sonarr",
		{Host: "http://203.0.113.5:8989", Port: 1}:               "http://203.0.113.5:8989",
		{Host: "2001:db8::1", Port: 80}:                          "http://[2001:db8::1]",
		{Host: "x", Port: 443, HTTPS: true, URLBase: "/radarr/"}: "https://x/radarr",
		{Host: "a b"}: "",
	} {
		if got, _ := in.url(); got != want {
			t.Errorf("%+v: %q, want %q", in, got, want)
		}
	}
}

func TestNextBackup(t *testing.T) {
	last := time.Date(2026, 12, 23, 14, 0, 0, 0, time.UTC) // a Wednesday
	for every, want := range map[string]string{"day": "2026-12-24", "week": "2026-12-27", "month": "2027-01-01"} {
		if got := nextBackup(every, last).Format("2006-01-02"); got != want {
			t.Error(every, got)
		}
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
