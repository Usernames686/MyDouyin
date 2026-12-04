package app

import (
	"testing"
	"time"

	"douyin/internal/hg"
)

func TestHGProgressUploadKeepsPUGCAsSingleVideo(t *testing.T) {
	t.Parallel()
	acct := &fakeHGAccount{loggedIn: true, account: hg.Account{BizUserID: "1"}}
	a, _ := newHGAuthTestApp(t, acct)
	waitForUploads := func(n int) []hg.CloudProgress {
		t.Helper()
		deadline := time.Now().Add(2 * time.Second)
		for {
			if ups, _, _ := acct.snapshot(); len(ups) >= n {
				return ups
			}
			if time.Now().After(deadline) {
				t.Fatalf("waiting for %d uploads", n)
			}
			select {
			case fn := <-a.posted:
				fn()
			case <-time.After(5 * time.Millisecond):
			}
		}
	}

	// Opened from search: absent from the cloud history, typed by its detail.
	a.hgSyncProgress(hg.Series{ID: "7300000000000000101", ContentType: hg.ContentTypePUGC}, hg.Episode{ID: "7300000000000000101", Index: 1}, 10*time.Second, time.Minute, true)
	waitForUploads(1)
	// Typed only by its episode listing.
	a.hgSyncProgress(hg.Series{ID: "7300000000000000102"}, hg.Episode{ID: "7300000000000000102", Index: 1, ContentType: hg.ContentTypePUGC}, 10*time.Second, time.Minute, true)
	// A drama stays a series.
	a.hgSyncProgress(hg.Series{ID: "7300000000000000103"}, hg.Episode{ID: "7400000000000000103", Index: 2}, 10*time.Second, time.Minute, true)
	ups := waitForUploads(3)
	for i, want := range []int{hg.BookTypeSingle, hg.BookTypeSingle, 0} {
		if ups[i].BookType != want {
			t.Fatalf("upload %d BookType = %d, want %d", i, ups[i].BookType, want)
		}
	}
}

func TestHGProgressUploadQueuesDistinctSeriesAndCoalescesPerSeries(t *testing.T) {
	t.Parallel()
	acct := &fakeHGAccount{loggedIn: true, account: hg.Account{BizUserID: "1"}, uploadGo: make(chan struct{})}
	a, _ := newHGAuthTestApp(t, acct)
	waitForUploads := func(n int) []hg.CloudProgress {
		t.Helper()
		deadline := time.Now().Add(2 * time.Second)
		for {
			if ups, _, _ := acct.snapshot(); len(ups) >= n {
				return ups
			}
			if time.Now().After(deadline) {
				t.Fatalf("waiting for %d uploads", n)
			}
			select {
			case fn := <-a.posted:
				fn()
			case <-time.After(5 * time.Millisecond):
			}
		}
	}

	sA := hg.Series{ID: "7300000000000000201", EpisodeCount: 20}
	sB := hg.Series{ID: "7300000000000000202", EpisodeCount: 30}
	sC := hg.Series{ID: "7300000000000000203", EpisodeCount: 40}

	// Upload #1 for series A stays in flight while B (updated twice) and C are queued.
	a.hgSyncProgress(sA, hg.Episode{ID: "epA1", Index: 1}, 10*time.Second, time.Minute, true)
	waitForUploads(1)
	a.hgSyncProgress(sB, hg.Episode{ID: "epB1", Index: 2}, 15*time.Second, time.Minute, true)
	a.hgSyncProgress(sB, hg.Episode{ID: "epB1", Index: 2}, 25*time.Second, time.Minute, true)
	a.hgSyncProgress(sC, hg.Episode{ID: "epC1", Index: 3}, 30*time.Second, time.Minute, true)

	acct.uploadGo <- struct{}{}
	waitForUploads(2)
	acct.uploadGo <- struct{}{}
	waitForUploads(3)
	acct.uploadGo <- struct{}{}

	ups, _, _ := acct.snapshot()
	if len(ups) != 3 {
		t.Fatalf("len(uploads) = %d, want 3: %+v", len(ups), ups)
	}
	if ups[0].Series.ID != sA.ID || ups[0].Position != 10*time.Second {
		t.Fatalf("upload[0] = %+v, want %s @ 10s", ups[0], sA.ID)
	}
	if ups[1].Series.ID != sB.ID || ups[1].Position != 25*time.Second {
		t.Fatalf("upload[1] = %+v, want %s @ 25s", ups[1], sB.ID)
	}
	if ups[2].Series.ID != sC.ID || ups[2].Position != 30*time.Second {
		t.Fatalf("upload[2] = %+v, want %s @ 30s", ups[2], sC.ID)
	}
}
