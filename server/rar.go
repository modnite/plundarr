package main

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/pbkdf2"
	"crypto/sha1"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"io"
	"unicode/utf16"
)

var (
	rar4Mark = []byte("Rar!\x1a\x07\x00")
	rar5Mark = []byte("Rar!\x1a\x07\x01\x00")

	errPacked  = errors.New("this release is compressed, so it can't play before it is unpacked")
	errLocked  = errors.New("this release needs a password that Plundarr doesn't have")
	errArchive = errors.New("Plundarr can't read how this release is packed")
)

// rarCrypt is what is needed to read an encrypted file.
type rarCrypt struct{ key, iv []byte }

// rarPart is the piece of a packed file that one volume holds.
type rarPart struct {
	name          string
	at, packed    int64 // where the piece starts in the volume, and its length
	size          int64 // of the whole file once unpacked
	stored        bool
	before, after bool // it goes on from the previous volume, or in the next one
	crypt         *rarCrypt
}

type rarKeys struct {
	password string
	five     map[string][]byte
	four     map[string]*rarCrypt
}

func (k *rarKeys) rar5(salt []byte, count byte) ([]byte, error) {
	if k.password == "" || count > 24 {
		return nil, errLocked
	}
	id := string(salt) + string(count)
	if k.five[id] == nil {
		key, err := pbkdf2.Key(sha256.New, k.password, salt, 1<<count, 32)
		if err != nil {
			return nil, err
		}
		if k.five == nil {
			k.five = map[string][]byte{}
		}
		k.five[id] = key
	}
	return k.five[id], nil
}

func (k *rarKeys) rar4(salt []byte) (*rarCrypt, error) {
	if k.password == "" {
		return nil, errLocked
	}
	if c := k.four[string(salt)]; c != nil {
		return c, nil
	}
	var raw []byte
	for _, u := range utf16.Encode([]rune(k.password)) {
		raw = binary.LittleEndian.AppendUint16(raw, u)
	}
	raw = append(raw, salt...)
	h, iv := sha1.New(), make([]byte, 16)
	const rounds = 1 << 18
	for i := range rounds {
		h.Write(raw)
		h.Write([]byte{byte(i), byte(i >> 8), byte(i >> 16)})
		if i%(rounds/16) == 0 {
			iv[i/(rounds/16)] = h.Sum(nil)[19]
		}
	}
	d, key := h.Sum(nil), make([]byte, 16)
	for i := range 4 {
		for j := range 4 {
			key[i*4+j] = d[i*4+3-j]
		}
	}
	if k.four == nil {
		k.four = map[string]*rarCrypt{}
	}
	k.four[string(salt)] = &rarCrypt{key, iv}
	return k.four[string(salt)], nil
}

func readAt(r io.ReaderAt, at int64, n int) ([]byte, error) {
	if n < 0 || n > 4<<20 {
		return nil, errArchive
	}
	b := make([]byte, n)
	if c, err := r.ReadAt(b, at); c < n {
		if err == io.EOF {
			err = errArchive
		}
		return nil, err
	}
	return b, nil
}

func align16(n int64) int64 { return (n + 15) &^ 15 }

// unlock reads n bytes that are encrypted from at on.
func unlock(r io.ReaderAt, at int64, n int, c *rarCrypt) ([]byte, error) {
	b, err := readAt(r, at, int(align16(int64(n))))
	if err != nil {
		return nil, err
	}
	block, err := aes.NewCipher(c.key)
	if err != nil {
		return nil, err
	}
	cipher.NewCBCDecrypter(block, c.iv).CryptBlocks(b, b)
	return b[:n], nil
}

type vints struct {
	b   []byte
	bad bool
}

func (v *vints) next() uint64 {
	n, shift := uint64(0), 0
	for i, c := range v.b {
		n |= uint64(c&0x7f) << shift
		if shift += 7; c < 0x80 {
			v.b = v.b[i+1:]
			return n
		}
		if shift > 63 {
			break
		}
	}
	v.bad = true
	return 0
}

func (v *vints) take(n uint64) []byte {
	if v.bad || n > uint64(len(v.b)) {
		v.bad = true
		return make([]byte, min(n, 64))
	}
	b := v.b[:n]
	v.b = v.b[n:]
	return b
}

// readRar lists what one volume holds. volume is its place in the set, or -1 when it doesn't say.
func readRar(r io.ReaderAt, size int64, keys *rarKeys) (parts []rarPart, volume int, err error) {
	head, err := readAt(r, 0, 8)
	if err != nil {
		return nil, -1, err
	}
	if bytes.Equal(head, rar5Mark) {
		return readRar5(r, size, keys)
	}
	if bytes.HasPrefix(head, rar4Mark) {
		return readRar4(r, size, keys)
	}
	return nil, -1, errArchive
}

func readRar5(r io.ReaderAt, size int64, keys *rarKeys) (parts []rarPart, volume int, err error) {
	var lock []byte
	for at := int64(8); at+7 < size; {
		var h []byte
		var next int64
		if lock == nil {
			b, err := readAt(r, at, int(min(size-at, 7)))
			if err != nil {
				return nil, 0, err
			}
			v := vints{b: b[4:]}
			n := v.next()
			if v.bad || n == 0 {
				return nil, 0, errArchive
			}
			from := at + 4 + int64(3-len(v.b))
			if h, err = readAt(r, from, int(min(n, 1<<30))); err != nil {
				return nil, 0, err
			}
			next = from + int64(n)
		} else {
			iv, err := readAt(r, at, 16)
			if err != nil {
				return nil, 0, err
			}
			c := &rarCrypt{lock, iv}
			b, err := unlock(r, at+16, 16, c)
			if err != nil {
				return nil, 0, err
			}
			v := vints{b: b[4:7]}
			n := v.next()
			if v.bad || n == 0 || n > 2<<20 {
				return nil, 0, errLocked
			}
			skip := 4 + 3 - len(v.b)
			if b, err = unlock(r, at+16, skip+int(n), c); err != nil {
				return nil, 0, err
			}
			h, next = b[skip:], at+16+align16(int64(skip)+int64(n))
		}
		v := vints{b: h}
		kind, flags := v.next(), v.next()
		var extra, data uint64
		if flags&1 != 0 {
			extra = v.next()
		}
		if flags&2 != 0 {
			data = v.next()
		}
		if v.bad || extra > uint64(len(v.b)) || data > 1<<50 {
			return nil, 0, errArchive
		}
		more := vints{b: v.b[uint64(len(v.b))-extra:]}
		v.b = v.b[:uint64(len(v.b))-extra]
		switch kind {
		case 1:
			if v.next()&2 != 0 {
				volume = int(v.next())
			}
		case 4:
			v.next()
			v.next()
			count := v.take(1)[0]
			if lock, err = keys.rar5(v.take(16), count); err != nil {
				return nil, 0, err
			}
		case 2:
			p := rarPart{at: next, packed: int64(data), before: flags&8 != 0, after: flags&16 != 0}
			ff := v.next()
			p.size = int64(v.next())
			v.next()
			if ff&2 != 0 {
				v.take(4)
			}
			if ff&4 != 0 {
				v.take(4)
			}
			p.stored = v.next()>>7&7 == 0
			v.next()
			p.name = string(v.take(v.next()))
			if v.bad {
				return nil, 0, errArchive
			}
			for len(more.b) > 0 && !more.bad {
				x := vints{b: more.take(more.next())}
				if x.next() == 1 {
					x.next()
					x.next()
					count := x.take(1)[0]
					key, err := keys.rar5(x.take(16), count)
					if err != nil {
						return nil, 0, err
					}
					p.crypt = &rarCrypt{key, bytes.Clone(x.take(16))}
				}
			}
			if ff&1 == 0 {
				parts = append(parts, p)
			}
			if p.after {
				return parts, volume, nil
			}
		case 5:
			return parts, volume, nil
		}
		at = next + int64(data)
	}
	return parts, volume, nil
}

func readRar4(r io.ReaderAt, size int64, keys *rarKeys) (parts []rarPart, volume int, err error) {
	volume = -1
	locked := false
	for at := int64(7); at+7 <= size; {
		from, next := at, int64(0)
		var h []byte
		if locked {
			salt, err := readAt(r, at, 8)
			if err != nil {
				return parts, volume, nil
			}
			c, err := keys.rar4(salt)
			if err != nil {
				return nil, 0, err
			}
			if h, err = unlock(r, at+8, 16, c); err != nil {
				return parts, volume, nil
			}
			n := int(binary.LittleEndian.Uint16(h[5:]))
			if n < 7 || h[2] < 0x72 || h[2] > 0x7b {
				return nil, 0, errLocked
			}
			if h, err = unlock(r, at+8, n, c); err != nil {
				return nil, 0, err
			}
			next = from + 8 + align16(int64(n))
		} else {
			b, err := readAt(r, at, 7)
			if err != nil {
				return nil, 0, err
			}
			n := int(binary.LittleEndian.Uint16(b[5:]))
			if n < 7 || b[2] < 0x72 || b[2] > 0x7b {
				return nil, 0, errArchive
			}
			if h, err = readAt(r, at, n); err != nil {
				return nil, 0, err
			}
			next = from + int64(n)
		}
		kind, flags := h[2], binary.LittleEndian.Uint16(h[3:])
		data := int64(0)
		if flags&0x8000 != 0 || kind == 0x74 {
			if len(h) < 11 {
				return nil, 0, errArchive
			}
			data = int64(binary.LittleEndian.Uint32(h[7:]))
		}
		switch kind {
		case 0x73:
			locked = flags&0x80 != 0
		case 0x74:
			if len(h) < 32 {
				return nil, 0, errArchive
			}
			p := rarPart{at: next, before: flags&1 != 0, after: flags&2 != 0, stored: h[25] == 0x30, size: int64(binary.LittleEndian.Uint32(h[11:]))}
			n, name := int(binary.LittleEndian.Uint16(h[26:])), 32
			if flags&0x100 != 0 {
				if len(h) < 40 {
					return nil, 0, errArchive
				}
				data |= int64(binary.LittleEndian.Uint32(h[32:])) << 32
				p.size |= int64(binary.LittleEndian.Uint32(h[36:])) << 32
				name = 40
			}
			if p.packed = data; name+n > len(h) || data < 0 {
				return nil, 0, errArchive
			}
			raw, _, _ := bytes.Cut(h[name:name+n], []byte{0})
			p.name = string(raw)
			if flags&4 != 0 {
				if flags&0x400 == 0 || name+n+8 > len(h) {
					return nil, 0, errLocked
				}
				if p.crypt, err = keys.rar4(h[name+n : name+n+8]); err != nil {
					return nil, 0, err
				}
			}
			if flags&0xe0 != 0xe0 { // not a folder
				parts = append(parts, p)
			}
			if p.after {
				return parts, volume, nil
			}
		case 0x7b:
			return parts, volume, nil
		}
		at = next + data
	}
	return parts, volume, nil
}
