package main

import (
	"errors"
	"io/fs"
	"log"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
)

// Subtitles that come with a video get its name, with the language and what they are for behind it, the way Radarr and Sonarr
// write it. Those two pass over some, such as "Subs/2_English.srt" next to a single video. Plundarr takes them along.

type subtitle struct {
	from  string
	of    *placing
	tail  string // ".en.forced"
	place int    // among others with the same tail, when there are more
}

var (
	subtitleParts = regexp.MustCompile(`[^\p{L}\p{N}]+`)
	subtitleSpot  = re(`s(\d{1,2})[ ._-]?e(\d{1,3})`)
	subtitleFlags = map[string]string{"forced": "forced", "foreign": "forced", "sdh": "sdh", "cc": "cc", "hi": "hi"}
	// Two letters for a code or a name.
	subtitleLanguages = func() map[string]string {
		short := map[string]string{}
		for c, name := range soundLanguages {
			if len(c) == 2 && (short[name] == "" || c < short[name]) {
				short[name] = c
			}
		}
		m := map[string]string{"brazilian": "pt", "castilian": "es", "latino": "es", "mandarin": "zh", "farsi": "fa", "ind": "id", "id": "id", "indonesian": "id", "may": "ms", "msa": "ms", "ms": "ms", "malay": "ms",
			"hrv": "hr", "hr": "hr", "croatian": "hr", "srp": "sr", "sr": "sr", "serbian": "sr", "slv": "sl", "sl": "sl", "slovenian": "sl", "est": "et", "et": "et", "estonian": "et"}
		for c, name := range soundLanguages {
			m[c], m[strings.ToLower(name)] = short[name], short[name]
		}
		return m
	}()
)

// subtitleTail reads what a subtitle's name says about it. Free text in front only counts when all of it is about the subtitle.
func subtitleTail(rest string, all bool) string {
	parts := strings.FieldsFunc(strings.ToLower(subtitleParts.ReplaceAllString(rest, " ")), func(r rune) bool { return r == ' ' })
	language, flags := "", []string{}
	for i, p := range parts {
		_, number := strconv.Atoi(p)
		l, f := subtitleLanguages[p], subtitleFlags[p]
		if p == "hi" && (language != "" || len(parts) > i+1 && subtitleLanguages[parts[i+1]] != "") {
			l = "" // for people who hear badly, not Hindi
		}
		switch {
		case l != "" && language == "":
			language = l
		case l != "":
		case f != "":
			if !slices.Contains(flags, f) {
				flags = append(flags, f)
			}
		case number == nil:
		case !all: // the words before this are a title
			language, flags = "", flags[:0]
		}
	}
	tail := ""
	if language != "" {
		tail = "." + language
	}
	for _, f := range flags {
		tail += "." + f
	}
	return tail
}

// subtitles finds what belongs to the videos in a download. It is an error when there is something else to take along.
func subtitles(dir, endings string, l []*placing) ([]*subtitle, error) {
	wanted := map[string]bool{}
	for _, x := range strings.Split(endings, ",") {
		if x = strings.ToLower(strings.Trim(x, " .")); x != "" {
			wanted["."+x] = true
		}
	}
	var out []*subtitle
	err := filepath.WalkDir(dir, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() || !wanted[strings.ToLower(path.Ext(p))] {
			return nil
		}
		if !d.Type().IsRegular() {
			return errors.New("it comes with a link")
		}
		if !subtitleFile.MatchString(p) {
			return errors.New("it comes with other files")
		}
		inside := filepath.ToSlash(strings.TrimPrefix(p, dir))
		if sampleFile.MatchString(inside) {
			return nil
		}
		name := strings.TrimSuffix(path.Base(inside), path.Ext(inside))
		var best *placing
		rest, all, long := name, false, -1
		for _, v := range l {
			base := strings.TrimSuffix(path.Base(v.video), path.Ext(v.video))
			after, ok := strings.CutPrefix(strings.ToLower(name), strings.ToLower(base))
			if ok && len(base) > long && (after == "" || !regexp.MustCompile(`^[\p{L}\p{N}]`).MatchString(after)) {
				best, rest, all, long = v, after, true, len(base)
			} else if !ok && long < 0 && slices.Contains(strings.Split(strings.ToLower(inside), "/"), strings.ToLower(base)) {
				best, long = v, 0
			}
		}
		if spot := subtitleSpot.FindAllStringSubmatch(inside, -1); best == nil && len(spot) > 0 && len(l) > 1 {
			for _, v := range l {
				at := subtitleSpot.FindStringSubmatch(path.Base(v.video))
				if last := spot[len(spot)-1]; at != nil && spotNumber(at[1]) == spotNumber(last[1]) && spotNumber(at[2]) == spotNumber(last[2]) {
					best = v
				}
			}
		}
		if best == nil && len(l) == 1 {
			best = l[0]
		}
		if best != nil { // otherwise nobody can tell which video it is for
			out = append(out, &subtitle{from: p, of: best, tail: subtitleTail(rest, all)})
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	type kind struct {
		of        *placing
		tail, ext string
	}
	many := map[kind]int{}
	key := func(x *subtitle) kind { return kind{x.of, x.tail, strings.ToLower(path.Ext(x.from))} }
	for _, x := range out {
		many[key(x)]++
	}
	next := map[kind]int{}
	for _, x := range out {
		if k := key(x); many[k] > 1 {
			next[k]++
			x.place = next[k]
		}
	}
	return out, nil
}

func spotNumber(s string) int {
	n, _ := strconv.Atoi(s)
	return n
}

// bring puts a video's subtitles next to it. The video is there already, so one that can't go along is only a pity.
func bring(l []*subtitle, p *placing, stays bool) {
	for _, x := range l {
		if x.of != p {
			continue
		}
		to := strings.TrimSuffix(p.to, path.Ext(p.to))
		if x.place > 0 {
			to += "." + strconv.Itoa(x.place)
		}
		to += x.tail + strings.ToLower(path.Ext(x.from))
		err := os.Link(x.from, to) // unlike moving it, this never writes over another file
		if err == nil && !stays {
			err = os.Remove(x.from)
		}
		if err != nil {
			log.Printf("error: %s stays behind: %v", path.Base(x.from), errors.Unwrap(err))
		}
	}
}
