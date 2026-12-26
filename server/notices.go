package main

import (
	"encoding/json"
	"os"
	"path/filepath"
)

// notice is something another program beside Plundarr has to say, such as the language keeper. It leaves notices.json in the config
// folder. They are shown among Radarr's or Sonarr's own warnings, so every app tells about them.
type notice struct {
	Engine  string `json:"engine"`
	Message string `json:"message"`
}

func addNotices(dir, engine string, body []byte) []byte {
	raw, err := os.ReadFile(filepath.Join(dir, "notices.json"))
	if err != nil {
		return body
	}
	var said []notice
	var list []json.RawMessage
	if json.Unmarshal(raw, &said) != nil || json.Unmarshal(body, &list) != nil {
		return body
	}
	for _, n := range said {
		if n.Engine != engine || n.Message == "" {
			continue
		}
		// The apps go by the source, and warn about anything with an indexer. It is about finding releases, so it belongs there.
		one, _ := json.Marshal(map[string]any{"source": "IndexerLanguageCheck", "type": "warning", "message": n.Message, "wikiUrl": ""})
		list = append(list, one)
	}
	if out, err := json.Marshal(list); err == nil && len(list) > 0 {
		return out
	}
	return body
}
