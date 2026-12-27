package main

import (
	"fmt"
	"reflect"
	"strings"
	"testing"
)

func TestReadErrors(t *testing.T) {
	one := `[2026-12-27 18:28:39.150 +00:00] [ERR] [16] Jellyfin.Api.Middleware.ExceptionMiddleware: Error processing request. URL "GET" "/Items/secret title".
System.InvalidOperationException: Sequence contains no elements in /data/Movies/Secret (2020).mkv
   at System.Linq.ThrowHelper.ThrowNoElementsException()
   at Jellyfin.Server.Implementations.Item.BaseItemRepository.<SaveAsync>d__12` + "`1" + `.MoveNext() in /src/a.cs:line 5
   at Emby.Server.Implementations.Library.LibraryManager.<>c__DisplayClass8_0.<<Scan>b__0>d.MoveNext()
[2026-12-27 18:28:40.150 +00:00] [INF] [16] Emby.Server.X: fine
System.Exception: not an error of ours
`
	got := map[string]*logged{}
	readErrors(strings.NewReader(one+one+"[2026-12-28 01:00:00.000 +00:00] [ERR] [2] MediaBrowser.MediaEncoding.Encoder.MediaEncoder: ffmpeg failed for /data/Secret.mkv\n"), got)
	if len(got) != 2 {
		t.Fatal(got)
	}
	for k, e := range got {
		if strings.Contains(strings.ToLower(k+fmt.Sprint(*e)), "secret") {
			t.Error("names a file:", *e)
		}
		if e.Kind == "InvalidOperationException" {
			if e.Times != 2 || e.Last != "2026-12-27" || e.Place[0] != "Jellyfin.Server.Implementations.Item.BaseItemRepository.SaveAsync" || len(e.Place) != 2 {
				t.Error(*e)
			}
		} else if !reflect.DeepEqual(*e, logged{Place: []string{"MediaBrowser.MediaEncoding.Encoder.MediaEncoder"}, Times: 1, Last: "2026-12-28"}) {
			t.Error(*e)
		}
	}
}

func TestReadConversion(t *testing.T) {
	got := map[string]int{}
	readConversion("FFmpeg.Transcode-2026-12-27_18-30-15_x.log", strings.NewReader(`{"Path":"/media/a -i b.mkv"}

/usr/lib/jellyfin-ffmpeg/ffmpeg -ss 00:01:00 -init_hw_device vaapi=va:/dev/dri/renderD128 -hwaccel vaapi -i file:"/media/Secret -f x (2021).mkv" -codec:v:0 h264_vaapi -vf "setparams=x,scale_vaapi=w=1" -codec:a:0 copy -f hls -y "/cache/a.m3u8"
`), got)
	want := map[string]int{"transcode": 1, "from the middle": 1, "hardware vaapi": 1, "video to h264_vaapi": 1, "filter scale": 1, "audio to copy": 1, "as hls": 1}
	if !reflect.DeepEqual(got, want) {
		t.Error(got)
	}
}
