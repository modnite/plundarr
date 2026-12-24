package main

import (
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"
)

// Before the first play Jellyfin looks through a file with ffprobe. With subtitles in it, that reads on for 200 seconds of
// film, to find a line of every language: easily 100 MB. While a download is on its way that is most of the wait, and only
// the size of picture subtitles comes of it. So during that look a Matroska file ends early. The saved copy is looked
// through in full.

const (
	briefFor  = 20 * time.Second
	briefRead = 3 << 20
)

type briefWriter struct {
	http.ResponseWriter
	left int64
	at   int64
	end  func(at int64)
}

func (b *briefWriter) Write(p []byte) (int, error) {
	if int64(len(p)) > b.left {
		n, _ := b.ResponseWriter.Write(p[:max(0, b.left)])
		b.end(b.at + int64(n))
		http.NewResponseController(b.ResponseWriter).Flush()
		panic(http.ErrAbortHandler) // ends the connection, and with it the look
	}
	n, err := b.ResponseWriter.Write(p)
	b.left -= int64(n)
	b.at += int64(n)
	return n, err
}

// briefly cuts an answer short when it is Jellyfin looking through a new stand-in. Nil when there is nothing left to say.
func (s *Server) briefly(w http.ResponseWriter, r *http.Request, film io.ReaderAt) http.ResponseWriter {
	if r.Method != http.MethodGet || !strings.HasPrefix(r.UserAgent(), "Lavf") {
		return w
	}
	token := r.PathValue("token")
	from, _, _ := strings.Cut(strings.TrimPrefix(r.Header.Get("Range"), "bytes="), "-")
	start, _ := strconv.ParseInt(from, 10, 64)
	place := func(at int64) string { return token + " " + strconv.FormatInt(at, 10) }
	if at, ok := s.ended.Load(place(start)); ok && time.Since(at.(time.Time)) < briefFor {
		http.NotFound(w, r) // it tries to go on
		return nil
	}
	at, ok := s.brief.Load(token)
	if !ok {
		return w
	}
	if time.Since(at.(time.Time)) > briefFor {
		s.brief.Delete(token)
		return w
	}
	first := firstCluster(film)
	if first <= 0 {
		return w
	}
	return &briefWriter{w, max(briefRead, first+briefRead-start), start, func(at int64) { s.ended.Store(place(at), time.Now()) }}
}

// firstCluster is where the pictures of a Matroska file start, after its tracks, fonts and covers. 0 for anything else.
func firstCluster(f io.ReaderAt) int64 {
	number := func(b []byte, keep bool) (int64, int) {
		n, bit := 1, byte(0x80)
		for ; n <= 8 && b[0]&bit == 0; n++ {
			bit >>= 1
		}
		if n > 8 {
			return -1, 0
		}
		v := int64(b[0])
		if !keep {
			v &^= int64(bit)
		}
		all := v == int64(bit)-1
		for _, c := range b[1:n] {
			v = v<<8 | int64(c)
			all = all && c == 0xff
		}
		if all && !keep {
			return -1, n // unknown size
		}
		return v, n
	}
	at := int64(0)
	for range 64 {
		b := make([]byte, 16)
		if n, _ := f.ReadAt(b, at); n < len(b) {
			return 0
		}
		id, n := number(b, true)
		if n == 0 || n > 4 {
			return 0
		}
		size, m := number(b[n:], false)
		if m == 0 || at == 0 && id != 0x1A45DFA3 {
			return 0
		}
		switch {
		case id == 0x1F43B675:
			return at
		case id == 0x18538067: // the segment, which holds the rest
			at += int64(n + m)
		case size < 0:
			return 0
		default:
			at += int64(n+m) + size
		}
	}
	return 0
}
