package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestQbittorrentKey(t *testing.T) {
	logins := 0
	qb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, "/auth/login") {
			logins++
		}
		if r.Header.Get("Authorization") != "Bearer right" {
			w.WriteHeader(403)
			return
		}
		io.WriteString(w, `[{"hash":"a"}]`)
	}))
	defer qb.Close()
	if l, err := newQbit(TorrentClient{URL: qb.URL + "/", Key: "right"}).torrents(t.Context(), "A"); err != nil || len(l) != 1 {
		t.Fatal(l, err)
	}
	if _, err := newQbit(TorrentClient{URL: qb.URL, Key: "wrong"}).torrents(t.Context(), "A"); err == nil || !strings.Contains(err.Error(), "key") {
		t.Fatal(err)
	}
	if logins != 0 {
		t.Fatal("tried a password sign-in with a key")
	}
}
