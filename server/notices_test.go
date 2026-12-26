package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestNotices(t *testing.T) {
	dir := t.TempDir()
	if got := string(addNotices(dir, "sonarr", []byte(`[]`))); got != `[]` {
		t.Error("without a file:", got)
	}
	file := filepath.Join(dir, "notices.json")
	os.WriteFile(file, []byte(`[{"engine":"sonarr","message":"Our Show: unclear"},{"engine":"radarr","message":"Our Film"}]`), 0o600)
	got := string(addNotices(dir, "sonarr", []byte(`[{"source":"UpdateCheck","type":"ok"}]`)))
	if !strings.HasPrefix(got, `[{"source":"UpdateCheck","type":"ok"},{`) || !strings.Contains(got, "Our Show: unclear") || strings.Contains(got, "Our Film") {
		t.Error(got)
	}
	os.WriteFile(file, []byte(`{broken`), 0o600)
	if got := string(addNotices(dir, "sonarr", []byte(`[]`))); got != `[]` {
		t.Error("with a broken file:", got)
	}
}
