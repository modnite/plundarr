package main

import (
	"regexp"
	"slices"
	"strconv"
	"strings"
)

// Radarr and Sonarr read what a release is from its name. Plundarr reads the usual names itself, which saves a question for
// every release. A name it isn't sure about is still read by them.

// released is what a release's name says.
type released struct {
	Title    string // as written, with spaces
	Year     int
	Season   int // -1 when it doesn't say
	Episodes []int
	Running  int  // counted through all seasons, the way fansubs do
	Whole    bool // a whole season
	Odd      bool // numbered or dated in another way than S01E02, so Sonarr has to read it
	Quality  foundQuality
	Source   string
	Version  int
	Repack   bool
	Group    string
}

func re(s string) *regexp.Regexp { return regexp.MustCompile(`(?i)` + s) }

// A mark stands on its own between dots, spaces or brackets.
func mark(s string) *regexp.Regexp {
	return re(`(?:^|[^a-z0-9])(?:` + s + `)(?:$|[^a-z0-9])`)
}

var (
	nameSize = []struct {
		size int
		is   *regexp.Regexp
	}{
		{2160, mark(`2160[pi]|3840x2160`)},
		{1080, mark(`(?:bd)?1080[pi]|1920x1080|1440p|fhd|4kto1080p`)},
		{720, mark(`(?:bd)?720[pi]|1280x720|960p`)},
		{576, mark(`576[pi]`)},
		{540, mark(`540p`)},
		{480, mark(`480[pi]|640x480|848x480`)},
		{360, mark(`360p`)},
	}
	nameSource = []struct {
		source string
		is     *regexp.Regexp
	}{
		{"bluray", mark(`blu-?ray|bd(?:1080|720)p|hd-?dvd|hddvd-?rip|bd|bdiso|uhd2bd|bd(?:25|50|66|100)`)},
		{"webdl", mark(`web[-_. ]?dl(?:mux)?|webhd|(?:amazon|amzn|nf|dsnp|atvp|hmax|hulu|pcok|itunes|netflix)hd|(?:amzn|nf|dp|dsnp|atvp|hmax|cr|hulu|pcok|max|pmtp|stan|it|adn|ip|atv)[-_. ]web(?:[-_. ]?dl)?`)},
		{"webrip", mark(`web-?rip|web[-_. ]?mux`)},
		{"hdtv", mark(`hdtv|hd[-_. ]tv`)},
		{"bdrip", mark(`bd[-_. ]?rip|bdlight|hd[-_. ]?dvd[-_. ]?rip|uhd[-_. ]?bd[-_. ]?rip`)},
		{"brrip", mark(`br[-_. ]?rip`)},
		{"dvdr", mark(`\d?x?m?dvd-?[r59]|full[-_. ]dvd`)},
		{"dvd", mark(`dvd(?:rip)?|xvidvd`)},
		{"dsr", mark(`dsr|ws[-_. ]dsr|dsr[-_. ]ws|dsrip`)},
		{"screener", mark(`(?:dvd|bd|web|hd)?-?(?:scr|screener|dvdscr|dvdscreener)`)},
		{"cam", mark(`(?:hd|hq|new)?-?cam(?:rip)?`)},
		{"telesync", mark(`(?:hd|hq)?-?ts(?:rip)?|telesynch?|pdvd|predvdrip`)},
		{"telecine", mark(`(?:hd)?-?tc(?:rip)?|telecine`)},
		{"workprint", mark(`workprint|wp`)},
		{"regional", mark(`r[0-9]`)},
		{"tv", mark(`tv[-_. ]?rip|pdtv|sdtv|satrip`)},
	}
	nameWeb    = re(`\[web\]|[(\[]web[-. ]\d{3,4}p|[a-z0-9][. ]web[. ](?:[xh][ .]?26[45]|hevc|avc|ddp?5[. ]1)|[. ]web$|(?:1080|2160)p[-. ]web[-. ]|[-. ]web[-. ](?:1080|2160|720)p|\s/\sweb\s/\s`)
	nameWebTV  = re(`720p[-. ]web[-. ]`)
	nameTVDVD  = mark(`dvd-r|ntsc|pal`)
	nameWebRip = mark(`(?:1080|2160)p[-. ]web-rip`)
	nameWebRTV = mark(`720p[-. ]web-rip`)
	nameUHD    = mark(`uhd|4k[-_. ](?:bd|uhd|hevc)|(?:bd|uhd|hevc)[-_. ]4k`)
	nameUHD265 = mark(`4k[-_. ]h\.265`)
	nameUHDone = mark(`4k[-_. ]h265`)
	nameBD     = mark(`bd(?:25|50|66|100)`)
	nameCodec  = re(`\b(?:x264|h264|xvid|divx)\b`)
	nameFull   = mark(`complete[-_. ](?:uhd[-_. ])?blu-?ray`)
	name1080i  = mark(`1080i`)
	nameEdit   = re(`[-_. ]+\(?(?:the[-_. ])?(?:unrated|uncut|uncensored|extended|theatrical|imax|remastered|restored|open[-_. ]matte|(?:director'?s?|final|ultimate|collector'?s?|assembly|fan)[-_. ](?:cut|edition|edit)|special[-_. ]edition|\d{2,3}(?:th|st|nd|rd)[-_. ]anniversary(?:[-_. ]edition)?|criterion)(?:[-_. ](?:cut|edition|version))?\)?$`)
	nameBare   = mark(`bd`)
	nameNotAll = re(`[^a-z0-9](?:parte?|vol(?:ume)?|ep?|episodes?|pt|disc|disk|cd|dvd|extras?|bonus|special)[-_. ]?\d|[^a-z0-9](?:specials?|extras?|bonus|sub-?pack|subs?-?pack|trailers?|sample|nc-?op|nc-?ed|making|finale|premiere|ova|oad)(?:$|[^a-z0-9])|[^a-z0-9](?:s|season[-_. ]?)\d{1,2}[-_. ([]+\d{1,3}(?:$|[^0-9a-z.])`)
	nameFile   = re(`\.[a-z0-9]{2,4}$`)
	nameTwo    = re(`s\d{1,3}e\d{1,4}.*[^a-z0-9]s\d{1,3}[-_. ]?e\d{1,4}`)
	nameCount  = regexp.MustCompile(` - `)
	nameKnown  = re(`(?:^|[^a-z0-9])(YTS[. ]?(?:MX|LT|AG|AM|BZ|GG)?|YIFY|RARBG|VARYG|Tigole|Joy|QxR|FreetheFish|Silence|Vyndros|E[. ]N[. ]D)\]?\s*$`)
	nameRemux  = mark(`(?:bd|uhd)?[-_. ]?remux`)
	nameDisc   = mark(`avc|vc-?1|mpeg-?2`)
	nameHEVCs  = mark(`hevc`)
	nameMade   = mark(`[xh][-_. ]?26[45]`)
	nameRaw    = mark(`mpeg[-_. ]?2|raw[-_. ]?hd`)
	nameProper = mark(`proper`)
	nameRepack = mark(`repack\d?|rerip\d?`)
	nameNumber = re(`(?:^|[^a-z0-9])(?:repack|rerip)(\d)(?:$|[^a-z0-9])`)
	nameVer    = re(`\d[-._ ]?v(\d)(?:$|[^a-z0-9])|\[v(\d)\]|repack(\d)`)
	nameReal   = regexp.MustCompile(`\bREAL\b`)

	nameEpisode = re(`^(.*?)(?:^|[^a-z0-9])s(\d{1,4})[-_. ]?((?:e\d{1,4}(?:[-_. ]?(?:e|-e|-)\d{1,4})*))(?:$|[^0-9a-z]|v\d)`)
	nameSeason  = re(`^(.*?)(?:^|[^a-z0-9])(?:s|season[-_. ]?|saison[-_. ]?)(\d{1,4})(?:$|[^0-9a-z])`)
	nameCross   = re(`^(.*?)(?:^|[^a-z0-9])(\d{1,2})x(\d{2,3})(?:$|[^0-9a-z])`)
	nameSpan    = re(`(?:^|[^a-z0-9])s\d{1,3}[-_. ]?(?:-|to|&)[-_. ]?s?\d{1,3}(?:$|[^0-9a-z])`)
	nameDate    = regexp.MustCompile(`(?:^|\D)((?:19|20)\d\d)[-_. ](\d\d)[-_. ](\d\d)(?:$|\D)`)
	nameYear    = regexp.MustCompile(`(?:^|[^0-9a-zA-Z])((?:19|20)\d\d)\b`)
	nameNumbers = regexp.MustCompile(`\d+`)
	nameTag     = regexp.MustCompile(`^\[[^\]]*\][-_. ]*`)
	nameRunning = re(`^\[([^\]]+)\][ _]*([^\[\]]*?[^\[\] _-])(?:[ _]-[ _]|[ _])(\d{2,3})(?:v\d)?(?: end)?((?:[ _]*[\[(][^\[\]()]*[\])])+)$`)
	nameTimes   = re(`(?:\d(?:st|nd|rd|th) season|[ _]-$|\d$|[ _]\d+[ _]*[-~]|[ _]s\d+[ _]*-?$)`)
	nameSite    = re(`^(?:\[\s*)?(?:www\.)?[-a-z0-9]{2,40}\.(?:com|org|net|to|in|io|cc|me|tv|xyz|ms|lol|mov|re|li)(?:\s*\])?\s*[-_ ]+\s*`)
	nameEnding  = re(`\.(?:mkv|mp4|avi|m4v|nzb|ts|wmv|torrent)$`)
	nameGroup   = regexp.MustCompile(`-((?:[A-Za-z][A-Za-z0-9]*-(?:Raws|raws|TAoE)|[A-Za-z0-9]+)(?:_[A-Za-z0-9]+)?)(?:\s*[\[({][^\])}]*[\])}])*\s*$`)
	nameTail    = re(`(?:-(?:rp|1|nzbgeek|obfuscated|obfuscation|scrambled|sample|pre|postbot|xpost|rakuv?[a-z0-9]*|whiterev|buymore|asrequested|alternativetorequested|gerov|z0ids3n|chamele0n|4p|4planet|altezachen|repackpost))+$`)
	nameNoGroup = re(`^(?:\d+p?|dl|rip|hd|ma|es|ex|web|x26[45]|h26[45]|ray|audio|dual|multi|[0-9]+bit|s\d+e?\d*|e\d+)$`)
)

type qualityName struct {
	id   int
	name string
	size int
}

// The two number a few qualities in their own way.
var filmQualities = map[string]qualityName{
	"unknown": {0, "Unknown", 0}, "workprint": {24, "WORKPRINT", 0}, "cam": {25, "CAM", 0}, "telesync": {26, "TELESYNC", 0}, "telecine": {27, "TELECINE", 0},
	"regional": {29, "REGIONAL", 480}, "screener": {28, "DVDSCR", 480}, "sdtv": {1, "SDTV", 480}, "dvd": {2, "DVD", 0}, "dvdr": {23, "DVD-R", 480},
	"webdl480": {8, "WEBDL-480p", 480}, "webrip480": {12, "WEBRip-480p", 480}, "bluray480": {20, "Bluray-480p", 480}, "bluray576": {21, "Bluray-576p", 576},
	"remux1080": {30, "Remux-1080p", 1080}, "remux2160": {31, "Remux-2160p", 2160}, "disc": {22, "BR-DISK", 1080},
}

var showQualities = map[string]qualityName{
	"unknown": {0, "Unknown", 0}, "sdtv": {1, "SDTV", 480}, "dvd": {2, "DVD", 480}, "webdl480": {8, "WEBDL-480p", 480}, "webrip480": {12, "WEBRip-480p", 480},
	"bluray480": {13, "Bluray-480p", 480}, "bluray576": {22, "Bluray-576p", 576}, "remux1080": {20, "Bluray-1080p Remux", 1080}, "remux2160": {21, "Bluray-2160p Remux", 2160},
}

var bothQualities = map[string]qualityName{
	"hdtv720": {4, "HDTV-720p", 720}, "webdl720": {5, "WEBDL-720p", 720}, "webrip720": {14, "WEBRip-720p", 720}, "bluray720": {6, "Bluray-720p", 720},
	"hdtv1080": {9, "HDTV-1080p", 1080}, "webdl1080": {3, "WEBDL-1080p", 1080}, "webrip1080": {15, "WEBRip-1080p", 1080}, "bluray1080": {7, "Bluray-1080p", 1080},
	"hdtv2160": {16, "HDTV-2160p", 2160}, "webdl2160": {18, "WEBDL-2160p", 2160}, "webrip2160": {17, "WEBRip-2160p", 2160}, "bluray2160": {19, "Bluray-2160p", 2160},
	"raw": {10, "Raw-HD", 1080},
}

// readQuality says which quality a name has, and what it was made from. The odd corners are what Radarr and Sonarr answer.
func readQuality(name string, film bool) (foundQuality, string) {
	name = strings.ReplaceAll(name, "_", " ")
	size, first := 0, len(name)
	for _, x := range nameSize { // the first one in the name counts
		if at := x.is.FindStringIndex(name); at != nil && at[0] < first {
			size, first = x.size, at[0]
		}
	}
	if size == 0 && (nameUHD.MatchString(name) || nameUHDone.MatchString(name) || film && nameUHD265.MatchString(name)) {
		size = 2160
	}
	source, last := "", -1
	take := func(kind string, is *regexp.Regexp) { // the last one counts, as a title can have such a word too
		if all := is.FindAllStringIndex(name, -1); all != nil {
			if at := all[len(all)-1][0]; at > last {
				source, last = kind, at
			}
		}
	}
	for _, x := range nameSource {
		if film || !slices.Contains(filmSources, x.source) {
			take(x.source, x.is)
		}
	}
	take("webdl", nameWeb)
	if !film {
		take("webdl", nameWebTV)
		take("dvd", nameTVDVD)
	}
	if source == "webrip" && (nameWebRip.MatchString(name) || !film && nameWebRTV.MatchString(name)) {
		source = "webdl"
	}
	codec := strings.ToLower(nameCodec.FindString(name)) // the first one counts
	remux, xvid := nameRemux.MatchString(name), codec == "xvid" || codec == "divx"
	pick := "unknown"
	by := func(kind string, none string) string {
		switch {
		case size == 0:
			return none
		case size >= 720:
			return kind + strconv.Itoa(size)
		case kind == "hdtv":
			return "sdtv"
		case size == 576 && kind == "bluray":
			return "bluray576"
		}
		return kind + "480"
	}
	plain := by("hdtv", "unknown")
	if size == 0 && codec == "x264" {
		plain = "sdtv"
	}
	switch source {
	case "bluray":
		whole := nameFull.MatchString(name)
		hevc := nameHEVCs.MatchString(name)
		pick = by("bluray", "bluray720")
		switch {
		case remux && size == 0 && !xvid:
			pick = "remux1080"
		case remux && size >= 1080 && !xvid:
			pick = "remux" + strconv.Itoa(size)
		case film && nameBD.MatchString(name):
			pick = "disc"
		case !film || remux || nameMade.MatchString(name) || size == 720 || whole && mark(`xvid`).MatchString(name):
		case hevc && size == 1080 && !name1080i.MatchString(name):
		case hevc, nameDisc.MatchString(name), whole:
			pick = "disc"
		}
		if xvid && pick != "disc" {
			pick = "bluray480"
		}
	case "bdrip", "brrip":
		if pick = by("bluray", "bluray480"); !film && pick == "bluray576" {
			pick = "bluray480"
		}
	case "webdl":
		pick = by("webdl", "webdl480")
	case "webrip":
		pick = by("webrip", "webrip480")
	case "hdtv":
		if pick = by("hdtv", "sdtv"); nameRaw.MatchString(name) {
			pick = "raw"
		}
	case "tv", "dsr":
		if pick = "sdtv"; size == 720 || size == 1080 {
			pick = by("hdtv", "")
		}
	case "":
		switch {
		case !remux || size == 0:
			pick = plain
		case size >= 1080:
			pick = "remux" + strconv.Itoa(size)
		case size == 480 || size == 720:
			pick = "bluray" + strconv.Itoa(size)
		}
	default:
		pick = source
	}
	q, ok := bothQualities[pick]
	if !ok {
		list := showQualities
		if film {
			list = filmQualities
		}
		if q, ok = list[pick]; !ok {
			q = list["unknown"]
		}
	}
	var out foundQuality
	out.Quality.ID, out.Quality.Name, out.Quality.Resolution = q.id, q.name, q.size
	if q.size == 0 {
		out.Quality.Resolution = size
	}
	return out, source
}

// filmSources are only known to Radarr.
var filmSources = []string{"dvdr", "screener", "cam", "telesync", "telecine", "workprint", "regional"}

func tidyTitle(s string) string {
	s = strings.NewReplacer(".", " ", "_", " ").Replace(s)
	return strings.Trim(strings.Join(strings.Fields(s), " "), " -([{")
}

// readRelease reads a release's name.
func readRelease(name string, film bool) *released {
	whole := strings.TrimSpace(name)
	name = strings.TrimSpace(nameEnding.ReplaceAllString(strings.TrimSpace(name), ""))
	name = nameSite.ReplaceAllString(name, "")
	r := &released{Season: -1, Version: 1}
	r.Quality, r.Source = readQuality(name, film)
	odd := r.Quality.Quality.Name == "BR-DISK"
	if nameProper.MatchString(name) {
		r.Version = 2
	}
	if nameRepack.MatchString(name) {
		r.Version, r.Repack = 2, true
	}
	if m := nameVer.FindStringSubmatch(name); m != nil {
		n, _ := strconv.Atoi(m[1] + m[2] + m[3])
		if m[3] != "" {
			n++
		}
		r.Version = max(r.Version, n)
	}
	r.Quality.Revision = []byte(`{"version":` + strconv.Itoa(r.Version) + `,"real":` + strconv.Itoa(len(nameReal.FindAllString(name, -1))) + `,"isRepack":` + strconv.FormatBool(r.Repack) + `}`)

	bare := nameTail.ReplaceAllString(name, "")
	if m := nameKnown.FindStringSubmatch(bare); m != nil {
		r.Group = m[1]
	} else if m := nameGroup.FindStringSubmatch(bare); m != nil && !nameNoGroup.MatchString(m[1]) {
		r.Group = m[1]
	} else if m := nameTag.FindString(name); m != "" {
		r.Group = strings.Trim(m, "[]-_. ")
	}

	if m := nameRunning.FindStringSubmatch(name); m != nil && !film {
		r.Title, r.Group = tidyTitle(m[2]), m[1]
		r.Running, _ = strconv.Atoi(m[3])
		r.Odd = odd || r.Title == "" || r.Running == 0 || r.Quality.Quality.ID == 0 || nameEpisode.MatchString(name) || nameSeason.MatchString(name) || nameCross.MatchString(name) || nameDate.MatchString(name) || nameTimes.MatchString(m[2])
		return r
	}

	body := nameTag.ReplaceAllString(name, "")
	if film {
		all := nameYear.FindAllStringSubmatchIndex(body, -1)
		if len(all) > 1 && all[0][2] > 1 || strings.Contains(body, "/") || nameBare.MatchString(name) {
			odd = true
		}
		for n := len(all) - 1; n >= 0; n-- { // "2012 (2009)": the last one is the year
			if all[n][2] == 0 {
				continue
			}
			r.Year, _ = strconv.Atoi(body[all[n][2]:all[n][3]])
			r.Title = tidyTitle(nameEdit.ReplaceAllString(tidyTitle(body[:all[n][2]]), ""))
			break
		}
		r.Odd = odd || r.Title == "" || r.Quality.Quality.ID == 0 && nameFile.MatchString(whole)
		return r
	}
	if m := nameEpisode.FindStringSubmatch(body); m != nil {
		r.Title = tidyTitle(m[1])
		r.Season, _ = strconv.Atoi(m[2])
		var l []int
		for _, x := range nameNumbers.FindAllString(m[3], -1) {
			n, _ := strconv.Atoi(x)
			l = append(l, n)
		}
		if len(l) == 2 && l[1] > l[0] && l[1]-l[0] < 50 {
			for n := l[0]; n <= l[1]; n++ {
				r.Episodes = append(r.Episodes, n)
			}
		} else {
			r.Episodes = l
		}
	} else if m := nameCross.FindStringSubmatch(body); m != nil {
		r.Title = tidyTitle(m[1])
		r.Season, _ = strconv.Atoi(m[2])
		n, _ := strconv.Atoi(m[3])
		r.Episodes = []int{n}
	} else if m := nameSeason.FindStringSubmatch(body); m != nil && !nameSpan.MatchString(body) {
		r.Title, r.Whole = tidyTitle(m[1]), true
		r.Season, _ = strconv.Atoi(m[2])
	}
	r.Odd = odd || r.Title == "" || r.Season > 100 || len(r.Episodes) > 1 && !slices.IsSorted(r.Episodes) || nameDate.MatchString(body) ||
		r.Season < 0 || r.Quality.Quality.ID == 0 && (r.Whole || nameFile.MatchString(whole)) || r.Whole && nameNotAll.MatchString(body) || nameTwo.MatchString(body) || nameCount.MatchString(r.Title) || strings.Contains(body, "/")
	if m := nameYear.FindStringSubmatchIndex(r.Title); m != nil && m[3] >= len(r.Title)-1 && m[2] > 1 {
		r.Year, _ = strconv.Atoi(r.Title[m[2]:m[3]])
	}
	return r
}
