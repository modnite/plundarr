package main

import (
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"path"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	cookieName  = "plundarr_session"
	setupCookie = "plundarr_setup"
)

type Server struct {
	mux      *http.ServeMux
	store    *Store
	register register
	engines  []*Engine
	limit    limiter
	tokens   tokens
	client   *http.Client
	slow     *http.Client // for backups and tests that take a while
	pictures *http.Client

	mu      sync.Mutex
	setup   claim
	asked   map[string]time.Time // when Jellyfin last confirmed a browser's account
	full    map[string]string    // signed-in browsers that have to wait for a place, by session
	quick   map[string]*quickConnect
	codes   map[string]*deviceCode
	swaps   map[string]swap // see addSwap
	backing bool
	backErr string
	qbit    *qbit
	grow    map[string]*growing
	news    *usenet
	linger  map[string]time.Time
	brief   sync.Map // token of a stand-in to when Jellyfin started to look through it
	ended   sync.Map // where such a look was ended, by token and place
	adding  sync.Map // the stand-ins being added, by download and file
	looked  sync.Map // Jellyfin's id of a stand-in to its one inspection
	finder  *finder
	sources *sources
	watcher *watcher
	library *library
	ledger  *ledger
	stuck   *stuck
	times   *times
	smaller *compress
	catalog *catalog
	away    awayList
	past    *past
	seen    *seen // screens with settings
	orders  orders
	changes *changes // that wait for Radarr or Sonarr
	soons   *soons   // titles that wait for Radarr or Sonarr
	books   books
	steps   sync.Map // what SABnzbd does with a download that is in, by its id in capitals
	waits   sync.Map // when a torrent last had to wait for someone who is watching the file it replaces
}

// claim is the browser doing the first-time setup.
type claim struct {
	hash string
	seen time.Time
}

type quickConnect struct {
	secret  string
	session Session
	until   time.Time
}

type deviceCode struct {
	name, user string
	until      time.Time
	used       bool
}

func NewServer(store *Store, engines []*Engine) (*Server, error) {
	s := &Server{mux: http.NewServeMux(), news: newUsenet(configDir()), finder: newFinder(), sources: newSources(), watcher: newWatcher(), stuck: newStuck(), library: newLibrary(filepath.Dir(store.path)), ledger: newLedger(filepath.Dir(store.path)), times: newTimes(filepath.Dir(store.path)), smaller: newCompress(filepath.Dir(store.path)), catalog: newCatalog(filepath.Dir(store.path)), past: newPast(filepath.Dir(store.path)), seen: newSeen(filepath.Dir(store.path)), changes: newChanges(filepath.Dir(store.path)), soons: newSoons(filepath.Dir(store.path)), books: books{list: map[string]*book{}}, store: store, engines: engines, quick: map[string]*quickConnect{}, codes: map[string]*deviceCode{},
		client: &http.Client{Timeout: 15 * time.Second}, slow: &http.Client{Timeout: 10 * time.Minute},
		pictures: &http.Client{Timeout: 10 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}
	for _, e := range engines {
		if _, err := url.Parse(e.URL); err != nil {
			return nil, fmt.Errorf("%s address: %w", e.Name, err)
		}
		store.Read(func(d *data) {
			if c := d.Engines[e.ID]; c != nil {
				e.Set(c)
			}
		})
	}
	h := s.mux.HandleFunc
	h("GET /healthz", func(w http.ResponseWriter, r *http.Request) { w.Write([]byte("ok")) })
	s.mux.Handle("/", webFiles())

	h("GET /plundarr/v1/state", s.state)
	h("POST /plundarr/v1/login", s.login)
	h("POST /plundarr/v1/quickconnect", s.quickStart)
	h("POST /plundarr/v1/quickconnect/{id}", s.quickCheck)
	h("POST /plundarr/v1/pair", s.pair)
	h("GET /plundarr/v1/certificate", s.certificate)
	h("POST /plundarr/v1/adopt", s.adopt)
	h("POST /plundarr/v1/logout", s.signed(s.logout))
	h("GET /plundarr/v1/me", s.signed(s.me))
	h("GET /plundarr/v1/address", s.known(s.address))
	h("GET /plundarr/v1/stream-token", s.signed(s.streamToken))

	h("GET /plundarr/v1/status", s.admin(s.status))
	h("GET /plundarr/v1/engines", s.admin(s.listEngines))
	h("PUT /plundarr/v1/engines/{id}", s.admin(s.saveEngine))
	h("POST /plundarr/v1/engines/{id}/test", s.admin(s.testEngine))
	h("GET /plundarr/v1/roles", s.admin(s.roles))
	h("PUT /plundarr/v1/roles/{id}", s.admin(s.setRole))
	h("GET /plundarr/v1/sessions", s.admin(s.sessions))
	h("DELETE /plundarr/v1/sessions/{id}", s.admin(s.endSession))
	h("GET /plundarr/v1/devices", s.admin(s.devices))
	h("POST /plundarr/v1/devices", s.admin(s.addDevice))
	h("POST /plundarr/v1/devices/code", s.admin(s.addCode))
	h("GET /plundarr/v1/devices/code/{code}", s.admin(s.codeState))
	h("DELETE /plundarr/v1/devices/{id}", s.admin(s.removeDevice))
	h("GET /plundarr/v1/logs", s.admin(func(w http.ResponseWriter, r *http.Request, _ *Session) { reply(w, 200, logs.Lines()) }))
	h("GET /plundarr/v1/updates", s.admin(s.updates))
	h("POST /plundarr/v1/connect", s.admin(s.connectAll))
	h("POST /plundarr/v1/open-backup", s.admin(s.openPhoneBackup))

	h("GET /plundarr/v1/releases", s.keyOr(s.getReleases, RoleAdmin))
	h("POST /plundarr/v1/releases", s.keyOr(s.postRelease, RoleAdmin))
	h("POST /plundarr/v1/get", s.keyOr(s.postGet, RoleAdmin, RoleAdd))
	h("GET /plundarr/v1/history", s.keyOr(s.getEvents, RoleAdmin))
	h("GET /plundarr/v1/downloads", s.admin(s.getDownloads))
	h("PUT /plundarr/v1/downloads", s.admin(s.saveDownloads))
	h("GET /plundarr/v1/indexers", s.admin(s.getSources))
	h("PUT /plundarr/v1/indexers", s.admin(s.saveSources))
	h("GET /plundarr/v1/indexers/{id}/api", s.getFeed)
	h("GET /plundarr/v1/indexers/{id}/get", s.getLink)
	h("GET /plundarr/v1/watching", s.admin(s.getWatching))
	h("PUT /plundarr/v1/watching", s.admin(s.saveWatching))
	h("GET /plundarr/v1/compress", s.admin(s.getCompress))
	h("PUT /plundarr/v1/compress", s.admin(s.saveCompress))
	h("POST /plundarr/v1/compress/back", s.admin(s.postPutBack))
	h("GET /plundarr/v1/tmdb", s.admin(s.getTMDb))
	h("PUT /plundarr/v1/tmdb", s.admin(s.saveTMDb))
	h("GET /plundarr/v1/library", s.admin(s.getLibrary))
	h("GET /plundarr/v1/arriving", s.known(s.arrivingNow))
	h("POST /plundarr/v1/arriving/play", s.known(s.playArriving))
	h("GET /plundarr/v1/arriving/stream/{token}/{name}", s.streamArriving)
	h("GET /plundarr/v1/arriving/settings", s.admin(s.arrivingSettings))
	h("PUT /plundarr/v1/arriving/settings", s.admin(s.saveArriving))

	h("GET /plundarr/v1/backups", s.admin(s.backups))
	h("POST /plundarr/v1/backups", s.admin(s.backupNow))
	h("PUT /plundarr/v1/backups/schedule", s.admin(s.backupSchedule))
	h("POST /plundarr/v1/backups/upload", s.admin(s.backupUpload))
	h("GET /plundarr/v1/backups/{name}", s.admin(s.backupFile))
	h("DELETE /plundarr/v1/backups/{name}", s.admin(s.backupDelete))
	h("POST /plundarr/v1/backups/{name}/restore", s.admin(s.backupRestore))

	h("POST /plundarr/v1/setup/claim", s.claimSetup)
	h("POST /plundarr/v1/setup/folder", s.admin(s.setupFolder))
	h("POST /plundarr/v1/setup/jellyfin", s.admin(s.setupJellyfin))
	h("POST /plundarr/v1/setup/arr/{id}", s.admin(s.setupArr))
	h("POST /plundarr/v1/setup/prowlarr", s.admin(s.setupProwlarr))
	h("POST /plundarr/v1/setup/check", s.admin(s.setupCheck))
	h("POST /plundarr/v1/setup/finish", s.admin(s.setupFinish))

	for _, e := range engines {
		to := s.withOwn(e, s.withCatalog(e, proxyFor(e)))
		if e.API == "" {
			to = s.withLines(to)
		}
		s.mux.Handle("/"+e.ID+"/", s.guard(e, s.withCompress(e, to)))
	}
	return s, nil
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if outside(r) {
		if strings.HasSuffix(strings.ToLower(r.URL.Path), "/authenticatebyname") {
			w = &codeWriter{ResponseWriter: w}
		}
		if !s.answerOutside(w, r) {
			return
		}
	}
	s.mux.ServeHTTP(w, r)
}

func reply(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, code int, msg string) {
	reply(w, code, map[string]string{"error": msg})
}

func failErr(w http.ResponseWriter, err error) {
	msg := err.Error()
	fail(w, http.StatusBadGateway, strings.ToUpper(msg[:1])+msg[1:])
}

func failSignIn(w http.ResponseWriter, err error) {
	if full := (*fullError)(nil); errors.As(err, &full) {
		denied(w, http.StatusForbidden, full.msg)
		return
	}
	failErr(w, err)
}

// unsigned answers a browser that has no sign-in, or one that has to wait because its account is online on enough devices.
func (s *Server) unsigned(w http.ResponseWriter, r *http.Request, msg string) {
	if full := s.waiting(r); full != "" {
		denied(w, http.StatusForbidden, full)
		return
	}
	fail(w, http.StatusUnauthorized, msg)
}

// waiting is what Jellyfin said when a browser that is signed in has to wait for a place, or empty.
func (s *Server) waiting(r *http.Request) string {
	c, err := r.Cookie(cookieName)
	if err != nil || !sameSite(r) {
		return ""
	}
	x := s.store.SessionFor(c.Value)
	if x == nil {
		return ""
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.full[x.ID]
}

func ok(w http.ResponseWriter) { reply(w, 200, map[string]bool{"ok": true}) }

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(v) != nil {
		fail(w, http.StatusBadRequest, "That request couldn't be read.")
		return false
	}
	return true
}

// guard decides who may reach a server. Apps bring their own key; a browser uses its Plundarr sign-in.
func (s *Server) guard(e *Engine, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p := strings.TrimPrefix(r.URL.Path, "/"+e.ID)
		if e.Addr() == "" {
			fail(w, http.StatusNotFound, e.Name+" isn't linked.")
			return
		}
		if e.API == "" {
			s.guardJellyfin(w, r, p, next)
			return
		}
		x := s.session(r)
		admin := x != nil && s.store.Role(x) == RoleAdmin
		if path.Clean(p) != strings.TrimRight(p, "/") || !arrAllowed(e, p, admin) {
			fail(w, http.StatusNotFound, "Not available through Plundarr.")
			return
		}
		// Browsers and the Samsung app ask permission first, without a key. That request carries no data.
		if r.Method == http.MethodOptions {
			next.ServeHTTP(w, r)
			return
		}
		if _, ok := s.store.DeviceFor(keyFrom(r)); !ok && !itsOwnKey(e, r) {
			if x == nil {
				s.unsigned(w, r, "Sign in to Plundarr, or use a device key.")
				return
			}
			if !roleAllows(s.store.Role(x), e, r, p) {
				fail(w, http.StatusForbidden, "Your account isn't allowed to do that.")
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

// itsOwnKey says whether a request to Radarr or Sonarr carries that server's own key, as programs that run beside Plundarr do.
// It counts nowhere else, not even for the other of the two, and only as a header, so it doesn't end up in addresses.
func itsOwnKey(e *Engine, r *http.Request) bool {
	if e.ID != "radarr" && e.ID != "sonarr" || outside(r) {
		return false
	}
	own := e.APIKey()
	return own != "" && subtle.ConstantTimeCompare([]byte(own), []byte(r.Header.Get("X-Api-Key"))) == 1
}

// guardJellyfin lets apps through as they are, since Jellyfin checks them. A browser gets its own Jellyfin sign-in added.
func (s *Server) guardJellyfin(w http.ResponseWriter, r *http.Request, p string, next http.Handler) {
	x := s.session(r)
	if low := strings.ToLower(path.Clean(p)); (low == "/startup" || strings.HasPrefix(low, "/startup/")) && (x == nil || !x.Setup) {
		fail(w, http.StatusNotFound, "Set Jellyfin up in Plundarr.")
		return
	}
	if x != nil && x.Token != "" && !ownJellyfinKey(r) {
		r.Header.Set("Authorization", jellyfinAuth(x))
	} else if x == nil && !ownJellyfinKey(r) {
		if full := s.waiting(r); full != "" {
			denied(w, http.StatusForbidden, full)
			return
		}
	}
	next.ServeHTTP(w, r)
}

func sameSite(r *http.Request) bool {
	if site := r.Header.Get("Sec-Fetch-Site"); site != "" && site != "same-origin" && site != "none" {
		return false
	}
	o := r.Header.Get("Origin")
	return o == "" || strings.HasSuffix(o, "://"+r.Host)
}

// session finds the signed-in browser, but never for another site's page.
func (s *Server) session(r *http.Request) *Session {
	if !sameSite(r) {
		return nil
	}
	if c, err := r.Cookie(cookieName); err == nil {
		if x := s.store.SessionFor(c.Value); x != nil && s.confirm(r.Context(), x, 5*time.Minute) {
			return x
		}
	}
	if c, err := r.Cookie(setupCookie); err == nil {
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.setup.hash != "" && s.setup.hash == hashKey(c.Value) {
			s.setup.seen = time.Now()
			return &Session{User: "Setup", Setup: true, Agent: agent(r), DeviceID: "plundarr-setup"}
		}
	}
	return nil
}

type handler func(w http.ResponseWriter, r *http.Request, x *Session)

func (s *Server) signed(h handler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		x := s.session(r)
		if x == nil {
			s.unsigned(w, r, "Sign in first.")
			return
		}
		h(w, r, x)
	}
}

func (s *Server) admin(h handler) http.HandlerFunc {
	return s.signed(func(w http.ResponseWriter, r *http.Request, x *Session) {
		if s.store.Role(x) != RoleAdmin {
			fail(w, http.StatusForbidden, "Your account can't change settings.")
			return
		}
		h(w, r, x)
	})
}

func (s *Server) engine(id string) *Engine {
	for _, e := range s.engines {
		if e.ID == id {
			return e
		}
	}
	return nil
}

// jelly calls Jellyfin with a browser's sign-in (or none, during setup).
func (s *Server) jelly(ctx context.Context, x *Session, method, p string, body, out any) error {
	e := s.engine("jellyfin")
	if e == nil || e.Addr() == "" {
		return errors.New("Jellyfin isn't linked")
	}
	return s.call(ctx, "Jellyfin", method, e.Addr()+p, map[string]string{"Authorization": jellyfinAuth(x)}, body, out)
}

// arr calls Radarr, Sonarr or Prowlarr.
func (s *Server) arr(ctx context.Context, e *Engine, method, p string, body, out any) error {
	if e == nil || e.Addr() == "" {
		return errors.New("that server isn't linked")
	}
	for try := 1; ; try++ {
		err := s.call(ctx, e.Name, method, e.Addr()+"/api/"+e.API+"/"+p, map[string]string{"X-Api-Key": e.APIKey()}, body, out)
		// Its database can be busy for a moment. Nothing was done then, so it can be asked again.
		if err == nil || try == 5 || !strings.Contains(err.Error(), "database is locked") {
			return err
		}
		select {
		case <-ctx.Done():
			return err
		case <-time.After(300 * time.Millisecond):
		}
	}
}

type statusError struct {
	code int
	msg  string
}

func (e *statusError) Error() string { return e.msg }

// fullError is Jellyfin's answer when an account is online on as many devices as it may be. Its text is meant for people.
type fullError struct{ msg string }

func (e *fullError) Error() string { return e.msg }

// limitHeader marks that answer.
const limitHeader = "X-Online-Limit"

func codeOf(err error) int {
	var e *statusError
	if errors.As(err, &e) {
		return e.code
	}
	return 0
}

func (s *Server) call(ctx context.Context, name, method, u string, head map[string]string, body, out any) error {
	var rd io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return err
		}
		rd = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, u, rd)
	if err != nil {
		return errors.New("that address isn't valid")
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	for k, v := range head {
		req.Header.Set(k, v)
	}
	res, err := s.slow.Do(req)
	if err != nil {
		return errors.New(name + " didn't answer")
	}
	defer res.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(res.Body, 64<<20))
	if res.Header.Get(limitHeader) != "" {
		return &fullError{strings.TrimSpace(string(raw))}
	}
	if res.StatusCode >= 300 {
		return &statusError{res.StatusCode, name + ": " + problem(raw, res.StatusCode)}
	}
	if out != nil && len(raw) > 0 && json.Unmarshal(raw, out) != nil {
		return errors.New(name + " sent something that isn't its own answer")
	}
	return nil
}

// problem finds the readable part of a server's error answer.
func problem(raw []byte, code int) string {
	type item struct{ ErrorMessage, Message, Title string }
	var list []item
	if json.Unmarshal(raw, &list) != nil {
		var one item
		json.Unmarshal(raw, &one)
		list = []item{one}
	}
	var all []string
	for _, i := range list {
		for _, m := range []string{i.ErrorMessage, i.Message, i.Title} {
			if m != "" {
				all = append(all, m)
				break
			}
		}
	}
	if len(all) == 0 {
		return "answered " + strconv.Itoa(code)
	}
	return strings.Join(all, " ")
}

// ---- signing in

var errSignIn = errors.New("Wrong username or password.")

type jellyfinUser struct {
	AccessToken string
	User        struct {
		ID     string `json:"Id"`
		Name   string
		Policy struct{ IsAdministrator bool }
	}
}

func agent(r *http.Request) string {
	ua := r.UserAgent()
	pick := func(def string, pairs ...string) string {
		for i := 0; i < len(pairs); i += 2 {
			if strings.Contains(ua, pairs[i]) {
				return pairs[i+1]
			}
		}
		return def
	}
	return pick("Browser", "Edg/", "Edge", "OPR/", "Opera", "Firefox/", "Firefox", "Chrome/", "Chrome", "Safari/", "Safari") + " on " +
		pick("a computer", "Windows", "Windows", "Android", "Android", "iPhone", "iPhone", "iPad", "iPad", "Mac OS", "Mac", "CrOS", "ChromeOS", "Linux", "Linux")
}

// jellyfinLogin checks a name and password with Jellyfin. The password is not kept.
func (s *Server) jellyfinLogin(r *http.Request, user, pass string) (*Session, error) {
	x := &Session{Agent: agent(r), DeviceID: "plundarr-web-" + newKey()[:16]}
	var out jellyfinUser
	err := s.jelly(r.Context(), x, "POST", "/Users/AuthenticateByName", map[string]string{"Username": user, "Pw": pass}, &out)
	if c := codeOf(err); c == 401 || c == 403 || c == 400 {
		return nil, errSignIn
	}
	if err != nil {
		return nil, err
	}
	return x, x.fill(out)
}

func (x *Session) fill(u jellyfinUser) error {
	if u.AccessToken == "" || u.User.ID == "" {
		return errors.New("Jellyfin sent an answer without a sign-in")
	}
	x.Token, x.User, x.UserID, x.Admin = u.AccessToken, u.User.Name, u.User.ID, u.User.Policy.IsAdministrator
	return nil
}

func (s *Server) keep(w http.ResponseWriter, r *http.Request, x *Session) error {
	key, err := s.store.AddSession(x)
	if err != nil {
		return errors.New("the sign-in couldn't be saved")
	}
	http.SetCookie(w, &http.Cookie{Name: cookieName, Value: key, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode,
		Secure: isHTTPS(r), MaxAge: int(sessionLife.Seconds())})
	return nil
}

func (s *Server) who(x *Session) map[string]any {
	linked := map[string]bool{}
	for _, e := range s.engines {
		linked[e.ID] = e.Addr() != ""
	}
	return map[string]any{"user": x.User, "userId": x.UserID, "role": s.store.Role(x), "setup": x.Setup, "version": version, "linked": linked,
		"session": x.ID, "agent": x.Agent, "deviceId": x.DeviceID}
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	if !sameSite(r) {
		fail(w, http.StatusForbidden, "Sign in from Plundarr's own page.")
		return
	}
	var in struct{ Username, Password string }
	if !readJSON(w, r, &in) {
		return
	}
	if in.Username == "" {
		fail(w, http.StatusBadRequest, "Enter your username and password.")
		return
	}
	who := tries(r, in.Username)
	if !s.limit.allowed(who...) {
		fail(w, http.StatusTooManyRequests, "Too many tries. Wait 15 minutes.")
		return
	}
	x, err := s.jellyfinLogin(r, in.Username, in.Password)
	if errors.Is(err, errSignIn) {
		s.limit.failed(who...)
		fail(w, http.StatusUnauthorized, err.Error())
		return
	}
	if err == nil {
		err = s.keep(w, r, x)
	}
	if err != nil {
		failSignIn(w, err)
		return
	}
	if outside(r) {
		s.limit.clear(who[1]) // someone with an account of their own mustn't get endless tries at another's
	} else {
		s.limit.clear(who...)
	}
	reply(w, 200, s.who(x))
}

func (s *Server) quickStart(w http.ResponseWriter, r *http.Request) {
	if !sameSite(r) {
		fail(w, http.StatusForbidden, "Sign in from Plundarr's own page.")
		return
	}
	q := &quickConnect{session: Session{Agent: agent(r), DeviceID: "plundarr-web-" + newKey()[:16]}, until: time.Now().Add(10 * time.Minute)}
	var out struct{ Code, Secret string }
	if err := s.jelly(r.Context(), &q.session, "POST", "/QuickConnect/Initiate", nil, &out); err != nil || out.Code == "" {
		fail(w, http.StatusBadGateway, "Quick Connect is turned off in Jellyfin.")
		return
	}
	q.secret = out.Secret
	id := newKey()
	s.mu.Lock()
	for k, o := range s.quick {
		if time.Now().After(o.until) {
			delete(s.quick, k)
		}
	}
	full := len(s.quick) > 200
	if !full {
		s.quick[id] = q
	}
	s.mu.Unlock()
	if full {
		fail(w, http.StatusTooManyRequests, "Too many tries. Wait a few minutes.")
		return
	}
	reply(w, 200, map[string]string{"id": id, "code": out.Code})
}

func (s *Server) quickCheck(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	q := s.quick[r.PathValue("id")]
	s.mu.Unlock()
	if q == nil || time.Now().After(q.until) || !sameSite(r) {
		fail(w, http.StatusGone, "That code has run out.")
		return
	}
	var st struct{ Authenticated bool }
	err := s.jelly(r.Context(), &q.session, "GET", "/QuickConnect/Connect?secret="+url.QueryEscape(q.secret), nil, &st)
	if err != nil {
		failErr(w, err)
		return
	}
	if !st.Authenticated {
		reply(w, 200, map[string]bool{"waiting": true})
		return
	}
	var out jellyfinUser
	err = s.jelly(r.Context(), &q.session, "POST", "/Users/AuthenticateWithQuickConnect", map[string]string{"Secret": q.secret}, &out)
	x := q.session
	if err == nil {
		err = x.fill(out)
	}
	if err == nil {
		err = s.keep(w, r, &x)
	}
	if err != nil {
		failSignIn(w, err)
		return
	}
	s.mu.Lock()
	delete(s.quick, r.PathValue("id"))
	s.mu.Unlock()
	reply(w, 200, s.who(&x))
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request, x *Session) {
	s.jelly(r.Context(), x, "POST", "/Sessions/Logout", nil, nil)
	s.store.RemoveSession(x.ID)
	http.SetCookie(w, &http.Cookie{Name: cookieName, Path: "/", MaxAge: -1})
	ok(w)
}

// confirm asks Jellyfin about an account again once the last answer is older than [age], so a removed or changed account is noticed.
// It is only false when Jellyfin says the sign-in is no longer good, or has to wait.
func (s *Server) confirm(ctx context.Context, x *Session, age time.Duration) bool {
	s.mu.Lock()
	if s.asked == nil {
		s.asked = map[string]time.Time{}
	}
	if time.Since(s.asked[x.ID]) < age {
		s.mu.Unlock()
		return true
	}
	s.asked[x.ID] = time.Now()
	s.mu.Unlock()
	var u struct {
		Name   string
		Policy struct{ IsAdministrator, IsDisabled bool }
	}
	ctx, stop := context.WithTimeout(ctx, 6*time.Second)
	defer stop()
	err := s.jelly(ctx, x, "GET", "/Users/Me", nil, &u)
	full := (*fullError)(nil)
	wait := errors.As(err, &full)
	s.mu.Lock()
	if delete(s.full, x.ID); wait {
		if s.full == nil {
			s.full = map[string]string{}
		}
		s.full[x.ID] = full.msg
		delete(s.asked, x.ID) // it gets in as soon as there is a place
	}
	s.mu.Unlock()
	if wait {
		return false
	}
	if codeOf(err) == 401 || err == nil && u.Policy.IsDisabled {
		s.store.RemoveSession(x.ID)
		return false
	}
	if err != nil {
		s.mu.Lock()
		delete(s.asked, x.ID) // ask again next time
		s.mu.Unlock()
		return true
	}
	if u.Name != x.User || u.Policy.IsAdministrator != x.Admin {
		x.User, x.Admin = u.Name, u.Policy.IsAdministrator
		s.store.Change(func(d *data) {
			for i := range d.Sessions {
				if d.Sessions[i].ID == x.ID {
					d.Sessions[i].User, d.Sessions[i].Admin = x.User, x.Admin
				}
			}
		})
	}
	return true
}

func (s *Server) me(w http.ResponseWriter, r *http.Request, x *Session) {
	if !x.Setup && !s.confirm(r.Context(), x, 5*time.Second) {
		fail(w, http.StatusUnauthorized, "Sign in again.")
		return
	}
	reply(w, 200, s.who(x))
}

// streamToken is for casting: a TV or speaker fetches the video itself and has no cookie.
func (s *Server) streamToken(w http.ResponseWriter, r *http.Request, x *Session) {
	out := map[string]string{"token": x.Token}
	if tv := tvAddress(); tv != "" {
		out["address"] = tv
	}
	reply(w, 200, out)
}

// ---- servers

type engineStatus struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	OK      bool   `json:"ok"`
	Off     bool   `json:"off,omitempty"`
	Version string `json:"version,omitempty"`
	Error   string `json:"error,omitempty"`
}

func (s *Server) check(ctx context.Context, e *Engine) engineStatus {
	out := engineStatus{ID: e.ID, Name: e.Name}
	base := e.Addr()
	if base == "" {
		out.Off, out.Error = true, "Not linked"
		return out
	}
	u := base + "/System/Info/Public"
	if e.API != "" {
		u = base + "/api/" + e.API + "/system/status"
	}
	req, err := http.NewRequestWithContext(ctx, "GET", u, nil)
	if err != nil {
		out.Error = "That address isn't valid"
		return out
	}
	if e.API != "" {
		req.Header.Set("X-Api-Key", e.APIKey())
	}
	res, err := s.client.Do(req)
	if err != nil {
		out.Error = "Didn't answer"
		return out
	}
	defer res.Body.Close()
	var v struct{ Version, AppName, ProductName string }
	switch {
	case res.StatusCode == 401 || res.StatusCode == 403:
		out.Error = "The API key isn't right"
	case res.StatusCode != 200 || json.NewDecoder(res.Body).Decode(&v) != nil || v.Version == "":
		out.Error = "Something else answered there"
	case e.API != "" && v.AppName != "" && !strings.EqualFold(v.AppName, e.Name):
		out.Error = "That is " + v.AppName + ", not " + e.Name
	default:
		out.OK, out.Version = true, v.Version
	}
	return out
}

func (s *Server) checkAll(ctx context.Context) []engineStatus {
	list := make([]engineStatus, len(s.engines))
	var wg sync.WaitGroup
	for i, e := range s.engines {
		wg.Add(1)
		go func() { defer wg.Done(); list[i] = s.check(ctx, e) }()
	}
	wg.Wait()
	return list
}

func (s *Server) status(w http.ResponseWriter, r *http.Request, x *Session) {
	reply(w, 200, map[string]any{"user": x.User, "version": version, "servers": s.checkAll(r.Context())})
}

type address struct {
	Host    string `json:"host"`
	Port    int    `json:"port"`
	HTTPS   bool   `json:"https"`
	URLBase string `json:"urlBase"`
	Key     string `json:"key,omitempty"`
	Off     bool   `json:"off"`
	Saved   bool   `json:"saved"` // a key is already saved
}

func splitAddress(raw string) address {
	u, err := url.Parse(raw)
	if err != nil || raw == "" {
		return address{}
	}
	port, _ := strconv.Atoi(u.Port())
	if port == 0 {
		port = map[bool]int{true: 443, false: 80}[u.Scheme == "https"]
	}
	return address{Host: u.Hostname(), Port: port, HTTPS: u.Scheme == "https", URLBase: strings.Trim(u.Path, "/")}
}

func (a address) url() (string, error) {
	host := strings.TrimSpace(a.Host)
	if strings.Contains(host, "://") {
		u, err := url.Parse(host)
		if err != nil {
			return "", errors.New("that address isn't valid")
		}
		b := splitAddress(host)
		host, a.HTTPS = b.Host, b.HTTPS
		if u.Port() != "" {
			a.Port = b.Port
		}
		if a.URLBase == "" {
			a.URLBase = b.URLBase
		}
	}
	host = strings.Trim(host, "/[]")
	if host == "" || strings.ContainsAny(host, " /?#@") {
		return "", errors.New("enter a name or IP address")
	}
	scheme, normal := "http", 80
	if a.HTTPS {
		scheme, normal = "https", 443
	}
	if a.Port < 0 || a.Port > 65535 {
		return "", errors.New("the port must be between 1 and 65535")
	}
	if a.Port == 0 || a.Port == normal {
		if strings.Contains(host, ":") {
			host = "[" + host + "]"
		}
	} else {
		host = net.JoinHostPort(host, strconv.Itoa(a.Port))
	}
	out := scheme + "://" + host
	if b := strings.Trim(strings.TrimSpace(a.URLBase), "/"); b != "" {
		out += "/" + b
	}
	return out, nil
}

func (s *Server) listEngines(w http.ResponseWriter, r *http.Request, _ *Session) {
	out := map[string]address{}
	for _, e := range s.engines {
		u, off := e.Saved()
		a := splitAddress(u)
		a.Off, a.Saved = off, e.API != "" && e.APIKey() != ""
		out[e.ID] = a
	}
	reply(w, 200, out)
}

// draft makes a copy of a server with the settings someone typed in.
func (s *Server) draft(w http.ResponseWriter, r *http.Request) (*Engine, *EngineConf) {
	e := s.engine(r.PathValue("id"))
	if e == nil {
		fail(w, http.StatusNotFound, "There is no such server.")
		return nil, nil
	}
	var in address
	if !readJSON(w, r, &in) {
		return nil, nil
	}
	c := &EngineConf{Off: in.Off, Key: strings.TrimSpace(in.Key)}
	var old EngineConf
	s.store.Read(func(d *data) {
		if o := d.Engines[e.ID]; o != nil {
			old = *o
		}
	})
	if c.Key == "" {
		c.Key = old.Key
	}
	if !in.Off || in.Host != "" {
		u, err := in.url()
		if err != nil {
			failErr(w, err)
			return nil, nil
		}
		// An address from the environment stays there, so changing the compose file still works.
		if u != e.URL {
			c.URL = u
		}
	}
	try := &Engine{ID: e.ID, Name: e.Name, API: e.API, URL: e.URL, Key: e.Key, KeyFile: e.KeyFile}
	try.Set(c)
	return e, c
}

func (s *Server) testEngine(w http.ResponseWriter, r *http.Request, _ *Session) {
	e, c := s.draft(w, r)
	if e == nil {
		return
	}
	c.Off = false
	try := &Engine{ID: e.ID, Name: e.Name, API: e.API, URL: e.URL, Key: e.Key, KeyFile: e.KeyFile}
	try.Set(c)
	st := s.check(r.Context(), try)
	out := map[string]any{"ok": st.OK, "version": st.Version, "error": st.Error}
	if st.OK && (e.ID == "radarr" || e.ID == "sonarr") {
		var list []json.RawMessage
		if s.arr(r.Context(), try, "GET", map[string]string{"radarr": "movie", "sonarr": "series"}[e.ID], nil, &list) == nil {
			out["count"] = len(list)
		}
	}
	reply(w, 200, out)
}

func (s *Server) saveEngine(w http.ResponseWriter, r *http.Request, _ *Session) {
	e, c := s.draft(w, r)
	if e == nil {
		return
	}
	err := s.store.Change(func(d *data) {
		if d.Engines == nil {
			d.Engines = map[string]*EngineConf{}
		}
		d.Engines[e.ID] = c
	})
	if err != nil {
		failErr(w, errors.New("the change couldn't be saved"))
		return
	}
	e.Set(c)
	reply(w, 200, s.check(r.Context(), e))
}

// ---- people and browsers

func (s *Server) roles(w http.ResponseWriter, r *http.Request, _ *Session) {
	out := map[string]string{}
	s.store.Read(func(d *data) {
		for k, v := range d.Roles {
			out[k] = v
		}
	})
	reply(w, 200, out)
}

func (s *Server) setRole(w http.ResponseWriter, r *http.Request, _ *Session) {
	var in struct {
		Role    string
		SignOut bool // the account was removed or may not sign in any more
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Role != RoleAdd && in.Role != RoleWatch && in.Role != "" {
		fail(w, http.StatusBadRequest, "There is no such role.")
		return
	}
	err := s.store.Change(func(d *data) {
		if d.Roles == nil {
			d.Roles = map[string]string{}
		}
		if in.Role == "" {
			delete(d.Roles, r.PathValue("id"))
		} else {
			d.Roles[r.PathValue("id")] = in.Role
		}
		if in.SignOut {
			d.Sessions = slices.DeleteFunc(d.Sessions, func(x Session) bool { return x.UserID == r.PathValue("id") })
		}
	})
	if err != nil {
		failErr(w, errors.New("the change couldn't be saved"))
		return
	}
	ok(w)
}

func (s *Server) sessions(w http.ResponseWriter, r *http.Request, x *Session) {
	out := []map[string]any{}
	for _, o := range s.store.Sessions() {
		if o.Sealed != "" && o.Expires.After(time.Now()) {
			out = append(out, map[string]any{"id": o.ID, "user": o.User, "agent": o.Agent, "lastSeen": o.LastSeen, "current": o.ID == x.ID})
		}
	}
	reply(w, 200, out)
}

func (s *Server) endSession(w http.ResponseWriter, r *http.Request, _ *Session) {
	if err := s.store.RemoveSession(r.PathValue("id")); err != nil {
		failErr(w, errors.New("the change couldn't be saved"))
		return
	}
	ok(w)
}

// ---- phones and TVs

func (s *Server) devices(w http.ResponseWriter, r *http.Request, _ *Session) {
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

func deviceName(w http.ResponseWriter, r *http.Request) (string, bool) {
	var in struct{ Name string }
	json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in)
	in.Name = strings.TrimSpace(in.Name)
	if in.Name == "" || len(in.Name) > 60 {
		fail(w, http.StatusBadRequest, "Give the device a name, up to 60 characters.")
		return "", false
	}
	return in.Name, true
}

func (s *Server) addDevice(w http.ResponseWriter, r *http.Request, x *Session) {
	if name, ok := deviceName(w, r); ok {
		s.giveDevice(w, r, name, x.User, s.engines)
	}
}

// giveDevice makes a key and the setup file the apps open with "Restore from backup".
func (s *Server) giveDevice(w http.ResponseWriter, r *http.Request, name, user string, engines []*Engine) {
	d, key, err := s.store.AddDevice(name, user)
	if err != nil {
		fail(w, http.StatusInternalServerError, "Couldn't save the device.")
		return
	}
	https, at := isHTTPS(r), r.Host
	if a := publicAddress(); a != "" {
		https, at = true, strings.TrimPrefix(a, "https://")
	}
	host, portText, err := net.SplitHostPort(at)
	port, _ := strconv.Atoi(portText)
	if err != nil {
		host, port = at, 80
		if https {
			port = 443
		}
	}
	servers := []map[string]any{}
	var jellyfin map[string]any
	for _, e := range engines {
		if e.Addr() == "" {
			continue
		}
		entry := map[string]any{"host": host, "port": port, "useHttps": https, "urlBase": "/" + e.ID}
		if e.API == "" {
			entry["auth"] = "USER" // address only: each device signs in to Jellyfin itself
			jellyfin = entry
			continue
		}
		entry["service"], entry["apiKey"] = strings.ToUpper(e.ID), key
		servers = append(servers, entry)
	}
	file := map[string]any{"format": "plundarr-backup", "version": 2, "encrypted": false, "servers": servers, "jellyfin": jellyfin}
	if t := trust(r, host); t != nil {
		file["settings"] = t
	}
	reply(w, 200, map[string]any{"id": d.ID, "name": d.Name, "key": key, "file": file})
}

const codeLife = 10 * time.Minute

// addCode makes a code for the QR on screen. It works once, for ten minutes, and holds no key itself.
func (s *Server) addCode(w http.ResponseWriter, r *http.Request, x *Session) {
	name, good := deviceName(w, r)
	if !good {
		return
	}
	code := newKey()
	s.mu.Lock()
	for k, c := range s.codes {
		if time.Now().After(c.until) {
			delete(s.codes, k)
		}
	}
	s.codes[hashKey(code)] = &deviceCode{name: name, user: x.User, until: time.Now().Add(codeLife)}
	s.mu.Unlock()
	out := map[string]any{"code": code, "seconds": int(codeLife.Seconds())}
	if a := publicAddress(); a != "" {
		out["address"] = a
	} else if _, mark := authority(); mark != "" && isHTTPS(r) {
		out["certificate"] = mark
	}
	reply(w, 200, out)
}

func (s *Server) codeState(w http.ResponseWriter, r *http.Request, _ *Session) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.codes[hashKey(r.PathValue("code"))]
	reply(w, 200, map[string]bool{"used": c != nil && c.used, "gone": c == nil || time.Now().After(c.until)})
}

// pair is what an app calls after scanning the code. "name" lets the app say what it is.
func (s *Server) pair(w http.ResponseWriter, r *http.Request) {
	var in struct{ Code string }
	if !readJSON(w, r, &in) {
		return
	}
	who := try{"pair " + caller(r).String(), limitTries}
	if !s.limit.allowed(who) {
		fail(w, http.StatusTooManyRequests, "Too many tries. Wait 15 minutes.")
		return
	}
	s.mu.Lock()
	c := s.codes[hashKey(in.Code)]
	good := c != nil && !c.used && time.Now().Before(c.until)
	if good {
		c.used = true
	}
	s.mu.Unlock()
	if !good {
		s.limit.failed(who)
		fail(w, http.StatusGone, "That code has run out. Show a new one in Plundarr under Settings, People and devices.")
		return
	}
	w.Header().Set("Access-Control-Allow-Origin", "*")
	s.giveDevice(w, r, c.name, c.user, s.engines)
}

func (s *Server) removeDevice(w http.ResponseWriter, r *http.Request, _ *Session) {
	done, err := s.store.RemoveDevice(r.PathValue("id"))
	switch {
	case err != nil:
		fail(w, http.StatusInternalServerError, "Couldn't save the change.")
	case !done:
		fail(w, http.StatusNotFound, "That device is already gone.")
	default:
		ok(w)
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

// try is a count, and how many it may reach.
type try struct {
	key string
	max int
}

func (l *limiter) allowed(keys ...try) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, k := range keys {
		if len(l.recent(k.key)) >= k.max {
			return false
		}
	}
	return true
}

func (l *limiter) failed(keys ...try) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.m == nil || len(l.m) > 10000 {
		l.m = map[string][]time.Time{}
	}
	for _, k := range keys {
		l.m[k.key] = append(l.recent(k.key), time.Now())
	}
}

// undo takes back the latest one of each.
func (l *limiter) undo(keys ...try) {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, k := range keys {
		if n := len(l.m[k.key]); n > 0 {
			l.m[k.key] = l.m[k.key][:n-1]
		}
	}
}

func (l *limiter) clear(keys ...try) {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, k := range keys {
		delete(l.m, k.key)
	}
}
