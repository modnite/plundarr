package main

import (
	"encoding/binary"
	"errors"
	"math"
	"os"
	"strings"
)

// sqliteTable reads one table from an SQLite file, without locks and without writing anything. It is for small tables of
// apps next door, such as Prowlarr's list of indexers. Changes that only are in the write-ahead log count too.
func sqliteTable(file, table string) (rows []map[string]any, err error) {
	defer func() { // a file that changes while it is read can look like anything
		if recover() != nil {
			rows, err = nil, errors.New("the database can't be read right now")
		}
	}()
	db, err := os.ReadFile(file)
	if err != nil {
		return nil, err
	}
	if len(db) < 100 || string(db[:15]) != "SQLite format 3" {
		return nil, errors.New("not a database")
	}
	f := &sqliteFile{db: db, size: int(binary.BigEndian.Uint16(db[16:]))}
	if f.size == 1 {
		f.size = 65536
	}
	f.use = f.size - int(db[20])
	if wal, err := os.ReadFile(file + "-wal"); err == nil {
		f.log = walPages(wal, f.size)
	}
	root, sql := 0, ""
	f.walk(1, 0, func(_ int64, v []any) {
		if len(v) > 4 && v[0] == "table" && v[1] == table {
			n, _ := v[3].(int64)
			root = int(n)
			sql, _ = v[4].(string)
		}
	})
	if root == 0 {
		return nil, errors.New("no such table")
	}
	names, key := sqliteColumns(sql)
	f.walk(root, 0, func(id int64, v []any) {
		row := map[string]any{}
		for n, name := range names {
			if n < len(v) {
				row[name] = v[n]
			}
			if n == key {
				row[name] = id
			}
		}
		rows = append(rows, row)
	})
	return rows, nil
}

// sqliteColumns gives the names in a CREATE TABLE, and which one is the row's number.
func sqliteColumns(sql string) (names []string, key int) {
	key = -1
	sql = sql[strings.Index(sql, "(")+1 : strings.LastIndex(sql, ")")]
	depth, from := 0, 0
	add := func(s string) {
		s = strings.TrimSpace(s)
		word, rest, _ := strings.Cut(s, " ")
		switch strings.ToUpper(word) {
		case "", "CONSTRAINT", "PRIMARY", "UNIQUE", "CHECK", "FOREIGN":
			return
		}
		if r := strings.ToUpper(rest); strings.HasPrefix(r, "INTEGER") && strings.Contains(r, "PRIMARY KEY") {
			key = len(names)
		}
		names = append(names, strings.Trim(word, "\"`[]'"))
	}
	for n, c := range sql {
		switch c {
		case '(':
			depth++
		case ')':
			depth--
		case ',':
			if depth == 0 {
				add(sql[from:n])
				from = n + 1
			}
		}
	}
	add(sql[from:])
	return names, key
}

type sqliteFile struct {
	db        []byte
	log       map[int][]byte // newer versions of pages
	size, use int
}

func (f *sqliteFile) page(n int) []byte {
	if p, ok := f.log[n]; ok {
		return p
	}
	return f.db[(n-1)*f.size : n*f.size]
}

func varint(b []byte) (int64, int) {
	var v uint64
	for n := range 8 {
		v = v<<7 | uint64(b[n]&0x7f)
		if b[n]&0x80 == 0 {
			return int64(v), n + 1
		}
	}
	return int64(v<<8 | uint64(b[8])), 9
}

func (f *sqliteFile) walk(n, depth int, row func(int64, []any)) {
	if depth > 20 {
		panic("goes round")
	}
	p, h := f.page(n), 0
	if n == 1 {
		h = 100
	}
	cells := int(binary.BigEndian.Uint16(p[h+3:]))
	switch p[h] {
	case 5: // points to other pages
		for c := range cells {
			at := int(binary.BigEndian.Uint16(p[h+12+2*c:]))
			f.walk(int(binary.BigEndian.Uint32(p[at:])), depth+1, row)
		}
		f.walk(int(binary.BigEndian.Uint32(p[h+8:])), depth+1, row)
	case 13:
		for c := range cells {
			at := int(binary.BigEndian.Uint16(p[h+8+2*c:]))
			length, a := varint(p[at:])
			id, b := varint(p[at+a:])
			row(id, sqliteValues(f.payload(p, at+a+b, int(length))))
		}
	default:
		panic("not a table")
	}
}

// payload puts together what is stored with a row. Long ones go on in other pages.
func (f *sqliteFile) payload(p []byte, at, length int) []byte {
	if length <= f.use-35 {
		return p[at : at+length]
	}
	least := (f.use-12)*32/255 - 23
	here := least + (length-least)%(f.use-4)
	if here > f.use-35 {
		here = least
	}
	out := append(make([]byte, 0, length), p[at:at+here]...)
	for next := int(binary.BigEndian.Uint32(p[at+here:])); next != 0 && len(out) < length; {
		q := f.page(next)
		out = append(out, q[4:4+min(f.use-4, length-len(out))]...)
		next = int(binary.BigEndian.Uint32(q))
	}
	return out
}

func sqliteValues(b []byte) []any {
	head, n := varint(b)
	at, out := int(head), []any{}
	for n < int(head) {
		kind, used := varint(b[n:])
		n += used
		num := func(size int) any {
			var v int64
			for i := range size {
				if i == 0 {
					v = int64(int8(b[at]))
				} else {
					v = v<<8 | int64(b[at+i])
				}
			}
			at += size
			return v
		}
		switch {
		case kind == 0:
			out = append(out, nil)
		case kind <= 4:
			out = append(out, num(int(kind)))
		case kind == 5:
			out = append(out, num(6))
		case kind == 6:
			out = append(out, num(8))
		case kind == 7:
			out = append(out, math.Float64frombits(binary.BigEndian.Uint64(b[at:])))
			at += 8
		case kind == 8, kind == 9:
			out = append(out, kind-8)
		case kind >= 12:
			size := int(kind-12) / 2
			if kind%2 == 1 {
				out = append(out, string(b[at:at+size]))
			} else {
				out = append(out, b[at:at+size])
			}
			at += size
		default:
			panic("unknown kind")
		}
	}
	return out
}

// walPages gives the newest finished version of every page in a write-ahead log.
func walPages(w []byte, size int) map[int][]byte {
	if len(w) < 32 || int(binary.BigEndian.Uint32(w[8:])) != size {
		return nil
	}
	var order binary.ByteOrder = binary.LittleEndian
	switch binary.BigEndian.Uint32(w) {
	case 0x377f0682:
	case 0x377f0683:
		order = binary.BigEndian
	default:
		return nil
	}
	var a, b uint32
	sum := func(p []byte) {
		for n := 0; n+8 <= len(p); n += 8 {
			a += order.Uint32(p[n:]) + b
			b += order.Uint32(p[n+4:]) + a
		}
	}
	sum(w[:24])
	if a != binary.BigEndian.Uint32(w[24:]) || b != binary.BigEndian.Uint32(w[28:]) {
		return nil
	}
	done, open := map[int][]byte{}, map[int][]byte{}
	for at := 32; at+24+size <= len(w); at += 24 + size {
		h, p := w[at:at+24], w[at+24:at+24+size]
		if string(h[8:16]) != string(w[16:24]) {
			break // left over from before
		}
		sum(h[:8])
		sum(p)
		if a != binary.BigEndian.Uint32(h[16:]) || b != binary.BigEndian.Uint32(h[20:]) {
			break
		}
		open[int(binary.BigEndian.Uint32(h))] = p
		if binary.BigEndian.Uint32(h[4:]) != 0 { // the end of a change
			for n, p := range open {
				done[n] = p
			}
			clear(open)
		}
	}
	return done
}
