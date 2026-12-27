package main

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"html"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"text/template"
	"text/template/parse"
	"time"

	"github.com/andybalholm/cascadia"
	"go.yaml.in/yaml/v3"
	xhtml "golang.org/x/net/html"
	"golang.org/x/text/encoding"
	"golang.org/x/text/encoding/charmap"
)

// This runs the site descriptions that Prowlarr and Jackett use ("Cardigann" files): how to search a torrent site and how to
// read its answer. A description that needs something Plundarr can't do, such as signing in, is turned down as a whole.

// word is a text that may be written as a number.
type word string

func (w *word) UnmarshalYAML(n *yaml.Node) error {
	if n.Kind != yaml.ScalarNode {
		return errors.New("a text was expected")
	}
	if n.Tag != "!!null" {
		*w = word(n.Value)
	}
	return nil
}

type siteFilter struct {
	Name string    `yaml:"name"`
	Args yaml.Node `yaml:"args"`
	args []string
}

type siteCase struct{ match, value string }

type siteCases []siteCase // in their order

func (c *siteCases) UnmarshalYAML(n *yaml.Node) error {
	for i := 0; i+1 < len(n.Content); i += 2 {
		*c = append(*c, siteCase{n.Content[i].Value, n.Content[i+1].Value})
	}
	return nil
}

// sitePick says where a value is.
type sitePick struct {
	Selector  string        `yaml:"selector"`
	Attribute string        `yaml:"attribute"`
	Text      *word         `yaml:"text"`
	Optional  bool          `yaml:"optional"`
	Default   word          `yaml:"default"`
	Remove    string        `yaml:"remove"`
	Case      siteCases     `yaml:"case"`
	Filters   []*siteFilter `yaml:"filters"`

	name string
}

type siteFields []*sitePick

func (f *siteFields) UnmarshalYAML(n *yaml.Node) error {
	for i := 0; i+1 < len(n.Content); i += 2 {
		p := &sitePick{name: n.Content[i].Value}
		if err := strict(n.Content[i+1], p); err != nil {
			return err
		}
		*f = append(*f, p)
	}
	return nil
}

// strict reads a part, and refuses what it doesn't know.
func strict(n *yaml.Node, to any) error {
	raw, err := yaml.Marshal(n)
	if err != nil {
		return err
	}
	d := yaml.NewDecoder(bytes.NewReader(raw))
	d.KnownFields(true)
	return d.Decode(to)
}

type siteResponse struct {
	Type      string `yaml:"type"`
	NoResults string `yaml:"noResultsMessage"`
}

type sitePath struct {
	Path     string          `yaml:"path"`
	Method   string          `yaml:"method"`
	Inputs   map[string]word `yaml:"inputs"`
	Inherit  *bool           `yaml:"inheritinputs"`
	Cats     []word          `yaml:"categories"`
	Follow   bool            `yaml:"followredirect"`
	Response siteResponse    `yaml:"response"`
}

type siteSearch struct {
	Path            string            `yaml:"path"`
	Paths           []sitePath        `yaml:"paths"`
	Inputs          map[string]word   `yaml:"inputs"`
	Headers         map[string][]word `yaml:"headers"`
	KeywordsFilters []*siteFilter     `yaml:"keywordsfilters"`
	AllowEmpty      bool              `yaml:"allowEmptyInputs"`
	Rows            struct {
		Selector   string        `yaml:"selector"`
		Remove     string        `yaml:"remove"`
		After      int           `yaml:"after"`
		Attribute  string        `yaml:"attribute"`
		Multiple   bool          `yaml:"multiple"`
		NoneIfGone bool          `yaml:"missingAttributeEqualsNoResults"`
		Filters    []*siteFilter `yaml:"filters"`
		Count      *sitePick     `yaml:"count"`
	} `yaml:"rows"`
	Fields siteFields `yaml:"fields"`
}

type siteFile struct {
	ID       string    `yaml:"id"`
	Name     string    `yaml:"name"`
	Encoding string    `yaml:"encoding"`
	Links    []string  `yaml:"links"`
	Login    yaml.Node `yaml:"login"`
	Caps     struct {
		Mappings []struct {
			ID      word   `yaml:"id"`
			Cat     string `yaml:"cat"`
			Default bool   `yaml:"default"`
		} `yaml:"categorymappings"`
		Categories map[string]string `yaml:"categories"`
	} `yaml:"caps"`
	Settings []struct {
		Name    string          `yaml:"name"`
		Type    string          `yaml:"type"`
		Default word            `yaml:"default"`
		Options map[string]word `yaml:"options"`
	} `yaml:"settings"`
	Search   yaml.Node `yaml:"search"`
	Download yaml.Node `yaml:"download"`
}

type siteDownload struct {
	Selectors []*sitePick `yaml:"selectors"`
}

// site is a description with someone's settings.
type site struct {
	name   string
	base   string
	config map[string]string
	cats   []siteCat
	usual  []string // asked for when nobody says what
	search siteSearch
	link   siteDownload
	abc    *charmap.Charmap // nil for UTF-8
}

type siteCat struct {
	id  string
	cat int
}

// siteCats are the numbers that indexers use for kinds of releases. Only films and shows matter here.
var siteCats = map[string]int{"Movies": 2000, "Movies/Foreign": 2010, "Movies/Other": 2020, "Movies/SD": 2030, "Movies/HD": 2040, "Movies/UHD": 2045, "Movies/BluRay": 2050,
	"Movies/3D": 2060, "Movies/DVD": 2070, "Movies/WEB-DL": 2080, "Movies/x265": 2090, "TV": 5000, "TV/WEB-DL": 5010, "TV/Foreign": 5020, "TV/SD": 5030, "TV/HD": 5040,
	"TV/UHD": 5045, "TV/Other": 5050, "TV/Sport": 5060, "TV/Anime": 5070, "TV/Documentary": 5080, "TV/x265": 5090, "Other": 8000, "Other/Misc": 8010, "Other/Hashed": 8020}

var errCloudflare = errors.New("the site wants to check for a person")

func newSite(raw []byte, base string, set map[string]any) (*site, error) {
	var d siteFile
	if err := yaml.Unmarshal(raw, &d); err != nil {
		return nil, err
	}
	switch {
	case d.Login.Kind != 0:
		return nil, errors.New("it needs signing in")
	case d.Encoding != "" && !strings.EqualFold(d.Encoding, "utf-8") && siteAlphabet(d.Encoding) == nil:
		return nil, errors.New("it has another alphabet: " + d.Encoding)
	case len(d.Links) == 0 && base == "":
		return nil, errors.New("it has no address")
	}
	s := &site{name: d.Name, base: strings.TrimRight(cmp.Or(base, append(d.Links, "")[0]), "/") + "/", config: map[string]string{}, abc: siteAlphabet(d.Encoding)}
	s.config["sitelink"] = s.base
	for _, x := range d.Settings {
		if x.Name == "info_flaresolverr" {
			return nil, errCloudflare
		}
		v, given := set[x.Name]
		switch x.Type {
		case "info", "info_cookie", "info_flaresolverr", "info_useragent", "info_category_8000":
		case "checkbox":
			if b, ok := v.(bool); ok && b || !given && x.Default == "true" {
				s.config[x.Name] = "True"
			}
		case "select": // kept as a place in the sorted list
			keys := make([]string, 0, len(x.Options))
			for k := range x.Options {
				keys = append(keys, k)
			}
			slices.SortFunc(keys, func(a, b string) int {
				return cmp.Or(cmp.Compare(netOrder(a), netOrder(b)), cmp.Compare(b, a))
			})
			s.config[x.Name] = string(x.Default)
			if n, ok := v.(float64); ok && int(n) >= 0 && int(n) < len(keys) {
				s.config[x.Name] = keys[int(n)]
			} else if t, ok := v.(string); ok && t != "" {
				s.config[x.Name] = t
			}
		default:
			s.config[x.Name] = string(x.Default)
			if t, ok := v.(string); ok {
				s.config[x.Name] = t
			}
		}
	}
	for _, m := range d.Caps.Mappings {
		s.cats = append(s.cats, siteCat{string(m.ID), siteCats[m.Cat]})
		if m.Default {
			s.usual = append(s.usual, string(m.ID))
		}
	}
	for id, cat := range d.Caps.Categories {
		s.cats = append(s.cats, siteCat{id, siteCats[cat]})
	}
	if err := strict(&d.Search, &s.search); err != nil {
		return nil, fmt.Errorf("its search can't be done here: %w", err)
	}
	if d.Download.Kind != 0 {
		if err := strict(&d.Download, &s.link); err != nil {
			return nil, fmt.Errorf("its downloads can't be done here: %w", err)
		}
	}
	if s.search.Path != "" {
		s.search.Paths = append(s.search.Paths, sitePath{Path: s.search.Path})
	}
	if len(s.search.Paths) == 0 {
		return nil, errors.New("it has no search")
	}
	return s, s.check()
}

// check tries everything out that could turn out to be impossible halfway.
func (s *site) check() error {
	picks := slices.Concat([]*sitePick(s.search.Fields), s.link.Selectors)
	if c := s.search.Rows.Count; c != nil {
		picks = append(picks, c)
	}
	list := s.search.KeywordsFilters
	for _, p := range picks {
		list = append(list, p.Filters...)
	}
	for _, f := range s.search.Rows.Filters {
		if f.Name != "andmatch" { // Radarr and Sonarr judge the names anyway
			return errors.New("rows can't be filtered by " + f.Name)
		}
	}
	for _, f := range list {
		if err := f.ready(); err != nil {
			return err
		}
	}
	for _, p := range s.search.Paths {
		if m := strings.ToLower(p.Method); m != "" && m != "get" && m != "post" {
			return errors.New("unknown method " + m)
		}
		if t := p.Response.Type; t != "" && t != "json" && t != "xml" && t != "html" {
			return errors.New("unknown answer " + t)
		}
	}
	return nil
}

func (f *siteFilter) ready() error {
	if f.Args.Kind == yaml.SequenceNode {
		for _, a := range f.Args.Content {
			f.args = append(f.args, a.Value)
		}
	} else if f.Args.Kind == yaml.ScalarNode {
		f.args = []string{f.Args.Value}
	}
	need, ok := map[string]int{"querystring": 1, "dateparse": 1, "timeparse": 1, "regexp": 1, "re_replace": 2, "split": 2, "replace": 2, "trim": 0, "prepend": 1, "append": 1,
		"tolower": 0, "toupper": 0, "urldecode": 0, "urlencode": 0, "htmldecode": 0, "htmlencode": 0, "timeago": 0, "reltime": 0, "fuzzytime": 0, "validfilename": 0}[f.Name]
	if !ok || len(f.args) < need {
		return errors.New("unknown filter " + f.Name)
	}
	if f.Name == "regexp" || f.Name == "re_replace" {
		_, err := netRegexp(f.args[0])
		return err
	}
	return nil
}

// ---- texts with blanks

var siteFuncs = template.FuncMap{
	"join": func(l []string, by string) string { return strings.Join(l, by) },
	"re_replace": func(s, re, to string) (string, error) {
		r, err := netRegexp(re)
		if err != nil {
			return "", err
		}
		return r.ReplaceAllString(s, netReplacement(to)), nil
	},
	"esc": func(v any) string { return "" }, // see fill
}

// siteAlphabet knows the older ways of writing letters as one byte.
func siteAlphabet(name string) *charmap.Charmap {
	plain := func(s string) string {
		return strings.NewReplacer("-", "", " ", "", "_", "").Replace(strings.ToLower(s))
	}
	for _, e := range charmap.All {
		if c, ok := e.(*charmap.Charmap); ok && plain(c.String()) == plain(name) {
			return c
		}
	}
	return nil
}

func siteBytes(abc *charmap.Charmap, s string) string {
	if abc == nil {
		return s
	}
	out, err := encoding.ReplaceUnsupported(abc.NewEncoder()).String(s)
	if err != nil {
		return s
	}
	return out
}

type siteVars map[string]any

// fill writes the values in a text. Escaped is for addresses.
func (v siteVars) fill(text string, escaped bool) (string, error) {
	if !strings.Contains(text, "{{") {
		return text, nil
	}
	abc, _ := v["abc"].(*charmap.Charmap)
	t, err := template.New("").Option("missingkey=zero").Funcs(siteFuncs).Funcs(template.FuncMap{"esc": func(v any) string {
		if v == nil {
			return ""
		}
		return url.QueryEscape(siteBytes(abc, fmt.Sprint(v)))
	}}).Parse(text)
	if err != nil {
		return "", err
	}
	if escaped {
		escapeAll(t.Root)
	}
	var b strings.Builder
	if err := t.Execute(&b, map[string]any(v)); err != nil {
		return "", err
	}
	return strings.ReplaceAll(b.String(), "<no value>", ""), nil
}

func escapeAll(n parse.Node) {
	switch n := n.(type) {
	case *parse.ListNode:
		if n != nil {
			for _, x := range n.Nodes {
				escapeAll(x)
			}
		}
	case *parse.ActionNode:
		n.Pipe.Cmds = append(n.Pipe.Cmds, &parse.CommandNode{NodeType: parse.NodeCommand, Args: []parse.Node{parse.NewIdentifier("esc").SetPos(n.Pos)}})
	case *parse.IfNode:
		escapeAll(n.List)
		escapeAll(n.ElseList)
	case *parse.RangeNode:
		escapeAll(n.List)
		escapeAll(n.ElseList)
	case *parse.WithNode:
		escapeAll(n.List)
		escapeAll(n.ElseList)
	}
}

// ---- searching

// ask searches the site the way an indexer is asked: q, season, ep and cat.
func (s *site) ask(ctx context.Context, q url.Values) ([]feedItem, error) {
	words := q.Get("q")
	if n, err := strconv.Atoi(q.Get("season")); err == nil {
		words += fmt.Sprintf(" S%02d", n)
		if e, err := strconv.Atoi(q.Get("ep")); err == nil {
			words += fmt.Sprintf("E%02d", e)
		}
	}
	var want []int
	for _, c := range strings.Split(q.Get("cat"), ",") {
		if n, err := strconv.Atoi(c); err == nil {
			want = append(want, n)
		}
	}
	fits := func(cat int) bool {
		return len(want) == 0 || slices.ContainsFunc(want, func(w int) bool { return w == cat || w%1000 == 0 && cat/1000 == w/1000 })
	}
	cats := []string{}
	for _, c := range s.cats {
		if len(want) > 0 && c.cat != 0 && fits(c.cat) && !slices.Contains(cats, c.id) {
			cats = append(cats, c.id)
		}
	}
	if len(cats) == 0 {
		if len(want) > 0 && len(s.cats) > 0 {
			return nil, nil // it has nothing of this kind
		}
		cats = s.usual
	}
	config := map[string]string{}
	for k, v := range s.config {
		config[k] = v
	}
	v := siteVars{"Config": config, "Categories": cats, "True": "True", "False": "", "Today": map[string]int{"Year": time.Now().Year()},
		"Query": map[string]string{"Q": words, "Keywords": words, "Season": q.Get("season"), "Ep": q.Get("ep"), "Series": q.Get("q")}, "Result": map[string]string{}}
	words, err := v.filter(strings.TrimSpace(words), s.search.KeywordsFilters)
	if err != nil {
		return nil, err
	}
	v["Keywords"] = strings.TrimSpace(words)
	var out []feedItem
	for _, p := range s.search.Paths {
		if len(p.Cats) > 0 && !slices.ContainsFunc(p.Cats, func(c word) bool { return slices.Contains(cats, string(c)) }) {
			continue
		}
		l, err := s.askPath(ctx, &p, v, cats)
		if err != nil {
			return nil, err
		}
		for _, r := range l {
			if len(r.cats) == 0 || slices.ContainsFunc(r.cats, fits) {
				for _, c := range r.cats {
					r.Attrs = append(r.Attrs, feedAttr{"category", strconv.Itoa(c)})
				}
				out = append(out, r.feedItem)
			}
		}
	}
	return out, nil
}

type siteRow struct {
	feedItem
	cats []int
}

func (s *site) askPath(ctx context.Context, p *sitePath, v siteVars, cats []string) ([]siteRow, error) {
	v["abc"] = s.abc
	where, err := v.fill(p.Path, true)
	if err != nil {
		return nil, err
	}
	base, err := url.Parse(s.base)
	if err != nil {
		return nil, err
	}
	u, err := base.Parse(strings.ReplaceAll(where, " ", "+"))
	if err != nil {
		return nil, errors.New("its address isn't right")
	}
	form := url.Values{}
	add := func(l map[string]word) error {
		for k, t := range l {
			if k == "$raw" {
				raw, err := v.fill(string(t), true)
				if err != nil {
					return err
				}
				more, _ := url.ParseQuery(strings.Trim(raw, "&"))
				for a, b := range more {
					form[a] = append(form[a], b...)
				}
				continue
			}
			x, err := v.fill(string(t), false)
			if err != nil {
				return err
			}
			if x != "" || s.search.AllowEmpty {
				form.Set(k, siteBytes(s.abc, x))
			}
		}
		return nil
	}
	if p.Inherit == nil || *p.Inherit {
		if err := add(s.search.Inputs); err != nil {
			return nil, err
		}
	}
	if err := add(p.Inputs); err != nil {
		return nil, err
	}
	post := strings.EqualFold(p.Method, "post")
	if !post && len(form) > 0 {
		if u.RawQuery != "" {
			u.RawQuery += "&"
		}
		u.RawQuery += form.Encode()
	}
	head := map[string]string{}
	for k, l := range s.search.Headers {
		if len(l) > 0 {
			if head[k], err = v.fill(string(l[0]), false); err != nil {
				return nil, err
			}
		}
	}
	raw, at, err := siteGet(ctx, u, post, form, head)
	if err != nil {
		return nil, err
	}
	raw = s.letters(raw)
	if p.Response.NoResults != "" && strings.Contains(string(raw), p.Response.NoResults) {
		return nil, nil
	}
	var rows []siteElement
	switch p.Response.Type {
	case "json":
		rows, err = s.jsonRows(raw, v)
	default:
		rows, err = s.pageRows(raw, p.Response.Type == "xml", v)
	}
	if err != nil {
		return nil, err
	}
	out := make([]siteRow, 0, len(rows))
	for _, r := range rows {
		if x := s.read(r, v, at); x != nil {
			out = append(out, *x)
		}
	}
	return out, nil
}

func (s *site) letters(raw []byte) []byte {
	if s.abc != nil {
		if out, err := s.abc.NewDecoder().Bytes(raw); err == nil {
			return out
		}
	}
	return raw
}

// siteGet fetches a page. A site that first wants to check for a person is left to Prowlarr.
func siteGet(ctx context.Context, u *url.URL, post bool, form url.Values, head map[string]string) ([]byte, *url.URL, error) {
	method, body := "GET", io.Reader(nil)
	if post {
		method, body = "POST", strings.NewReader(form.Encode())
	}
	r, err := http.NewRequestWithContext(ctx, method, u.String(), body)
	if err != nil {
		return nil, nil, errors.New("its address isn't right")
	}
	r.Header.Set("User-Agent", "Plundarr/"+version)
	if post {
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	for k, v := range head {
		r.Header.Set(k, v)
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		return nil, nil, errSilent
	}
	defer res.Body.Close()
	if res.Header.Get("Cf-Mitigated") == "challenge" {
		return nil, nil, errCloudflare
	}
	if res.StatusCode != 200 {
		return nil, nil, fmt.Errorf("answer %d", res.StatusCode)
	}
	raw, err := io.ReadAll(io.LimitReader(res.Body, 32<<20))
	if err != nil {
		return nil, nil, errors.New("half an answer")
	}
	return raw, res.Request.URL, nil
}

// ---- reading

// siteElement is one result, on a page or in JSON.
type siteElement interface {
	pick(p *sitePick, selector string) (string, bool)
}

// siteNeeds are the fields a result is nothing without.
var siteNeeds = []string{"title", "details", "comments", "download", "magnet", "infohash", "size", "date", "seeders", "leechers", "category"}

func (s *site) read(r siteElement, v siteVars, at *url.URL) *siteRow {
	got := map[string]string{}
	mine := siteVars{}
	for k, x := range v {
		mine[k] = x
	}
	mine["Result"] = got
	out := siteRow{}
	var link, magnet, hash, details string
	var seeds, leeches *int
	for _, f := range s.search.Fields {
		name, _, _ := strings.Cut(f.name, "|")
		t, ok, err := mine.value(r, f)
		if _, data := r.(*jsonElement); err == nil && !ok && data && !slices.Contains(siteNeeds, name) {
			got[name] = "" // such as the IMDb number of a film that has none yet
			continue
		}
		if err != nil || !ok && !f.Optional {
			return nil // an advert or a heading
		}
		if t = strings.TrimSpace(t); t == "" && f.Optional {
			if t, _ = mine.fill(string(f.Default), false); t == "" {
				continue
			}
		}
		got[name] = t
		count := func() *int {
			n, err := strconv.Atoi(regexp.MustCompile(`[^0-9]`).ReplaceAllString(t, ""))
			if err != nil {
				n = 0
			}
			return &n
		}
		whole := func() string {
			if x, err := at.Parse(t); err == nil && t != "" {
				return x.String()
			}
			return ""
		}
		switch name {
		case "title":
			out.Title = t
		case "details", "comments":
			details = cmp.Or(whole(), details)
		case "download":
			if strings.HasPrefix(t, "magnet:") {
				magnet = t
			} else {
				link = whole()
			}
		case "magnet":
			magnet = t
		case "infohash":
			hash = strings.ToLower(t)
		case "size":
			out.Size = siteSize(t)
		case "date":
			if d, ok := siteDate(t, time.Now()); ok {
				out.Date = d.Format(time.RFC1123Z)
			}
		case "seeders":
			seeds = count()
		case "leechers":
			leeches = count()
		case "category":
			for _, c := range s.cats {
				if strings.EqualFold(c.id, t) {
					out.cats = append(out.cats, c.cat)
				}
			}
		}
	}
	if magnet == "" && len(hash) == 40 && link == "" {
		magnet = siteMagnet(hash, out.Title)
	}
	out.Link, out.Comments = cmp.Or(link, magnet), details
	out.GUID = cmp.Or(details, out.Link)
	if out.Title == "" || out.Link == "" {
		return nil
	}
	if seeds != nil {
		out.Attrs = append(out.Attrs, feedAttr{"seeders", strconv.Itoa(*seeds)})
		if leeches != nil {
			out.Attrs = append(out.Attrs, feedAttr{"peers", strconv.Itoa(*seeds + *leeches)})
		}
	}
	return &out
}

// value gives what a field says, and whether it is there.
func (v siteVars) value(r siteElement, p *sitePick) (string, bool, error) {
	if p.Text != nil {
		t, err := v.fill(string(*p.Text), false)
		if err != nil {
			return "", false, err
		}
		t, err = v.filter(t, p.Filters)
		return t, true, err
	}
	sel, err := v.fill(p.Selector, false)
	if err != nil {
		return "", false, err
	}
	t, ok := r.pick(p, sel)
	if !ok {
		return "", false, nil
	}
	if p.Case != nil { // from the description, not from the site
		if t, err = v.fill(t, false); err != nil {
			return "", false, err
		}
	}
	t, err = v.filter(strings.TrimSpace(t), p.Filters)
	return t, true, err
}

// link finds the download on a page of its own.
func (s *site) open(ctx context.Context, page string) (string, error) {
	if len(s.link.Selectors) == 0 || strings.HasPrefix(page, "magnet:") {
		return page, nil
	}
	u, err := url.Parse(page)
	if err != nil {
		return "", err
	}
	raw, at, err := siteGet(ctx, u, false, nil, nil)
	if err != nil {
		return "", err
	}
	doc, err := xhtml.Parse(bytes.NewReader(s.letters(raw)))
	if err != nil {
		return "", err
	}
	v := siteVars{"Config": s.config, "Result": map[string]string{}}
	for _, p := range s.link.Selectors {
		if t, ok, err := v.value(pageElement{doc}, p); err == nil && ok && t != "" {
			if x, err := at.Parse(t); err == nil {
				return x.String(), nil
			}
		}
	}
	return "", errors.New("there is no download on its page")
}

type pageElement struct{ n *xhtml.Node }

func pageText(n *xhtml.Node) string {
	if n.Type == xhtml.TextNode {
		return n.Data
	}
	var b strings.Builder
	for c := n.FirstChild; c != nil; c = c.NextSibling {
		b.WriteString(pageText(c))
	}
	return b.String()
}

func (e pageElement) pick(p *sitePick, selector string) (string, bool) {
	n := e.n
	if selector != "" && selector != ":root" {
		q, err := cascadia.ParseGroup(selector)
		if err != nil {
			return "", false
		}
		if !q.Match(n) {
			if n = cascadia.Query(n, q); n == nil {
				return "", false
			}
		}
	}
	for _, c := range p.Case {
		if q, err := cascadia.ParseGroup(c.match); err == nil && (q.Match(n) || cascadia.Query(n, q) != nil) {
			return c.value, true
		}
	}
	if p.Case != nil {
		return "", false
	}
	if p.Attribute != "" {
		for _, a := range n.Attr {
			if strings.EqualFold(a.Key, p.Attribute) {
				return a.Val, true
			}
		}
		return "", false
	}
	if p.Remove != "" {
		if q, err := cascadia.ParseGroup(p.Remove); err == nil {
			for _, x := range cascadia.QueryAll(n, q) {
				if x.Parent != nil {
					x.Parent.RemoveChild(x)
				}
			}
		}
	}
	return pageText(n), true
}

func (s *site) pageRows(raw []byte, isXML bool, v siteVars) ([]siteElement, error) {
	doc, err := xhtml.Parse(bytes.NewReader(raw))
	if isXML {
		doc, err = xmlPage(raw)
	}
	if err != nil {
		return nil, errors.New("its answer can't be read")
	}
	sel, err := v.fill(s.search.Rows.Selector, false)
	if err != nil {
		return nil, err
	}
	q, err := cascadia.ParseGroup(sel)
	if err != nil {
		return nil, fmt.Errorf("its rows can't be found: %w", err)
	}
	l := cascadia.QueryAll(doc, q)
	out := make([]siteElement, 0, len(l))
	for n := 0; n < len(l); n += 1 + s.search.Rows.After {
		for _, more := range l[n+1 : min(len(l), n+1+s.search.Rows.After)] { // the rest of the same result
			for c := more.FirstChild; c != nil; c = more.FirstChild {
				more.RemoveChild(c)
				l[n].AppendChild(c)
			}
		}
		out = append(out, pageElement{l[n]})
	}
	return out, nil
}

// xmlPage makes a page of XML, so that the same selectors work.
func xmlPage(raw []byte) (*xhtml.Node, error) {
	d := xml.NewDecoder(bytes.NewReader(raw))
	top := &xhtml.Node{Type: xhtml.DocumentNode}
	at := top
	for {
		t, err := d.Token()
		if err == io.EOF {
			return top, nil
		} else if err != nil {
			return nil, err
		}
		switch t := t.(type) {
		case xml.StartElement:
			n := &xhtml.Node{Type: xhtml.ElementNode, Data: strings.ToLower(t.Name.Local)}
			for _, a := range t.Attr {
				n.Attr = append(n.Attr, xhtml.Attribute{Key: strings.ToLower(a.Name.Local), Val: a.Value})
			}
			at.AppendChild(n)
			at = n
		case xml.EndElement:
			at = at.Parent
		case xml.CharData:
			at.AppendChild(&xhtml.Node{Type: xhtml.TextNode, Data: string(t)})
		}
	}
}

type jsonElement struct {
	v  any
	up *jsonElement
}

var jsonStep = regexp.MustCompile(`^[\w\-]+$|^\[\d+\]$`)

// find follows a path such as data.movies, $[0].id or ..title, where the last is something of the result around this one.
func (e *jsonElement) find(p string) (any, error) {
	at := e
	if rest, ok := strings.CutPrefix(p, ".."); ok {
		if at.up == nil {
			return nil, nil
		}
		at, p = at.up, rest
	}
	p = strings.TrimPrefix(strings.TrimPrefix(p, "$"), ".")
	v := at.v
	for _, step := range strings.Split(strings.ReplaceAll(p, "[", ".["), ".") {
		if step == "" {
			continue
		}
		if !jsonStep.MatchString(step) {
			return nil, errors.New("Plundarr can't follow " + p)
		}
		if step[0] == '[' {
			l, _ := v.([]any)
			n, _ := strconv.Atoi(step[1 : len(step)-1])
			if n >= len(l) {
				return nil, nil
			}
			v = l[n]
			continue
		}
		m, _ := v.(map[string]any)
		v = m[step]
	}
	return v, nil
}

func (e *jsonElement) pick(p *sitePick, selector string) (string, bool) {
	v, err := e.find(selector)
	if err != nil || v == nil {
		return "", false
	}
	t := ""
	switch v := v.(type) {
	case string:
		t = v
	case bool:
		t = map[bool]string{true: "True", false: "False"}[v]
	case []any:
		l := []string{}
		for _, x := range v {
			l = append(l, fmt.Sprint(x))
		}
		t = strings.Join(l, ",")
	default:
		t = fmt.Sprint(v)
	}
	for _, c := range p.Case {
		if c.match == t || c.match == "*" {
			return c.value, true
		}
	}
	return t, p.Case == nil
}

func (s *site) jsonRows(raw []byte, v siteVars) ([]siteElement, error) {
	d := json.NewDecoder(bytes.NewReader(raw))
	d.UseNumber()
	top := &jsonElement{}
	if err := d.Decode(&top.v); err != nil {
		return nil, errors.New("its answer can't be read")
	}
	rows := s.search.Rows
	if rows.Count != nil {
		if t, ok, err := v.value(top, rows.Count); err != nil || !ok || t == "0" || t == "" {
			return nil, err
		}
	}
	sel, err := v.fill(rows.Selector, false)
	if err != nil {
		return nil, err
	}
	x, err := top.find(sel)
	if err != nil {
		return nil, err
	}
	l, ok := x.([]any)
	if !ok {
		return nil, nil
	}
	var out []siteElement
	for _, one := range l {
		e := &jsonElement{v: one, up: top}
		if rows.Attribute == "" {
			out = append(out, e)
			continue
		}
		in, err := e.find(rows.Attribute)
		if err != nil {
			return nil, err
		}
		if many, ok := in.([]any); ok && rows.Multiple {
			for _, y := range many {
				out = append(out, &jsonElement{y, e})
			}
		} else if in != nil {
			out = append(out, &jsonElement{in, e})
		}
	}
	return out, nil
}

// ---- filters

func (v siteVars) filter(t string, l []*siteFilter) (string, error) {
	for _, f := range l {
		args := make([]string, len(f.args))
		for n, a := range f.args {
			args[n] = a
			if n > 0 || f.Name != "re_replace" && f.Name != "regexp" {
				x, err := v.fill(a, false)
				if err != nil {
					return "", err
				}
				args[n] = x
			}
		}
		switch f.Name {
		case "querystring":
			if u, err := url.Parse(t); err == nil {
				t = u.Query().Get(args[0])
			} else {
				t = ""
			}
		case "dateparse", "timeparse":
			if d, err := time.Parse(netLayout(args[0]), t); err == nil {
				if d.Year() == 0 {
					d = d.AddDate(time.Now().Year(), 0, 0)
				}
				t = d.Format(time.RFC1123Z)
			}
		case "timeago", "reltime", "fuzzytime":
			if d, ok := siteDate(t, time.Now()); ok {
				t = d.Format(time.RFC1123Z)
			}
		case "regexp":
			r, err := netRegexp(args[0])
			if err != nil {
				return "", err
			}
			m := r.FindStringSubmatch(t)
			t = ""
			if len(m) > 1 {
				t = m[1]
			}
		case "re_replace":
			r, err := netRegexp(args[0])
			if err != nil {
				return "", err
			}
			t = r.ReplaceAllString(t, netReplacement(args[1]))
		case "split":
			parts := strings.Split(t, args[0])
			n, err := strconv.Atoi(args[1])
			if n < 0 {
				n += len(parts)
			}
			if err != nil || args[0] == "" || n < 0 || n >= len(parts) {
				return "", errors.New("nothing to split")
			}
			t = parts[n]
		case "replace":
			t = strings.ReplaceAll(t, args[0], args[1])
		case "trim":
			t = strings.Trim(t, strings.Join(args, "")+map[bool]string{true: " \t\r\n"}[len(args) == 0])
		case "prepend":
			t = args[0] + t
		case "append":
			t += args[0]
		case "tolower":
			t = strings.ToLower(t)
		case "toupper":
			t = strings.ToUpper(t)
		case "urldecode":
			if x, err := url.QueryUnescape(t); err == nil {
				t = x
			}
		case "urlencode":
			t = url.QueryEscape(t)
		case "htmldecode":
			t = html.UnescapeString(t)
		case "htmlencode":
			t = html.EscapeString(t)
		case "validfilename":
			t = regexp.MustCompile(`[<>:"/\\|?*\x00-\x1f]`).ReplaceAllString(t, "_")
		}
	}
	return t, nil
}

var siteAmount = regexp.MustCompile(`(?i)([\d.,]+)\s*([kmgtкмгт]?)`)

// siteSize reads "1.4 GB", "1,234.5 MiB" and plain bytes.
func siteSize(t string) int64 {
	m := siteAmount.FindStringSubmatch(strings.ReplaceAll(t, "\u00a0", " "))
	if m == nil {
		return 0
	}
	n := m[1]
	if strings.Contains(n, ".") || strings.Count(n, ",") > 1 || len(n)-strings.LastIndex(n, ",") == 4 {
		n = strings.ReplaceAll(n, ",", "")
	}
	f, err := strconv.ParseFloat(strings.ReplaceAll(n, ",", "."), 64)
	if err != nil {
		return 0
	}
	switch strings.ToLower(m[2]) {
	case "k", "к":
		f *= 1 << 10
	case "m", "м":
		f *= 1 << 20
	case "g", "г":
		f *= 1 << 30
	case "t", "т":
		f *= 1 << 40
	}
	return int64(f)
}

var siteAgo = regexp.MustCompile(`(?i)([\d.]+|an?)\s*(sec|min|hour|hr|day|week|wk|month|mo|year|yr|[smhdwy]\b)`)

// siteDate reads the many ways sites write a time: a number of seconds, "3 days ago", "Yesterday 14:05", or a date.
func siteDate(t string, now time.Time) (time.Time, bool) {
	t = strings.TrimSpace(t)
	if n, err := strconv.ParseInt(t, 10, 64); err == nil && n > 1e8 {
		if n > 1e11 {
			n /= 1000
		}
		return time.Unix(n, 0), true
	}
	low := strings.ToLower(t)
	for name, back := range map[string]int{"today": 0, "yesterday": -1, "yday": -1} {
		if rest, ok := strings.CutPrefix(low, name); ok {
			d := time.Date(now.Year(), now.Month(), now.Day()+back, 0, 0, 0, 0, now.Location())
			rest = strings.TrimSpace(strings.Replace(strings.Trim(rest, " ,-"), "at ", "", 1))
			for _, f := range []string{"15:04", "15:04:05", "3:04 pm", "3:04pm"} {
				if c, err := time.Parse(f, rest); err == nil {
					d = d.Add(time.Duration(c.Hour())*time.Hour + time.Duration(c.Minute())*time.Minute)
				}
			}
			return d, true
		}
	}
	if strings.Contains(low, "now") {
		return now, true
	}
	for _, f := range []string{time.RFC1123Z, time.RFC1123, time.RFC3339, "2006-01-02 15:04:05 -0700", "2006-01-02 15:04:05", "2006-01-02 15:04", "2006-01-02", "2 Jan 2006 15:04", "2 Jan 2006", "Jan 2 2006",
		"Jan 2, 2006", "January 2, 2006", "2 January 2006", "02/01/2006 15:04", "02/01/2006", "2006/01/02", "02-01-2006", "02.01.2006", "Mon, 2 Jan 2006 15:04:05 -0700"} {
		if d, err := time.Parse(f, t); err == nil {
			return d, true
		}
	}
	d, any := now, false
	for _, m := range siteAgo.FindAllStringSubmatch(low, -1) {
		n, err := strconv.ParseFloat(m[1], 64)
		if err != nil {
			n = 1
		}
		size := time.Second
		switch unit := m[2]; {
		case strings.HasPrefix(unit, "mo"):
			size = 30 * 24 * time.Hour
		case unit[0] == 'm':
			size = time.Minute
		case unit[0] == 'h':
			size = time.Hour
		case unit[0] == 'd':
			size = 24 * time.Hour
		case unit[0] == 'w':
			size = 7 * 24 * time.Hour
		case unit[0] == 'y':
			size = 365 * 24 * time.Hour
		}
		d, any = d.Add(-time.Duration(n*float64(size))), true
	}
	return d, any
}

// siteMagnet makes a link from only the torrent's fingerprint. The trackers are open ones that anyone can use.
func siteMagnet(hash, name string) string {
	l := "magnet:?xt=urn:btih:" + hash + "&dn=" + url.QueryEscape(name)
	for _, t := range []string{"udp://tracker.opentrackr.org:1337/announce", "udp://open.stealth.si:80/announce", "udp://tracker.torrent.eu.org:451/announce", "udp://exodus.desync.com:6969/announce",
		"udp://open.demonii.com:1337/announce", "udp://tracker.openbittorrent.com:6969/announce"} {
		l += "&tr=" + url.QueryEscape(t)
	}
	return l
}

// ---- the ways of .NET, for which the descriptions are written

var netPieces = strings.NewReplacer(`\\`, `\\`, `\p{IsCJKUnifiedIdeographs}`, `\p{Han}`, `\p{IsCyrillic}`, `\p{Cyrillic}`, `\P{IsCyrillic}`, `\P{Cyrillic}`, `\/`, `/`, `\'`, `'`, `\"`, `"`, `\!`, `!`, `\&`, `&`,
	`\,`, `,`, `\:`, `:`, `\;`, `;`, `\=`, `=`, `\<`, `<`, `\>`, `>`, `\@`, `@`, `\%`, `%`, `\#`, `#`, `\_`, `_`, `\~`, `~`, "\\`", "`", `\ `, ` `)

const netLetter = `\p{L}\p{Mn}\p{Nd}\p{Pc}`

// netRegexp reads an expression as .NET does, where \w is a letter in any alphabet.
func netRegexp(s string) (*regexp.Regexp, error) {
	s = netPieces.Replace(s)
	var b strings.Builder
	for n := 0; n < len(s); n++ {
		switch {
		case s[n] == '\\' && n+1 < len(s):
			n++
			switch s[n] {
			case 'w':
				b.WriteString("[" + netLetter + "]")
			case 'W':
				b.WriteString("[^" + netLetter + "]")
			default:
				b.WriteString(s[n-1 : n+1])
			}
		case s[n] == '[':
			end := n + 1
			if end < len(s) && s[end] == '^' {
				end++
			}
			if end < len(s) && s[end] == ']' {
				end++
			}
			for end < len(s) && s[end] != ']' {
				if s[end] == '\\' {
					end++
				}
				end++
			}
			if end >= len(s) {
				return nil, errors.New("unfinished expression")
			}
			b.WriteString(netClass(s[n+1 : end]))
			n = end
		default:
			b.WriteByte(s[n])
		}
	}
	return regexp.Compile(b.String())
}

// netClass writes what is between [ and ]. "No letter" can't be part of it in Go, so that becomes a choice of its own.
func netClass(in string) string {
	in, not := strings.CutPrefix(in, "^")
	var b strings.Builder
	other := false
	for n := 0; n < len(in); n++ {
		if in[n] == '\\' && n+1 < len(in) {
			n++
			switch in[n] {
			case 'w':
				b.WriteString(netLetter)
			case 'W':
				other = true
			default:
				b.WriteString(in[n-1 : n+1])
			}
			continue
		}
		if in[n] == '[' {
			b.WriteByte('\\')
		}
		b.WriteByte(in[n])
	}
	switch rest := b.String(); {
	case not && other:
		return `[\x{10FFFF}[:^ascii:]` // not possible: makes the expression, and with it the description, fail
	case not:
		return "[^" + rest + "]"
	case other && rest == "":
		return "[^" + netLetter + "]"
	case other:
		return "(?:[" + rest + "]|[^" + netLetter + "])"
	default:
		return "[" + rest + "]"
	}
}

// netOrder makes texts sort as they do in .NET: signs, then numbers, then letters.
func netOrder(s string) string {
	return strings.Map(func(c rune) rune {
		if c < 128 && !(c >= '0' && c <= '9' || c >= 'a' && c <= 'z') {
			return c % 32
		}
		return c
	}, strings.ToLower(s))
}

var netGroup = regexp.MustCompile(`\$(\d+)`)

func netReplacement(s string) string { return netGroup.ReplaceAllString(s, `$${${1}}`) }

var netTokens = regexp.MustCompile(`d+|M+|y+|H+|h+|m+|s+|t+|z+|K|'[^']*'|\\.`)

// netLayout turns "ddd, dd MMM yyyy HH:mm:ss zzz" into Go's way of writing it.
func netLayout(s string) string {
	return netTokens.ReplaceAllStringFunc(s, func(t string) string {
		if t[0] == '\'' || t[0] == '\\' {
			return strings.Trim(t, `'\`)
		}
		if g, ok := map[string]string{"d": "2", "dd": "02", "ddd": "Mon", "dddd": "Monday", "M": "1", "MM": "01", "MMM": "Jan", "MMMM": "January", "yy": "06", "yyyy": "2006",
			"H": "15", "HH": "15", "h": "3", "hh": "03", "m": "4", "mm": "04", "s": "5", "ss": "05", "t": "PM", "tt": "PM", "z": "-07", "zz": "-07", "zzz": "-07:00", "K": "Z07:00"}[t]; ok {
			return g
		}
		return t
	})
}
