package main

import (
	"context"
	"encoding/json"
	"log"
	"os"
	"path/filepath"
	"time"
)

// notice is something another program beside Plundarr has to say, such as the language keeper. It leaves notices.json in the config
// folder, or a file of its own in the folder notices. They are shown among Radarr's or Sonarr's own warnings, so every app tells about them.
type notice struct {
	Engine  string `json:"engine"`
	Message string `json:"message"`
	Source  string `json:"source"`
}

func addNotices(dir, engine string, body []byte, own ...notice) []byte {
	var said []notice
	files, _ := filepath.Glob(filepath.Join(dir, "notices*.json"))
	more, _ := filepath.Glob(filepath.Join(dir, "notices", "*.json")) // of programs that shouldn't see the rest of the config folder
	files = append(files, more...)
	for _, f := range files {
		var l []notice
		if raw, err := os.ReadFile(f); err == nil && json.Unmarshal(raw, &l) == nil {
			said = append(said, l...)
		}
	}
	var list []json.RawMessage
	if json.Unmarshal(body, &list) != nil {
		return body
	}
	for _, n := range append(said, own...) {
		if n.Engine != engine || n.Message == "" {
			continue
		}
		// The apps go by the source, and warn about anything with an indexer. What doesn't say its own is about finding releases, so it
		// belongs there.
		if n.Source == "" {
			n.Source = "IndexerLanguageCheck"
		}
		one, _ := json.Marshal(map[string]any{"source": n.Source, "type": "warning", "message": n.Message, "wikiUrl": ""})
		list = append(list, one)
	}
	if out, err := json.Marshal(list); err == nil && len(list) > 0 {
		return out
	}
	return body
}

// refusals takes what the language keeper found to be in the wrong language after Plundarr had downloaded it: refused.json in the config
// folder, with the ids of the downloads in Plundarr's own history. Those releases aren't used again, and another one is looked for.
func (s *Server) refusals(dir string, again bool) int {
	file := filepath.Join(dir, "refused.json")
	raw, err := os.ReadFile(file)
	if err != nil {
		return 0
	}
	os.Remove(file)
	var l []struct {
		Engine string `json:"engine"`
		ID     int    `json:"id"`
	}
	if err := json.Unmarshal(raw, &l); err != nil {
		log.Print("error: refused.json can't be read: ", err)
		return 0
	}
	for _, x := range l {
		s.blockOwn(x.Engine, func(e *Event) bool { return e.ID == x.ID }, again)
	}
	return len(l)
}

func (s *Server) refusalsLoop(ctx context.Context) {
	for {
		s.refusals(filepath.Dir(s.store.path), true)
		select {
		case <-ctx.Done():
			return
		case <-time.After(30 * time.Second):
		}
	}
}
