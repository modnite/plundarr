package main

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// Device is a phone or TV that was given its own key. Only the key's hash is stored.
type Device struct {
	ID       string    `json:"id"`
	Name     string    `json:"name"`
	User     string    `json:"user"`
	Hash     string    `json:"hash"`
	Created  time.Time `json:"created"`
	LastSeen time.Time `json:"lastSeen"`
}

// Session is a signed-in browser. Its Jellyfin sign-in is sealed with the browser's own cookie, so this file can't be used to sign in.
type Session struct {
	ID       string    `json:"id"`
	Hash     string    `json:"hash"`
	User     string    `json:"user"`
	UserID   string    `json:"userId"`
	Admin    bool      `json:"admin"`
	Sealed   string    `json:"sealed"`
	DeviceID string    `json:"deviceId"`
	Agent    string    `json:"agent"`
	Expires  time.Time `json:"expires"`
	LastSeen time.Time `json:"lastSeen"`
	Visitor  string    `json:"visitor,omitempty"` // the browser, also after signing in again
	App      bool      `json:"app,omitempty"`     // a phone or TV, which brings its key along

	Token string `json:"-"` // only while handling a request
	Setup bool   `json:"-"` // the browser doing the first-time setup
}

const (
	RoleAdmin = "admin"
	RoleAdd   = "add"
	RoleWatch = "watch"
)

type data struct {
	Devices     []Device               `json:"devices"`
	Sessions    []Session              `json:"sessions"`
	Engines     map[string]*EngineConf `json:"engines,omitempty"`
	Roles       map[string]string      `json:"roles,omitempty"`   // Jellyfin user id to role, for people who aren't administrators
	DayMost     int                    `json:"dayMost,omitempty"` // titles a day for a guest
	Days        map[string]*dayCount   `json:"days,omitempty"`    // what guests got today
	SetupDone   bool                   `json:"setupDone,omitempty"`
	JellyfinKey string                 `json:"jellyfinKey,omitempty"` // for backups that run by themselves
	TMDbKey     string                 `json:"tmdbKey,omitempty"`     // what TMDB gave whoever runs this server
	BackupEvery string                 `json:"backupEvery,omitempty"` // day, week, month; empty = off
	LastBackup  time.Time              `json:"lastBackup"`
	Drop        []string               `json:"drop,omitempty"`     // torrents that another one was quicker than, still to be removed
	Sharing     []string               `json:"sharing,omitempty"`  // torrents that are saved and still shared
	Torrents    *TorrentClient         `json:"torrents,omitempty"` // for playing downloads before they finish
	Arriving    map[string]Arriving    `json:"arriving,omitempty"` // by the token in the stand-in's address

	LeaveDownloads bool            `json:"leaveDownloads,omitempty"` // Radarr and Sonarr send and save everything themselves
	LeaveIndexers  bool            `json:"leaveIndexers,omitempty"`  // every search goes through Prowlarr
	LeaveWatching  bool            `json:"leaveWatching,omitempty"`  // only Radarr and Sonarr watch for new releases
	Sent           map[string]Sent `json:"sent,omitempty"`           // what Plundarr sent, by SABnzbd's id
	Events         []Event         `json:"events,omitempty"`         // oldest first

	Compress *Compress `json:"compress,omitempty"` // making old files smaller

	UnpackSet bool `json:"unpackSet,omitempty"` // SABnzbd was told once to unpack while it downloads

	Refused map[string][]time.Time `json:"refused,omitempty"` // when stuck downloads of a title were refused
}

type Store struct {
	mu    sync.Mutex
	path  string
	d     data
	dirty bool
	saved time.Time
}

const sessionLife = 90 * 24 * time.Hour

// newKey makes a 128-bit key in the same shape as a Radarr or Sonarr key, so the apps accept it as one.
func newKey() string {
	b := make([]byte, 16)
	rand.Read(b)
	return hex.EncodeToString(b)
}

func hashKey(k string) string {
	s := sha256.Sum256([]byte(k))
	return hex.EncodeToString(s[:])
}

func sealer(key string) cipher.AEAD {
	k := sha256.Sum256([]byte("plundarr session token " + key))
	b, _ := aes.NewCipher(k[:])
	g, _ := cipher.NewGCM(b)
	return g
}

func seal(key, text string) string {
	g := sealer(key)
	n := make([]byte, g.NonceSize())
	rand.Read(n)
	return base64.StdEncoding.EncodeToString(g.Seal(n, n, []byte(text), nil))
}

func unseal(key, text string) string {
	raw, err := base64.StdEncoding.DecodeString(text)
	g := sealer(key)
	if err != nil || len(raw) < g.NonceSize() {
		return ""
	}
	out, err := g.Open(nil, raw[:g.NonceSize()], raw[g.NonceSize():], nil)
	if err != nil {
		return ""
	}
	return string(out)
}

func OpenStore(path string) (*Store, error) {
	s := &Store{path: path}
	raw, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, s.save()
	}
	if err != nil {
		return nil, err
	}
	return s, json.Unmarshal(raw, &s.d)
}

// save writes a temporary file and swaps it in, so a crash can't leave half a file.
func (s *Store) save() error {
	raw, err := json.MarshalIndent(s.d, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	s.dirty, s.saved = false, time.Now()
	return os.Rename(tmp, s.path)
}

func (s *Store) Flush() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.dirty {
		s.save()
	}
}

// Read and Change give safe access to the rest of the settings.
func (s *Store) Read(f func(d *data)) {
	s.mu.Lock()
	defer s.mu.Unlock()
	f(&s.d)
}

func (s *Store) Change(f func(d *data)) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	f(&s.d)
	return s.save()
}

func (s *Store) AddDevice(name, user string) (Device, string, error) {
	key := newKey()
	d := Device{ID: newKey()[:12], Name: name, User: user, Hash: hashKey(key), Created: time.Now().UTC()}
	return d, key, s.Change(func(x *data) { x.Devices = append(x.Devices, d) })
}

func (s *Store) Devices() []Device {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]Device{}, s.d.Devices...)
}

func (s *Store) RemoveDevice(id string) (bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i, d := range s.d.Devices {
		if d.ID == id {
			s.d.Devices = append(s.d.Devices[:i:i], s.d.Devices[i+1:]...)
			return true, s.save()
		}
	}
	return false, nil
}

// touched saves "last seen" times now and then, not on every request. Call with the lock held.
func (s *Store) touched() {
	s.dirty = true
	if time.Since(s.saved) > 5*time.Minute {
		s.save()
	}
}

// DeviceFor finds the device a key belongs to and notes that it was seen.
func (s *Store) DeviceFor(key string) (Device, bool) {
	if key == "" {
		return Device{}, false
	}
	h := hashKey(key)
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range s.d.Devices {
		if s.d.Devices[i].Hash == h {
			s.d.Devices[i].LastSeen = time.Now().UTC()
			s.touched()
			return s.d.Devices[i], true
		}
	}
	return Device{}, false
}

// AddSession saves a signed-in browser and returns its cookie.
func (s *Store) AddSession(x *Session) (string, error) {
	key := newKey() + newKey()
	if x.App {
		key = newKey() // the apps take it for a key of Radarr's
	}
	now := time.Now().UTC()
	x.ID, x.Hash, x.Sealed, x.Expires, x.LastSeen = newKey()[:12], hashKey(key), seal(key, x.Token), now.Add(sessionLife), now
	return key, s.Change(func(d *data) {
		keep := d.Sessions[:0:0]
		for _, o := range d.Sessions {
			if o.Expires.After(now) && o.Sealed != "" {
				keep = append(keep, o)
			}
		}
		d.Sessions = append(keep, *x)
	})
}

func (s *Store) Sessions() []Session {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]Session{}, s.d.Sessions...)
}

func (s *Store) SessionFor(key string) *Session {
	if key == "" {
		return nil
	}
	h := hashKey(key)
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range s.d.Sessions {
		x := &s.d.Sessions[i]
		if x.Hash == h && x.Expires.After(time.Now()) && x.Sealed != "" {
			if time.Since(x.LastSeen) > time.Minute {
				x.LastSeen = time.Now().UTC()
				if x.App { // an app stays signed in until someone signs out
					x.Expires = x.LastSeen.Add(sessionLife)
				}
				s.touched()
			}
			out := *x
			out.Token = unseal(key, x.Sealed)
			return &out
		}
	}
	return nil
}

func (s *Store) RemoveSession(id string) error {
	return s.Change(func(d *data) {
		for i, x := range d.Sessions {
			if x.ID == id {
				d.Sessions = append(d.Sessions[:i:i], d.Sessions[i+1:]...)
				return
			}
		}
	})
}

// Role says what someone may do here. Jellyfin administrators can do everything.
func (s *Store) Role(x *Session) string {
	if x.Admin || x.Setup {
		return RoleAdmin
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.d.role(x) == RoleWatch {
		return RoleWatch
	}
	return RoleAdd
}

// role is what was chosen for an account that isn't an administrator. When nobody chose, an account called "guest" is one for guests.
func (d *data) role(x *Session) string {
	switch r := d.Roles[x.UserID]; {
	case r == RoleAdd || r == RoleWatch || r == RoleGuest:
		return r
	case strings.EqualFold(x.User, "guest"):
		return RoleGuest
	}
	return RoleAdd
}
