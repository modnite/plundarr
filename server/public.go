package main

import (
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/json"
	"io"
	"log"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

// Plundarr can have an address on the internet. Whoever comes in from there can sign in, watch and add things as at
// home, but settings that could take over the server stay at home, and nothing of Jellyfin answers without a sign-in.

// publicAddress is Plundarr's own https address that works everywhere, such as https://plundarr.example.com. Empty when it has none.
func publicAddress() string {
	a := strings.TrimRight(env("PLUNDARR_PUBLIC_URL", ""), "/")
	if u, err := url.Parse(a); err != nil || u.Scheme != "https" || u.Hostname() == "" || u.Path != "" {
		return ""
	}
	return a
}

// filmAddress is where films come straight from the house, such as https://films.example.com:44444, when the public address
// goes through a service that shouldn't carry video. Nobody has to know it: whoever asks for a film is sent on to it.
func filmAddress() string {
	a := strings.TrimRight(env("PLUNDARR_FILMS_URL", ""), "/")
	if u, err := url.Parse(a); err != nil || u.Scheme != "https" || u.Hostname() == "" || u.Path != "" || publicAddress() == "" {
		return ""
	}
	return a
}

// atFilms says whether a request came by the address for films.
func atFilms(r *http.Request) bool {
	u, err := url.Parse(filmAddress())
	return err == nil && u.Host != "" && strings.EqualFold(r.Host, u.Host)
}

// trustedProxies are the addresses in PLUNDARR_PROXIES. Only what comes from there may say who is really asking.
var trustedProxies = sync.OnceValue(func() []netip.Prefix { return readProxies(os.Getenv("PLUNDARR_PROXIES")) })

func readProxies(list string) (out []netip.Prefix) {
	for _, x := range strings.FieldsFunc(list, func(r rune) bool { return r == ',' || r == ' ' }) {
		p, err := netip.ParsePrefix(x)
		if err != nil {
			a, err := netip.ParseAddr(x)
			if err != nil {
				log.Printf("error: PLUNDARR_PROXIES: %q isn't an address", x)
				continue
			}
			p = netip.PrefixFrom(a, a.BitLen())
		}
		out = append(out, p)
	}
	return out
}

func within(a netip.Addr, list []netip.Prefix) bool {
	return slices.ContainsFunc(list, func(p netip.Prefix) bool { return p.Contains(a) })
}

// caller is the address of whoever is asking, also when a trusted proxy passes the question on.
func caller(r *http.Request) netip.Addr { return callerFrom(r, trustedProxies()) }

func callerFrom(r *http.Request, proxies []netip.Prefix) netip.Addr {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	a, _ := netip.ParseAddr(host)
	a = a.Unmap().WithZone("")
	if !a.IsValid() || !within(a, proxies) {
		return a
	}
	// The last one that isn't a proxy itself. What stands before it can be made up.
	said := strings.Split(strings.Join(r.Header.Values("X-Forwarded-For"), ","), ",")
	for i := len(said) - 1; i >= 0; i-- {
		b, err := netip.ParseAddr(strings.TrimSpace(said[i]))
		if err != nil {
			break
		}
		if a = b.Unmap().WithZone(""); !within(a, proxies) {
			break
		}
	}
	return a
}

// outside says whether someone asks from the internet, and not from home or over a private network such as WireGuard.
// The house's own public address isn't home: providers let many customers share one.
func outside(r *http.Request) bool {
	a := caller(r)
	return !(a.IsPrivate() || a.IsLoopback() || a.IsLinkLocalUnicast())
}

const homeOnly = "That only works at home, or over your private network."

// denied answers in the shape Plundarr's page reads and the one the apps read.
func denied(w http.ResponseWriter, code int, msg string) {
	reply(w, code, map[string]string{"error": msg, "message": msg})
}

// homeSetting says whether a request to Plundarr itself, Radarr, Sonarr or Prowlarr could change how the server works or
// show what it keeps secret. "p" is in small letters.
func homeSetting(method, p string) bool {
	read := method == http.MethodGet || method == http.MethodHead || method == http.MethodOptions
	if rest, ok := strings.CutPrefix(p, "/plundarr/v1/"); ok {
		first, more, _ := strings.Cut(rest, "/")
		switch first {
		case "setup", "engines", "backups", "open-backup", "connect", "logs":
			return true
		case "indexers":
			return more != "" || !read // the feeds are for Radarr and Sonarr
		case "downloads", "watching", "tmdb", "roles", "compress":
			return !read
		case "devices":
			return method == http.MethodPost // removing one is fine
		case "arriving":
			return more == "settings" && !read
		}
		return false
	}
	for _, id := range []string{"radarr", "sonarr", "prowlarr"} {
		rest, ok := strings.CutPrefix(p, "/"+id+"/api/")
		if !ok || read {
			continue
		}
		_, rest, _ = strings.Cut(rest, "/")
		first, _, _ := strings.Cut(rest, "/")
		switch first {
		// Each of these can make the server run a program, call another address or write somewhere else.
		case "config", "notification", "downloadclient", "indexer", "indexerproxy", "importlist", "applications", "metadata", "rootfolder", "remotepathmapping", "system":
			return true
		}
	}
	return false
}

var (
	jellyfinPicture = regexp.MustCompile(`^/(items|artists|genres|musicgenres|persons|studios|years)/[^/]+/images/[a-z]+(/\d+)?$|^/userimage$|^/users/[^/]+/images/[a-z]+$`)
	// Film and sound itself. Subtitles and pictures are small and stay where they are.
	jellyfinFilm = regexp.MustCompile(`^/(videos|audio)/[^/]+/(stream|universal|main|master|live|original|hls|hls1)([./].*)?$|^/videos/[^/]+/[^/]+/(stream|main|master|live|original|hls|hls1)([./].*)?$|^/items/[^/]+/(download|file)$|^/livetv/live(streamfiles|recordings)/.+$`)
	jellyfinOpen = []string{"/system/info/public", "/system/ping", "/branding/configuration", "/branding/css", "/branding/css.css", "/branding/splashscreen",
		"/quickconnect/enabled", "/quickconnect/connect"}
	jellyfinSignIn = []string{"/users/authenticatebyname", "/users/authenticatewithquickconnect", "/quickconnect/initiate"}
	// With these someone who guessed an administrator's password could take over the server itself.
	jellyfinHome = []string{"/startup", "/packages", "/repositories", "/plugins", "/environment", "/backup", "/auth/keys", "/system/configuration", "/system/restart",
		"/system/shutdown", "/system/logs", "/library/virtualfolders"}
)

// jellyfinPath is how Jellyfin reads a path: it doesn't look at capitals and also answers under two old names.
func jellyfinPath(p string) string {
	p = strings.ToLower(path.Clean("/" + p))
	for _, old := range []string{"/emby", "/mediabrowser"} {
		if rest, ok := strings.CutPrefix(p, old); ok && strings.HasPrefix(rest, "/") {
			return rest
		}
	}
	return p
}

// jellyfinToken is the sign-in a request to Jellyfin carries, wherever it is.
func jellyfinToken(r *http.Request) string {
	for _, h := range []string{"X-Emby-Token", "X-MediaBrowser-Token"} {
		if v := r.Header.Get(h); v != "" {
			return v
		}
	}
	for _, h := range []string{"Authorization", "X-Emby-Authorization"} {
		if _, v, ok := strings.Cut(r.Header.Get(h), "Token="); ok {
			v, _, _ = strings.Cut(strings.TrimPrefix(v, `"`), `"`)
			if v, _, _ = strings.Cut(v, ","); v != "" {
				return v
			}
		}
	}
	for name, v := range r.URL.Query() {
		if strings.EqualFold(name, "apikey") || strings.EqualFold(name, "api_key") {
			return v[0]
		}
	}
	return ""
}

// tokens remembers for a few minutes what Jellyfin said about a sign-in.
type tokens struct {
	mu sync.Mutex
	m  map[string]tokenSeen
}

type tokenSeen struct {
	good  bool
	until time.Time
}

func (s *Server) goodToken(ctx context.Context, token string) bool {
	if token == "" || len(token) > 200 {
		return false
	}
	k := hashKey(token)
	s.tokens.mu.Lock()
	seen, ok := s.tokens.m[k]
	s.tokens.mu.Unlock()
	if ok && time.Now().Before(seen.until) {
		return seen.good
	}
	ctx, stop := context.WithTimeout(ctx, 10*time.Second)
	defer stop()
	e := s.engine("jellyfin")
	if e == nil || strings.ContainsAny(token, "\"\r\n") {
		return false
	}
	// Only the sign-in itself: with a name beside it, Jellyfin would give the phone or TV it belongs to that name.
	err := s.call(ctx, "Jellyfin", "GET", e.Addr()+"/Users/Me", map[string]string{"Authorization": `MediaBrowser Token="` + token + `"`}, nil, nil)
	code := codeOf(err)
	// A key made in Jellyfin's settings belongs to nobody, so Jellyfin answers 400: it knows the key, but not a person.
	good := err == nil || code == http.StatusBadRequest
	if !good && code != http.StatusUnauthorized && code != http.StatusForbidden {
		return false // Jellyfin didn't really answer: ask again next time
	}
	life := time.Minute
	if good {
		life = 5 * time.Minute
	}
	s.tokens.mu.Lock()
	defer s.tokens.mu.Unlock()
	if s.tokens.m == nil || len(s.tokens.m) > 5000 {
		s.tokens.m = map[string]tokenSeen{}
	}
	s.tokens.m[k] = tokenSeen{good, time.Now().Add(life)}
	return good
}

// answerOutside looks at a request from the internet first. It returns false when it answered itself.
func (s *Server) answerOutside(w http.ResponseWriter, r *http.Request) bool {
	low := strings.ToLower(path.Clean(r.URL.Path))
	if homeSetting(r.Method, low) {
		denied(w, http.StatusForbidden, homeOnly)
		return false
	}
	if atFilms(r) && !strings.HasPrefix(low, "/jellyfin/videos/") && !strings.HasPrefix(low, "/jellyfin/audio/") && !strings.HasPrefix(low, "/jellyfin/items/") && !strings.HasPrefix(low, "/jellyfin/livetv/") {
		http.NotFound(w, r)
		return false
	}
	rest, ok := strings.CutPrefix(low, "/jellyfin/")
	if !ok || r.Method == http.MethodOptions { // asking permission carries no data
		return true
	}
	// An encoded slash could mean something else to Jellyfin than it does here.
	if strings.Contains(strings.ToLower(r.URL.RawPath), "%2f") || strings.Contains(r.URL.Path, `\`) {
		denied(w, http.StatusBadRequest, "That address isn't valid.")
		return false
	}
	p := jellyfinPath(rest)
	for _, h := range jellyfinHome {
		if p == h || strings.HasPrefix(p, h+"/") {
			denied(w, http.StatusForbidden, homeOnly)
			return false
		}
	}
	read := r.Method == http.MethodGet || r.Method == http.MethodHead
	switch {
	case read && (slices.Contains(jellyfinOpen, p) || jellyfinPicture.MatchString(p)), p == "/system/ping":
		return true
	case read && (p == "/web" || strings.HasPrefix(p, "/web/") || p == "/favicon.ico" || p == "/robots.txt"): // Jellyfin's own page, for an address of its own
		return true
	case read && p == "/users/public": // who has an account is nobody's business
		reply(w, 200, []string{})
		return false
	case slices.Contains(jellyfinSignIn, p):
		return s.outsideSignIn(w, r, p)
	}
	token := jellyfinToken(r)
	if x := s.session(r); x != nil && x.Token != "" && !ownJellyfinKey(r) {
		token = x.Token
	} else if !s.goodToken(r.Context(), token) {
		denied(w, http.StatusUnauthorized, "Sign in first.")
		return false
	}
	if to := filmAddress(); to != "" && read && !atFilms(r) && jellyfinFilm.MatchString(p) {
		q := r.URL.RawQuery
		if u := *r.URL; jellyfinToken(&http.Request{URL: &u}) == "" { // a cookie or header doesn't come along to another address
			q = strings.TrimPrefix(q+"&ApiKey="+url.QueryEscape(token), "&")
		}
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("Location", to+r.URL.EscapedPath()+"?"+q)
		w.WriteHeader(http.StatusFound)
		return false
	}
	return true
}

// outsideSignIn passes an app's sign-in on to Jellyfin, unless there were too many wrong ones.
func (s *Server) outsideSignIn(w http.ResponseWriter, r *http.Request, p string) bool {
	keys := []try{{"ask " + caller(r).String(), 60}}
	if p == "/users/authenticatebyname" {
		raw, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 1<<16))
		if err != nil {
			denied(w, http.StatusBadRequest, "That request couldn't be read.")
			return false
		}
		r.Body = io.NopCloser(bytes.NewReader(raw))
		var in struct{ Username string }
		if json.Unmarshal(raw, &in) != nil || in.Username == "" { // so a name can't slip past the count in another shape
			denied(w, http.StatusBadRequest, "Enter your username and password.")
			return false
		}
		keys = tries(r, in.Username)
	}
	if !s.limit.allowed(keys...) {
		denied(w, http.StatusTooManyRequests, "Too many tries. Wait 15 minutes.")
		return false
	}
	// Counted before the answer, so many tries at once don't get past. A right password takes it back.
	s.limit.failed(keys...)
	if p == "/users/authenticatebyname" {
		if c, ok := w.(*codeWriter); ok {
			c.good = func() { s.limit.undo(keys...) }
		}
	}
	return true
}

// tries are the counts a wrong password goes on. From the internet nobody can lock someone out at home, and hardly
// anyone out elsewhere, as most of it counts for the address that asks.
func tries(r *http.Request, user string) []try {
	ip, user := caller(r).String(), strings.ToLower(strings.TrimSpace(user))
	if outside(r) {
		return []try{{"ip " + ip, 2 * limitTries}, {"user " + user + " from " + ip, limitTries}, {"user " + user + " outside", 60}}
	}
	return []try{{"ip " + ip, limitTries}, {"user " + user, limitTries}}
}

// codeWriter calls good once the answer turns out to be a yes.
type codeWriter struct {
	http.ResponseWriter
	good func()
}

func (c *codeWriter) WriteHeader(code int) {
	if c.good != nil && code == http.StatusOK {
		c.good()
	}
	c.good = nil
	c.ResponseWriter.WriteHeader(code)
}

func (c *codeWriter) Unwrap() http.ResponseWriter { return c.ResponseWriter }

// address tells linked phones and TVs where Plundarr is reachable from everywhere, so they can move there by themselves.
func (s *Server) address(w http.ResponseWriter, r *http.Request) {
	out := map[string]string{"address": publicAddress()}
	if e := s.arrOf(r); e != nil && out["address"] != "" {
		if code := s.addSwap(e.ID); code != "" {
			out["code"] = code
		}
	}
	w.Header().Set("Cache-Control", "no-store")
	reply(w, 200, out)
}

// A swap is a code that shows an app was at home a moment ago. A device at home can still reach the public address from
// outside, when it asks another name server than the one in the house. It works once, and only next to the key it was given for.
type swap struct {
	engine string
	until  time.Time
}

const swapLife, swapMost = 5 * time.Minute, 200

func (s *Server) addSwap(engine string) string {
	code := newKey() + newKey()
	s.mu.Lock()
	defer s.mu.Unlock()
	for k, c := range s.swaps {
		if time.Now().After(c.until) {
			delete(s.swaps, k)
		}
	}
	if len(s.swaps) >= swapMost {
		return ""
	}
	if s.swaps == nil {
		s.swaps = map[string]swap{}
	}
	s.swaps[hashKey(code)] = swap{engine, time.Now().Add(swapLife)}
	return code
}

// useSwap takes a code out of the list, whatever comes of it, and says whose key has to come with it.
func (s *Server) useSwap(code string) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := hashKey(code)
	c, ok := s.swaps[k]
	delete(s.swaps, k)
	if !ok || time.Now().After(c.until) {
		return ""
	}
	return c.engine
}

// adopt gives an app that is linked straight to Radarr, Sonarr or Prowlarr a key of its own, so it can go through Plundarr's
// encrypted address from then on. It has to be at home, or have a code it was given there just before, and show their real
// keys, with which it could do everything already.
func (s *Server) adopt(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name string
		Keys map[string]string
		Code string
	}
	if !isHTTPS(r) || publicAddress() == "" {
		denied(w, http.StatusForbidden, homeOnly)
		return
	}
	must := "" // whose key has to be there
	if outside(r) {
		// Whatever is wrong gets the same answer, before the keys are looked at.
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 2048)).Decode(&in) == nil && in.Code != "" {
			must = s.useSwap(in.Code)
		}
		if must == "" {
			denied(w, http.StatusForbidden, homeOnly)
			return
		}
	} else if !readJSON(w, r, &in) {
		return
	}
	who := try{"adopt " + caller(r).String(), limitTries}
	if !s.limit.allowed(who) {
		fail(w, http.StatusTooManyRequests, "Too many tries. Wait 15 minutes.")
		return
	}
	own := []*Engine{}
	for _, e := range s.engines {
		k := e.APIKey()
		if e.API == "" || e.Addr() != "" && k != "" && subtle.ConstantTimeCompare([]byte(k), []byte(in.Keys[e.ID])) == 1 {
			own = append(own, e)
		}
	}
	if !slices.ContainsFunc(own, func(e *Engine) bool { return e.API != "" && (must == "" || e.ID == must) }) {
		s.limit.failed(who)
		fail(w, http.StatusUnauthorized, "Those keys aren't from here.")
		return
	}
	if in.Name = strings.TrimSpace(in.Name); in.Name == "" || len(in.Name) > 60 {
		in.Name = "Phone or TV"
	}
	s.giveDevice(w, r, in.Name, "", own)
}
