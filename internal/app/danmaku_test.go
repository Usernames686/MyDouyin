package app

import (
	"fmt"
	"testing"
	"time"

	"douyin/internal/bili"
	"douyin/internal/dy"
	"douyin/internal/hg"
	"douyin/internal/rr"

	"github.com/egoist/mygo/ui"
)

func TestDanmakuFieldPruneBounded(t *testing.T) {
	t.Parallel()
	a := &app{}
	var f dmField

	const total = 10000
	list := make([]dy.Danmaku, total)
	for i := range total {
		list[i] = dy.Danmaku{
			At:   time.Duration(i) * 100 * time.Millisecond,
			Text: fmt.Sprintf("弹幕内容-%d", i),
		}
	}

	const flightDur = 8 * time.Second
	for step := 1; step <= total/10; step++ {
		at := time.Duration(step) * time.Second
		flyDanmakuIn(a, &f, list, sameDanmaku, at, 1280, 720, flightDur, dmPointer{})
		if len(f.lane) > dmPruneLaneLimit {
			t.Fatalf("at %v: len(f.lane) = %d, want <= %d", at, len(f.lane), dmPruneLaneLimit)
		}
		if len(f.group) > dmPruneLaneLimit {
			t.Fatalf("at %v: len(f.group) = %d, want <= %d", at, len(f.group), dmPruneLaneLimit)
		}
		if len(f.repeat) > dmPruneRepeatLimit {
			t.Fatalf("at %v: len(f.repeat) = %d, want <= %d", at, len(f.repeat), dmPruneRepeatLimit)
		}
	}

	// Verify held comments are preserved by prune until released.
	heldDM := dy.Danmaku{At: 0, Text: "悬停保留弹幕"}
	f.lane[heldDM] = 0
	f.group[heldDM] = &dmGroup{d: heldDM, n: 1}
	f.held = map[dy.Danmaku]*dmHeld{heldDM: {since: time.Second, still: true}}
	f.prune(2000*time.Second, flightDur)
	if _, ok := f.lane[heldDM]; !ok {
		t.Fatal("prune removed held comment from f.lane")
	}
	if _, ok := f.group[heldDM]; !ok {
		t.Fatal("prune removed held comment from f.group")
	}
	delete(f.held, heldDM)
	f.prune(2000*time.Second, flightDur)
	if _, ok := f.lane[heldDM]; ok {
		t.Fatal("prune failed to remove expired unheld comment from f.lane")
	}
	if _, ok := f.group[heldDM]; ok {
		t.Fatal("prune failed to remove expired unheld comment from f.group")
	}
}

func TestBiliLiveDanmakuTrimPrunesField(t *testing.T) {
	t.Parallel()
	a := &app{}
	lp := &biliLivePlayer{
		startedAt: time.Now().Add(-20 * time.Minute),
	}

	const total = biliLiveMaxMessages * 4
	for i := range total {
		// Advance startedAt backwards so each event has a monotonically increasing `at`.
		lp.startedAt = lp.startedAt.Add(-200 * time.Millisecond)
		a.biliHandleLiveEvent(lp, bili.LiveEvent{
			Kind:  bili.LiveEventDanmaku,
			User:  "观众",
			Text:  fmt.Sprintf("直播弹幕-%d", i),
			Color: 0xFFFFFF,
		})
		if i%20 == 0 {
			at := time.Since(lp.startedAt)
			flyDanmakuArea(a, &lp.dm, lp.screenDMs, func(d bili.Danmaku) dy.Danmaku {
				return dy.Danmaku{At: d.At, Text: d.Text}
			}, at, 1280, 720, dmPointer{})
		}
	}

	if len(lp.screenDMs) > biliLiveMaxMessages {
		t.Fatalf("len(lp.screenDMs) = %d, want <= %d", len(lp.screenDMs), biliLiveMaxMessages)
	}
	if len(lp.dm.lane) > biliLiveMaxMessages {
		t.Fatalf("len(lp.dm.lane) = %d, want <= %d", len(lp.dm.lane), biliLiveMaxMessages)
	}
	if len(lp.dm.group) > biliLiveMaxMessages {
		t.Fatalf("len(lp.dm.group) = %d, want <= %d", len(lp.dm.group), biliLiveMaxMessages)
	}
	if len(lp.dm.repeat) > dmPruneRepeatLimit {
		t.Fatalf("len(lp.dm.repeat) = %d, want <= %d", len(lp.dm.repeat), dmPruneRepeatLimit)
	}
}

func TestDanmakuClearCanvasesOnModeSwitchAndStop(t *testing.T) {
	t.Parallel()
	a, _, _ := newBiliTestApp(t, &stubBiliService{})
	seedCaches := func() {
		sh := a.danmakuText("测试弹幕画布释放")
		if a.dmSprites.m == nil {
			a.dmSprites.m = map[*dmShaped]*dmSprite{}
		}
		a.dmSprites.m[sh] = &dmSprite{sh: sh}
		a.danmakuBadge(2)
		a.danmakuBadge(12)
		if len(a.dmSprites.m) == 0 || len(a.dmBadges) == 0 {
			t.Fatal("failed to seed dmSprites and dmBadges")
		}
	}
	assertCleared := func(what string) {
		t.Helper()
		if len(a.dmSprites.m) != 0 {
			t.Fatalf("%s left %d dmSprites retained", what, len(a.dmSprites.m))
		}
		if len(a.dmBadges) != 0 {
			t.Fatalf("%s left %d dmBadges retained", what, len(a.dmBadges))
		}
	}

	// Direct clearDanmakuCanvases clears both sprites and badges.
	seedCaches()
	a.clearDanmakuCanvases()
	assertCleared("clearDanmakuCanvases")

	// Switching modes clears both sprites and badges.
	seedCaches()
	a.switchMode(modeBili)
	assertCleared("switchMode")

	// Stopping players clears both sprites and badges.
	seedCaches()
	a.biliStopPlayer()
	assertCleared("biliStopPlayer")

	seedCaches()
	a.biliStopLive()
	assertCleared("biliStopLive")

	seedCaches()
	a.rrStopPlayer()
	assertCleared("rrStopPlayer")

	seedCaches()
	a.hgStopPlayer()
	assertCleared("hgStopPlayer")
}

func TestHGFeedReplacementReleasesDanmakuCanvases(t *testing.T) {
	comments := []hg.Danmaku{
		{At: time.Second, Text: "重叠弹幕"},
		{At: 1100 * time.Millisecond, Text: "重叠弹幕"},
	}
	old := &hgPlayer{
		series:   hg.Series{ID: "old"},
		episodes: []hg.Episode{{ID: "old-ep"}},
		feed:     true,
		pl:       players{vp: &fakeHGVideoPlayer{dur: time.Minute, pos: 2 * time.Second}},
		danmaku:  comments,
	}
	a := withRoots(&app{mode: modeHongguo, pages: []*page{stub("feed", 1)}, hg: &hgApp{player: old}})
	now := time.Now()
	a.now = func() time.Time { return now }
	tt := ui.NewTesterWith(func(c *ui.Context) { a.hgStage(c, a.hg, a.hg.player) }, 640, 360, ui.TesterOptions{Now: now})
	a.now = tt.Now
	sh := a.danmakuText(comments[0].Text)
	badgeKey := dmBadgeKey{n: 2, size: a.danmakuStyle().Size}
	sprite, badge := a.dmSprites.m[sh], a.dmBadges[badgeKey]
	if sprite == nil || sprite.cv == nil || badge == nil || badge.cv == nil {
		t.Fatal("first drama did not paint sprite and badge canvases")
	}

	a.hgFeedOpen(hg.Series{ID: "next"})
	next := a.hg.player
	if next == old || next.series.ID != "next" || !next.feed {
		t.Fatal("刷剧 did not replace the drama player")
	}
	if len(a.dmSprites.m) != 0 || len(a.dmBadges) != 0 {
		t.Errorf("replacing the drama retained %d sprites and %d badges", len(a.dmSprites.m), len(a.dmBadges))
	}

	next.episodes = []hg.Episode{{ID: "next-ep"}}
	next.pl.vp = &fakeHGVideoPlayer{dur: time.Minute, pos: 2 * time.Second}
	next.danmaku = comments
	tt.Frame()
	newSprite, newBadge := a.dmSprites.m[sh], a.dmBadges[badgeKey]
	if newSprite == nil || newSprite.cv == nil || newSprite.cv == sprite.cv ||
		newBadge == nil || newBadge.cv == nil || newBadge.cv == badge.cv {
		t.Fatal("the new drama did not paint with fresh sprite and badge canvases")
	}
}

// delayedSeekPlayer keeps the pre-seek clock visible until the test completes the seek.
type delayedSeekPlayer struct{ fakeHGVideoPlayer }

func (p *delayedSeekPlayer) Seek(target time.Duration) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.seeks = append(p.seeks, target)
	p.seeking = true
}

func (p *delayedSeekPlayer) completeSeek() {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.pos = p.seeks[len(p.seeks)-1]
	p.seeking = false
}

func TestLongVideoReplayResetsDanmakuLanes(t *testing.T) {
	const end = 12 * time.Minute
	opening := dy.Danmaku{At: time.Second, Text: "片头弹幕"}
	comments := []dy.Danmaku{opening}
	for i := range dmLanesMax {
		comments = append(comments, dy.Danmaku{At: end - time.Second, Text: fmt.Sprintf("片尾弹幕-%d", i)})
	}

	for _, name := range []string{"Bilibili", "Hongguo", "Renren"} {
		t.Run(name, func(t *testing.T) {
			vp := &delayedSeekPlayer{fakeHGVideoPlayer: fakeHGVideoPlayer{dur: end}}
			a := withRoots(&app{pages: []*page{stub("feed", 1)}, dmMergeOff: true})
			var dm *dmField
			var replay func()
			var stage func(*ui.Context)
			switch name {
			case "Bilibili":
				bp := &biliPlayer{video: bili.Video{BVID: "BV1replay"}, pl: players{vp: vp}, finished: true, paused: true}
				for _, d := range comments {
					bp.danmaku = append(bp.danmaku, bili.Danmaku{At: d.At, Text: d.Text})
				}
				a.mode, a.bili = modeBili, &biliApp{player: bp}
				dm, replay = &bp.dm, a.biliTogglePlay
				stage = func(c *ui.Context) { a.biliStage(c, a.bili, bp, false) }
			case "Hongguo":
				hp := &hgPlayer{episodes: []hg.Episode{{ID: "ep1"}}, pl: players{vp: vp}, finished: true, paused: true}
				for _, d := range comments {
					hp.danmaku = append(hp.danmaku, hg.Danmaku{At: d.At, Text: d.Text})
				}
				a.mode, a.hg = modeHongguo, &hgApp{player: hp}
				dm, replay = &hp.dm, a.hgTogglePlay
				stage = func(c *ui.Context) { a.hgStage(c, a.hg, hp) }
			case "Renren":
				rp := &rrPlayer{drama: rr.Drama{ID: "rr1"}, pl: players{vp: vp}, finished: true, paused: true}
				for _, d := range comments {
					rp.danmaku = append(rp.danmaku, rr.Danmaku{At: d.At, Text: d.Text})
				}
				a.mode, a.rr = modeRenren, &rrApp{player: rp}
				dm, replay = &rp.dm, a.rrTogglePlay
				stage = func(c *ui.Context) { a.rrStage(c, a.rr, rp, false) }
			}

			now := time.Now()
			a.now = func() time.Time { return now }
			tt := ui.NewTesterWith(stage, 640, 360, ui.TesterOptions{Now: now})
			a.now = tt.Now
			vp.setPos(end)
			tt.Frame()
			if dm.lanes == 0 {
				t.Fatal("ending danmaku never laid out")
			}
			for lane, tail := range dm.tail[:dm.lanes] {
				if !tail.used || tail.at != end-time.Second {
					t.Fatalf("closing comments did not fill lane %d", lane)
				}
			}

			replay()
			if !vp.Seeking() || vp.Position() != end || len(vp.seeks) != 1 || vp.seeks[0] != 0 {
				t.Fatal("replay did not start a pending seek from the end to zero")
			}
			tt.Frame() // The old position is still visible when the overlay paints.
			vp.completeSeek()
			tt.Frame()
			vp.setPos(2 * time.Second)
			tt.Frame()

			lane, placed := dm.lane[opening]
			withDanmaku := tt.Image()
			a.dmOff = true
			tt.Frame()
			withoutDanmaku := tt.Image()
			pixels := 0
			laneY := dmTop + max(0, lane)*a.dmLaneHeight()
			for y := laneY; y < laneY+a.dmLaneHeight(); y++ {
				for x := 0; x < withDanmaku.Bounds().Dx(); x++ {
					if withDanmaku.RGBAAt(x, y) != withoutDanmaku.RGBAAt(x, y) {
						pixels++
					}
				}
			}
			if !placed || lane < 0 || lane >= dm.lanes || pixels == 0 {
				t.Fatalf("opening danmaku after replay: placed=%v lane=%d painted pixels=%d", placed, lane, pixels)
			}
			t.Logf("opening danmaku after replay: lane=%d painted pixels=%d", lane, pixels)
		})
	}
}
