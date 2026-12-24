package main

import (
	"bytes"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"
)

func TestBrief(t *testing.T) {
	film := []byte{0x1A, 0x45, 0xDF, 0xA3, 0x84, 1, 2, 3, 4, 0x18, 0x53, 0x80, 0x67, 0x01, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff}
	film = append(film, 0x15, 0x49, 0xA9, 0x66, 0x40, 0xC8) // 200 bytes of info
	film = append(film, make([]byte, 200)...)
	first := int64(len(film))
	film = append(film, 0x1F, 0x43, 0xB6, 0x75, 0x10, 0xff, 0xff, 0xff)
	film = append(film, make([]byte, 9<<20)...)
	if n := firstCluster(bytes.NewReader(film)); n != first {
		t.Fatalf("the pictures start at %d, got %d", first, n)
	}
	if firstCluster(bytes.NewReader(make([]byte, 5000))) != 0 {
		t.Error("something else has no such place")
	}
	s := &Server{}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /{token}", func(w http.ResponseWriter, r *http.Request) {
		b := bytes.NewReader(film)
		if w = s.briefly(w, r, b); w != nil {
			http.ServeContent(w, r, "", time.Time{}, b)
		}
	})
	h := httptest.NewServer(mux)
	defer h.Close()
	get := func(agent, from string) int64 {
		q, _ := http.NewRequest("GET", h.URL+"/x", nil)
		q.Header.Set("User-Agent", agent)
		q.Header.Set("Range", "bytes="+from+"-")
		res, err := http.DefaultClient.Do(q)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		n, _ := io.Copy(io.Discard, res.Body)
		return n
	}
	all := int64(len(film))
	if n := get("Lavf/61", "0"); n != all {
		t.Errorf("an ordinary read is whole, got %d of %d", n, all)
	}
	s.brief.Store("x", time.Now())
	if n := get("Lavf/61", "0"); n != first+briefRead {
		t.Errorf("Jellyfin's look ends early, got %d", n)
	}
	if n := get("Lavf/61", "9000000"); n != all-9000000 {
		t.Errorf("the end of the file can be read, got %d", n)
	}
	if res, err := http.DefaultClient.Do(func() *http.Request {
		q, _ := http.NewRequest("GET", h.URL+"/x", nil)
		q.Header.Set("User-Agent", "Lavf/61")
		q.Header.Set("Range", "bytes="+strconv.FormatInt(first+briefRead, 10)+"-")
		return q
	}()); err == nil && res.StatusCode < 400 {
		t.Error("a look that ended doesn't go on")
	}
	if n := get("Player", "0"); n != all {
		t.Errorf("a player gets everything, got %d", n)
	}
	s.brief.Store("x", time.Now().Add(-time.Minute))
	if n := get("Lavf/61", "0"); n != all {
		t.Errorf("only for a while, got %d", n)
	}
}
