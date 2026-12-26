package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func TestFilmWhileRadarrIsAway(t *testing.T) {
	const key = "0123456789abcdef-secret"
	var said bytes.Buffer
	log.SetOutput(&said)
	defer log.SetOutput(os.Stderr)
	const film = `{"id":%d,"title":"A: Film","original_title":"Ein Film","original_language":"de","imdb_id":"tt9","overview":"O","release_date":"2020-02-01","runtime":90,"poster_path":"/p.jpg",
		"spoken_languages":[{"iso_639_1":"de","english_name":"German"}],"genres":[{"name":"Drama"}],"production_companies":[{"name":"S"}],"belongs_to_collection":{"id":3,"name":"C"},
		"release_dates":{"results":[{"iso_3166_1":"DE","release_dates":[{"type":1,"release_date":"2020-01-01T00:00:00.000Z"},{"type":2,"release_date":"2020-01-15T00:00:00.000Z"},{"type":3,"release_date":"2020-02-03T00:00:00.000Z"}]},
		{"iso_3166_1":"US","release_dates":[{"type":3,"release_date":"2020-02-02T00:00:00.000Z","certification":"R"},{"type":4,"release_date":"2020-06-01T00:00:00.000Z"},{"type":6,"release_date":"2020-05-01T00:00:00.000Z"}]}]},
		"videos":{"results":[{"key":"yt","site":"YouTube","type":"Trailer"}]},"credits":{"cast":[{"id":1,"name":"Actor","character":"Her","profile_path":"/a.jpg"}],"crew":[{"id":2,"name":"Boss","job":"Director","department":"Directing"}]}}`
	works := true
	tmdb := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		switch {
		case !works || q.Get("api_key") != key:
			w.WriteHeader(401)
			io.WriteString(w, `{"status_message":"Invalid API key"}`)
		case r.URL.Path == "/configuration":
			io.WriteString(w, `{}`)
		case r.URL.Path == "/search/movie" && q.Get("query") == "a film" && q.Get("year") == "2020":
			io.WriteString(w, `{"results":[{"id":55},{"id":404}]}`)
		case r.URL.Path == "/search/movie":
			io.WriteString(w, `{"results":[]}`)
		case r.URL.Path == "/find/tt9" && q.Get("external_source") == "imdb_id":
			io.WriteString(w, `{"movie_results":[{"id":55}]}`)
		case r.URL.Path == "/movie/55", r.URL.Path == "/movie/7":
			var id int
			fmt.Sscanf(r.URL.Path, "/movie/%d", &id)
			fmt.Fprintf(w, film, id)
		default:
			w.WriteHeader(404)
		}
	}))
	defer tmdb.Close()
	away, films, posted := false, `{"id":1,"title":"A: Film","year":2020,"tmdbId":7,"imdbId":"tt9","runtime":90,"inCinemas":"2020-02-02T00:00:00Z","digitalRelease":"2020-05-01T00:00:00Z","images":[{"coverType":"poster","remoteUrl":"https://x/p.jpg"}]}`, []string{}
	radarr := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if away {
			c, _, _ := w.(http.Hijacker).Hijack()
			c.Close()
			return
		}
		w.Header().Set("Content-Type", "application/json")
		switch p := strings.TrimPrefix(r.URL.Path, "/api/v3/"); {
		case p == "movie" && r.Method == "POST":
			b, _ := io.ReadAll(r.Body)
			posted = append(posted, string(b))
			films += `,{"id":2,"title":"A: Film","tmdbId":55}`
			w.WriteHeader(201)
			io.WriteString(w, `{"id":2}`)
		case p == "movie":
			io.WriteString(w, "["+films+"]")
		case p == "movie/lookup" && r.URL.Query().Get("term") == "tmdb:55":
			io.WriteString(w, `[{"title":"A: Film","tmdbId":55,"titleSlug":"55"}]`)
		default:
			io.WriteString(w, `[]`)
		}
	}))
	defer radarr.Close()
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.library, s.soons = newLibrary(dir), newSoons(dir)
	s.library.tmdb = tmdb.URL + "/"
	e := &Engine{ID: "radarr", Name: "Radarr", API: "v3", URL: radarr.URL, Key: "k"}
	s.engines = []*Engine{e}
	c := context.Background()
	h := s.withOwn(e, proxyFor(e))
	ask := func(method, what, body string) (int, string) {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest(method, "/radarr/api/v3/"+what, strings.NewReader(body)))
		return w.Code, w.Body.String()
	}
	save := func(k string) int {
		w := httptest.NewRecorder()
		s.saveTMDb(w, httptest.NewRequest("PUT", "/plundarr/v1/tmdb", strings.NewReader(fmt.Sprintf(`{"key":%q}`, k))), nil)
		return w.Code
	}
	if err := s.copyLibrary(c, e); err != nil {
		t.Fatal(err)
	}
	away = true
	if code, _ := ask("GET", "movie/lookup?term=a+film", ""); code != 502 {
		t.Error("without a key there is nothing to answer with:", code)
	}
	if code := save("wrong"); code != 400 || s.tmdbKey() != "" {
		t.Error("a wrong key is kept:", code)
	}
	if code := save(" " + key + " "); code != 200 || s.tmdbKey() != key {
		t.Fatal("the key isn't kept:", code)
	}
	w := httptest.NewRecorder()
	if s.getTMDb(w, nil, nil); !strings.Contains(w.Body.String(), `"set":true`) || strings.Contains(w.Body.String(), key) {
		t.Error(w.Body)
	}
	code, b := ask("GET", "movie/lookup?term=a+film+2020", "")
	var l []map[string]any
	if json.Unmarshal([]byte(b), &l); code != 200 || len(l) != 1 || l[0]["inCinemas"] != "2020-02-02T00:00:00Z" || l[0]["digitalRelease"] != "2020-05-01T00:00:00Z" || l[0]["physicalRelease"] != nil ||
		l[0]["status"] != "released" || l[0]["certification"] != "R" || l[0]["folder"] != "A Film (2020)" || l[0]["remotePoster"] != "https://image.tmdb.org/t/p/original/p.jpg" {
		t.Fatal(code, b)
	}
	for _, what := range []string{"movie/lookup/tmdb?tmdbId=55", "movie/lookup/imdb?imdbId=tt9"} {
		if code, b := ask("GET", what, ""); code != 200 || !strings.HasPrefix(b, "{") || !strings.Contains(b, `"tmdbId":55`) {
			t.Error(what, code, b)
		}
	}
	if code, b := ask("GET", "credit?movieId=1", ""); code != 200 || !strings.Contains(b, "Actor") || !strings.Contains(b, "Director") {
		t.Error("the people:", code, b)
	}
	l[0]["qualityProfileId"], l[0]["rootFolderPath"], l[0]["addOptions"] = 4, "/films", map[string]any{"searchForMovie": true}
	body, _ := json.Marshal(l[0])
	code, b = ask("POST", "movie", string(body))
	if code != 201 || !strings.Contains(b, `"path":"/films/A Film (2020)"`) || !strings.Contains(b, fmt.Sprint(soonTitle+55)) {
		t.Fatal(code, b)
	}
	if _, b = ask("GET", "movie", ""); strings.Count(b, "A: Film") != 2 {
		t.Error("the film isn't with the others:", b)
	}
	if code, b = ask("GET", fmt.Sprintf("movie/%d", soonTitle+55), ""); code != 200 || !strings.Contains(b, `"qualityProfileId":4`) {
		t.Error(code, b)
	}
	if code, _ = ask("POST", "movie", `{"title":"A: Film","tmdbId":7}`); code != 502 {
		t.Error("a film that is there is added again:", code)
	}
	if len(s.library.of("radarr").Titles) != 1 || len(s.library.of("radarr").items()) != 1 {
		t.Error("what Plundarr searches for has a film that Radarr doesn't have")
	}
	if s.soons = newSoons(dir); s.handOver(c, e) == nil || len(s.soons.of("radarr")) != 1 || len(s.soons.of("sonarr")) != 0 {
		t.Error("the film is gone while Radarr is away")
	}
	away = false
	if err := s.handOver(c, e); err != nil {
		t.Fatal(err)
	}
	if len(posted) != 1 || len(s.soons.of("radarr")) != 0 || !strings.Contains(posted[0], `"titleSlug":"55"`) || !strings.Contains(posted[0], `"searchForMovie":true`) || !strings.Contains(posted[0], `"rootFolderPath":"/films"`) {
		t.Error(posted)
	}
	// TMDB's details against Radarr's.
	s.filmsFacts(c)
	if n, l := s.library.of("radarr").againstTMDb(); n["same"] != 1 || len(l) != 0 {
		t.Error(n, l)
	}
	s.library.of("radarr").Films[7].Digital = nil
	if n, l := s.library.of("radarr").againstTMDb(); n["other"] != 1 || len(l) != 1 || !strings.HasSuffix(l[0], ": digital date") {
		t.Error(n, l)
	}
	// Whatever goes wrong, the key isn't said.
	works, away = false, true
	_, b = ask("GET", "movie/lookup?term=x", "")
	tmdb.Close()
	_, b2 := ask("GET", "movie/lookup?term=x", "")
	if strings.Contains(said.String()+b+b2, key) || !strings.Contains(said.String(), "Nothing else could answer") {
		t.Error("the log:", said.String())
	}
	if code := save(""); code != 200 || s.tmdbKey() != "" {
		t.Error("the key can't be removed")
	}
}

// Against the real servers. Reads all films, and adds one without following it, which is taken away again.
func TestLiveFilm(t *testing.T) {
	if os.Getenv("LIVE_FILM") == "" {
		t.Skip()
	}
	_, s := newArrWorld(t)
	dir := t.TempDir()
	s.engines, s.library, s.soons = EnginesFromEnv(), newLibrary(dir), newSoons(dir)
	e, c := s.engine("radarr"), context.Background()
	if err := s.copyLibrary(c, e); err != nil {
		t.Fatal(err)
	}
	at := time.Now()
	s.filmsFacts(c)
	n, others := s.library.of("radarr").againstTMDb()
	t.Logf("%v in %.0f s", n, time.Since(at).Seconds())
	for _, x := range others {
		t.Log("   ", x)
	}
	at = time.Now()
	l, err := s.lookupFilm(c, os.Getenv("LIVE_FILM"))
	if err != nil || len(l) == 0 {
		t.Fatal(err, l)
	}
	t.Logf("%d found in %.2f s", len(l), time.Since(at).Seconds())
	x := l[0]
	h := s.library.of("radarr")
	var profiles []struct{ ID int }
	var roots []struct{ Path string }
	json.Unmarshal(h.Profiles, &profiles)
	json.Unmarshal(h.Roots, &roots)
	x["qualityProfileId"], x["rootFolderPath"], x["monitored"] = profiles[0].ID, roots[0].Path, false
	x["addOptions"] = map[string]any{"searchForMovie": false}
	body, _ := json.Marshal(x)
	if _, err := s.addSoon(c, e, body); err != nil { // refuses one that is in the library
		t.Fatal(err)
	}
	if err := s.handOver(c, e); err != nil || len(s.soons.of("radarr")) != 0 {
		t.Fatal(err)
	}
	var have []struct {
		ID, TMDbID  int
		Title, Path string
		Monitored   bool
	}
	s.arr(c, e, "GET", "movie", nil, &have)
	for _, y := range have {
		if y.TMDbID == x["tmdbId"] {
			t.Logf("Radarr has it: %+v", y)
			if err := s.arr(c, e, "DELETE", fmt.Sprintf("movie/%d?deleteFiles=false", y.ID), nil, nil); err != nil {
				t.Error("it is still there:", err)
			}
			return
		}
	}
	t.Error("Radarr doesn't have it")
}
