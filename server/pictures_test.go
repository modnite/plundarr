package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

type pretendWeb func(*http.Request) (*http.Response, error)

func (f pretendWeb) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestPictureFrom(t *testing.T) {
	raw := json.RawMessage(`{"images":[{"coverType":"poster","remoteUrl":"https://image.tmdb.org/t/p/original/a.jpg"},{"coverType":"fanart","remoteUrl":"https://artworks.thetvdb.com/banners/v4/series/1/backgrounds/b.jpg"},{"coverType":"banner","remoteUrl":"http://10.0.0.1/c.jpg"},{"coverType":"clearlogo","remoteUrl":"https://example.com/d.png"}]}`)
	for _, x := range [][3]string{
		{"poster", "250", "https://image.tmdb.org/t/p/w342/a.jpg"},
		{"poster", "500", "https://image.tmdb.org/t/p/w500/a.jpg"},
		{"poster", "", "https://image.tmdb.org/t/p/original/a.jpg"},
		{"fanart", "360", "https://artworks.thetvdb.com/banners/v4/series/1/backgrounds/b_t.jpg https://artworks.thetvdb.com/banners/v4/series/1/backgrounds/b.jpg"},
		{"banner", "", ""}, {"clearlogo", "", ""}, {"other", "", ""},
	} {
		if got := strings.Join(pictureFrom(raw, x[0], x[1]), " "); got != x[2] {
			t.Errorf("%s %s: %s", x[0], x[1], got)
		}
	}
}

// While Radarr is away, the website's posters come from where Radarr got them.
func TestPicturesWhileAway(t *testing.T) {
	gone := httptest.NewServer(http.NotFoundHandler())
	e := &Engine{ID: "radarr", Name: "Radarr", API: "v3", URL: gone.URL}
	gone.Close()
	s, dir := &Server{}, t.TempDir()
	s.library, s.soons = newLibrary(dir), newSoons(dir)
	s.library.shelf["radarr"] = &shelf{Titles: map[int]json.RawMessage{7: json.RawMessage(`{"id":7,"images":[{"coverType":"poster","remoteUrl":"https://image.tmdb.org/t/p/original/a.jpg"}]}`)}}
	kind, asked := "image/jpeg", ""
	s.pictures = &http.Client{Transport: pretendWeb(func(r *http.Request) (*http.Response, error) {
		asked = r.URL.String()
		if len(r.Header) != 0 {
			t.Error("it passes on", r.Header)
		}
		return &http.Response{StatusCode: 200, Header: http.Header{"Content-Type": {kind}}, Body: io.NopCloser(strings.NewReader("picture"))}, nil
	})}
	web := httptest.NewServer(s.withOwn(e, proxyFor(e)))
	defer web.Close()
	get := func(p string) (int, string) {
		r, err := http.Get(web.URL + p)
		if err != nil {
			t.Fatal(err)
		}
		defer r.Body.Close()
		b, _ := io.ReadAll(r.Body)
		return r.StatusCode, string(b)
	}
	for _, p := range []string{"/radarr/MediaCover/7/poster-250.jpg?h=1", "/radarr/api/v3/mediacover/7/poster-250.jpg"} {
		if c, b := get(p); c != 200 || b != "picture" || asked != "https://image.tmdb.org/t/p/w342/a.jpg" {
			t.Fatal(p, c, b, asked)
		}
	}
	for _, p := range []string{"/radarr/MediaCover/8/poster-250.jpg", "/radarr/MediaCover/7/fanart-360.jpg", "/radarr/MediaCover/../x.jpg"} {
		if c, _ := get(p); c == 200 {
			t.Fatal(p, "got an answer")
		}
	}
	kind = "text/html"
	if c, _ := get("/radarr/MediaCover/7/poster.jpg"); c == 200 {
		t.Fatal("a page passed as a picture")
	}
}
