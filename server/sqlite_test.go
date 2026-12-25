package main

import (
	"fmt"
	"strings"
	"testing"
)

// testdata/test.db has 60 rows, the later ones longer than a page. Its log renames row 7 and deletes row 9.
func TestSqliteTable(t *testing.T) {
	l, err := sqliteTable("testdata/test.db", "Indexers")
	if err != nil || len(l) != 59 {
		t.Fatal(err, len(l))
	}
	for _, r := range l {
		id := r["Id"].(int64)
		name, on := fmt.Sprintf("site %d", id), id%2
		if id == 7 {
			name, on = "renamed", -300
		}
		if id == 9 || r["Name"] != name || r["Enable"] != on || r["Price"] != float64(id)+.5 || r["Settings"] != strings.Repeat("s", int(id)*90) {
			t.Error(id, r["Name"], r["Enable"], r["Price"], len(r["Settings"].(string)))
		}
	}
	if _, err := sqliteTable("testdata/test.db", "Nothing"); err == nil {
		t.Error("found a table that isn't there")
	}
	if _, err := sqliteTable("sqlite_test.go", "Indexers"); err == nil {
		t.Error("read a file that isn't a database")
	}
}
