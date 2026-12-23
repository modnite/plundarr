package main

import (
	"bytes"
	"context"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"
)

//go:embed web/index.html
var page []byte

const cookieName = "plundarr_session"

type Server struct {
	mux     *http.ServeMux
	store   *Store
	engines []*Engine
	limit   limiter
	client  *http.Client
}

func NewServer(store *Store, engines []*Engine) (*Server, error) {
	s := &Server{mux: http.NewServeMux(), store: store, engines: engines, client: &http.Client{Timeout: 15 * time.Second}}
	s.mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-cache")
		w.Header().Set("X-Frame-Options", "DENY")
		w.Write(page)
	})
	s.mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) { w.Write([]byte("ok")) })
	s.mux.HandleFunc("POST /plundarr/v1/login", s.login)
	s.mux.HandleFunc("POST /plundarr/v1/logout", s.owner(s.logout))
	s.mux.HandleFunc("GET /plundarr/v1/status", s.owner(s.status))
	s.mux.HandleFunc("GET /plundarr/v1/devices", s.owner(s.devices))
	s.mux.HandleFunc("POST /plundarr/v1/devices", s.owner(s.addDevice))
	s.mux.HandleFunc("DELETE /plundarr/v1/devices/{id}", s.owner(s.removeDevice))
	for _, e := range engines {
		if e.URL == "" {
			continue
		}
		proxy, err := proxyFor(e)
		if err != nil {
			return nil, fmt.Errorf("%s address: %w", e.Name, err)
		}
		s.mux.Handle("/"+e.ID+"/", s.guard(e, proxy))
	}
	return s, nil
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) { s.mux.ServeHTTP(w, r) }

func reply(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, code int, msg string) { reply(w, code, map[string]string{"error": msg}) }

// guard decides who may reach a server. Jellyfin checks its own sign-ins; the others need a Plundarr device key or session.
func (s *Server) guard(e *Engine, next http.Handler) http.Handler {
	if e.API == "" {
		return next
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p := strings.TrimPrefix(r.URL.Path, "/"+e.ID)
		if path.Clean(p) != strings.TrimRight(p, "/") || !arrAllowed(e, p) {
			fail(w, http.StatusNotFound, "Not available through Plundarr.")
			return
		}
		// Browsers and the Samsung app ask permission first, without a key. That request carries no data.
		if r.Method == http.MethodOptions {
			next.ServeHTTP(w, r)
			return
		}
		if _, ok := s.store.DeviceFor(keyFrom(r)); !ok {
			if _, ok := s.sessionUser(r); !ok {
				fail(w, http.StatusUnauthorized, "Sign in to Plundarr, or use a device key.")
				return
			}
		}
		if e.APIKey() == "" {
			fail(w, http.StatusBadGateway, e.Name+"'s API key isn't available to Plundarr.")
			return
		}
		next.ServeHTTP(w, r)
	})
}

// sessionUser accepts the browser cookie, but never from another site's page.
func (s *Server) sessionUser(r *http.Request) (string, bool) {
	if site := r.Header.Get("Sec-Fetch-Site"); site != "" && site != "same-origin" && site != "none" {
		return "", false
	}
	if o := r.Header.Get("Origin"); o != "" && !strings.HasSuffix(o, "://"+r.Host) {
		return "", false
	}
	c, err := r.Cookie(cookieName)
	if err != nil {
		return "", false
	}
	return s.store.SessionUser(c.Value)
}

type handler func(w http.ResponseWriter, r *http.Request, user string)

func (s *Server) owner(h handler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		user, ok := s.sessionUser(r)
		if !ok {
			fail(w, http.StatusUnauthorized, "Sign in first.")
			return
		}
		h(w, r, user)
	}
}

func (s *Server) engine(id string) *Engine {
	for _, e := range s.engines {
		if e.ID == id && e.URL != "" {
			return e
		}
	}
	return nil
}

var errSignIn = errors.New("wrong username or password")
var errNotAdmin = errors.New("only a Jellyfin administrator can manage Plundarr")

// jellyfinLogin checks a name and password with Jellyfin. The password is not kept and the Jellyfin session is closed again.
func (s *Server) jellyfinLogin(ctx context.Context, user, pass string) (string, error) {
	jf := s.engine("jellyfin")
	if jf == nil {
		return "", errors.New("Jellyfin isn't linked, so there is nothing to sign in with")
	}
	who := `MediaBrowser Client="Plundarr Server", Device="Plundarr Server", DeviceId="plundarr-server-` + newKey()[:12] + `", Version="` + version + `"`
	body, _ := json.Marshal(map[string]string{"Username": user, "Pw": pass})
	req, _ := http.NewRequestWithContext(ctx, "POST", jf.URL+"/Users/AuthenticateByName", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", who)
	res, err := s.client.Do(req)
	if err != nil {
		return "", errors.New("Jellyfin didn't answer")
	}
	defer res.Body.Close()
	if res.StatusCode == 401 || res.StatusCode == 403 {
		return "", errSignIn
	}
	var out struct {
		AccessToken string
		User        struct {
			Name   string
			Policy struct{ IsAdministrator bool }
		}
	}
	if res.StatusCode != 200 || json.NewDecoder(res.Body).Decode(&out) != nil || out.AccessToken == "" {
		return "", fmt.Errorf("Jellyfin answered %d", res.StatusCode)
	}
	end, _ := http.NewRequestWithContext(ctx, "POST", jf.URL+"/Sessions/Logout", nil)
	end.Header.Set("Authorization", who+`, Token="`+out.AccessToken+`"`)
	if r, err := s.client.Do(end); err == nil {
		r.Body.Close()
	}
	if !out.User.Policy.IsAdministrator {
		return "", errNotAdmin
	}
	return out.User.Name, nil
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	if site := r.Header.Get("Sec-Fetch-Site"); site != "" && site != "same-origin" {
		fail(w, http.StatusForbidden, "Sign in from Plundarr's own page.")
		return
	}
	var in struct{ Username, Password string }
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in) != nil || in.Username == "" {
		fail(w, http.StatusBadRequest, "Enter your Jellyfin username and password.")
		return
	}
	ip, _, _ := net.SplitHostPort(r.RemoteAddr)
	who := []string{"ip " + ip, "user " + strings.ToLower(in.Username)}
	if !s.limit.allowed(who...) {
		fail(w, http.StatusTooManyRequests, "Too many tries. Wait 15 minutes.")
		return
	}
	user, err := s.jellyfinLogin(r.Context(), in.Username, in.Password)
	if err != nil {
		code := http.StatusBadGateway
		if errors.Is(err, errSignIn) || errors.Is(err, errNotAdmin) {
			s.limit.failed(who...)
			code = http.StatusUnauthorized
		}
		msg := err.Error()
		fail(w, code, strings.ToUpper(msg[:1])+msg[1:]+".")
		return
	}
	s.limit.clear(who...)
	key, err := s.store.AddSession(user)
	if err != nil {
		fail(w, http.StatusInternalServerError, "Couldn't save the sign-in.")
		return
	}
	http.SetCookie(w, &http.Cookie{Name: cookieName, Value: key, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode,
		Secure: isHTTPS(r), MaxAge: int(sessionLife.Seconds())})
	reply(w, 200, map[string]string{"user": user})
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request, _ string) {
	if c, err := r.Cookie(cookieName); err == nil {
		s.store.RemoveSession(c.Value)
	}
	http.SetCookie(w, &http.Cookie{Name: cookieName, Path: "/", MaxAge: -1})
	reply(w, 200, map[string]bool{"ok": true})
}

type engineStatus struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	OK      bool   `json:"ok"`
	Version string `json:"version,omitempty"`
	Error   string `json:"error,omitempty"`
}

func (s *Server) check(ctx context.Context, e *Engine) engineStatus {
	out := engineStatus{ID: e.ID, Name: e.Name}
	if e.URL == "" {
		out.Error = "Not linked"
		return out
	}
	u := e.URL + "/System/Info/Public"
	if e.API != "" {
		u = e.URL + "/api/" + e.API + "/system/status"
	}
	req, _ := http.NewRequestWithContext(ctx, "GET", u, nil)
	if e.API != "" {
		req.Header.Set("X-Api-Key", e.APIKey())
	}
	res, err := s.client.Do(req)
	if err != nil {
		out.Error = "Didn't answer"
		return out
	}
	defer res.Body.Close()
	var v struct{ Version string }
	if res.StatusCode != 200 || json.NewDecoder(res.Body).Decode(&v) != nil {
		out.Error = "Answered " + strconv.Itoa(res.StatusCode)
		return out
	}
	out.OK, out.Version = true, v.Version
	return out
}

func (s *Server) status(w http.ResponseWriter, r *http.Request, user string) {
	list := make([]engineStatus, len(s.engines))
	var wg sync.WaitGroup
	for i, e := range s.engines {
		wg.Add(1)
		go func() { defer wg.Done(); list[i] = s.check(r.Context(), e) }()
	}
	wg.Wait()
	reply(w, 200, map[string]any{"user": user, "version": version, "servers": list})
}

func (s *Server) devices(w http.ResponseWriter, r *http.Request, _ string) {
	type view struct {
		ID       string     `json:"id"`
		Name     string     `json:"name"`
		Created  time.Time  `json:"created"`
		LastSeen *time.Time `json:"lastSeen"`
	}
	out := []view{}
	for _, d := range s.store.Devices() {
		v := view{ID: d.ID, Name: d.Name, Created: d.Created}
		if !d.LastSeen.IsZero() {
			v.LastSeen = &d.LastSeen
		}
		out = append(out, v)
	}
	reply(w, 200, out)
}

func isHTTPS(r *http.Request) bool {
	return r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https")
}

// addDevice makes a key and the setup file the current apps can already open with "Restore from backup".
func (s *Server) addDevice(w http.ResponseWriter, r *http.Request, user string) {
	var in struct{ Name string }
	json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in)
	in.Name = strings.TrimSpace(in.Name)
	if in.Name == "" || len(in.Name) > 60 {
		fail(w, http.StatusBadRequest, "Give the device a name, up to 60 characters.")
		return
	}
	d, key, err := s.store.AddDevice(in.Name, user)
	if err != nil {
		fail(w, http.StatusInternalServerError, "Couldn't save the device.")
		return
	}
	https := isHTTPS(r)
	host, portText, err := net.SplitHostPort(r.Host)
	port, _ := strconv.Atoi(portText)
	if err != nil {
		host, port = r.Host, 80
		if https {
			port = 443
		}
	}
	servers := []map[string]any{}
	var jellyfin map[string]any
	for _, e := range s.engines {
		if e.URL == "" {
			continue
		}
		entry := map[string]any{"host": host, "port": port, "useHttps": https, "urlBase": "/" + e.ID}
		if e.API == "" {
			jellyfin = entry // address only: each device signs in to Jellyfin itself
			continue
		}
		entry["service"], entry["apiKey"] = strings.ToUpper(e.ID), key
		servers = append(servers, entry)
	}
	reply(w, 200, map[string]any{"id": d.ID, "name": d.Name, "key": key, "file": map[string]any{
		"format": "plundarr-backup", "version": 2, "encrypted": false, "servers": servers, "jellyfin": jellyfin}})
}

func (s *Server) removeDevice(w http.ResponseWriter, r *http.Request, _ string) {
	ok, err := s.store.RemoveDevice(r.PathValue("id"))
	switch {
	case err != nil:
		fail(w, http.StatusInternalServerError, "Couldn't save the change.")
	case !ok:
		fail(w, http.StatusNotFound, "That device is already gone.")
	default:
		reply(w, 200, map[string]bool{"ok": true})
	}
}

// limiter blocks an address or a name for 15 minutes after 8 failed sign-ins.
type limiter struct {
	mu sync.Mutex
	m  map[string][]time.Time
}

const limitTries, limitWindow = 8, 15 * time.Minute

func (l *limiter) recent(k string) []time.Time {
	keep := l.m[k][:0:0]
	for _, t := range l.m[k] {
		if time.Since(t) < limitWindow {
			keep = append(keep, t)
		}
	}
	return keep
}

func (l *limiter) allowed(keys ...string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, k := range keys {
		if len(l.recent(k)) >= limitTries {
			return false
		}
	}
	return true
}

func (l *limiter) failed(keys ...string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.m == nil || len(l.m) > 10000 {
		l.m = map[string][]time.Time{}
	}
	for _, k := range keys {
		l.m[k] = append(l.recent(k), time.Now())
	}
}

func (l *limiter) clear(keys ...string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, k := range keys {
		delete(l.m, k)
	}
}
