package main

import (
	"encoding/json"
	"testing"
	"time"
)

func TestSteps(t *testing.T) {
	s := &Server{}
	page := []byte(`{"totalRecords":2,"records":[{"downloadId":"SABnzbd_nzo_a","trackedDownloadState":"downloading"},{"downloadId":"b","trackedDownloadState":"downloading"}]}`)
	if string(s.withSteps(page)) != string(page) {
		t.Fatal("changed without a step")
	}
	s.steps.Store("SABNZBD_NZO_A", sabStep("Extracting"))
	var got struct {
		TotalRecords int
		Records      []struct{ Step, TrackedDownloadState string }
	}
	if err := json.Unmarshal(s.withSteps(page), &got); err != nil || got.TotalRecords != 2 || got.Records[0].Step != "unpacking" || got.Records[0].TrackedDownloadState != "downloading" || got.Records[1].Step != "" {
		t.Fatal(err, got)
	}
	var list []struct{ Step string }
	if err := json.Unmarshal(s.withSteps([]byte(`[{"downloadId":"SABnzbd_nzo_a","trackedDownloadState":"downloading"},{"downloadId":"SABnzbd_nzo_a","trackedDownloadState":"importBlocked"}]`)), &list); err != nil || list[0].Step != "unpacking" || list[1].Step != "" {
		t.Fatal(err, list)
	}
	if sabStep("Failed") != "" || sabStep("Completed") != "saving" || sabStep("QuickCheck") != "checking" {
		t.Fatal("the steps of SABnzbd aren't read right")
	}
}

func TestPace(t *testing.T) {
	r := &newsReader{v: &newsVideo{Size: 1 << 30}}
	at := time.Now()
	for range 31 {
		r.pace(1 << 20)
	}
	if time.Since(at) > 50*time.Millisecond {
		t.Fatal("the start is held back")
	}
	for range 13 { // the first two seconds of it are given at once
		r.pace(1 << 20)
	}
	if took := time.Since(at); took < 500*time.Millisecond || took > 3*time.Second {
		t.Fatal("not held back right:", took)
	}
	r.at = 5
	r.Seek(9, 0)
	if r.read != 0 {
		t.Fatal("a skip starts at full speed")
	}
}
