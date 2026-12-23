package main

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"mime/multipart"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

// A backup is one zip: Plundarr's own settings and each server's own backup file inside it. Movies and shows are never included.

const keepBackups = 3

var backupName = regexp.MustCompile(`^plundarr-\d{4}-\d{2}-\d{2}-\d{6}\.zip$`)

func backupDir() string { return filepath.Join(configDir(), "backups") }

// jellyfinBackups is Jellyfin's own backup folder, when it is shared with Plundarr: either its whole
// config folder at /engines/jellyfin, or only the backups at /engines/jellyfin/backups.
func jellyfinBackups() string {
	dir := filepath.Join(env("PLUNDARR_ENGINES", "/engines"), "jellyfin")
	// Jellyfin keeps its backups beside its database. Where that is depends on the image.
	for _, sub := range []string{"data/data", "data"} {
		if _, err := os.Stat(filepath.Join(dir, sub, "jellyfin.db")); err == nil {
			dir = filepath.Join(dir, sub)
			break
		}
	}
	return env("PLUNDARR_JELLYFIN_BACKUPS", filepath.Join(dir, "backups"))
}

func isDir(p string) bool {
	st, err := os.Stat(p)
	return err == nil && st.IsDir()
}

type backupInfo struct {
	Name string    `json:"name"`
	Made time.Time `json:"made"`
	Size int64     `json:"size"`
}

func listBackups() []backupInfo {
	out := []backupInfo{}
	files, _ := os.ReadDir(backupDir())
	for _, f := range files {
		if !backupName.MatchString(f.Name()) {
			continue
		}
		made, err := time.ParseInLocation("2006-01-02-150405", strings.TrimSuffix(strings.TrimPrefix(f.Name(), "plundarr-"), ".zip"), time.UTC)
		st, err2 := f.Info()
		if err == nil && err2 == nil {
			out = append(out, backupInfo{f.Name(), made, st.Size()})
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Made.After(out[j].Made) })
	return out
}

func (s *Server) backups(w http.ResponseWriter, r *http.Request, _ *Session) {
	s.mu.Lock()
	running, problem := s.backing, s.backErr
	s.mu.Unlock()
	every := ""
	s.store.Read(func(d *data) { every = d.BackupEvery })
	reply(w, 200, map[string]any{"list": listBackups(), "every": every, "running": running, "error": problem})
}

func (s *Server) backupSchedule(w http.ResponseWriter, r *http.Request, x *Session) {
	var in struct{ Every string }
	if !readJSON(w, r, &in) {
		return
	}
	if in.Every != "" && in.Every != "day" && in.Every != "week" && in.Every != "month" {
		fail(w, http.StatusBadRequest, "Pick every day, week or month.")
		return
	}
	if e := s.engine("jellyfin"); in.Every != "" && e != nil && e.Addr() != "" {
		if _, err := s.jellyfinKey(r.Context(), x); err != nil {
			failErr(w, err)
			return
		}
	}
	if err := s.store.Change(func(d *data) { d.BackupEvery = in.Every }); err != nil {
		failErr(w, errors.New("the change couldn't be saved"))
		return
	}
	ok(w)
}

func (s *Server) backupNow(w http.ResponseWriter, r *http.Request, x *Session) {
	if !s.startBackup(x) {
		fail(w, http.StatusConflict, "A backup is already being made.")
		return
	}
	reply(w, 202, map[string]bool{"running": true})
}

func (s *Server) startBackup(x *Session) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.backing {
		return false
	}
	s.backing, s.backErr = true, ""
	go func() {
		ctx, stop := context.WithTimeout(context.Background(), 30*time.Minute)
		defer stop()
		err := s.makeBackup(ctx, x)
		s.mu.Lock()
		defer s.mu.Unlock()
		s.backing = false
		if err != nil {
			s.backErr = err.Error()
			log.Printf("error: backup: %v", err)
			return
		}
		log.Print("Backup made")
	}()
	return true
}

// nextBackup is three in the morning on the next due day (Sunday for weekly, the 1st for monthly).
func nextBackup(every string, last time.Time) time.Time {
	d := time.Date(last.Year(), last.Month(), last.Day(), 3, 0, 0, 0, last.Location())
	for !d.After(last) || every == "week" && d.Weekday() != time.Sunday || every == "month" && d.Day() != 1 {
		d = d.AddDate(0, 0, 1)
	}
	return d
}

func (s *Server) backupLoop(ctx context.Context) {
	started := time.Now()
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(5 * time.Minute):
		}
		var d data
		s.store.Read(func(x *data) { d.BackupEvery, d.LastBackup, d.JellyfinKey = x.BackupEvery, x.LastBackup, x.JellyfinKey })
		if d.BackupEvery == "" {
			continue
		}
		last := d.LastBackup.Local()
		if d.LastBackup.IsZero() {
			last = started
		}
		if time.Now().After(nextBackup(d.BackupEvery, last)) {
			s.startBackup(&Session{Agent: "Plundarr Server", DeviceID: "plundarr-server", Token: d.JellyfinKey})
		}
	}
}

func (s *Server) makeBackup(ctx context.Context, x *Session) error {
	if err := os.MkdirAll(backupDir(), 0o700); err != nil {
		return errors.New("the backup folder can't be written to")
	}
	now := time.Now().UTC()
	name := filepath.Join(backupDir(), "plundarr-"+now.Format("2006-01-02-150405")+".zip")
	f, err := os.OpenFile(name+".part", os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return errors.New("the backup folder can't be written to")
	}
	defer os.Remove(name + ".part")
	defer f.Close()
	z := zip.NewWriter(f)
	about := map[string]any{"format": "plundarr-server-backup", "version": 1, "plundarr": version, "made": now}

	var own []byte
	s.store.Read(func(d *data) {
		c := *d
		c.Sessions = nil
		own, _ = json.MarshalIndent(c, "", "  ")
	})
	if err := put(z, "plundarr.json", bytes.NewReader(own)); err != nil {
		return err
	}
	for _, e := range s.engines {
		if e.Addr() == "" {
			continue
		}
		if e.API == "" {
			file, err := s.jellyfinBackup(ctx, x, z)
			if err != nil {
				return err
			}
			about["jellyfinFile"] = file
			continue
		}
		if err := s.arrBackup(ctx, e, z); err != nil {
			return err
		}
	}
	raw, _ := json.Marshal(about)
	if err := put(z, "about.json", bytes.NewReader(raw)); err != nil {
		return err
	}
	if err := z.Close(); err != nil {
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	if err := os.Rename(name+".part", name); err != nil {
		return err
	}
	s.store.Change(func(d *data) { d.LastBackup = now })
	for i, b := range listBackups() {
		if i >= keepBackups {
			os.Remove(filepath.Join(backupDir(), b.Name))
		}
	}
	return nil
}

func put(z *zip.Writer, name string, r io.Reader) error {
	// The parts are zips already.
	w, err := z.CreateHeader(&zip.FileHeader{Name: name, Method: zip.Store, Modified: time.Now()})
	if err != nil {
		return err
	}
	_, err = io.Copy(w, r)
	return err
}

type arrBackupFile struct {
	ID               int
	Name, Path, Type string
	Time             time.Time
}

// arrBackup has a server make its own backup, copies that in, and removes the copy the server kept.
func (s *Server) arrBackup(ctx context.Context, e *Engine, z *zip.Writer) error {
	var before, after []arrBackupFile
	if err := s.arr(ctx, e, "GET", "system/backup", nil, &before); err != nil {
		return err
	}
	old := map[string]bool{}
	for _, b := range before {
		old[b.Path] = true
	}
	var cmd struct{ ID int }
	if err := s.arr(ctx, e, "POST", "command", obj{"name": "Backup"}, &cmd); err != nil {
		return err
	}
	for {
		var st struct{ Status, Message string }
		if err := s.arr(ctx, e, "GET", "command/"+strconv.Itoa(cmd.ID), nil, &st); err != nil {
			return err
		}
		if st.Status == "completed" {
			break
		}
		if st.Status == "failed" || st.Status == "aborted" || st.Status == "cancelled" {
			return fmt.Errorf("%s couldn't make its backup: %s", e.Name, st.Message)
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("%s took too long to make its backup", e.Name)
		case <-time.After(time.Second):
		}
	}
	if err := s.arr(ctx, e, "GET", "system/backup", nil, &after); err != nil {
		return err
	}
	for _, b := range after {
		if old[b.Path] {
			continue
		}
		body, err := s.openArrBackup(ctx, e, b)
		if err != nil {
			return err
		}
		err = put(z, e.ID+".zip", body)
		body.Close()
		if err != nil {
			return err
		}
		s.arr(ctx, e, "DELETE", "system/backup/"+strconv.Itoa(b.ID), nil, nil)
		return nil
	}
	return fmt.Errorf("%s made a backup but doesn't list it", e.Name)
}

func (s *Server) openArrBackup(ctx context.Context, e *Engine, b arrBackupFile) (io.ReadCloser, error) {
	if e.KeyFile != "" {
		file := filepath.Join(filepath.Dir(e.KeyFile), "Backups", filepath.FromSlash(strings.TrimPrefix(path.Clean("/"+b.Path), "/backup/")))
		if f, err := os.Open(file); err == nil {
			return f, nil
		}
	}
	req, err := http.NewRequestWithContext(ctx, "GET", e.Addr()+b.Path, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("X-Api-Key", e.APIKey())
	res, err := s.slow.Do(req)
	if err != nil {
		return nil, fmt.Errorf("%s didn't hand over its backup", e.Name)
	}
	if res.StatusCode != 200 || strings.HasPrefix(res.Header.Get("Content-Type"), "text/html") {
		res.Body.Close()
		return nil, fmt.Errorf("%s didn't hand over its backup. Share its config folder with Plundarr, as in the example compose file", e.Name)
	}
	return res.Body, nil
}

func (s *Server) jellyfinBackup(ctx context.Context, x *Session, z *zip.Writer) (string, error) {
	var made struct{ Path string }
	if err := s.jelly(ctx, x, "POST", "/Backup/Create", obj{"Metadata": false, "Trickplay": false, "Subtitles": false, "Database": true}, &made); err != nil {
		return "", err
	}
	name := path.Base(strings.ReplaceAll(made.Path, "\\", "/"))
	f, err := os.Open(filepath.Join(jellyfinBackups(), name))
	if err != nil {
		log.Print("warning: Jellyfin keeps its own part of the backup, because its backup folder isn't shared with Plundarr")
		return name, nil
	}
	err = put(z, "jellyfin.zip", f)
	f.Close()
	if err == nil {
		os.Remove(filepath.Join(jellyfinBackups(), name)) // stays when the folder is read-only
	}
	return name, err
}

func backupPath(w http.ResponseWriter, r *http.Request) string {
	name := r.PathValue("name")
	if !backupName.MatchString(name) {
		fail(w, http.StatusNotFound, "There is no such backup.")
		return ""
	}
	p := filepath.Join(backupDir(), name)
	if _, err := os.Stat(p); err != nil {
		fail(w, http.StatusNotFound, "That backup is gone.")
		return ""
	}
	return p
}

func (s *Server) backupFile(w http.ResponseWriter, r *http.Request, _ *Session) {
	if p := backupPath(w, r); p != "" {
		w.Header().Set("Content-Type", "application/zip")
		w.Header().Set("Content-Disposition", `attachment; filename="`+filepath.Base(p)+`"`)
		http.ServeFile(w, r, p)
	}
}

func (s *Server) backupDelete(w http.ResponseWriter, r *http.Request, _ *Session) {
	if p := backupPath(w, r); p != "" {
		if os.Remove(p) != nil {
			failErr(w, errors.New("the backup couldn't be deleted"))
			return
		}
		ok(w)
	}
}

func (s *Server) backupRestore(w http.ResponseWriter, r *http.Request, x *Session) {
	if p := backupPath(w, r); p != "" {
		s.restoreAndReply(w, r, x, p)
	}
}

// backupUpload restores from a file someone picked, also during the first-time setup.
func (s *Server) backupUpload(w http.ResponseWriter, r *http.Request, x *Session) {
	f, err := os.CreateTemp(configDir(), "restore-*.zip")
	if err != nil {
		failErr(w, errors.New("there is no room for that file"))
		return
	}
	defer os.Remove(f.Name())
	_, err = io.Copy(f, http.MaxBytesReader(w, r.Body, 8<<30))
	f.Close()
	if err != nil {
		failErr(w, errors.New("the file didn't arrive in one piece"))
		return
	}
	s.restoreAndReply(w, r, x, f.Name())
}

func (s *Server) restoreAndReply(w http.ResponseWriter, r *http.Request, x *Session, file string) {
	notes, err := s.restore(r, x, file)
	if err != nil {
		failErr(w, err)
		return
	}
	log.Print("Backup restored")
	if x.Setup {
		// Jellyfin may be restarting, which also means it has its people back.
		if needed, _ := s.setupState(r.Context()); !needed {
			s.endSetup(w)
		}
	}
	reply(w, 200, map[string]any{"ok": true, "notes": notes})
}

func (s *Server) restore(r *http.Request, x *Session, file string) ([]string, error) {
	ctx, notes := r.Context(), []string{}
	z, err := zip.OpenReader(file)
	if err != nil {
		return nil, errors.New("that isn't a Plundarr Server backup")
	}
	defer z.Close()
	parts := map[string]*zip.File{}
	for _, f := range z.File {
		parts[f.Name] = f
	}
	var about struct{ Format, JellyfinFile string }
	var own data
	if err := unzipJSON(parts["about.json"], &about); err != nil || about.Format != "plundarr-server-backup" {
		return nil, errors.New("that isn't a Plundarr Server backup")
	}
	if err := unzipJSON(parts["plundarr.json"], &own); err != nil {
		return nil, errors.New("that backup is damaged")
	}
	err = s.store.Change(func(d *data) {
		d.Devices, d.Roles, d.Engines, d.BackupEvery = own.Devices, own.Roles, own.Engines, own.BackupEvery
		d.JellyfinKey = own.JellyfinKey
	})
	if err != nil {
		return nil, errors.New("the settings couldn't be saved")
	}
	for _, e := range s.engines {
		e.Set(own.Engines[e.ID])
	}
	for _, e := range s.engines {
		if e.API == "" || parts[e.ID+".zip"] == nil {
			continue
		}
		if e.Addr() == "" {
			notes = append(notes, e.Name+" isn't linked, so its part was left out.")
			continue
		}
		if err := s.wait(ctx, e); err != nil {
			return nil, err
		}
		if err := s.restoreArr(ctx, e, parts[e.ID+".zip"]); err != nil {
			return nil, err
		}
	}
	if note, err := s.restoreJellyfin(r, x, parts["jellyfin.zip"], about.JellyfinFile); err != nil {
		return nil, err
	} else if note != "" {
		notes = append(notes, note)
	}
	return notes, nil
}

func unzipJSON(f *zip.File, v any) error {
	if f == nil {
		return errors.New("missing")
	}
	r, err := f.Open()
	if err != nil {
		return err
	}
	defer r.Close()
	return json.NewDecoder(io.LimitReader(r, 16<<20)).Decode(v)
}

func (s *Server) restoreArr(ctx context.Context, e *Engine, f *zip.File) error {
	in, err := f.Open()
	if err != nil {
		return err
	}
	defer in.Close()
	pr, pw := io.Pipe()
	form := multipart.NewWriter(pw)
	go func() {
		w, err := form.CreateFormFile("restore", e.ID+".zip")
		if err == nil {
			_, err = io.Copy(w, in)
		}
		if err == nil {
			err = form.Close()
		}
		pw.CloseWithError(err)
	}()
	req, err := http.NewRequestWithContext(ctx, "POST", e.Addr()+"/api/"+e.API+"/system/backup/restore/upload", pr)
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", form.FormDataContentType())
	req.Header.Set("X-Api-Key", e.APIKey())
	res, err := s.slow.Do(req)
	if err != nil {
		return fmt.Errorf("%s didn't answer", e.Name)
	}
	raw, _ := io.ReadAll(io.LimitReader(res.Body, 1<<16))
	res.Body.Close()
	if res.StatusCode >= 300 {
		return fmt.Errorf("%s: %s", e.Name, problem(raw, res.StatusCode))
	}
	return s.arr(ctx, e, "POST", "system/restart", obj{}, nil)
}

func (s *Server) restoreJellyfin(r *http.Request, x *Session, f *zip.File, name string) (string, error) {
	jf := s.engine("jellyfin")
	if jf == nil || jf.Addr() == "" || name == "" {
		return "", nil
	}
	ctx := r.Context()
	if err := s.wait(ctx, jf); err != nil {
		return "", err
	}
	name = path.Base(name)
	placed := false
	if f != nil {
		in, err := f.Open()
		if err != nil {
			return "", err
		}
		defer in.Close()
		// A new Jellyfin hasn't made the folder yet.
		if dir := jellyfinBackups(); isDir(filepath.Dir(dir)) {
			_ = makeOwned(filepath.ToSlash(dir))
		}
		if out, err := os.Create(filepath.Join(jellyfinBackups(), name)); err == nil {
			_, err = io.Copy(out, in)
			out.Close()
			if err != nil {
				return "", errors.New("there is no room for Jellyfin's part of the backup")
			}
			placed = true
		}
	}
	if x.Setup {
		var info jellyfinInfo
		if err := s.jelly(ctx, &Session{Agent: "Plundarr Server", DeviceID: "plundarr-setup"}, "GET", "/System/Info/Public", nil, &info); err != nil {
			return "", err
		}
		if info.StartupWizard != nil && *info.StartupWizard {
			// This Jellyfin has people of its own. Only the key from the backup may replace them, which works when it is the same Jellyfin.
			key := ""
			s.store.Read(func(d *data) { key = d.JellyfinKey })
			x = &Session{Agent: "Plundarr Server", DeviceID: "plundarr-server", Token: key}
			if key == "" || s.jelly(ctx, x, "GET", "/System/Info", nil, nil) != nil {
				return "Jellyfin already has an owner, so it was left as it is. Sign in with a Jellyfin administrator.", nil
			}
		} else if !placed {
			return "Jellyfin's part was left out, because Plundarr can't write to Jellyfin's backup folder. Make your account first, then restore this backup again in Settings.", nil
		} else {
			// A new Jellyfin only takes a backup from an administrator. This one is replaced by the people in the backup.
			n, err := s.startJellyfin(r, "restore", newKey(), "", "")
			if err != nil {
				return "", err
			}
			x = n
		}
	}
	err := s.jelly(ctx, x, "POST", "/Backup/Restore", map[string]string{"ArchiveFileName": name}, nil)
	if codeOf(err) == 404 {
		return "Jellyfin's part is inside the backup as jellyfin.zip. Put it in Jellyfin's own backup folder as " + name + ", then restore again.", nil
	}
	return "", err
}
