package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/pbkdf2"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"os"
	"path"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// ---- first-time setup: who may do it, and when

type jellyfinInfo struct {
	Version       string
	StartupWizard *bool `json:"StartupWizardCompleted"`
}

// setupState says whether Plundarr still has to be set up. It never does once Jellyfin has an owner.
func (s *Server) setupState(ctx context.Context) (needed bool, err error) {
	done := false
	s.store.Read(func(d *data) { done = d.SetupDone })
	if done {
		return false, nil
	}
	jf := s.engine("jellyfin")
	if jf == nil || jf.Addr() == "" {
		return true, nil
	}
	ctx, stop := context.WithTimeout(ctx, 6*time.Second)
	defer stop()
	var info jellyfinInfo
	if err := s.call(ctx, "Jellyfin", "GET", jf.Addr()+"/System/Info/Public", nil, nil, &info); err != nil {
		return false, err
	}
	if info.StartupWizard != nil && !*info.StartupWizard {
		return true, nil
	}
	s.store.Change(func(d *data) { d.SetupDone = true })
	return false, nil
}

func (s *Server) state(w http.ResponseWriter, r *http.Request) {
	x := s.session(r)
	out := map[string]any{"version": version}
	if x != nil {
		for k, v := range s.who(x) {
			out[k] = v
		}
		if !x.Setup {
			reply(w, 200, out)
			return
		}
	}
	needed, err := s.setupState(r.Context())
	if err != nil {
		out["error"] = err.Error()
	} else if full := s.waiting(r); full != "" {
		out["error"] = full
	}
	out["needsSetup"] = needed || x != nil && x.Setup
	reply(w, 200, out)
}

// claimSetup lets one browser do the setup. Another one can take over once the first has been idle for ten minutes.
func (s *Server) claimSetup(w http.ResponseWriter, r *http.Request) {
	if !sameSite(r) {
		fail(w, http.StatusForbidden, "Open Plundarr's own page.")
		return
	}
	if x := s.session(r); x != nil && x.Setup {
		ok(w)
		return
	}
	needed, err := s.setupState(r.Context())
	if err != nil {
		failErr(w, err)
		return
	}
	if !needed {
		fail(w, http.StatusConflict, "Plundarr is already set up. Sign in.")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.setup.hash != "" && time.Since(s.setup.seen) < 10*time.Minute {
		fail(w, http.StatusConflict, "Another browser is setting this up. Continue there, or try again in ten minutes.")
		return
	}
	key := newKey() + newKey()
	s.setup = claim{hash: hashKey(key), seen: time.Now()}
	http.SetCookie(w, &http.Cookie{Name: setupCookie, Value: key, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode, Secure: isHTTPS(r)})
	ok(w)
}

func (s *Server) setupFinish(w http.ResponseWriter, r *http.Request, _ *Session) {
	s.endSetup(w)
	ok(w)
}

func (s *Server) endSetup(w http.ResponseWriter) {
	s.store.Change(func(d *data) { d.SetupDone = true })
	s.mu.Lock()
	s.setup = claim{}
	s.mu.Unlock()
	http.SetCookie(w, &http.Cookie{Name: setupCookie, Path: "/", MaxAge: -1})
	log.Print("First-time setup finished")
}

// setupFolder makes a missing folder when Plundarr can see the disk, owned like the folder it is in.
func (s *Server) setupFolder(w http.ResponseWriter, r *http.Request, _ *Session) {
	var in struct{ Path string }
	if !readJSON(w, r, &in) {
		return
	}
	p := path.Clean(in.Path)
	root := path.Clean(env("PLUNDARR_DATA", "/data"))
	if p != root && !strings.HasPrefix(p, root+"/") {
		fail(w, http.StatusBadRequest, "Make this folder first. Plundarr can only make folders inside "+root+".")
		return
	}
	if err := makeOwned(p); err != nil {
		fail(w, http.StatusBadRequest, "Make this folder first. Plundarr can't write to that disk.")
		return
	}
	ok(w)
}

func makeOwned(p string) error {
	if st, err := os.Stat(p); err == nil {
		if !st.IsDir() {
			return errors.New("that is a file")
		}
		return nil
	}
	parent := path.Dir(p)
	if parent == p {
		return errors.New("no such disk")
	}
	if parent != "/" {
		if err := makeOwned(parent); err != nil {
			return err
		}
	} else {
		return errors.New("no such disk")
	}
	if err := os.Mkdir(p, 0o775); err != nil {
		return err
	}
	uid, gid := 0, 0
	if st, err := os.Stat(parent); err == nil {
		uid, gid = owner(st)
	}
	if uid == 0 {
		uid, _ = strconv.Atoi(env("PUID", "1000"))
		gid, _ = strconv.Atoi(env("PGID", "1000"))
	}
	os.Chmod(p, 0o775)
	return os.Chown(p, uid, gid)
}

func owner(st os.FileInfo) (int, int) {
	if x, good := st.Sys().(*syscall.Stat_t); good {
		return int(x.Uid), int(x.Gid)
	}
	return 0, 0
}

// ---- setting up each server

func (s *Server) wait(ctx context.Context, e *Engine) error {
	for i := 0; ; i++ {
		st := s.check(ctx, e)
		if st.OK {
			return nil
		}
		if i >= 40 || ctx.Err() != nil {
			return fmt.Errorf("%s: %s", e.Name, strings.ToLower(st.Error[:1])+st.Error[1:])
		}
		time.Sleep(1500 * time.Millisecond)
	}
}

func (s *Server) addLibrary(ctx context.Context, x *Session, name, kind, folder, lang, country string) error {
	var have []struct {
		Name      string
		Locations []string
	}
	if err := s.jelly(ctx, x, "GET", "/Library/VirtualFolders", nil, &have); err != nil {
		return err
	}
	for _, l := range have {
		for _, p := range l.Locations {
			if path.Clean(p) == path.Clean(folder) {
				return nil
			}
		}
	}
	q := url.Values{"name": {name}, "collectionType": {kind}, "refreshLibrary": {"true"}}
	return s.jelly(ctx, x, "POST", "/Library/VirtualFolders?"+q.Encode(), map[string]any{"LibraryOptions": map[string]any{
		"Enabled": true, "EnableRealtimeMonitor": true, "PathInfos": []map[string]string{{"Path": folder}},
		"PreferredMetadataLanguage": lang, "MetadataCountryCode": country, "EnableTrickplayImageExtraction": true}}, nil)
}

func (s *Server) setupJellyfin(w http.ResponseWriter, r *http.Request, x *Session) {
	var in struct{ Username, Password, Language, Country, Movies, Shows string }
	if !readJSON(w, r, &in) {
		return
	}
	in.Username = strings.TrimSpace(in.Username)
	if in.Username == "" || len(in.Password) < 10 {
		fail(w, http.StatusBadRequest, "Pick a username and a password of at least 10 characters.")
		return
	}
	jf := s.engine("jellyfin")
	if jf == nil || jf.Addr() == "" {
		fail(w, http.StatusBadRequest, "Jellyfin isn't linked.")
		return
	}
	if err := s.wait(r.Context(), jf); err != nil {
		failErr(w, err)
		return
	}
	n, err := s.startJellyfin(r, in.Username, in.Password, in.Language, in.Country)
	if err != nil {
		failErr(w, err)
		return
	}
	for _, l := range [][3]string{{"Movies", "movies", in.Movies}, {"Shows", "tvshows", in.Shows}} {
		if l[2] == "" {
			continue
		}
		if err := s.addLibrary(r.Context(), n, l[0], l[1], l[2], in.Language, in.Country); err != nil {
			failErr(w, err)
			return
		}
	}
	if _, err := s.jellyfinKey(r.Context(), n); err != nil {
		failErr(w, err)
		return
	}
	if err := s.keep(w, r, n); err != nil {
		failErr(w, err)
		return
	}
	log.Print("Jellyfin is set up")
	reply(w, 200, s.who(n))
}

// startJellyfin answers Jellyfin's own first questions, then signs in as the new owner.
func (s *Server) startJellyfin(r *http.Request, user, pass, lang, country string) (*Session, error) {
	ctx, anon := r.Context(), &Session{Agent: "Plundarr Server", DeviceID: "plundarr-setup"}
	var info jellyfinInfo
	if err := s.jelly(ctx, anon, "GET", "/System/Info/Public", nil, &info); err != nil {
		return nil, err
	}
	if info.StartupWizard == nil || !*info.StartupWizard {
		conf := map[string]any{}
		if err := s.jelly(ctx, anon, "GET", "/Startup/Configuration", nil, &conf); err != nil {
			return nil, err
		}
		conf["ServerName"] = "Plundarr"
		if lang != "" {
			conf["PreferredMetadataLanguage"] = lang
		}
		if country != "" {
			conf["MetadataCountryCode"] = country
		}
		if err := s.jelly(ctx, anon, "POST", "/Startup/Configuration", conf, nil); err != nil {
			return nil, err
		}
		// Jellyfin makes its first user when it is asked for it.
		if err := s.jelly(ctx, anon, "GET", "/Startup/User", nil, nil); err != nil {
			return nil, err
		}
		if err := s.jelly(ctx, anon, "POST", "/Startup/User", map[string]string{"Name": user, "Password": pass}, nil); err != nil {
			return nil, err
		}
		if err := s.jelly(ctx, anon, "POST", "/Startup/RemoteAccess", map[string]bool{"EnableRemoteAccess": true}, nil); err != nil {
			return nil, err
		}
		if err := s.jelly(ctx, anon, "POST", "/Startup/Complete", nil, nil); err != nil {
			return nil, err
		}
	}
	x, err := s.jellyfinLogin(r, user, pass)
	if errors.Is(err, errSignIn) {
		return nil, errors.New("Jellyfin already has an owner, and this isn't their password")
	}
	return x, err
}

// jellyfinKey is Plundarr's own key in Jellyfin, for backups by themselves and for telling Jellyfin about new files.
func (s *Server) jellyfinKey(ctx context.Context, x *Session) (string, error) {
	key := ""
	s.store.Read(func(d *data) { key = d.JellyfinKey })
	type keys struct {
		Items []struct{ AccessToken, AppName string }
	}
	var have keys
	if err := s.jelly(ctx, x, "GET", "/Auth/Keys", nil, &have); err != nil {
		return "", err
	}
	for _, k := range have.Items {
		if k.AccessToken == key && key != "" {
			return key, nil
		}
	}
	old := map[string]bool{}
	for _, k := range have.Items {
		old[k.AccessToken] = true
	}
	if err := s.jelly(ctx, x, "POST", "/Auth/Keys?app=Plundarr%20Server", nil, nil); err != nil {
		return "", err
	}
	have = keys{}
	if err := s.jelly(ctx, x, "GET", "/Auth/Keys", nil, &have); err != nil {
		return "", err
	}
	for _, k := range have.Items {
		if !old[k.AccessToken] && k.AppName == "Plundarr Server" {
			return k.AccessToken, s.store.Change(func(d *data) { d.JellyfinKey = k.AccessToken })
		}
	}
	return "", errors.New("Jellyfin didn't make a key")
}

type obj = map[string]any

// field sets one of the named fields these servers use for downloaders, apps and connections.
func setField(o obj, name string, value any) {
	list, _ := o["fields"].([]any)
	for _, f := range list {
		if m, good := f.(obj); good && m["name"] == name {
			m["value"] = value
			return
		}
	}
	o["fields"] = append(list, obj{"name": name, "value": value})
}

func getField(o obj, name string) any {
	list, _ := o["fields"].([]any)
	for _, f := range list {
		if m, good := f.(obj); good && m["name"] == name {
			return m["value"]
		}
	}
	return nil
}

func number(v any) int { f, _ := v.(float64); return int(f) }

// format makes a custom format unless one with that name exists, and returns its id.
func (s *Server) format(ctx context.Context, e *Engine, name, kind string, value any, negate bool) (int, error) {
	var have []obj
	if err := s.arr(ctx, e, "GET", "customformat", nil, &have); err != nil {
		return 0, err
	}
	for _, f := range have {
		if f["name"] == name {
			return number(f["id"]), nil
		}
	}
	var made obj
	err := s.arr(ctx, e, "POST", "customformat", obj{"name": name, "includeCustomFormatWhenRenaming": false, "specifications": []obj{{
		"name": name, "implementation": kind, "negate": negate, "required": true, "fields": []obj{{"name": "value", "value": value}}}}}, &made)
	return number(made["id"]), err
}

func (s *Server) setupArr(w http.ResponseWriter, r *http.Request, x *Session) {
	var in struct{ Root, Choice, Language string }
	if !readJSON(w, r, &in) {
		return
	}
	e := s.engine(r.PathValue("id"))
	if e == nil || e.API != "v3" {
		fail(w, http.StatusNotFound, "There is no such server.")
		return
	}
	if err := s.prepareArr(r.Context(), e, x, in.Root, in.Choice, in.Language); err != nil {
		failErr(w, err)
		return
	}
	log.Print(e.Name + " is set up")
	ok(w)
}

func (s *Server) prepareArr(ctx context.Context, e *Engine, x *Session, root, choice, language string) error {
	if err := s.wait(ctx, e); err != nil {
		return err
	}
	var roots []obj
	if err := s.arr(ctx, e, "GET", "rootfolder", nil, &roots); err != nil {
		return err
	}
	found := root == ""
	for _, o := range roots {
		p, _ := o["path"].(string)
		found = found || path.Clean(p) == path.Clean(root)
	}
	if !found {
		if err := s.arr(ctx, e, "POST", "rootfolder", obj{"path": root}, nil); err != nil {
			return err
		}
	}
	change := func(p string, set obj) error {
		var c obj
		if err := s.arr(ctx, e, "GET", p, nil, &c); err != nil {
			return err
		}
		for k, v := range set {
			c[k] = v
		}
		return s.arr(ctx, e, "PUT", p+"/"+strconv.Itoa(number(c["id"])), c, nil)
	}
	if err := change("config/mediamanagement", obj{"copyUsingHardlinks": true, "importExtraFiles": true, "extraFileExtensions": "srt,ass,sub,idx"}); err != nil {
		return err
	}
	if err := change("config/naming", obj{"renameMovies": true, "renameEpisodes": true}); err != nil {
		return err
	}
	if err := s.quality(ctx, e, choice, language); err != nil {
		return err
	}
	return s.tellJellyfin(ctx, e, x)
}

// quality turns one of the three choices into a profile, scores and preferred sizes.
func (s *Server) quality(ctx context.Context, e *Engine, choice, language string) error {
	if choice == "" {
		return nil
	}
	scores := map[int]int{}
	add := func(score int, name, kind string, value any, negate bool) error {
		id, err := s.format(ctx, e, name, kind, value, negate)
		scores[id] = score
		return err
	}
	name, res, stop := "HD-1080p", 1080, "Bluray-1080p"
	perMinute, reach := 34.0, 100 // about 4 GB for two hours
	switch choice {
	case "small":
		if err := add(100, "x265, smaller files", "ReleaseTitleSpecification", `(?i)[xh][ ._-]?265|\bhevc\b`, false); err != nil {
			return err
		}
	case "best":
		perMinute, reach = 85, 40
		if err := add(40, "Surround sound", "ReleaseTitleSpecification", `(?i)\b(dts|truehd|atmos|ddp?[ ._-]?5[ ._-]?1|ac3|[57][ ._-]1)\b`, false); err != nil {
			return err
		}
	case "4k":
		name, res, stop, perMinute, reach = "Ultra-HD", 2160, "Bluray-2160p", 170, 40
		if err := add(40, "Surround sound", "ReleaseTitleSpecification", `(?i)\b(dts|truehd|atmos|ddp?[ ._-]?5[ ._-]?1|ac3|[57][ ._-]1)\b`, false); err != nil {
			return err
		}
	default:
		return errors.New("there is no such quality choice")
	}
	if language != "" {
		var langs []obj
		if err := s.arr(ctx, e, "GET", "language", nil, &langs); err != nil {
			return err
		}
		for _, l := range langs {
			if n, _ := l["name"].(string); strings.EqualFold(n, language) {
				if err := add(-1000, "Not in "+n, "LanguageSpecification", number(l["id"]), true); err != nil {
					return err
				}
			}
		}
	}
	var profiles []obj
	if err := s.arr(ctx, e, "GET", "qualityprofile", nil, &profiles); err != nil {
		return err
	}
	for _, p := range profiles {
		if p["name"] != name {
			continue
		}
		p["upgradeAllowed"], p["minFormatScore"], p["cutoffFormatScore"] = true, 0, reach
		items, _ := p["items"].([]any)
		for _, i := range items {
			o, _ := i.(obj)
			q, _ := o["quality"].(obj)
			if q != nil && q["name"] == stop && o["allowed"] == true {
				p["cutoff"] = q["id"]
			}
		}
		forms, _ := p["formatItems"].([]any)
		for _, f := range forms {
			if o, good := f.(obj); good {
				if v, has := scores[number(o["format"])]; has {
					o["score"] = v
				}
			}
		}
		if err := s.arr(ctx, e, "PUT", "qualityprofile/"+strconv.Itoa(number(p["id"])), p, nil); err != nil {
			return err
		}
	}
	var sizes []obj
	if err := s.arr(ctx, e, "GET", "qualitydefinition", nil, &sizes); err != nil {
		return err
	}
	for _, d := range sizes {
		q, _ := d["quality"].(obj)
		if q == nil || number(q["resolution"]) != res {
			continue
		}
		low, _ := d["minSize"].(float64)
		high, capped := d["maxSize"].(float64)
		want := max(perMinute, low)
		if capped && want > high {
			want = high
		}
		d["preferredSize"] = want
	}
	return s.arr(ctx, e, "PUT", "qualitydefinition/update", sizes, nil)
}

// tellJellyfin makes Radarr or Sonarr tell Jellyfin about new files, so they show up at once.
func (s *Server) tellJellyfin(ctx context.Context, e *Engine, x *Session) error {
	jf := s.engine("jellyfin")
	if jf == nil || jf.Addr() == "" {
		return nil
	}
	if err := s.quickLibrary(ctx, x); err != nil {
		log.Print("error: can't shorten Jellyfin's wait for new files: ", err)
	}
	var have, kinds []obj
	if err := s.arr(ctx, e, "GET", "notification", nil, &have); err != nil {
		return err
	}
	for _, n := range have {
		if n["implementation"] == "MediaBrowser" {
			return nil
		}
	}
	key, err := s.jellyfinKey(ctx, x)
	if err != nil {
		return err
	}
	if err := s.arr(ctx, e, "GET", "notification/schema", nil, &kinds); err != nil {
		return err
	}
	at := splitAddress(jf.Addr())
	for _, n := range kinds {
		if n["implementation"] != "MediaBrowser" {
			continue
		}
		n["name"] = "Jellyfin"
		for _, k := range []string{"Download", "Upgrade", "Rename", "SeriesDelete", "EpisodeFileDelete", "MovieDelete", "MovieFileDelete"} {
			if n["supportsOn"+k] == true {
				n["on"+k] = true
			}
		}
		setField(n, "host", at.Host)
		setField(n, "port", at.Port)
		setField(n, "useSsl", at.HTTPS)
		if at.URLBase != "" {
			setField(n, "urlBase", "/"+at.URLBase)
		}
		setField(n, "apiKey", key)
		setField(n, "notify", false)
		setField(n, "updateLibrary", true)
		return s.arr(ctx, e, "POST", "notification", n, nil)
	}
	return nil
}

// linkProwlarr gives Prowlarr the addresses and keys of Radarr and Sonarr, so it can hand them its indexers.
func (s *Server) linkProwlarr(ctx context.Context) error {
	p := s.engine("prowlarr")
	if p == nil || p.Addr() == "" {
		return nil
	}
	if err := s.wait(ctx, p); err != nil {
		return err
	}
	var have, kinds []obj
	if err := s.arr(ctx, p, "GET", "applications", nil, &have); err != nil {
		return err
	}
	if err := s.arr(ctx, p, "GET", "applications/schema", nil, &kinds); err != nil {
		return err
	}
next:
	for _, id := range []string{"radarr", "sonarr"} {
		e := s.engine(id)
		if e == nil || e.Addr() == "" {
			continue
		}
		for _, a := range have {
			if a["implementation"] == e.Name {
				continue next
			}
		}
		for _, a := range kinds {
			if a["implementation"] != e.Name {
				continue
			}
			a["name"], a["syncLevel"] = e.Name, "fullSync"
			setField(a, "prowlarrUrl", p.Addr())
			setField(a, "baseUrl", e.Addr())
			setField(a, "apiKey", e.APIKey())
			if err := s.arr(ctx, p, "POST", "applications", a, nil); err != nil {
				return err
			}
		}
	}
	return s.arr(ctx, p, "POST", "command", obj{"name": "ApplicationIndexerSync"}, nil)
}

func (s *Server) setupProwlarr(w http.ResponseWriter, r *http.Request, _ *Session) {
	if err := s.linkProwlarr(r.Context()); err != nil {
		failErr(w, err)
		return
	}
	log.Print("Prowlarr is set up")
	ok(w)
}

// connectAll repairs the links between the servers from the Servers page.
func (s *Server) connectAll(w http.ResponseWriter, r *http.Request, x *Session) {
	if err := s.linkProwlarr(r.Context()); err != nil {
		failErr(w, err)
		return
	}
	for _, id := range []string{"radarr", "sonarr"} {
		if e := s.engine(id); e != nil && e.Addr() != "" {
			if err := s.tellJellyfin(r.Context(), e, x); err != nil {
				failErr(w, err)
				return
			}
		}
	}
	ok(w)
}

type checked struct {
	Name string `json:"name"`
	OK   bool   `json:"ok"`
	Note string `json:"note"`
}

func (s *Server) setupCheck(w http.ResponseWriter, r *http.Request, x *Session) {
	ctx, out := r.Context(), []checked{}
	for _, st := range s.checkAll(ctx) {
		if !st.Off {
			out = append(out, checked{st.Name, st.OK, st.Error})
		}
	}
	for _, id := range []string{"radarr", "sonarr"} {
		e := s.engine(id)
		if e == nil || e.Addr() == "" {
			continue
		}
		var roots []struct {
			Path       string
			Accessible bool
		}
		if err := s.arr(ctx, e, "GET", "rootfolder", nil, &roots); err != nil {
			out = append(out, checked{e.Name + " folders", false, err.Error()})
		}
		for _, f := range roots {
			note := ""
			if !f.Accessible {
				note = e.Name + " can't write to it. Check who owns the folder."
			}
			out = append(out, checked{f.Path, f.Accessible, note})
		}
		var tests []struct {
			ID                 int
			IsValid            bool
			ValidationFailures []struct{ ErrorMessage string }
		}
		s.arr(ctx, e, "POST", "downloadclient/testall", obj{}, &tests)
		for _, t := range tests {
			if !t.IsValid && len(t.ValidationFailures) > 0 {
				out = append(out, checked{e.Name + " downloader", false, t.ValidationFailures[0].ErrorMessage})
			}
		}
	}
	reply(w, 200, out)
}

// openPhoneBackup reads a backup file made by the phone app, also when it is protected with a passphrase.
func (s *Server) openPhoneBackup(w http.ResponseWriter, r *http.Request, _ *Session) {
	var in struct {
		File       json.RawMessage
		Passphrase string
	}
	if !readJSON(w, r, &in) {
		return
	}
	var f struct {
		Format         string
		Version        int
		Encrypted      *bool
		Iterations     int
		Salt, IV, Data string
	}
	if json.Unmarshal(in.File, &f) != nil || f.Format != "plundarr-backup" && f.Format != "sodarr-backup" && f.Format != "arrhub-backup" {
		fail(w, http.StatusBadRequest, "That file isn't a Plundarr backup.")
		return
	}
	plain := []byte(in.File)
	if f.Encrypted == nil || *f.Encrypted {
		if in.Passphrase == "" {
			reply(w, 200, map[string]bool{"needsPassphrase": true})
			return
		}
		salt, e1 := base64.StdEncoding.DecodeString(f.Salt)
		iv, e2 := base64.StdEncoding.DecodeString(f.IV)
		body, e3 := base64.StdEncoding.DecodeString(f.Data)
		if e1 != nil || e2 != nil || e3 != nil || len(iv) != 12 || f.Iterations < 10_000 || f.Iterations > 10_000_000 {
			fail(w, http.StatusBadRequest, "That backup file is damaged.")
			return
		}
		key, err := pbkdf2.Key(sha256.New, in.Passphrase, salt, f.Iterations, 32)
		if err != nil {
			fail(w, http.StatusBadRequest, "That backup file is damaged.")
			return
		}
		b, _ := aes.NewCipher(key)
		g, _ := cipher.NewGCM(b)
		if plain, err = g.Open(nil, iv, body, nil); err != nil {
			fail(w, http.StatusBadRequest, "Wrong passphrase.")
			return
		}
	}
	type server struct {
		Service, Host, URLBase, ApiKey string
		Port                           int
		UseHTTPS                       bool `json:"useHttps"`
	}
	var c struct {
		Servers  []server
		Jellyfin *server
	}
	if json.Unmarshal(plain, &c) != nil {
		if json.Unmarshal(plain, &c.Servers) != nil {
			fail(w, http.StatusBadRequest, "That backup file is damaged.")
			return
		}
	}
	out := map[string]address{}
	put := func(id string, v server) {
		out[id] = address{Host: v.Host, Port: v.Port, HTTPS: v.UseHTTPS, URLBase: strings.Trim(v.URLBase, "/"), Key: v.ApiKey}
	}
	for _, v := range c.Servers {
		put(strings.ToLower(v.Service), v)
	}
	if c.Jellyfin != nil {
		c.Jellyfin.ApiKey = ""
		put("jellyfin", *c.Jellyfin)
	}
	reply(w, 200, map[string]any{"servers": out})
}
