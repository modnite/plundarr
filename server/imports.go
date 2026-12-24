package main

import (
	"context"
	"strconv"
	"strings"
	"time"
)

// Radarr and Sonarr ask the download clients for news once a minute, so a finished download waits half a minute on average.
// While something is about to finish, Plundarr asks them to look every few seconds instead. It works with any download client.
const (
	importLook   = 5 * time.Second  // how often to look at the queue, and to nudge when a download is about to finish
	importSlow   = 20 * time.Second // how often to nudge while downloads have longer to go
	importClose  = 3 * time.Minute  // what counts as about to finish
	importListed = 1000
)

type queueItem struct {
	Status   string `json:"status"`
	State    string `json:"trackedDownloadState"`
	Health   string `json:"trackedDownloadStatus"`
	Protocol string `json:"protocol"`
	TimeLeft string `json:"timeleft"`
}

// timeLeft reads .NET's [d.]hh:mm:ss.
func timeLeft(v string) (time.Duration, bool) {
	days := 0
	if d, rest, ok := strings.Cut(v, "."); ok && strings.Contains(rest, ":") {
		for _, c := range d {
			if c < '0' || c > '9' {
				return 0, false
			}
			days = days*10 + int(c-'0')
		}
		v = rest
	}
	t, err := time.Parse("15:04:05", v)
	if err != nil || days > 3650 {
		return 0, false
	}
	return time.Duration(days)*24*time.Hour + t.Sub(t.Truncate(24*time.Hour)), true
}

// nudgeAfter says how long to leave between nudges for this queue. Zero means none is needed: nothing is moving,
// or what is left waits for a person.
func nudgeAfter(items []queueItem) time.Duration {
	wait := time.Duration(0)
	for _, i := range items {
		if i.Health == "warning" || i.Health == "error" {
			continue
		}
		switch {
		case i.Status == "completed" && (i.State == "downloading" || i.State == "importPending"):
			return importLook
		case i.Status == "downloading" && i.State == "downloading":
			left, known := timeLeft(i.TimeLeft)
			// Usenet downloads often take under a minute, so the estimate from the last look can't be trusted.
			if i.Protocol == "usenet" || known && left <= importClose {
				return importLook
			}
			if known {
				wait = importSlow
			}
		}
	}
	return wait
}

func (s *Server) importLoop(ctx context.Context, e *Engine) {
	tick := time.NewTicker(importLook)
	defer tick.Stop()
	var last time.Time
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		if e.Addr() == "" || e.APIKey() == "" {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 15*time.Second)
		last = s.nudge(c, e, last)
		cancel()
	}
}

// nudge asks the server to look at its download clients when that is due, and returns when it last did.
// A server that doesn't answer is tried again at the next look. Its own check every minute carries on either way.
func (s *Server) nudge(ctx context.Context, e *Engine, last time.Time) time.Time {
	var q struct {
		Records []queueItem `json:"records"`
	}
	if s.arr(ctx, e, "GET", "queue?pageSize="+strconv.Itoa(importListed), nil, &q) != nil {
		return last
	}
	wait := nudgeAfter(q.Records)
	if wait == 0 || time.Since(last) < wait-time.Second {
		return last
	}
	if s.arr(ctx, e, "POST", "command", map[string]string{"name": "RefreshMonitoredDownloads"}, nil) != nil {
		return last
	}
	return time.Now()
}

// quickLibrary has Jellyfin pick up new files after a second or two. Its own setting is 60, counted again from every new file,
// so a season stayed hidden until its last episode was in. A longer wait that someone chose is left alone.
func (s *Server) quickLibrary(ctx context.Context, x *Session) error {
	var c obj
	if err := s.jelly(ctx, x, "GET", "/System/Configuration", nil, &c); err != nil {
		return err
	}
	changed := false
	if n := number(c["LibraryMonitorDelay"]); n == 60 || n == 2 { // 2 is what Plundarr used to set
		c["LibraryMonitorDelay"], changed = 1, true
	}
	if number(c["LibraryUpdateDuration"]) == 30 {
		c["LibraryUpdateDuration"], changed = 2, true
	}
	if !changed {
		return nil
	}
	return s.jelly(ctx, x, "POST", "/System/Configuration", c, nil)
}
