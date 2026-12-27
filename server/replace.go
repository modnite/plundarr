package main

import (
	"context"
	"errors"
	"log"
	"os"
	"path"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// A better release takes the place of a file. Radarr or Sonarr has agreed that it is better by then, and removes the old file
// itself. The new one is next to it before that happens, so there is always one of the two.

const (
	comingTail  = ".plundarr" // of a file that is about to get its name; nobody takes it for a video
	watchedLook = time.Minute
)

var subtitleFile = regexp.MustCompile(`(?i)\.(srt|ass|ssa|sub|idx|vtt|smi|sup)$`)

var errWatched = errors.New("someone is watching the file it replaces")

type oldFile struct {
	ID   int    `json:"id"`
	Path string `json:"path"`
	kind string
}

// oldFile is the file a title has now. One that holds more than this title isn't Plundarr's to replace.
func (s *Server) oldFile(ctx context.Context, e *Engine, kind string, id int, mine func(int) bool, all ...shelfEpisode) (*oldFile, error) {
	f := oldFile{kind: kind}
	if err := s.know(ctx, e, kind+"/"+strconv.Itoa(id), &f); err != nil {
		return nil, err
	}
	if f.ID != id || id == 0 || !path.IsAbs(f.Path) {
		return nil, errors.New("the file it has now isn't clear")
	}
	for _, x := range all {
		if x.File == id && !mine(x.ID) {
			return nil, errors.New("the file it has now holds more episodes")
		}
	}
	return &f, nil
}

// alone says whether the old file is there, in the folder the new one goes to, without subtitles of its own.
var errOldSubs = errors.New("the file it has now comes with subtitles")

func (o *oldFile) alone(to string) error {
	if i, err := os.Lstat(o.Path); err != nil || !i.Mode().IsRegular() {
		return errors.New("the file it has now isn't where it should be")
	}
	if path.Dir(o.Path) != path.Dir(to) {
		return errors.New("the file it has now is in another folder")
	}
	l, err := os.ReadDir(path.Dir(o.Path))
	if err != nil {
		return errors.New("Plundarr can't read the library's folder")
	}
	name := strings.TrimSuffix(path.Base(o.Path), path.Ext(o.Path))
	for _, x := range l {
		if strings.HasPrefix(x.Name(), name) && subtitleFile.MatchString(x.Name()) {
			return errOldSubs
		}
	}
	return nil
}

// watched says whether Jellyfin is playing a file. When that isn't clear it says yes.
func (s *Server) watched(ctx context.Context, file string) bool {
	x := s.jellyKey()
	if x.Token == "" {
		return false
	}
	var l []struct{ NowPlayingItem *struct{ Id, Path string } }
	if s.jelly(ctx, x, "GET", "/Sessions", nil, &l) != nil {
		return true
	}
	for _, p := range l {
		if p.NowPlayingItem != nil && (p.NowPlayingItem.Path == "" || p.NowPlayingItem.Path == file) {
			return true
		}
	}
	return false
}

// replace puts video at to, in place of the old file.
func (s *Server) replace(ctx context.Context, e *Engine, old *oldFile, video, to string, stays bool) error {
	coming := to + comingTail
	os.Remove(coming) // of an attempt that was cut off
	if err := os.Link(video, coming); err != nil {
		return errors.New("the new file can't be put next to the old one")
	}
	err := s.arr(ctx, e, "DELETE", old.kind+"/"+strconv.Itoa(old.ID), nil, nil)
	if s.gone(ctx, e, err) && os.Rename(coming, to) == nil { // the new one is there before the old one goes
		if err = nil; old.Path != to {
			err = os.Remove(old.Path)
		}
	}
	if err != nil {
		if _, gone := os.Lstat(old.Path); gone == nil {
			os.Remove(coming)
			return errors.New("the old file can't be removed: " + err.Error())
		}
	}
	if _, err := os.Lstat(old.Path); err == nil && old.Path != to {
		os.Remove(coming)
		return errors.New("the old file is still there")
	}
	if err := os.Rename(coming, to); err != nil && !(errors.Is(err, os.ErrNotExist) && s.away.is(e.ID)) {
		os.Remove(coming)
		return errors.New("the new file can't get its name")
	}
	os.Remove(coming) // still there when Radarr or Sonarr put the same file there at the same moment
	if !stays {
		if err := os.Remove(video); err != nil && !errors.Is(err, os.ErrNotExist) {
			log.Print("error: can't remove a download that is saved: ", path.Base(video))
		}
	}
	return nil
}
