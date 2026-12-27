package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"strings"
	"sync"
	"time"
)

// TorrentClient is the qBittorrent that Plundarr asks which parts of a download have arrived.
type TorrentClient struct {
	URL      string `json:"url"`
	Username string `json:"username,omitempty"`
	Password string `json:"password,omitempty"`
	Key      string `json:"key,omitempty"` // qBittorrent 5.2 and newer can make one, so no password has to be kept here
}

type qbit struct {
	conf TorrentClient
	http *http.Client
	mu   sync.Mutex // one sign-in at a time
}

type qbTorrent struct {
	Hash         string  `json:"hash"`
	SavePath     string  `json:"save_path"`
	DownloadPath string  `json:"download_path"`
	Progress     float64 `json:"progress"`
	Speed        int64   `json:"dlspeed"`
	Seeds        int     `json:"num_seeds"`
	State        string  `json:"state"`
	Sequential   bool    `json:"seq_dl"`
	FirstLast    bool    `json:"f_l_piece_prio"`
	Name         string  `json:"name"`
	Content      string  `json:"content_path"`
	Category     string  `json:"category"`
	Auto         bool    `json:"auto_tmm"`
	Ratio        float64 `json:"ratio"`
	RatioLimit   float64 `json:"ratio_limit"`
	Shared       float64 `json:"seeding_time"`       // seconds
	TimeLimit    float64 `json:"seeding_time_limit"` // minutes
	Size         float64 `json:"size"`
	Left         float64 `json:"amount_left"`
	ETA          float64 `json:"eta"`      // seconds, 8640000 when nobody knows
	Added        int64   `json:"added_on"` // seconds since 1970
}

type qbFile struct {
	Index    int     `json:"index"`
	Name     string  `json:"name"`
	Size     int64   `json:"size"`
	Progress float64 `json:"progress"`
	Priority int     `json:"priority"`
	Pieces   []int64 `json:"piece_range"`
}

func newQbit(c TorrentClient) *qbit {
	jar, _ := cookiejar.New(nil)
	c.URL = strings.TrimRight(c.URL, "/")
	return &qbit{conf: c, http: &http.Client{Timeout: 15 * time.Second, Jar: jar}}
}

func (q *qbit) login(ctx context.Context) error {
	q.mu.Lock()
	defer q.mu.Unlock()
	form := url.Values{"username": {q.conf.Username}, "password": {q.conf.Password}}
	req, err := http.NewRequestWithContext(ctx, "POST", q.conf.URL+"/api/v2/auth/login", strings.NewReader(form.Encode()))
	if err != nil {
		return errors.New("that address can't be used")
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := q.http.Do(req)
	if err != nil {
		return errors.New("qBittorrent didn't answer")
	}
	defer res.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(res.Body, 200))
	if res.StatusCode >= 300 || strings.HasPrefix(string(raw), "Fails") {
		return errors.New("qBittorrent didn't accept that username and password")
	}
	return nil
}

// call sends a request, signing in first when qBittorrent asks for it.
func (q *qbit) call(ctx context.Context, method, p string, form url.Values, out any) error {
	if method == "GET" {
		if len(form) > 0 {
			p += "?" + form.Encode()
		}
		return q.send(ctx, method, p, "", "", out)
	}
	return q.send(ctx, method, p, form.Encode(), "application/x-www-form-urlencoded", out)
}

func (q *qbit) send(ctx context.Context, method, p, body, kind string, out any) error {
	u := q.conf.URL + "/api/v2/" + p
	for try := 0; ; try++ {
		req, err := http.NewRequestWithContext(ctx, method, u, strings.NewReader(body))
		if err != nil {
			return errors.New("that address can't be used")
		}
		if kind != "" {
			req.Header.Set("Content-Type", kind)
		}
		if q.conf.Key != "" {
			req.Header.Set("Authorization", "Bearer "+q.conf.Key)
		}
		res, err := q.http.Do(req)
		if err != nil {
			return errors.New("qBittorrent didn't answer")
		}
		raw, err := io.ReadAll(io.LimitReader(res.Body, 64<<20))
		res.Body.Close()
		if (res.StatusCode == 403 || res.StatusCode == 401) && try == 0 {
			if q.conf.Key != "" {
				return errors.New("qBittorrent didn't accept that key")
			}
			if err := q.login(ctx); err != nil {
				return err
			}
			continue
		}
		if err != nil || res.StatusCode >= 300 {
			return fmt.Errorf("qBittorrent answered %d", res.StatusCode)
		}
		if out != nil && json.Unmarshal(raw, out) != nil {
			return errors.New("qBittorrent's answer couldn't be read")
		}
		return nil
	}
}

func (q *qbit) torrents(ctx context.Context, hashes ...string) ([]qbTorrent, error) {
	var list []qbTorrent
	if len(hashes) == 0 {
		return nil, nil
	}
	err := q.call(ctx, "GET", "torrents/info", url.Values{"hashes": {strings.ToLower(strings.Join(hashes, "|"))}}, &list)
	return list, err
}

// kind lists the torrents of a category.
func (q *qbit) kind(ctx context.Context, category string) ([]qbTorrent, error) {
	var list []qbTorrent
	err := q.call(ctx, "GET", "torrents/info", url.Values{"category": {category}}, &list)
	return list, err
}

// inOrder asks for the start and end of each file first and the rest in order. Both settings are switches, so they are
// only flipped when they are off.
func (q *qbit) inOrder(ctx context.Context, t qbTorrent) error {
	h := url.Values{"hashes": {t.Hash}}
	if !t.Sequential {
		if err := q.call(ctx, "POST", "torrents/toggleSequentialDownload", h, nil); err != nil {
			return err
		}
	}
	if !t.FirstLast {
		return q.call(ctx, "POST", "torrents/toggleFirstLastPiecePrio", h, nil)
	}
	return nil
}
