package main

import (
	"compress/gzip"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
)

func TestSqueeze(t *testing.T) {
	list := `[` + strings.Repeat(`{"title":"A film"},`, 5000) + `{}]`
	h := httptest.NewServer(squeeze(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, kind := list, "application/json; charset=utf-8"
		switch r.URL.Path {
		case "/film":
			kind = "video/x-matroska"
		case "/small":
			body = `{}`
		}
		w.Header().Set("Content-Type", kind)
		w.Header().Set("Content-Length", strconv.Itoa(len(body)))
		io.WriteString(w, body)
	})))
	defer h.Close()
	for _, c := range []struct {
		path, accept string
		squeezed     bool
	}{{"/list", "gzip", true}, {"/list", "identity", false}, {"/film", "gzip", false}, {"/small", "gzip", false}} {
		q, _ := http.NewRequest("GET", h.URL+c.path, nil)
		q.Header.Set("Accept-Encoding", c.accept)
		r, err := http.DefaultClient.Do(q)
		if err != nil {
			t.Fatal(err)
		}
		raw, _ := io.ReadAll(r.Body)
		r.Body.Close()
		if got := r.Header.Get("Content-Encoding") == "gzip"; got != c.squeezed {
			t.Errorf("%s with %s: compressed %v", c.path, c.accept, got)
		}
		if c.squeezed {
			z, err := gzip.NewReader(strings.NewReader(string(raw)))
			if err != nil {
				t.Fatal(err)
			}
			b, err := io.ReadAll(z)
			if err != nil || string(b) != list || len(raw) > len(list)/5 {
				t.Errorf("%s: %d bytes, %v", c.path, len(raw), err)
			}
		} else if c.path != "/small" && string(raw) != list {
			t.Errorf("%s changed", c.path)
		}
	}
}
