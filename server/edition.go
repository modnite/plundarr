package main

import (
	"regexp"
	"strings"
)

// The editions that Radarr was asked about, and what it makes of each when it comes after the year. Anything else that looks like
// one, or one in the film's own title, is for Radarr to judge.
var editions = func() map[string]string {
	m := map[string]string{}
	for _, x := range strings.Split("Extended|Extended Cut|Extended Edition|Extended Version|Extended Directors Cut|Extended Theatrical Cut|Extended Remastered|Extended Unrated|Extended Uncut|Extended Collectors Edition|"+
		"Unrated|Uncut|Uncensored|Theatrical|Theatrical Cut|Theatrical Edition|Theatrical Version|Theatrical Uncut|IMAX|Remastered|Restored|Directors Cut|Director's Cut|Directors Edition|"+
		"25th Anniversary|25th Anniversary Edition|40th Anniversary Edition|Final Cut|Final Edition|Ultimate Cut|Ultimate Edition|Ultimate Extended Edition|Ultimate Collectors Edition|Collectors Edition|Collector's Edition|"+
		"Collectors Cut|Special Edition|Special Cut|Assembly Cut|Despecialized|Despecialized Edition|Open Matte|Fan Edit|Fanedit|2in1|3in1|4in1|Diamond Edition|Signature Edition", "|") {
		m[strings.ToLower(x)] = ""
	}
	for x, as := range map[string]string{"Unrated Edition": "Unrated", "Unrated Directors Cut": "Unrated", "Unrated Extended": "Unrated", "Unrated Version": "Unrated", "Unrated Cut": "Unrated", "Uncut Version": "Uncut",
		"Uncensored Cut": "Uncensored", "IMAX Edition": "IMAX", "IMAX Enhanced": "IMAX", "Open Matte Edition": "Open Matte", "2in1 Edition": "2in1", "Remastered Edition": "Remastered", "Remastered Extended": "Remastered",
		"4K Remastered": "Remastered", "Digitally Remastered": "Remastered", "Hybrid Remastered": "Remastered", "Restored Edition": "Restored", "Restored Cut": "Restored", "The Final Cut": "Final Cut",
		"2K Remaster": "-", "Remaster": "-", "Restoration": "-", "4K Restoration": "-", "Anniversary": "-", "Anniversary Edition": "-", "Criterion": "-", "Criterion Collection": "-", "Criterion Edition": "-", "Limited Edition": "-",
		"Platinum Edition": "-", "Deluxe Edition": "-", "Alternate Cut": "-", "Rogue Cut": "-", "Definitive Edition": "-"} {
		m[strings.ToLower(x)] = as
	}
	return m
}()

var (
	editionYear  = re(`[ ._(\[](?:19|20)\d\d(?:$|[ ._)\]])`)
	editionWords = regexp.MustCompile(`[^ ._()\[\]-]+`)
)

// editionOf reads the edition in a release's name. It isn't sure when it is one Radarr wasn't asked about.
func editionOf(name string) (edition string, sure bool) {
	if !oddEdition.MatchString(name) {
		return "", true
	}
	at := editionYear.FindAllStringIndex(name, -1)
	if len(at) != 1 || oddEdition.MatchString(name[:at[0][0]+1]) {
		return "", false
	}
	rest := name[at[0][1]:]
	words := editionWords.FindAllStringIndex(rest, -1)
	for i := range words {
		for j := min(len(words), i+4); j > i; j-- {
			said := make([]string, 0, 4)
			for _, w := range words[i:j] {
				said = append(said, rest[w[0]:w[1]])
			}
			as, known := editions[strings.ToLower(strings.Join(said, " "))]
			if !known {
				continue
			}
			if oddEdition.MatchString(rest[:words[i][0]]) || oddEdition.MatchString(rest[words[j-1][1]:]) {
				return "", false
			}
			switch {
			case as == "-":
				return "", true
			case as == "":
				return strings.Join(said, " "), true
			}
			if k := strings.Index(strings.ToLower(strings.Join(said, " ")), strings.ToLower(as)); k >= 0 {
				as = strings.Join(said, " ")[k : k+len(as)] // written the way the release does
			}
			return as, true
		}
	}
	return "", false
}
