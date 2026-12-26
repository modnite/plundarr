package main

import "testing"

func TestEdition(t *testing.T) {
	for _, c := range []struct {
		name, want string
		sure       bool
	}{
		{"The.Matrix.1999.1080p.BluRay.x264-GRP", "", true},
		{"The.Matrix.1999.Extended.Cut.1080p.BluRay.x264-GRP", "Extended Cut", true},
		{"The Matrix (1999) [25th Anniversary Edition] [1080p BluRay x264]-GRP", "25th Anniversary Edition", true},
		{"The.Matrix.1999.2160p.UHD.4k.remastered.HDR.WEB-DL.x265-GRP", "remastered", true},
		{"The.Matrix.1999.REPACK.Criterion.Collection.1080p.WEB-DL.H.264-GRP", "", true},
		{"The.Matrix.1999.Unrated.Directors.Cut.1080p.BluRay.x264-GRP", "Unrated", true},
		{"The.Matrix.Extended.Cut.1999.1080p.BluRay.x264-GRP", "", false},
		{"The.Final.Cut.2004.1080p.BluRay.x264-GRP", "", false},
		{"The.Matrix.1999.Bootleg.Cut.1080p.BluRay.x264-GRP", "", false},
		{"The.Matrix.1999.IMAX.1080p.Extended.BluRay.x264-GRP", "", false},
	} {
		if got, sure := editionOf(c.name); got != c.want || sure != c.sure {
			t.Errorf("%s: %q %v", c.name, got, sure)
		}
	}
}
