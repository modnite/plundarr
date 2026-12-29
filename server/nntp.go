package main

import (
	"bufio"
	"bytes"
	"container/list"
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"hash/crc32"
	"io"
	"net"
	"net/textproto"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	newsIdle  = 50 * time.Second // servers drop a quiet connection after a minute or more
	newsWait  = 20 * time.Second
	newsLate  = 1200 * time.Millisecond
	newsCache = 128 // decoded articles kept, about 90 MB
)

var (
	errNoArticle = errors.New("a part of this release is missing on the Usenet server")
	errNewsGone  = errors.New("too much of this release is missing on the Usenet server")
	errNewsAway  = errors.New("can't reach the Usenet server")
)

// newsServer is a Usenet provider.
type newsServer struct {
	Host, Port, User, Pass string
	TLS                    bool
}

// yencPart is one decoded article.
type yencPart struct {
	name        string
	size, begin int64 // of the whole file, and where this part starts in it
	data        []byte
}

type newsArticle struct {
	done chan struct{}
	part *yencPart
	err  error
	at   *list.Element
}

// newsPool reads articles over a few connections that it keeps open, and remembers the last ones.
type newsPool struct {
	servers []newsServer
	slots   chan struct{}
	names   newsNames

	mu    sync.Mutex
	idle  map[int][]*newsConn
	cache map[string]*newsArticle
	order *list.List
}

type newsConn struct {
	c    net.Conn
	r    *bufio.Reader
	last time.Time
}

func newNewsPool(servers []newsServer, connections int) *newsPool {
	return &newsPool{servers: servers, slots: make(chan struct{}, max(1, connections)), idle: map[int][]*newsConn{}, cache: map[string]*newsArticle{}, order: list.New()}
}

func (n *newsConn) command(line string, want int) error {
	n.c.SetDeadline(time.Now().Add(newsWait))
	if line != "" {
		if _, err := io.WriteString(n.c, line+"\r\n"); err != nil {
			return err
		}
	}
	l, err := n.r.ReadString('\n')
	if err != nil {
		return err
	}
	l = strings.TrimSpace(l)
	if len(l) < 3 {
		return errors.New("the Usenet server sent something unexpected")
	}
	if code, _ := strconv.Atoi(l[:3]); code != want {
		return &textproto.Error{Code: code, Msg: strings.TrimSpace(l[3:])}
	}
	return nil
}

func newsCode(err error) int {
	var e *textproto.Error
	if errors.As(err, &e) {
		return e.Code
	}
	return 0
}

// newsNames remembers where a server is. Many connections open at once, and a name server can refuse that many questions.
type newsNames struct {
	mu   sync.Mutex
	list map[string][]string
	at   map[string]time.Time
	turn int
}

func (n *newsNames) find(host string) (string, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.list == nil {
		n.list, n.at = map[string][]string{}, map[string]time.Time{}
	}
	if len(n.list[host]) == 0 || time.Since(n.at[host]) > 10*time.Minute {
		c, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		got, err := net.DefaultResolver.LookupHost(c, host)
		cancel()
		if four := slices.DeleteFunc(slices.Clone(got), func(ip string) bool { return strings.Contains(ip, ":") }); len(four) > 0 {
			got = four // many home networks have no way out over IPv6
		}
		if err == nil && len(got) > 0 {
			n.list[host], n.at[host] = got, time.Now()
		} else if len(n.list[host]) == 0 {
			return "", errNewsAway
		}
	}
	n.turn++
	return n.list[host][n.turn%len(n.list[host])], nil
}

func dialNews(s newsServer, names *newsNames) (*newsConn, error) {
	var c net.Conn
	for try := range 3 { // one of its addresses can be out of reach for a moment
		ip, err := names.find(s.Host)
		if err != nil {
			return nil, err
		}
		if c, err = net.DialTimeout("tcp", net.JoinHostPort(ip, s.Port), 4*time.Second); err == nil {
			break
		} else if try == 2 {
			return nil, fmt.Errorf("%w: %w", errNewsAway, err)
		}
	}
	if s.TLS {
		t := tls.Client(c, &tls.Config{ServerName: s.Host})
		c.SetDeadline(time.Now().Add(5 * time.Second))
		if err := t.Handshake(); err != nil {
			c.Close()
			return nil, fmt.Errorf("%w: %w", errNewsAway, err)
		}
		c = t
	}
	n := &newsConn{c: c, r: bufio.NewReaderSize(c, 128<<10)}
	var err error
	if err = n.command("", 200); newsCode(err) == 201 {
		err = nil
	}
	if err == nil && s.User != "" {
		if err = n.command("AUTHINFO USER "+s.User, 281); newsCode(err) == 381 {
			err = n.command("AUTHINFO PASS "+s.Pass, 281)
		}
	}
	if err != nil {
		c.Close()
		if code := newsCode(err); code != 0 { // never the server's own words, which can repeat the login
			return nil, fmt.Errorf("%w: it refused the connection (%d)", errNewsAway, code)
		}
		return nil, fmt.Errorf("%w: %w", errNewsAway, err)
	}
	return n, nil
}

func (p *newsPool) take(server int) (n *newsConn, reused bool, err error) {
	p.mu.Lock()
	for l := p.idle[server]; len(l) > 0; l = p.idle[server] {
		n = l[len(l)-1]
		p.idle[server] = l[:len(l)-1]
		if time.Since(n.last) < newsIdle {
			p.mu.Unlock()
			return n, true, nil
		}
		n.c.Close()
	}
	p.mu.Unlock()
	n, err = dialNews(p.servers[server], &p.names)
	return n, false, err
}

func (p *newsPool) give(server int, n *newsConn) {
	n.last = time.Now()
	p.mu.Lock()
	p.idle[server] = append(p.idle[server], n)
	p.mu.Unlock()
}

// rest closes connections nobody used for a while, so that SABnzbd can have them.
func (p *newsPool) rest() {
	p.mu.Lock()
	defer p.mu.Unlock()
	for s, l := range p.idle {
		keep := l[:0]
		for _, n := range l {
			if time.Since(n.last) < newsIdle {
				keep = append(keep, n)
			} else {
				n.c.Close()
			}
		}
		p.idle[s] = keep
	}
}

// fetch gets one article. While SABnzbd fills the line, a single connection can hang for seconds, so when an answer is late
// it asks again over another one, and a third, and takes what comes first.
func (p *newsPool) fetch(id string) (*yencPart, error) {
	type answer struct {
		part *yencPart
		err  error
	}
	got := make(chan answer, 3)
	ask := func() {
		defer func() { <-p.slots }()
		part, err := p.ask(id)
		got <- answer{part, err}
	}
	p.slots <- struct{}{}
	go ask()
	late := time.NewTimer(newsLate)
	defer late.Stop()
	for waiting, more := 1, 2; ; {
		select {
		case a := <-got:
			if waiting--; a.err == nil || waiting == 0 {
				return a.part, a.err
			}
		case <-late.C:
			select {
			case p.slots <- struct{}{}:
				waiting++
				go ask()
				if more--; more > 0 {
					late.Reset(newsLate)
				}
			default: // everything is in use, so another one would only be slower
			}
		}
	}
}

// ask gets one article from the first server that has it.
func (p *newsPool) ask(id string) (*yencPart, error) {
	err := errors.New("no Usenet server is set up")
	for s := range p.servers {
		for range 3 {
			var n *newsConn
			var reused bool
			if n, reused, err = p.take(s); err != nil {
				time.Sleep(300 * time.Millisecond)
				continue
			}
			var part *yencPart
			if err = n.command("BODY <"+id+">", 222); err == nil {
				if part, err = readYenc(n.r); err == nil {
					p.give(s, n)
					return part, nil
				}
				n.c.Close()
				continue
			}
			if newsCode(err) == 430 || newsCode(err) == 423 {
				p.give(s, n)
				err = errNoArticle
				break
			}
			n.c.Close()
			if reused { // it had gone stale
				continue
			}
		}
	}
	return nil, err
}

// article is fetch with a memory. Someone who asks for an article that is already on its way waits for that one.
func (p *newsPool) article(id string) *newsArticle {
	p.mu.Lock()
	a := p.cache[id]
	if a != nil {
		p.order.MoveToFront(a.at)
		p.mu.Unlock()
		return a
	}
	a = &newsArticle{done: make(chan struct{})}
	a.at = p.order.PushFront(id)
	p.cache[id] = a
	for p.order.Len() > newsCache {
		old := p.order.Back()
		delete(p.cache, old.Value.(string))
		p.order.Remove(old)
	}
	p.mu.Unlock()
	go func() {
		a.part, a.err = p.fetch(id)
		if a.err != nil && !errors.Is(a.err, errNoArticle) { // worth another try later
			p.mu.Lock()
			if p.cache[id] == a {
				delete(p.cache, id)
				p.order.Remove(a.at)
			}
			p.mu.Unlock()
		}
		close(a.done)
	}()
	return a
}

func (p *newsPool) get(id string) (*yencPart, error) {
	a := p.article(id)
	<-a.done
	return a.part, a.err
}

func yencField(line, name string) string {
	_, v, ok := strings.Cut(line, " "+name+"=")
	if !ok {
		return ""
	}
	if name != "name" {
		v, _, _ = strings.Cut(v, " ")
	}
	return strings.TrimSpace(v)
}

// readYenc reads the body of an article up to the line with a single dot.
func readYenc(r *bufio.Reader) (*yencPart, error) {
	p := &yencPart{}
	sum, began, ended := "", false, false
	for {
		line, err := r.ReadSlice('\n')
		if err != nil {
			return nil, errNewsAway
		}
		line = bytes.TrimRight(line, "\r\n")
		if len(line) > 0 && line[0] == '.' {
			if len(line) == 1 {
				break
			}
			line = line[1:]
		}
		if bytes.HasPrefix(line, []byte("=y")) {
			switch l := string(line); {
			case strings.HasPrefix(l, "=ybegin "):
				began = true
				p.name = yencField(l, "name")
				p.size, _ = strconv.ParseInt(yencField(l, "size"), 10, 64)
			case strings.HasPrefix(l, "=ypart "):
				b, _ := strconv.ParseInt(yencField(l, "begin"), 10, 64)
				e, _ := strconv.ParseInt(yencField(l, "end"), 10, 64)
				p.begin = b - 1
				if n := e - b + 1; n > 0 && n < 16<<20 {
					p.data = make([]byte, 0, n)
				}
			case strings.HasPrefix(l, "=yend"):
				ended = true
				if sum = yencField(l, "pcrc32"); sum == "" && p.begin == 0 && int64(len(p.data)) == p.size {
					sum = yencField(l, "crc32")
				}
			}
			continue
		}
		if !began || ended {
			continue
		}
		for i := 0; i < len(line); i++ {
			c := line[i]
			if c == '=' && i+1 < len(line) {
				i++
				c = line[i] - 64
			}
			p.data = append(p.data, c-42)
		}
	}
	if !began || p.begin < 0 || p.size <= 0 {
		return nil, errNoArticle
	}
	if v, err := strconv.ParseUint(sum, 16, 32); err == nil && sum != "" && uint32(v) != crc32.ChecksumIEEE(p.data) {
		return nil, errNoArticle
	}
	return p, nil
}
