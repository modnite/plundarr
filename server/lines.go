package main

import (
	"bytes"
	"compress/gzip"
	"compress/zlib"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// The first time someone turns on subtitles that are inside a film, Jellyfin reads the whole film to get them: minutes for a
// large one, longer than Cloudflare waits. Nearly every mkv says in its index where each line is, so Plundarr reads only those
// places, which takes seconds. What it can't read that way is left to Jellyfin.

type line struct {
	From, To int64 // milliseconds
	Text     string
}

// lineTrack is one track of subtitles. Head is the start of an ASS file, with its styles; empty for plain text.
type lineTrack struct {
	Styled bool `json:",omitempty"`
	Head   string
	Lines  []line
}

var errLines = errors.New("the index doesn't say where these subtitles are")

// subtitleSpots is where the index of a film says the lines of a track are.
type subtitleSpots struct {
	track *lineTrack
	open  func([]byte) ([]byte, error)
	scale float64 // milliseconds for one unit of time
	id    uint64
	head  int64
	at    []spot
}

type spot struct {
	from, long int64 // units of time; long is -1 when the index doesn't say
	group, at  int64 // the group of blocks it is in, and the place inside that
}

// kids is like elements, for what may be missing: it stops at the first thing it can't read.
func kids(f io.ReaderAt, at, n, most int64, each func(id uint64, body []byte)) error {
	if n < 0 || n > most {
		return errLines
	}
	raw := make([]byte, n)
	if _, err := f.ReadAt(raw, at); err != nil {
		return err
	}
	return elements(raw, each)
}

// findLines reads the head and the index of an mkv. The number is the one ffmpeg and Jellyfin give a track. The list says which
// numbers Jellyfin knows as subtitles: when the two don't agree, the file isn't what Jellyfin saw.
func findLines(f io.ReaderAt, size int64, number int, known []int) (*subtitleSpots, error) {
	id, n, at, err := element(f, 0)
	if err != nil || id != 0x1A45DFA3 || n < 0 {
		return nil, errLines
	}
	id, n, start, err := element(f, at+n)
	if err != nil || id != 0x18538067 {
		return nil, errLines
	}
	end := size
	if n >= 0 {
		end = min(end, start+n)
	}
	where := map[uint64]int64{}
	for at := start; at < end; {
		id, n, body, err := element(f, at)
		if err != nil {
			return nil, err
		}
		if id == 0x1F43B675 || n < 0 {
			break
		}
		where[id] = at
		if id == 0x114D9B74 {
			err := kids(f, body, n, mostHeader, func(id uint64, b []byte) {
				var what uint64
				var to int64
				elements(b, func(id uint64, b []byte) {
					switch id {
					case 0x53AB:
						what = bigEndian(b)
					case 0x53AC:
						to = int64(bigEndian(b))
					}
				})
				if _, had := where[what]; !had && what != 0 {
					where[what] = start + to
				}
			})
			if err != nil {
				return nil, err
			}
		}
		at = body + n
	}
	part := func(id uint64, most int64, each func(id uint64, body []byte)) error {
		at, had := where[id]
		if !had {
			return errLines
		}
		got, n, body, err := element(f, at)
		if err != nil || got != id {
			return errLines
		}
		return kids(f, body, n, most, each)
	}
	s := &subtitleSpots{scale: 1}
	if err := part(0x1549A966, mostHeader, func(id uint64, b []byte) {
		if id == 0x2AD7B1 {
			s.scale = float64(bigEndian(b)) / 1e6
		}
	}); err != nil {
		return nil, err
	}
	var uid uint64
	var subs []int
	next := 0
	err = part(0x1654AE6B, mostHeader, func(id uint64, b []byte) {
		if id != 0xAE {
			return
		}
		var kind, no, itsUID uint64
		var codec string
		var private []byte
		open := func(b []byte) ([]byte, error) { return b, nil }
		elements(b, func(id uint64, b []byte) {
			switch id {
			case 0x83:
				kind = bigEndian(b)
			case 0xD7:
				no = bigEndian(b)
			case 0x73C5:
				itsUID = bigEndian(b)
			case 0x86:
				codec = strings.TrimRight(string(b), "\x00")
			case 0x63A2:
				private = b
			case 0x6D80:
				open = unpacker(b)
			}
		})
		if kind != 1 && kind != 2 && kind != 0x11 && kind != 0x21 {
			return
		}
		if kind == 0x11 {
			subs = append(subs, next)
		}
		if next == number && kind == 0x11 {
			switch codec {
			case "S_TEXT/UTF8", "S_TEXT/WEBVTT":
				s.track = &lineTrack{}
			case "S_TEXT/ASS":
				s.track = &lineTrack{Styled: true, Head: string(private)}
			}
			s.id, s.open, uid = no, open, itsUID
		}
		next++
	})
	if err != nil {
		return nil, err
	}
	if s.track == nil || !slices.Equal(subs, known) {
		return nil, errLines
	}
	if err := part(0x1C53BB6B, 128<<20, func(id uint64, b []byte) {
		if id != 0xBB {
			return
		}
		var from int64
		elements(b, func(id uint64, b []byte) {
			if id == 0xB3 {
				from = int64(bigEndian(b))
			}
			if id != 0xB7 {
				return
			}
			var no uint64
			x := spot{from: from, long: -1, group: -1, at: -1}
			elements(b, func(id uint64, b []byte) {
				switch id {
				case 0xF7:
					no = bigEndian(b)
				case 0xF1:
					x.group = start + int64(bigEndian(b))
				case 0xF0:
					x.at = int64(bigEndian(b))
				case 0xB2:
					x.long = int64(bigEndian(b))
				}
			})
			if no == s.id {
				s.at = append(s.at, x)
			}
		})
	}); err != nil {
		return nil, err
	}
	if len(s.at) == 0 || s.at[0].group < 0 {
		return nil, errLines
	}
	id, _, body, err := element(f, s.at[0].group)
	if err != nil || id != 0x1F43B675 {
		return nil, errLines
	}
	s.head = body - s.at[0].group
	// Where the file says how many lines a track has, the index must have them all.
	short := false
	part(0x1254C367, mostHeader, func(id uint64, b []byte) {
		var of, count uint64
		elements(b, func(id uint64, b []byte) {
			var name, value string
			elements(b, func(id uint64, b []byte) {
				switch id {
				case 0x63C5:
					of = bigEndian(b)
				case 0x45A3:
					name = string(b)
				case 0x4487:
					value = string(b)
				}
			})
			if name == "NUMBER_OF_FRAMES" {
				count, _ = strconv.ParseUint(value, 10, 32)
			}
		})
		short = short || of == uid && uid != 0 && count > uint64(len(s.at))
	})
	if short {
		return nil, errLines
	}
	return s, nil
}

// unpacker undoes how a track's lines are packed.
func unpacker(settings []byte) func([]byte) ([]byte, error) {
	no := func([]byte) ([]byte, error) { return nil, errLines }
	how, rounds := no, 0
	elements(settings, func(id uint64, b []byte) {
		if id != 0x6240 {
			return
		}
		rounds++
		scope, kind, algo := uint64(1), uint64(0), uint64(0)
		var front []byte
		elements(b, func(id uint64, b []byte) {
			switch id {
			case 0x5032:
				scope = bigEndian(b)
			case 0x5033:
				kind = bigEndian(b)
			case 0x5034:
				elements(b, func(id uint64, b []byte) {
					switch id {
					case 0x4254:
						algo = bigEndian(b)
					case 0x4255:
						front = b
					}
				})
			}
		})
		if scope != 1 || kind != 0 {
			return
		}
		switch algo {
		case 0:
			how = func(b []byte) ([]byte, error) {
				z, err := zlib.NewReader(bytes.NewReader(b))
				if err != nil {
					return nil, err
				}
				return io.ReadAll(io.LimitReader(z, 4<<20))
			}
		case 3:
			how = func(b []byte) ([]byte, error) { return append(slices.Clone(front), b...), nil }
		}
	})
	if rounds != 1 {
		return no
	}
	return how
}

// read gets the lines between two moments, in milliseconds. An end of 0 is the end of the film.
func (s *subtitleSpots) read(ctx context.Context, f io.ReaderAt, from, to int64) (*lineTrack, error) {
	var want []spot
	for _, x := range s.at {
		at := int64(float64(x.from) * s.scale)
		// Without its length a line may still show at the start.
		if to > 0 && at > to || at < from && (x.long < 0 && at < from-60000 || x.long >= 0 && at+int64(float64(x.long)*s.scale) < from) {
			continue
		}
		want = append(want, x)
	}
	type got struct {
		line
		order int
	}
	all, errs := make([]got, len(want)), make(chan error, 1)
	stop := func(err error) {
		select {
		case errs <- err:
		default:
		}
	}
	// Many at once, so the disk can pick the shortest way along them.
	var wait sync.WaitGroup
	todo := make(chan int)
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	for range 64 {
		wait.Go(func() {
			for i := range todo {
				l, order, err := s.one(f, want[i])
				if err != nil {
					stop(err)
					cancel()
					continue
				}
				all[i] = got{l, order}
			}
		})
	}
feed:
	for i := range want {
		select {
		case todo <- i:
		case <-ctx.Done():
			stop(ctx.Err())
			break feed
		}
	}
	close(todo)
	wait.Wait()
	select {
	case err := <-errs:
		return nil, err
	default:
	}
	slices.SortStableFunc(all, func(a, b got) int {
		if s.track.Styled {
			return a.order - b.order
		}
		return int(a.From - b.From)
	})
	t := &lineTrack{Styled: s.track.Styled, Head: s.track.Head}
	for i, x := range all {
		if x.To < 0 { // no length anywhere: until the next one
			x.To = x.From + 5000
			if i+1 < len(all) && all[i+1].From > x.From {
				x.To = min(x.To, all[i+1].From)
			}
		}
		if x.Text != "" && x.To >= from {
			t.Lines = append(t.Lines, x.line)
		}
	}
	return t, nil
}

func (s *subtitleSpots) one(f io.ReaderAt, x spot) (l line, order int, err error) {
	l, order, err = s.oneAt(f, x, s.head)
	if err == errLines && x.group >= 0 {
		if id, _, body, e := element(f, x.group); e == nil && id == 0x1F43B675 && body-x.group != s.head {
			return s.oneAt(f, x, body-x.group)
		}
	}
	return
}

func (s *subtitleSpots) oneAt(f io.ReaderAt, x spot, head int64) (l line, order int, err error) {
	if x.group < 0 || x.at < 0 {
		return l, 0, errLines
	}
	// The place counts from after the group's head, which is as long in the whole file. Reading it every time would cost
	// the disk a second trip for each line.
	near := make([]byte, 4096)
	got, err := f.ReadAt(near, x.group+head+x.at)
	if err != nil && err != io.EOF {
		return l, 0, err
	}
	near = near[:got]
	id, n, at, err := element(bytes.NewReader(near), 0)
	if err != nil || n < 4 || n > 4<<20 || id != 0xA0 && id != 0xA3 {
		return l, 0, errLines
	}
	raw := make([]byte, n)
	if at+n <= int64(len(near)) {
		copy(raw, near[at:])
	} else if _, err := f.ReadAt(raw, x.group+head+x.at+at); err != nil {
		return l, 0, err
	}
	block := raw
	if id == 0xA0 {
		block = nil
		if err := elements(raw, func(id uint64, b []byte) {
			switch id {
			case 0xA1:
				block = b
			case 0x9B:
				x.long = int64(bigEndian(b))
			}
		}); err != nil {
			return l, 0, err
		}
	}
	no, w := uint64(0), 0
	if len(block) > 0 && block[0] != 0 {
		for w = 1; block[0]&(0x80>>(w-1)) == 0; w++ {
		}
		if len(block) >= w {
			no = bigEndian(block[:w]) &^ (1 << (7 * w))
		}
	}
	if len(block) < w+3 || no != s.id || block[w+2]&0x06 != 0 {
		return l, 0, errLines
	}
	text, err := s.open(block[w+3:])
	if err != nil {
		return l, 0, err
	}
	l.From, l.To = int64(math.Round(float64(x.from)*s.scale)), -1
	if x.long >= 0 {
		l.To = l.From + int64(math.Round(float64(x.long)*s.scale))
	}
	l.Text = strings.TrimSpace(strings.ToValidUTF8(strings.ReplaceAll(strings.ReplaceAll(strings.TrimRight(string(text), "\x00"), "\r\n", "\n"), "\r", "\n"), "\uFFFD"))
	if s.track.Styled {
		first, rest, ok := strings.Cut(l.Text, ",")
		if !ok {
			return l, 0, errLines
		}
		order, _ = strconv.Atoi(strings.TrimSpace(first))
		l.Text = rest
	}
	return l, order, nil
}

// ---- writing

var (
	tagIn    = regexp.MustCompile(`<[^<>]*>`)
	colourIn = regexp.MustCompile(`(?i)^<font[^>]*color\s*=\s*["']?#?([0-9a-z]+)`)
	placeIn  = regexp.MustCompile(`\\an?(\d+)`)
	fancyIn  = regexp.MustCompile(`\\(?:pos|move|org|i?clip|p[1-9]|k|K|t|fr[xyz]?|fa[xy]|fsc[xy])(?:[^a-z]|$)`)
	drawIn   = regexp.MustCompile(`\\(p\d+|i[01]?)(?:[^a-z0-9]|$)`)
	colours  = map[string]string{"ffffff": "white", "ffff00": "yellow", "00ffff": "cyan", "00ff00": "lime", "ff0000": "red", "ff00ff": "magenta", "0000ff": "blue", "000000": "black"}
)

func moment(ms int64, comma string) string {
	ms = max(ms, 0)
	return fmt.Sprintf("%02d:%02d:%02d%s%03d", ms/3600000, ms/60000%60, ms/1000%60, comma, ms%1000)
}

// words is plain text the way WebVTT wants it: italics and colours stay, anything else between brackets or braces goes.
func words(s string) (text string, top bool) {
	parts := strings.Split(s, "{\\")
	for i, p := range parts[1:] {
		if inside, rest, ok := strings.Cut(p, "}"); ok {
			if m := placeIn.FindStringSubmatch("\\" + inside); m != nil {
				top = len(m[1]) == 1 && m[1] >= "7"
			}
			parts[i+1] = rest
		} else {
			parts[i+1] = "{\\" + p
		}
	}
	s = strings.Join(parts, "")
	var b strings.Builder
	var fonts []string
	at := 0
	plain := func(s string) { b.WriteString(strings.ReplaceAll(strings.ReplaceAll(s, "<", "&lt;"), "-->", "->")) }
	for _, m := range tagIn.FindAllStringIndex(s, -1) {
		plain(s[at:m[0]])
		at = m[1]
		tag := s[m[0]:m[1]]
		switch low := strings.ToLower(tag); {
		case low == "<i>" || low == "</i>" || low == "<b>" || low == "</b>" || low == "<u>" || low == "</u>":
			b.WriteString(low)
		case strings.HasPrefix(low, "<font"):
			end := ""
			if m := colourIn.FindStringSubmatch(tag); m != nil {
				c := strings.ToLower(m[1])
				if n := colours[c]; n != "" {
					c = n
				}
				for _, n := range colours {
					if n == c {
						b.WriteString("<c." + c + ">")
						end = "</c>"
					}
				}
			}
			fonts = append(fonts, end)
		case strings.HasPrefix(low, "</font") && len(fonts) > 0:
			b.WriteString(fonts[len(fonts)-1])
			fonts = fonts[:len(fonts)-1]
		case strings.HasPrefix(low, "<c.") || low == "</c>" || strings.HasPrefix(low, "<v") || low == "</v>":
			b.WriteString(tag)
		case !strings.HasPrefix(low, "</") && (len(low) < 3 || low[1] < 'a' || low[1] > 'z' || strings.ContainsAny(low, " \n")):
			plain(tag) // not a tag, but words such as <3
		}
	}
	plain(s[at:])
	return strings.Join(linesIn(b.String()), "\n"), top
}

// linesIn leaves out empty lines, which would end a line of subtitles early.
func linesIn(s string) (out []string) {
	for l := range strings.Lines(s) {
		if l = strings.TrimSpace(l); l != "" {
			out = append(out, l)
		}
	}
	return
}

// plain takes the words out of styled subtitles, for players that can't draw them: no notes between translators, no drawings,
// and one line where a sign was built from many.
func (t *lineTrack) plain() []vttLine {
	type style struct{ italic, top bool }
	styles, form, seen, old := map[string]style{}, []string{}, map[string]bool{}, false
	for l := range strings.Lines(t.Head) {
		l = strings.TrimSpace(l)
		key, rest, _ := strings.Cut(l, ":")
		switch {
		case strings.HasPrefix(l, "["):
			old = old || strings.EqualFold(l, "[V4 Styles]")
		case key == "Format":
			form = strings.Split(strings.ToLower(strings.ReplaceAll(rest, " ", "")), ",")
		case key == "Style":
			f := strings.Split(rest, ",")
			get := func(n string) string {
				if i := slices.Index(form, n); i >= 0 && i < len(f) {
					return strings.TrimSpace(f[i])
				}
				return ""
			}
			a, _ := strconv.Atoi(get("alignment"))
			styles[strings.TrimPrefix(get("name"), "*")] = style{get("italic") != "0" && get("italic") != "", old && a >= 5 && a <= 7 || !old && a >= 7}
		}
	}
	var out []vttLine
	for _, l := range t.Lines {
		f := strings.SplitN(l.Text, ",", 8) // layer, style, name, three margins, effect, words
		if len(f) < 8 {
			continue
		}
		st := styles[strings.TrimPrefix(strings.TrimSpace(f[1]), "*")]
		italic, top, drawing, fancy := st.italic, st.top, false, false
		var b strings.Builder
		say := func(s string) {
			if drawing || s == "" {
				return
			}
			s = strings.NewReplacer("\\h", "\u00A0", "\\N", "\n", "\\n", " ", "&", "&amp;", "<", "&lt;", "-->", "->").Replace(s)
			if italic && strings.TrimSpace(s) != "" {
				s = "<i>" + s + "</i>"
			}
			b.WriteString(s)
		}
		rest := f[7]
		for {
			before, after, ok := strings.Cut(rest, "{")
			in, next, closed := strings.Cut(after, "}")
			if !ok || !closed {
				say(rest)
				break
			}
			say(before)
			rest = next
			fancy = fancy || fancyIn.MatchString(in)
			if m := placeIn.FindStringSubmatch(in); m != nil {
				n, _ := strconv.Atoi(m[1])
				top = strings.HasPrefix(m[0], "\\an") && n >= 7 || !strings.HasPrefix(m[0], "\\an") && n >= 5 && n <= 7
			}
			for _, m := range drawIn.FindAllStringSubmatch(strings.ReplaceAll(in, "\\", " \\"), -1) {
				switch {
				case m[1][0] == 'p':
					drawing = m[1] != "p0"
				case m[1] == "i":
					italic = st.italic
				default:
					italic = m[1] == "i1"
				}
			}
		}
		text := strings.Join(linesIn(b.String()), "\n")
		bare := strings.TrimSpace(tagIn.ReplaceAllString(text, ""))
		id := fmt.Sprint(l.From, l.To, bare)
		if bare == "" || l.To <= l.From || seen[id] || fancy && len([]rune(bare)) < 3 {
			continue
		}
		seen[id] = true
		out = append(out, vttLine{line{l.From, l.To, text}, top})
	}
	slices.SortStableFunc(out, func(a, b vttLine) int { return int(a.From - b.From) })
	return out
}

type vttLine struct {
	line
	top bool
}

// write makes the file a player asked for: "vtt", "srt" or "ass".
func (t *lineTrack) write(kind string, head string, from, to int64, keep bool) string {
	var b strings.Builder
	shift := func(ms int64) int64 {
		if keep {
			return ms
		}
		return max(0, ms-from)
	}
	in := func(l line) bool { return l.To >= from && (to <= 0 || l.From <= to) }
	if kind == "ass" {
		h := strings.TrimRight(strings.ReplaceAll(strings.ReplaceAll(strings.TrimRight(t.Head, "\x00"), "\r\n", "\n"), "\r", "\n"), "\n ")
		b.WriteString(h + "\n")
		if !strings.Contains(strings.ToLower(h), "[events]") {
			b.WriteString("\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n")
		}
		short := func(ms int64) string {
			ms = (ms + 5) / 10
			return fmt.Sprintf("%d:%02d:%02d.%02d", ms/360000, ms/6000%60, ms/100%60, ms%100)
		}
		for _, l := range t.Lines {
			if layer, rest, ok := strings.Cut(l.Text, ","); ok && in(l) {
				b.WriteString("Dialogue: " + layer + "," + short(shift(l.From)) + "," + short(shift(l.To)) + "," + strings.ReplaceAll(rest, "\n", "\\N") + "\n")
			}
		}
		return b.String()
	}
	var lines []vttLine
	if t.Styled {
		lines = t.plain()
	} else {
		for _, l := range t.Lines {
			if text, top := words(l.Text); text != "" {
				lines = append(lines, vttLine{line{l.From, l.To, text}, top})
			}
		}
	}
	comma := "."
	if kind == "srt" {
		comma = ","
	} else {
		b.WriteString("WEBVTT\n" + head + "\n")
	}
	n := 0
	for _, l := range lines {
		if !in(l.line) {
			continue
		}
		n++
		text, place := l.Text, ""
		if kind == "srt" {
			b.WriteString(strconv.Itoa(n) + "\n")
			text = strings.NewReplacer("&lt;", "<", "&amp;", "&").Replace(text)
			if l.top {
				text = `{\an8}` + text
			}
		} else if l.top {
			place = " line:5%"
		}
		b.WriteString(moment(shift(l.From), comma) + " --> " + moment(shift(l.To), comma) + place + "\n" + text + "\n\n")
	}
	return b.String()
}

// ---- serving

type lineReads struct {
	mu   sync.Mutex
	busy map[string]chan struct{}
}

var lineReading = lineReads{busy: map[string]chan struct{}{}}

var subtitlePath = regexp.MustCompile(`^/videos/([0-9a-f-]{32,36})/([0-9a-f-]{32,36})/subtitles/(\d+)/(?:(\d+)/)?stream\.(vtt|srt|ass)$`)

// withLines answers a request for subtitles inside a film from its index, and leaves the rest to Jellyfin.
func (s *Server) withLines(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		m := subtitlePath.FindStringSubmatch(jellyfinPath(strings.TrimPrefix(r.URL.Path, "/jellyfin")))
		if r.Method != http.MethodGet || m == nil {
			next.ServeHTTP(w, r)
			return
		}
		q := func(name string) string {
			for k, v := range r.URL.Query() {
				if strings.EqualFold(k, name) {
					return v[0]
				}
			}
			return ""
		}
		number, _ := strconv.Atoi(m[3])
		ticks := func(v string) int64 { n, _ := strconv.ParseInt(v, 10, 64); return n / 10000 }
		from, to := ticks(m[4]), ticks(q("endPositionTicks"))
		if v := q("startPositionTicks"); v != "" {
			from = ticks(v)
		}
		began := time.Now()
		t, err := s.linesOf(r.Context(), m[1], strings.ReplaceAll(m[2], "-", ""), number, from, to, m[5])
		if err != nil {
			if r.Context().Err() == nil {
				if !errors.Is(err, errLines) {
					log.Printf("Subtitles %d of %s are left to Jellyfin: %v", number, m[2], err)
				}
				next.ServeHTTP(w, r)
			}
			return
		}
		if d := time.Since(began); d > 5*time.Second {
			log.Printf("Reading subtitles %d of %s took %.1f s", number, m[2], d.Seconds())
		}
		head := ""
		if strings.EqualFold(q("addVttTimeMap"), "true") {
			at := q("vttTimestampMapMpegts")
			if _, err := strconv.ParseUint(at, 10, 40); err != nil {
				at = "900000"
			}
			head = "X-TIMESTAMP-MAP=MPEGTS:" + at + ",LOCAL:00:00:00.000\n"
		}
		body := t.write(m[5], head, from, to, strings.EqualFold(q("copyTimestamps"), "true"))
		h := w.Header()
		h.Set("Content-Type", map[string]string{"vtt": "text/vtt", "srt": "application/x-subrip", "ass": "text/x-ssa"}[m[5]]+"; charset=utf-8")
		h.Set("Content-Length", strconv.Itoa(len(body)))
		h.Set("Cache-Control", "private, no-cache")
		if h.Get("Access-Control-Allow-Origin") == "" {
			h.Set("Access-Control-Allow-Origin", "*") // as Jellyfin does, for casting and the Samsung app
		}
		io.WriteString(w, body)
	})
}

func (s *Server) linesOf(ctx context.Context, item, source string, number int, from, to int64, kind string) (*lineTrack, error) {
	x := s.jellyKey()
	if x.Token == "" {
		return nil, errLines
	}
	var got struct {
		Items []struct {
			MediaSources []struct {
				Id, Path     string
				MediaStreams []struct {
					Type, Codec string
					Index       int
					IsExternal  bool
				}
			}
		}
	}
	if err := s.jelly(ctx, x, "GET", "/Items?Fields=Path,MediaSources&Ids="+url.QueryEscape(item), nil, &got); err != nil {
		return nil, err
	}
	file, known := "", []int{}
	for _, i := range got.Items {
		for _, m := range i.MediaSources {
			if m.Id != source {
				continue
			}
			file = m.Path
			for _, t := range m.MediaStreams {
				if t.Type == "Subtitle" && !t.IsExternal {
					known = append(known, t.Index)
				}
				if t.Index == number && kind == "ass" && t.Codec != "ass" {
					return nil, errLines
				}
			}
		}
	}
	if !strings.EqualFold(filepath.Ext(file), ".mkv") || !slices.Contains(known, number) {
		return nil, errLines
	}
	slices.Sort(known)
	f, err := os.Open(file)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	// Small pieces all over the file: without this the system reads megabytes around each.
	syscall.Syscall6(syscall.SYS_FADVISE64, f.Fd(), 0, 0, 1, 0, 0)
	info, err := f.Stat()
	if err != nil {
		return nil, err
	}
	kept := filepath.Join(configDir(), "subtitles", fmt.Sprintf("%s-%d-%x-%x.gz", source, number, info.Size(), info.ModTime().UnixNano()))
	if t := keptLines(kept); t != nil {
		return t, nil
	}
	if from > 0 || to > 0 { // only a part: read just that
		spots, err := findLines(f, info.Size(), number, known)
		if err != nil {
			return nil, err
		}
		return spots.read(ctx, f, from, to)
	}
	// Two who ask at once read it once.
	lineReading.mu.Lock()
	wait, busy := lineReading.busy[kept]
	if !busy {
		wait = make(chan struct{})
		lineReading.busy[kept] = wait
	}
	lineReading.mu.Unlock()
	if busy {
		select {
		case <-wait:
		case <-ctx.Done():
			return nil, ctx.Err()
		}
		if t := keptLines(kept); t != nil {
			return t, nil
		}
	} else {
		defer func() {
			lineReading.mu.Lock()
			delete(lineReading.busy, kept)
			lineReading.mu.Unlock()
			close(wait)
		}()
	}
	spots, err := findLines(f, info.Size(), number, known)
	if err != nil {
		return nil, err
	}
	// Someone who gives up shouldn't make the next one wait again.
	ctx, cancel := context.WithTimeout(context.WithoutCancel(ctx), time.Minute)
	defer cancel()
	t, err := spots.read(ctx, f, 0, 0)
	if err == nil {
		keepLines(kept, t)
	}
	return t, err
}

func keptLines(file string) *lineTrack {
	f, err := os.Open(file)
	if err != nil {
		return nil
	}
	defer f.Close()
	z, err := gzip.NewReader(f)
	t := &lineTrack{}
	if err != nil || json.NewDecoder(z).Decode(t) != nil {
		return nil
	}
	return t
}

const mostKeptLines = 300 << 20

// keepLines saves a track, so the next time is instant, and drops the oldest when they take too much room.
func keepLines(file string, t *lineTrack) {
	dir := filepath.Dir(file)
	os.MkdirAll(dir, 0o700)
	var b bytes.Buffer
	z := gzip.NewWriter(&b)
	if json.NewEncoder(z).Encode(t) != nil || z.Close() != nil {
		return
	}
	if err := os.WriteFile(file+".new", b.Bytes(), 0o600); err != nil {
		log.Print("Subtitles can't be kept: ", err)
		return
	}
	os.Rename(file+".new", file)
	l, _ := os.ReadDir(dir)
	var all []os.FileInfo
	sum := int64(0)
	for _, e := range l {
		if i, err := e.Info(); err == nil {
			all = append(all, i)
			sum += i.Size()
		}
	}
	slices.SortFunc(all, func(a, b os.FileInfo) int { return a.ModTime().Compare(b.ModTime()) })
	for _, i := range all {
		if sum <= mostKeptLines {
			break
		}
		os.Remove(filepath.Join(dir, i.Name()))
		sum -= i.Size()
	}
}
