package main

import (
	"encoding/json"
	"regexp"
	"strings"
)

// Radarr and Sonarr know mostly the same words for a language, but not all, and they number some languages in their own way.
// This is what they answer, not how they get there.

type languageWord struct {
	is          *regexp.Regexp
	name        string
	film, show  bool
	ofSubtitles bool // it doesn't count when it is about subtitles
}

func ownWord(s string) *regexp.Regexp {
	return regexp.MustCompile(`(?:^|[^A-Za-z0-9])(?:` + s + `)(?:$|[^A-Za-z0-9])`)
}

var languageWords = func() (l []languageWord) {
	const film, show, both = 1, 2, 3
	add := func(name string, who int, is *regexp.Regexp) {
		l = append(l, languageWord{is: is, name: name, film: who&film != 0, show: who&show != 0})
	}
	// These count inside another word too.
	for name, s := range map[string]string{"English": "english", "Spanish": "spanish", "Danish": "danish", "Dutch": "dutch", "Finnish": "finnish", "Flemish": "flemish", "Greek": "greek",
		"Hebrew": "hebrew", "Hindi": "hindi", "Hungarian": "hungarian", "Icelandic": "icelandic", "Korean": "korean", "Latvian": "latvian", "Malayalam": "malayalam",
		"Chinese": "chinese|mandarin|cantonese", "Norwegian": "norwegian", "Polish": "polish", "Portuguese": "portuguese", "Portuguese (Brazil)": "brazilian", "Russian": "russian",
		"Slovak": "slovak", "Swedish": "swedish", "Turkish": "turkish", "Ukrainian": "ukrainian", "Vietnamese": "vietnamese", "Arabic": "arabic", "Bulgarian": "bulgarian",
		"Spanish (Latino)": "latino", "Japanese": "japanese"} {
		add(name, both, re(s))
	}
	for name, s := range map[string]string{"Afrikaans": "afrikaans", "Albanian": "albanian", "Bengali": "bengali", "Kannada": "kannada", "Marathi": "marathi", "Persian": "persian",
		"Tagalog": "tagalog", "Tamil": "tamil", "Telugu": "telugu", "Thai": "thai", "Romanian": "romanian|rodubbed", "Ukrainian": "ukr", "Bulgarian": "bgaudio"} {
		add(name, film, re(s))
	}
	add("Portuguese (Brazil)", show, re(`dublado`))
	add("Ukrainian", show, re(`\bukr`))
	// And these on their own.
	for name, s := range map[string]string{"French": "french|truefrench|fr|vff|vfq|vfi|vf2|vf", "German": "german", "Italian": "ita|italian", "Catalan": "catalan", "Hebrew": "hebdub",
		"Hungarian": "hun|hundub", "Latvian": "lat|lav|lv", "Russian": "rus|ru", "Spanish": "castellano", "English": "eng", "Polish": "pldub|pllek"} {
		add(name, both, ownWord(`(?i:`+s+`)`))
	}
	for name, s := range map[string]string{"French": "fra|fre", "German": "ger", "Japanese": "jap", "Korean": "kor", "Vietnamese": "vie", "Telugu": "tel", "Mongolian": "mongolian", "Georgian": "georgian",
		"Urdu": "urdu", "Portuguese (Brazil)": "dublado"} {
		add(name, film, ownWord(`(?i:`+s+`)`))
	}
	for name, s := range map[string]string{"Spanish": "spa|esp", "Turkish": "tur", "Thai": "thai", "Romanian": "romanian|rodubbed", "Bulgarian": "bgaudio"} {
		add(name, show, ownWord(`(?i:`+s+`)`))
	}
	add("Portuguese (Brazil)", film, re(`(?:^|[^a-z0-9])pt-br(?:$|[^a-z0-9-])`))
	n := len(l)
	for name, s := range map[string]string{"Lithuanian": "LT", "Polish": "PL", "Bulgarian": "BG", "Czech": "CZ", "Slovak": "SK"} { // only in capitals
		add(name, both, ownWord(s))
	}
	for name, s := range map[string]string{"German": "DE", "Spanish": "ES", "English": "EN"} {
		add(name, film, ownWord(s))
	}
	for i := n; i < len(l); i++ {
		l[i].ofSubtitles = true
	}
	return
}()

var (
	languageSubs = re(`[^a-z0-9]((?:lt|pl|bg|cz|sk|de|es|en))([-_. ]subs?)`)
	languageTwo  = re(`(?:^|[^a-z0-9])german(?:[-_. ](?:\w|\w\w|[^w\W]\w\w|w[^e\W]\w|we[^b\W]|\w{4,}))??[-_. ]dl(?:$|[^a-z0-9])`)
	languageMore = re(`(?:^|[^a-z0-9])german(?:[-_. ]\w+)??[-_. ]ml(?:$|[^a-z0-9])`)
)

var filmLanguages = map[string]int{"English": 1, "French": 2, "Spanish": 3, "German": 4, "Italian": 5, "Danish": 6, "Dutch": 7, "Japanese": 8, "Icelandic": 9, "Chinese": 10, "Russian": 11,
	"Polish": 12, "Vietnamese": 13, "Swedish": 14, "Norwegian": 15, "Finnish": 16, "Turkish": 17, "Portuguese": 18, "Flemish": 19, "Greek": 20, "Korean": 21, "Hungarian": 22, "Hebrew": 23,
	"Lithuanian": 24, "Czech": 25, "Hindi": 26, "Romanian": 27, "Thai": 28, "Bulgarian": 29, "Portuguese (Brazil)": 30, "Arabic": 31, "Ukrainian": 32, "Persian": 33, "Bengali": 34, "Slovak": 35,
	"Latvian": 36, "Spanish (Latino)": 37, "Catalan": 38, "Tamil": 43, "Telugu": 45, "Malayalam": 48, "Kannada": 49, "Albanian": 50, "Afrikaans": 51, "Marathi": 52, "Tagalog": 53, "Urdu": 54,
	"Mongolian": 56, "Georgian": 57}

var showLanguages = map[string]int{"Arabic": 26, "Hindi": 27, "Bulgarian": 28, "Malayalam": 29, "Ukrainian": 30, "Slovak": 31, "Thai": 32, "Portuguese (Brazil)": 33, "Spanish (Latino)": 34,
	"Romanian": 35}

// readLanguages says which languages a name gives. A name that says nothing (silent) is in the title's own.
func readLanguages(name string, film bool, own json.RawMessage) (list json.RawMessage, silent bool) {
	type language struct {
		ID   int    `json:"id"`
		Name string `json:"name"`
	}
	var l []language
	seen := map[string]bool{}
	put := func(n string) {
		if seen[n] {
			return
		}
		seen[n] = true
		id, ok := filmLanguages[n]
		if other, has := showLanguages[n]; !film && has {
			id = other
		}
		if ok {
			l = append(l, language{id, n})
		}
	}
	plain := languageSubs.ReplaceAllString(name, " $2") // for those that don't count for subtitles
	for _, w := range languageWords {
		in := name
		if w.ofSubtitles {
			in = plain
		}
		if (film && w.film || !film && w.show) && w.is.MatchString(in) {
			put(w.name)
		}
	}
	var mine language
	json.Unmarshal(own, &mine)
	silent = len(l) == 0
	more := languageMore.MatchString(name)
	if more {
		put("English")
	}
	if (more || languageTwo.MatchString(name)) && !seen[mine.Name] {
		l = append(l, mine)
	}
	if len(l) == 0 {
		l = append(l, mine)
	}
	list, _ = json.Marshal(l)
	return list, silent
}

// afterTitle is the part of a name that comes after the title.
func afterTitle(name, title string) string {
	if n := strings.LastIndexAny(title, " "); n >= 0 {
		title = title[n+1:]
	}
	if at := strings.Index(name, title); at >= 0 && title != "" {
		return name[at+len(title):]
	}
	return name
}
