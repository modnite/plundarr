package main

import (
	"os"
	"path"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

// What Radarr and Sonarr made of the same names, with a few that they lose or don't understand.
func TestSubtitles(t *testing.T) {
	for _, c := range []struct {
		name       string
		videos     int
		subs, want string
	}{
		{"same name", 1, "{1}.srt {1}.en.srt {1}.eng.forced.srt {1}.en.sdh.srt {1}.hi.srt {1}.ger.srt {1}.French.srt {1}.xx.srt {1}.und.srt", "1.1.srt 1.2.srt 1.3.srt 1.de.srt 1.en.forced.srt 1.en.sdh.srt 1.en.srt 1.fr.srt 1.hi.srt"},
		{"one", 1, "{1}.srt", "1.srt"},
		{"another name", 1, "English.srt", "1.en.srt"},
		{"numbered", 1, "Subs/2_English.srt Subs/3_English.srt Subs/4_French.srt", "1.1.en.srt 1.2.en.srt 1.fr.srt"},
		{"kinds", 1, "{1}.idx {1}.sub {1}.en.ass {1}.de.SRT {1}.txt", "1.de.srt 1.en.ass 1.idx 1.sub"},
		{"words", 1, "{1}.english.srt {1}.en.cc.srt {1}.forced.srt {1}.en.hi.srt {1}.2.en.srt", "1.1.en.srt 1.2.en.srt 1.en.cc.srt 1.en.hi.srt 1.forced.srt"},
		{"a title", 1, "The.French.Dispatch.srt en.srt", "1.en.srt 1.srt"},
		{"a sample", 1, "Sample/{1}.sample.en.srt", ""},
		{"season", 2, "{1}.en.srt {2}.en.srt {2}.srt", "1.en.srt 2.en.srt 2.srt"},
		{"season with folders", 2, "Subs/{1}/2_English.srt Subs/{1}/3_French.srt Subs/{2}/2_English.srt", "1.en.srt 1.fr.srt 2.en.srt"},
		{"season with short names", 2, "S01E01.en.srt S01E02.srt Subs/S01E02.fr.srt English.srt", "1.en.srt 2.fr.srt 2.srt"},
	} {
		d := t.TempDir()
		os.Mkdir(d+"/in", 0o755)
		os.Mkdir(d+"/out", 0o755)
		names := strings.NewReplacer("{1}", "The.Show.S01E01.1080p.WEB-GRP", "{2}", "The.Show.S01E02.1080p.WEB-GRP")
		l := []*placing{{video: d + "/in/" + names.Replace("{1}.mkv"), to: d + "/out/1.mkv"}, {video: d + "/in/" + names.Replace("{2}.mkv"), to: d + "/out/2.mkv"}}[:c.videos]
		for _, s := range strings.Fields(names.Replace(c.subs)) {
			os.MkdirAll(path.Dir(d+"/in/"+s), 0o755)
			os.WriteFile(d+"/in/"+s, []byte("x"), 0o644)
		}
		subs, err := subtitles(d+"/in", "srt,ass,ssa,sub,idx,vtt", l)
		if err != nil {
			t.Error(c.name, err)
		}
		for _, p := range l {
			bring(subs, p, false)
		}
		got, _ := filepath.Glob(d + "/out/*")
		for i := range got {
			got[i] = path.Base(got[i])
		}
		slices.Sort(got)
		if strings.Join(got, " ") != c.want {
			t.Errorf("%s:\n%s\n%s", c.name, strings.Join(got, " "), c.want)
		}
	}
	d := t.TempDir()
	os.WriteFile(d+"/a.nfo", nil, 0o644)
	if _, err := subtitles(d, "srt,nfo", []*placing{{video: d + "/a.mkv"}}); err == nil {
		t.Error("other files are for Radarr and Sonarr")
	}
}
