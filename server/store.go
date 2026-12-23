package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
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

// Session is a signed-in browser.
type Session struct {
	Hash    string    `json:"hash"`
	User    string    `json:"user"`
	Expires time.Time `json:"expires"`
}

type data struct {
	Devices  []Device  `json:"devices"`
	Sessions []Session `json:"sessions"`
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

func (s *Store) AddDevice(name, user string) (Device, string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	key := newKey()
	d := Device{ID: newKey()[:12], Name: name, User: user, Hash: hashKey(key), Created: time.Now().UTC()}
	s.d.Devices = append(s.d.Devices, d)
	return d, key, s.save()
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
			s.dirty = true
			if time.Since(s.saved) > 5*time.Minute {
				s.save()
			}
			return s.d.Devices[i], true
		}
	}
	return Device{}, false
}

func (s *Store) AddSession(user string) (string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	keep := s.d.Sessions[:0:0]
	for _, x := range s.d.Sessions {
		if x.Expires.After(now) {
			keep = append(keep, x)
		}
	}
	key := newKey() + newKey()
	s.d.Sessions = append(keep, Session{Hash: hashKey(key), User: user, Expires: now.Add(sessionLife).UTC()})
	return key, s.save()
}

func (s *Store) SessionUser(key string) (string, bool) {
	if key == "" {
		return "", false
	}
	h := hashKey(key)
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, x := range s.d.Sessions {
		if x.Hash == h && x.Expires.After(time.Now()) {
			return x.User, true
		}
	}
	return "", false
}

func (s *Store) RemoveSession(key string) error {
	h := hashKey(key)
	s.mu.Lock()
	defer s.mu.Unlock()
	for i, x := range s.d.Sessions {
		if x.Hash == h {
			s.d.Sessions = append(s.d.Sessions[:i:i], s.d.Sessions[i+1:]...)
			return s.save()
		}
	}
	return nil
}
