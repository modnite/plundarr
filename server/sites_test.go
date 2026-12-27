package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

const jsonSite = `
id: a
name: A
links: [https://a.example/]
caps:
  categorymappings:
    - {id: 201, cat: Movies}
    - {id: 205, cat: TV}
    - {id: 208, cat: TV/HD}
settings:
  - {name: by, type: text}
  - {name: order, type: select, default: seeds, options: {date: Date, _: None, seeds: Seeds}}
  - {name: tags, type: checkbox, default: false}
search:
  paths:
    - path: "{{ if .Keywords }}q.php?q={{ .Keywords }}&cat={{ join .Categories \",\" }}{{ else }}top.json{{ end }}"
      response: {type: json}
  inputs: {o: "{{ .Config.order }}", none: "{{ .Config.by }}"}
  keywordsfilters:
    - {name: re_replace, args: ["([\\p{IsCJKUnifiedIdeographs}\\W]+)", "."]}
    - {name: tolower}
  rows: {selector: "$.films", attribute: files, multiple: true, count: {selector: "$.count"}}
  fields:
    category: {selector: cat}
    title:
      selector: ..name
      filters:
        - {name: re_replace, args: ["(\\w+) \\((\\d+)\\)", "$2 $1"]}
        - {name: append, args: " {{ if eq .Result.category \"201\" }}Film{{ else }}Show{{ end }}"}
    infohash: {selector: hash}
    size: {selector: bytes}
    date: {selector: added}
    seeders: {selector: up}
    leechers: {selector: down}
    imdbid: {selector: imdb}
    description: {selector: gone, optional: true}
`

const pageSite = `
id: b
name: B
links: [https://b.example/]
caps:
  categorymappings:
    - {id: Films, cat: Movies/HD}
settings: []
download:
  selectors:
    - {selector: "a[href^=\"magnet:\"]", attribute: href}
search:
  path: "find/{{ .Keywords }}/"
  rows: {selector: "table > tbody > tr:has(a)"}
  fields:
    title: {selector: a}
    category: {selector: "td:nth-child(2)", case: {"b.film": Films, "*": Other}}
    details: {selector: a, attribute: href}
    download: {selector: a, attribute: href}
    size: {selector: "td:nth-child(3)"}
    date: {selector: "td:nth-child(4)", filters: [{name: dateparse, args: "d MMMM yyyy HH:mm zzz"}]}
    seeders: {text: 7}
`

func TestSites(t *testing.T) {
	var asked []string
	w := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked = append(asked, r.URL.String())
		switch r.URL.Path {
		case "/q.php":
			w.Write([]byte(`{"count":2,"films":[{"name":"Alien {{.Config.by}} (1979)","files":[{"cat":201,"imdb":null,"hash":"` + strings.Repeat("AB", 20) + `","bytes":"1500000000","added":"1700000000","up":5,"down":2},{"cat":999,"hash":"x"}]},{"name":"Other","files":null}]}`))
		case "/find/a+b/":
			w.Write([]byte(`<table><tr><td>head</td></tr><tr><td><a href="/t/1">A &amp; B 1080p</a></td><td><b class="film">x</b></td><td>1.5 GB</td><td>3 March 2024 10:00 +03:00</td></tr></table>`))
		case "/t/1":
			w.Write([]byte(`<a href="/x">no</a><a href="magnet:?xt=urn:btih:1">yes</a>`))
		case "/wall/find/a+b/":
			w.Header().Set("Cf-Mitigated", "challenge")
			w.WriteHeader(403)
		}
	}))
	defer w.Close()
	a, err := newSite([]byte(jsonSite), w.URL, map[string]any{"order": 1.0, "by": ""})
	if err != nil {
		t.Fatal(err)
	}
	l, err := a.ask(context.Background(), url.Values{"q": {"The Alien"}, "season": {"1"}, "ep": {"2"}, "cat": {"5000,2000"}})
	if err != nil || len(l) != 1 {
		t.Fatal(err, l)
	}
	if asked[0] != "/q.php?q=the.alien.s01e02&cat=201%2C205%2C208&o=date" {
		t.Error(asked[0])
	}
	// A blank in the site's own text stays as it is.
	if r := l[0]; r.Title != "Alien {{.Config.by}} (1979) Film" || r.Size != 1500000000 || !strings.HasPrefix(r.Link, "magnet:?xt=urn:btih:abab") || r.Date != time.Unix(1700000000, 0).Format(time.RFC1123Z) {
		t.Errorf("%+v", r)
	}
	if n, _ := l[0].attr("peers"); n != 7 {
		t.Error("peers", n)
	}
	b, err := newSite([]byte(pageSite), w.URL, nil)
	if err != nil {
		t.Fatal(err)
	}
	l, err = b.ask(context.Background(), url.Values{"q": {"a b"}, "cat": {"2000"}})
	if err != nil || len(l) != 1 || l[0].Title != "A & B 1080p" || l[0].Size != 1610612736 || l[0].Comments != w.URL+"/t/1" || l[0].Date != "Sun, 03 Mar 2024 10:00:00 +0300" {
		t.Fatalf("%v %+v", err, l)
	}
	if link, err := b.open(context.Background(), l[0].Link); err != nil || link != "magnet:?xt=urn:btih:1" {
		t.Error(link, err)
	}
	if l, err := b.ask(context.Background(), url.Values{"q": {"a b"}, "cat": {"5000"}}); err != nil || len(l) != 0 {
		t.Error("asked a film site for shows", l, err)
	}
	if b, _ = newSite([]byte(pageSite), w.URL+"/wall", nil); b == nil {
		t.Fatal("no site")
	}
	if _, err := b.ask(context.Background(), url.Values{"q": {"a b"}, "cat": {"2000"}}); err != errCloudflare {
		t.Error("a check for a person wasn't noticed", err)
	}
}

func TestSitesLeftToProwlarr(t *testing.T) {
	for name, more := range map[string][2]string{
		"signing in":     {"settings: []", "settings: []\nlogin: {path: x}"},
		"person check":   {"settings: []", "settings: [{name: info_flaresolverr, type: info_flaresolverr}]"},
		"alphabet":       {"settings: []", "settings: []\nencoding: klingon"},
		"unknown filter": {"name: dateparse", "name: sing"},
		"unknown part":   {"seeders: {text: 7}", "seeders: {txet: 7}"},
		"expression":     {"name: dateparse, args: \"d", "name: regexp, args: \"(?=x)d"},
	} {
		text := strings.Replace(pageSite, more[0], more[1], 1)
		if text == pageSite {
			t.Fatal(name)
		}
		if _, err := newSite([]byte(text), "", nil); err == nil {
			t.Error("took on", name)
		}
	}
}

func TestSiteTexts(t *testing.T) {
	now := time.Date(2026, 5, 10, 12, 0, 0, 0, time.UTC)
	for in, want := range map[string]string{"3 days ago": "2026-05-07 12:00", "1 Year ago": "2025-05-10 12:00", "Yesterday 14:05": "2026-05-09 14:05", "2 hours 30 min ago": "2026-05-10 09:30", "1700000000": "2023-11-14 22:13", "2024-02-03": "2024-02-03 00:00", "2 months ago": "2026-03-11 12:00"} {
		if d, ok := siteDate(in, now); !ok || d.UTC().Format("2006-01-02 15:04") != want {
			t.Error(in, d)
		}
	}
	for in, want := range map[string]int64{"1.5 GB": 1610612736, "1,234.5 KB": 1264128, "700 MiB": 734003200, "1,5 ГБ": 1610612736, "123456": 123456, "1,000": 1000} {
		if n := siteSize(in); n != want {
			t.Error(in, n)
		}
	}
	for _, x := range [][4]string{{`([\p{IsCJKUnifiedIdeographs}\W]+)`, ".", "a 中 b", "a.b"}, {`^[\s&,\.!\?\+\-_\|\/':]+`, "", " -/x", "x"}, {`Season (\d)`, "S0$1E", "Season 4", "S04E"}, {`\w+$`, "x", "da é", "da x"}, {`[^\w]+`, " ", "a'é", "a é"}} {
		r, err := netRegexp(x[0])
		if err != nil {
			t.Fatal(x[0], err)
		}
		if got := r.ReplaceAllString(x[2], netReplacement(x[1])); got != x[3] {
			t.Errorf("%s: %q", x[0], got)
		}
	}
}

func TestSiteAlphabet(t *testing.T) {
	var asked string
	w := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked = r.RequestURI
		w.Write([]byte("<table><tr><td><a href=/1>\xcc\xe8\xf0</a><td><b class=film>x</b><td>1 GB<td>3 March 2024 10:00 +03:00</table>"))
	}))
	defer w.Close()
	s, err := newSite([]byte(strings.Replace(pageSite, "settings: []", "settings: []\nencoding: windows-1251", 1)), w.URL, nil)
	if err != nil {
		t.Fatal(err)
	}
	l, err := s.ask(context.Background(), url.Values{"q": {"Мир"}})
	if err != nil || len(l) != 1 || l[0].Title != "Мир" || asked != "/find/%CC%E8%F0/" {
		t.Error(err, l, asked)
	}
}

func TestReadFeed(t *testing.T) {
	l, err := readFeed([]byte(`<rss xmlns:newznab="x"><channel><item><title>A</title><enclosure url="u" length="5"/><newznab:attr name="size" value="9"/></item></channel></rss>`))
	if err != nil || len(l) != 1 || l[0].Size != 9 {
		t.Error(err, l)
	}
	if _, err := readFeed([]byte(`<error code="500" description="Request limit reached"/>`)); err == nil {
		t.Error("a complaint was taken for an answer")
	}
}
