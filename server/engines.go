package main

import (
	"encoding/xml"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// Engine is one upstream server Plundarr sits in front of.
type Engine struct {
	ID      string // path prefix: radarr, sonarr, prowlarr, jellyfin
	Name    string
	API     string // v3, v1; empty for Jellyfin
	URL     string // address from the environment; empty = not linked there
	Key     string // key from the environment, wins over KeyFile
	KeyFile string // the server's own config.xml

	mu     sync.Mutex
	conf   *EngineConf // what was set in Plundarr's own settings, wins over the environment
	cached string
	read   time.Time
}

// EngineConf is an address and key set in Plundarr's settings.
type EngineConf struct {
	URL string `json:"url"`
	Key string `json:"key,omitempty"`
	Off bool   `json:"off,omitempty"`
}

func (e *Engine) Set(c *EngineConf) {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.conf, e.read = c, time.Time{}
}

// Addr is the address in use, or empty when the server isn't linked or is turned off.
func (e *Engine) Addr() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.conf == nil {
		return e.URL
	}
	if e.conf.Off {
		return ""
	}
	if e.conf.URL == "" {
		return e.URL
	}
	return e.conf.URL
}

// Saved is the address to show in settings, also while the server is turned off.
func (e *Engine) Saved() (url string, off bool) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.conf == nil {
		return e.URL, e.URL == ""
	}
	if e.conf.URL == "" {
		return e.URL, e.conf.Off
	}
	return e.conf.URL, e.conf.Off
}

// APIKey returns the server's key. It is re-read now and then, so resetting the key upstream needs no change here.
func (e *Engine) APIKey() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.conf != nil && e.conf.Key != "" {
		return e.conf.Key
	}
	if e.Key != "" || e.KeyFile == "" {
		return e.Key
	}
	if time.Since(e.read) < 10*time.Second {
		return e.cached
	}
	e.read = time.Now()
	raw, err := os.ReadFile(e.KeyFile)
	if err != nil {
		return e.cached
	}
	var c struct {
		ApiKey string `xml:"ApiKey"`
	}
	if xml.Unmarshal(raw, &c) == nil && c.ApiKey != "" {
		e.cached = c.ApiKey
	}
	return e.cached
}

// EnginesFromEnv reads PLUNDARR_<NAME>_URL and PLUNDARR_<NAME>_KEY. Without a key it uses <PLUNDARR_ENGINES>/<name>/config.xml.
func EnginesFromEnv() []*Engine {
	dir := env("PLUNDARR_ENGINES", "/engines")
	list := []*Engine{
		{ID: "radarr", Name: "Radarr", API: "v3"},
		{ID: "sonarr", Name: "Sonarr", API: "v3"},
		{ID: "prowlarr", Name: "Prowlarr", API: "v1"},
		{ID: "jellyfin", Name: "Jellyfin"},
	}
	for _, e := range list {
		p := "PLUNDARR_" + strings.ToUpper(e.ID)
		e.URL = strings.TrimRight(os.Getenv(p+"_URL"), "/")
		if e.API != "" {
			e.Key = os.Getenv(p + "_KEY")
			e.KeyFile = filepath.Join(dir, e.ID, "config.xml")
		}
	}
	return list
}
