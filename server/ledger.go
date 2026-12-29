package main

import (
	"encoding/json"
	"log"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// The ledger counts by day what Plundarr did itself and what it left to Radarr or Sonarr, with the reason. Those two can
// only be done without once nothing is left to them for a while.

const (
	ledgerKept = 300 // things that were left, the last ones in full
	ledgerDays = 60
)

// What can be left to Radarr or Sonarr.
const (
	leftName     = "reading a name"
	leftDownload = "downloading"
	leftSearch   = "searching"
	leftLook     = "looking inside a file"
	leftSave     = "saving"
	leftImport   = "saving a download of its own"
	leftNumber   = "numbering an episode"
	leftSetting  = "keeping a setting"
	leftAnswer   = "answering a question"
)

type leftThing struct {
	At     time.Time `json:"at"`
	Engine string    `json:"engine"`
	What   string    `json:"what"`
	Title  string    `json:"title"`
	Why    string    `json:"why"`
}

type ledgerDay struct {
	Own  map[string]int `json:"own"`
	Left map[string]int `json:"left"`
}

type ledger struct {
	mu    sync.Mutex
	path  string
	dirty bool

	Since time.Time             `json:"since"`
	Days  map[string]*ledgerDay `json:"days"` // by date and engine
	Last  []leftThing           `json:"last"`
}

func newLedger(dir string) *ledger {
	l := &ledger{path: filepath.Join(dir, "ledger.json")}
	if raw, err := os.ReadFile(l.path); err == nil && json.Unmarshal(raw, l) != nil {
		log.Print("The count of what Radarr and Sonarr still do can't be read, so it starts again")
		l.Since, l.Days, l.Last = time.Time{}, nil, nil
	}
	if l.Since.IsZero() || l.Days == nil {
		l.Since, l.Days = time.Now().UTC(), map[string]*ledgerDay{}
	}
	return l
}

func (l *ledger) day(engine string) *ledgerDay {
	k := time.Now().UTC().Format(time.DateOnly) + " " + engine
	d := l.Days[k]
	if d == nil {
		d = &ledgerDay{}
		l.Days[k] = d
		for len(l.Days) > 2*ledgerDays {
			delete(l.Days, slices.Min(slices.Collect(maps.Keys(l.Days))))
		}
	}
	if d.Own == nil {
		d.Own = map[string]int{}
	}
	if d.Left == nil {
		d.Left = map[string]int{}
	}
	return d
}

func (l *ledger) own(engine, what string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.day(engine).Own[what]++
	l.dirty = true
}

// left writes down something that was left to Radarr or Sonarr. The same thing on the same day counts once.
func (l *ledger) left(engine, what, title, why string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := time.Now().UTC()
	for _, x := range l.Last {
		if x.Engine == engine && x.What == what && x.Title == title && x.At.Format(time.DateOnly) == now.Format(time.DateOnly) {
			return
		}
	}
	l.day(engine).Left[what]++
	l.Last = append(l.Last, leftThing{now, engine, what, title, why})
	if n := len(l.Last) - ledgerKept; n > 0 {
		l.Last = slices.Delete(l.Last, 0, n)
	}
	l.dirty = true
}

func (l *ledger) save() {
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.dirty {
		return
	}
	raw, err := json.Marshal(l)
	if err == nil {
		if err = os.WriteFile(l.path+".tmp", raw, 0o600); err == nil {
			err = os.Rename(l.path+".tmp", l.path)
		}
	}
	if err != nil {
		log.Print("error: can't save the count of what Radarr and Sonarr still do: ", err)
		return
	}
	l.dirty = false
}

// today is a line for the log.
func (l *ledger) today(engine string) string {
	l.mu.Lock()
	defer l.mu.Unlock()
	d := l.day(engine)
	list := func(m map[string]int) string {
		var p []string
		for _, k := range slices.Sorted(maps.Keys(m)) {
			p = append(p, k+" "+strconv.Itoa(m[k]))
		}
		if p == nil {
			return "nothing"
		}
		return strings.Join(p, ", ")
	}
	return "did itself: " + list(d.Own) + "; left: " + list(d.Left)
}
