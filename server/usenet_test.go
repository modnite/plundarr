package main

import (
	"bufio"
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/pbkdf2"
	"crypto/sha256"
	"encoding/binary"
	"fmt"
	"hash/crc32"
	"io"
	"math/rand"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// fakeNews is a Usenet server that holds whatever is posted to it.
type fakeNews struct {
	articles map[string]string
	server   newsServer
}

func newFakeNews(t *testing.T) *fakeNews {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	host, port, _ := net.SplitHostPort(l.Addr().String())
	f := &fakeNews{articles: map[string]string{}, server: newsServer{Host: host, Port: port, User: "u", Pass: "p#1"}}
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go f.talk(c)
		}
	}()
	return f
}

func (f *fakeNews) talk(c net.Conn) {
	defer c.Close()
	r := bufio.NewReader(c)
	fmt.Fprint(c, "200 hello\r\n")
	in := false
	for {
		l, err := r.ReadString('\n')
		if err != nil {
			return
		}
		l = strings.TrimSpace(l)
		verb, id, _ := strings.Cut(l, " ")
		switch {
		case l == "AUTHINFO USER u":
			fmt.Fprint(c, "381 more\r\n")
		case l == "AUTHINFO PASS p#1":
			in = true
			fmt.Fprint(c, "281 ok\r\n")
		case !in:
			fmt.Fprint(c, "480 no\r\n")
		case f.articles[id] == "":
			fmt.Fprint(c, "430 none\r\n")
		case verb == "STAT":
			fmt.Fprint(c, "223 0 here\r\n")
		default:
			fmt.Fprint(c, "222 0 here\r\n"+f.articles[id]+".\r\n")
		}
	}
}

func (f *fakeNews) post(name string, data []byte, part int) nzbFile {
	out := nzbFile{Subject: `x "` + name + `" yEnc`}
	for at, n := 0, 1; at < len(data); at, n = at+part, n+1 {
		b := data[at:min(at+part, len(data))]
		var e bytes.Buffer
		fmt.Fprintf(&e, "=ybegin part=%d line=128 size=%d name=%s\r\n=ypart begin=%d end=%d\r\n", n, len(data), name, at+1, at+len(b))
		var line []byte
		flush := func() {
			if len(line) > 0 && line[0] == '.' {
				e.WriteByte('.')
			}
			e.Write(line)
			e.WriteString("\r\n")
			line = line[:0]
		}
		for _, c := range b {
			if c += 42; c == 0 || c == '\n' || c == '\r' || c == '=' {
				line = append(line, '=', c+64)
			} else {
				line = append(line, c)
			}
			if len(line) >= 128 {
				flush()
			}
		}
		flush()
		fmt.Fprintf(&e, "=yend size=%d part=%d pcrc32=%08x\r\n", len(b), n, crc32.ChecksumIEEE(b))
		id := fmt.Sprintf("%s.%d@test", name, n)
		f.articles["<"+id+">"] = e.String()
		out.Segments = append(out.Segments, nzbSegment{Number: n, ID: id})
	}
	return out
}

func vint(n uint64) []byte { return binary.AppendUvarint(nil, n) }

func join(b ...[]byte) []byte { return bytes.Join(b, nil) }

func block5(h, data []byte) []byte {
	return join([]byte{0, 0, 0, 0}, vint(uint64(len(h))), h, data)
}

// rar5 makes volumes with a stored file, the way WinRAR does.
func rar5(data []byte, size, per int, extra []byte) (out [][]byte) {
	for i := 0; i*per < len(data); i++ {
		b := data[i*per : min((i+1)*per, len(data))]
		flags := uint64(2)
		if extra != nil {
			flags |= 1
		}
		if i > 0 {
			flags |= 8
		}
		if (i+1)*per < len(data) {
			flags |= 16
		}
		h := join(vint(2), vint(flags))
		if extra != nil {
			h = join(h, vint(uint64(len(extra))))
		}
		h = join(h, vint(uint64(len(b))), vint(4), vint(uint64(size)), vint(0), []byte{1, 2, 3, 4}, vint(0), vint(1), vint(8), []byte("film.mkv"), extra)
		out = append(out, join(rar5Mark, block5(join(vint(1), vint(0), vint(3), vint(uint64(i))), nil), block5(h, b), block5([]byte{5, 0, 0}, nil)))
	}
	return
}

func rar4(data []byte, per int) (out [][]byte) {
	for i := 0; i*per < len(data); i++ {
		b := data[i*per : min((i+1)*per, len(data))]
		flags := uint16(0x8000)
		if i > 0 {
			flags |= 1
		}
		if (i+1)*per < len(data) {
			flags |= 2
		}
		h := binary.LittleEndian.AppendUint16([]byte{0, 0, 0x74}, flags)
		h = binary.LittleEndian.AppendUint16(h, 32+8)
		h = binary.LittleEndian.AppendUint32(h, uint32(len(b)))
		h = binary.LittleEndian.AppendUint32(h, uint32(len(data)))
		h = append(h, 0, 0, 0, 0, 0, 0, 0, 0, 0, 29, 0x30, 8, 0, 0, 0, 0, 0)
		out = append(out, join(rar4Mark, []byte{0, 0, 0x73, 0, 0, 13, 0, 0, 0, 0, 0, 0, 0}, h, []byte("film.mkv"), b, []byte{0, 0, 0x7b, 0, 0, 7, 0}))
	}
	return
}

func TestUsenetStream(t *testing.T) {
	film := make([]byte, 300_001)
	rand.New(rand.NewSource(1)).Read(film)
	copy(film, "\x1a\x45\xdf\xa3")
	salt, iv := bytes.Repeat([]byte{7}, 16), bytes.Repeat([]byte{9}, 16)
	key, _ := pbkdf2.Key(sha256.New, "secret", salt, 1<<5, 32)
	locked := append(bytes.Clone(film), make([]byte, align16(int64(len(film)))-int64(len(film)))...)
	c, _ := aes.NewCipher(key)
	cipher.NewCBCEncrypter(c, iv).CryptBlocks(locked, locked)
	record := join(vint(1), vint(0), vint(0), []byte{5}, salt, iv)

	for name, set := range map[string]struct {
		files    [][]byte
		names    string
		password string
		bad      string
	}{
		"plain":           {files: [][]byte{film}, names: "film%d.mkv"},
		"rar5, no names":  {files: rar5(film, len(film), 70_000, nil), names: "abc%dxyz"},
		"rar5, password":  {files: rar5(locked, len(film), 70_001, join(vint(uint64(len(record))), record)), names: "abc%dxyz", password: "secret"},
		"rar5, no key":    {files: rar5(locked, len(film), 70_001, join(vint(uint64(len(record))), record)), names: "abc%dxyz", bad: errLocked.Error()},
		"rar5, named":     {files: rar5(locked, len(film), 70_001, join(vint(uint64(len(record))), record)), names: "x.part%d.rar", password: "secret"},
		"rar4":            {files: rar4(film, 70_000), names: "film.part%d.rar"},
		"rar4, lost part": {files: append(rar4(film, 70_000)[:2], rar4(film, 70_000)[3:]...), names: "film.part%d.rar", bad: errArchive.Error()},
	} {
		t.Run(name, func(t *testing.T) {
			f, doc := newFakeNews(t), &nzbDoc{}
			for i := range set.files { // out of order, like many posts
				n := (i + 2) % len(set.files)
				doc.Files = append(doc.Files, f.post(fmt.Sprintf(set.names, n+1), set.files[n], 9_000))
			}
			doc.Meta = append(doc.Meta, struct {
				Type  string `xml:"type,attr"`
				Value string `xml:",chardata"`
			}{"password", set.password})
			videos, err := openNews(newNewsPool([]newsServer{f.server}, 4), doc)
			if set.bad != "" {
				if err == nil || err.Error() != set.bad {
					t.Fatalf("got %v, want %s", err, set.bad)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			if err := videos[0].whole(); err != nil {
				t.Fatal(err)
			}
			for _, at := range [][2]int{{0, len(film) - 1}, {1, 17}, {69_990, 140_020}, {299_990, 300_000}} {
				r := httptest.NewRequest("GET", "/", nil)
				r.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", at[0], at[1]))
				w := httptest.NewRecorder()
				videos[0].serve(w, r)
				got, _ := io.ReadAll(w.Body)
				if w.Code != http.StatusPartialContent || !bytes.Equal(got, film[at[0]:at[1]+1]) {
					t.Fatalf("range %v: %d, %d bytes", at, w.Code, len(got))
				}
			}
		})
	}
}

func TestUsenetShortcut(t *testing.T) {
	film := make([]byte, 700_123)
	rand.New(rand.NewSource(3)).Read(film)
	copy(film, "\x1a\x45\xdf\xa3")
	for _, c := range []struct {
		volume int
		odd    bool
	}{{70_000, false}, {70_000, true}, {4_500, false}} { // the last has more than 128 volumes
		f, doc, odd := newFakeNews(t), &nzbDoc{}, c.odd
		set := rar5(film, len(film), c.volume, nil)
		if odd { // one volume starts differently, so the sizes don't tell where everything is
			set[4] = join(set[4][:len(rar5Mark)], block5([]byte{3, 0, 9, 9, 9}, nil), set[4][len(rar5Mark):])
		}
		for i := range set {
			doc.Files = append(doc.Files, f.post(fmt.Sprintf("x.part%03d.rar", i+1), set[i], 9_000))
		}
		p := newNewsPool([]newsServer{f.server}, 4)
		videos, err := openNews(p, doc)
		if err != nil {
			t.Fatal(err)
		}
		got := make([]byte, len(film))
		if _, err := videos[0].ReadAt(got, 0); err != nil || !bytes.Equal(got, film) {
			t.Fatal(c, len(set), err)
		}
		if quick := videos[0].exact != nil; quick == odd {
			t.Fatal(c, "read with the quick layout:", quick)
		}
	}
}

func TestUsenetGone(t *testing.T) {
	f := newFakeNews(t)
	film := bytes.Repeat([]byte("\x1a\x45\xdf\xa3"), 50_000)
	doc := &nzbDoc{Files: []nzbFile{f.post("film.mkv", film, 9_000)}}
	for i, s := range doc.Files[0].Segments {
		if i > 0 {
			delete(f.articles, "<"+s.ID+">")
		}
	}
	videos, err := openNews(newNewsPool([]newsServer{f.server}, 4), doc)
	if err != nil {
		t.Fatal(err)
	}
	if videos[0].whole() == nil {
		t.Fatal("a release that was taken down looks complete")
	}
}

func TestUsenetSavedCopy(t *testing.T) {
	f := newFakeNews(t)
	film := make([]byte, 200_000)
	rand.New(rand.NewSource(2)).Read(film)
	copy(film, "\x1a\x45\xdf\xa3")
	videos, err := openNews(newNewsPool([]newsServer{f.server}, 4), &nzbDoc{Files: []nzbFile{f.post("film.mkv", film, 9_000)}})
	if err != nil {
		t.Fatal(err)
	}
	other, same := filepath.Join(t.TempDir(), "a.mkv"), filepath.Join(t.TempDir(), "b.mkv")
	os.WriteFile(other, append(bytes.Clone(film[:199_999]), film[199_999]+1), 0o644)
	os.WriteFile(same, film, 0o644)
	done := make(chan struct{})
	close(done)
	u := &usenet{jobs: map[string]*newsJob{"film": {name: "film", videos: videos, done: done}}}
	if u.saved("Film", []string{other}); videos[0].copy != "" {
		t.Fatal("took another file for the film")
	}
	r := &newsReader{v: videos[0]}
	got := make([]byte, 50_000)
	io.ReadFull(r, got)
	u.saved("Film", []string{other, same})
	clear(f.articles) // taken down halfway
	videos[0].pieces[0].file.pool.cache = map[string]*newsArticle{}
	rest, err := io.ReadAll(r)
	if err != nil || !bytes.Equal(append(got, rest...), film) {
		t.Fatalf("%v, %d bytes", err, len(got)+len(rest))
	}
	r.disk.Close()
}

func TestReadSab(t *testing.T) {
	c := readSab("[misc]\ndownload_dir = /data/in\n[servers]\n[[b]]\nhost = b\nport = 563\nssl = 1\nenable = 1\npriority = 1\n[[a]]\nhost = a\nusername = u\npassword = \"p#1\"\nenable = 1\npriority = 0\n[[off]]\nhost = c\nenable = 0\n[categories]\n[[*]]\nhost = x\nenable = 1\n")
	if c.incomplete != "/data/in" || len(c.servers) != 2 || c.servers[0].Host != "a" || c.servers[0].Pass != "p#1" || !c.servers[1].TLS || c.servers[1].Port != "563" {
		t.Fatalf("%d servers", len(c.servers))
	}
	if jobKey("The.Film (1999) [x265].nzb") != jobKey("The Film 1999 x265") {
		t.Fatal("names differ")
	}
}
