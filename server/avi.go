package main

import (
	"encoding/binary"
	"io"
)

// insideAVI reads the head of an avi: lists of small blocks, each with a name and a size. A track's language is hardly ever in
// there, so the name of the release has to say it.
func insideAVI(r io.ReaderAt, size int64) (*inside, error) {
	head := make([]byte, min(size, 256<<10))
	if _, err := r.ReadAt(head, 0); err != nil && err != io.EOF {
		return nil, err
	}
	if len(head) < 12 || string(head[:4]) != "RIFF" || string(head[8:12]) != "AVI " {
		return nil, errInside
	}
	in := &inside{}
	var walk func(b []byte)
	kind, rate, scale := "", uint32(0), uint32(0)
	walk = func(b []byte) {
		for len(b) >= 8 {
			name, n := string(b[:4]), int64(binary.LittleEndian.Uint32(b[4:]))
			b = b[8:]
			body := b[:min(n, int64(len(b)))]
			switch {
			case name == "LIST" && len(body) >= 4 && (string(body[:4]) == "hdrl" || string(body[:4]) == "strl"):
				walk(body[4:])
			case name == "strh" && len(body) >= 36:
				kind = string(body[:4])
				scale, rate = binary.LittleEndian.Uint32(body[20:]), binary.LittleEndian.Uint32(body[24:])
				if kind == "vids" && rate > 0 && in.Seconds == 0 {
					in.Seconds = float64(binary.LittleEndian.Uint32(body[32:])) * float64(scale) / float64(rate)
				} else if kind == "auds" {
					in.Sound = append(in.Sound, "")
				}
			case name == "strf" && kind == "vids" && len(body) >= 12 && in.Width == 0:
				in.Width = int(int32(binary.LittleEndian.Uint32(body[4:])))
				if in.Height = int(int32(binary.LittleEndian.Uint32(body[8:]))); in.Height < 0 { // upside down
					in.Height = -in.Height
				}
			}
			n += n & 1
			if n > int64(len(b)) {
				return
			}
			b = b[n:]
		}
	}
	walk(head[12:])
	return in, nil
}
