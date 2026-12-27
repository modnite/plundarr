package main

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"net/url"
	"slices"
	"strings"
	"time"
)

// A torrent can have seeders and still not start, because none of them answers. When someone waits for a title, Plundarr
// starts the next best torrent of the same quality beside it: at once when the first has few seeders, and otherwise when it
// hasn't got going after a few seconds, as two together are slower than one good one. The first that can be played stays, and
// the other is removed with its files. Until then Radarr and Sonarr only know the first.

var (
	secondAfter = 5 * time.Second // most torrents have got going by then
	secondLook  = 300 * time.Millisecond
	secondLong  = 2 * time.Minute // if neither can be played by then, the one that has more stays
)

const (
	secondFew    = 40      // seeders
	secondSpeed  = 1 << 20 // bytes a second at which a torrent has got going
	secondTries  = 4
	secondFolder = "second" // so that two torrents with the same name don't write into the same file
)

// Second is a torrent beside another one for the same title.
type Second struct {
	Sent
	About     map[string]string `json:"about"`
	Languages json.RawMessage   `json:"languages,omitempty"`
}

// second starts another torrent if the one that was just sent doesn't get going. The list is what else was found, best first.
func (s *Server) second(t *target, f *found, sent string, list []*found) {
	c, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	few := f.Seeders != nil && *f.Seeders < secondFew
	if !few {
		time.Sleep(secondAfter)
	}
	w, err := s.torrentWay(c, t.Engine)
	if err != nil {
		return
	}
	l, err := w.q.torrents(c, strings.ToLower(sent))
	if err != nil || len(l) == 0 || l[0].Progress >= 1 || !few && l[0].Speed >= secondSpeed || s.playable(c, w.q, l[0]) {
		return
	}
	no, err := s.blocked(c, t)
	if err != nil {
		return
	}
	tries := 0
	for _, x := range list {
		if x == f || x.Protocol != "torrent" || x.Rejected || x.unknown || x.rank != f.rank || !slices.Equal(x.eps, f.eps) || refused(no, x) {
			continue
		}
		if tries++; tries > secondTries {
			return
		}
		file, err := s.torrent(c, x)
		if err != nil || len(file.files) > 0 && wrongFiles(file.files) != "" || strings.EqualFold(file.hash, sent) { // the same torrent is often on more than one site
			continue
		}
		if have, err := w.q.torrents(c, file.hash); err != nil || len(have) > 0 { // it is someone's already
			continue
		}
		it, about := sentAs(t, x, Sent{ID: strings.ToUpper(file.hash), Torrent: true}), torrentAbout(x)
		about = grabAbout(x, about)
		// It is written down first, so that it is never forgotten in qBittorrent.
		ours := false
		if err := s.store.Change(func(d *data) {
			if a, ok := d.Sent[sent]; ok && a.Second == nil {
				a.Second, ours = &Second{Sent: it, About: about, Languages: x.Languages}, true
				d.Sent[sent] = a
			}
		}); err != nil || !ours {
			return
		}
		more := s.seedLimits(c, x)
		more["savepath"], more["useDownloadPath"] = strings.TrimRight(l[0].SavePath, `/\`)+"/"+secondFolder, "false"
		beside := *w
		beside.category = ""
		if err := beside.add(c, file, more); err != nil {
			log.Printf("error: can't start %s beside %s: %v", x.Title, f.Title, err)
			s.keepFirst(sent)
			return
		}
		if few {
			log.Printf("%s has few seeders, so %s is tried beside it", f.Title, x.Title)
		} else {
			log.Printf("%s doesn't get going, so %s is tried beside it", f.Title, x.Title)
		}
		return
	}
}

// playable says whether a torrent has enough of its video to start playing it.
func (s *Server) playable(ctx context.Context, q *qbit, t qbTorrent) bool {
	t.Hash = strings.ToLower(t.Hash)
	if t.Progress >= 1 {
		return true
	}
	var files []qbFile
	if q.call(ctx, "GET", "torrents/files", url.Values{"hash": {t.Hash}}, &files) != nil {
		return false
	}
	best := -1
	for i, f := range files {
		if files[i].Index == 0 {
			files[i].Index = i
		}
		if videoFile.MatchString(f.Name) && !sampleFile.MatchString(f.Name) && f.Priority != 0 && (best < 0 || f.Size > files[best].Size) {
			best = i
		}
	}
	if best < 0 {
		return false
	}
	g, err := s.growing(ctx, q, t.Hash, files[best].Index)
	if err != nil || g.look(ctx) != nil {
		return false
	}
	return arrivingState(&arrivingItem{Size: files[best].Size, Progress: files[best].Progress, Speed: t.Speed}, g) == "ready"
}

// race looks which of two torrents can be played first.
func (s *Server) race(ctx context.Context, w *torrentWay, x Sent, missing map[string]int) error {
	list, err := w.q.torrents(ctx, strings.ToLower(x.ID), strings.ToLower(x.Second.ID))
	if err != nil {
		return err
	}
	var a, b *qbTorrent
	for i := range list {
		if strings.EqualFold(list[i].Hash, x.ID) {
			a = &list[i]
		} else if strings.EqualFold(list[i].Hash, x.Second.ID) {
			b = &list[i]
		}
	}
	late := time.Since(x.Second.At) > secondLong
	switch {
	case a == nil: // someone removed it, so nobody wants the other one either
		k := x.ID + " second"
		if missing[k]++; missing[k] <= 5 {
			return nil
		}
		delete(missing, k)
		s.keepFirst(x.ID)
	case s.playable(ctx, w.q, *a):
		s.keepFirst(x.ID)
		log.Printf("%s got going after all", x.Title)
	case b == nil && time.Since(x.Second.At) > 20*time.Second:
		s.keepFirst(x.ID)
	case b != nil && (s.playable(ctx, w.q, *b) || late && b.Progress*float64(x.Second.Size) > 2*a.Progress*float64(x.Size)):
		if err := w.q.file(ctx, *b, w.category); err != nil {
			return err
		}
		if err := s.keepSecond(x.ID); err != nil {
			return err
		}
		log.Printf("%s was quicker than %s, so that one is removed", x.Second.Title, x.Title)
		go s.poke(x.Engine)
	case late:
		s.keepFirst(x.ID)
	}
	return nil
}

// keepFirst ends a race. The other torrent is written down as one to remove.
func (s *Server) keepFirst(id string) {
	s.store.Change(func(d *data) {
		if x, ok := d.Sent[id]; ok && x.Second != nil {
			d.Drop = append(d.Drop, x.Second.ID)
			x.Second = nil
			d.Sent[id] = x
		}
	})
}

// keepSecond has the second torrent take the place of the first, also in the history.
func (s *Server) keepSecond(id string) error {
	return s.store.Change(func(d *data) {
		x, ok := d.Sent[id]
		if !ok || x.Second == nil {
			return
		}
		n := x.Second
		n.Sent.Try, n.Sent.Second = x.Try, nil
		delete(d.Sent, id)
		d.Sent[n.ID] = n.Sent
		d.Drop = append(d.Drop, id)
		for i := range d.Events {
			if e := &d.Events[i]; e.DownloadID == id && e.EventType == "grabbed" {
				e.Release, e.DownloadID, e.Quality, e.Languages, e.Data = n.Title, n.ID, n.Quality, n.Languages, n.About
			}
		}
	})
}

// dropped removes the torrents that lost, with their files. Each stays on the list until qBittorrent no longer has it.
func (s *Server) dropped(ctx context.Context) error {
	var ids []string
	s.store.Read(func(d *data) { ids = slices.Clone(d.Drop) })
	if len(ids) == 0 {
		return nil
	}
	q := s.torrentClient()
	if q == nil {
		return errors.New("qBittorrent isn't linked")
	}
	l, err := q.torrents(ctx, ids...)
	if err != nil {
		return err
	}
	for _, t := range l {
		if err := q.call(ctx, "POST", "torrents/delete", url.Values{"hashes": {t.Hash}, "deleteFiles": {"true"}}, nil); err != nil {
			return err
		}
	}
	return s.store.Change(func(d *data) {
		d.Drop = slices.DeleteFunc(d.Drop, func(id string) bool {
			return slices.Contains(ids, id) && !slices.ContainsFunc(l, func(t qbTorrent) bool { return strings.EqualFold(t.Hash, id) })
		})
	})
}
