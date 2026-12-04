package core

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sync"
)

// Settings are the TV's own (GET/PUT /api/v1/settings).
type Settings struct {
	Theme             string   `json:"theme"` // dark oled
	ProxyURL          string   `json:"proxyUrl"`
	SkipLive          bool     `json:"skipLive"`
	AutoNext          bool     `json:"autoNext"`
	Danmaku           bool     `json:"danmaku"`
	DanmakuDensity    float64  `json:"danmakuDensity"` // 0..1 share of comments shown
	DanmakuSize       float64  `json:"danmakuSize"`    // scale, 1 standard
	DanmakuOpacity    float64  `json:"danmakuOpacity"`
	DanmakuArea       float64  `json:"danmakuArea"` // share of the screen's height from the top
	DanmakuBlock      []string `json:"danmakuBlock"`
	Subtitles         bool     `json:"subtitles"`
	SubtitleBilingual bool     `json:"subtitleBilingual"`
	SubtitleSize      float64  `json:"subtitleSize"`
	OLEDBlack         bool     `json:"oledBlack"` // pure black instead of the blurred ambience beside 9:16
	SkipIntroOutro    bool     `json:"skipIntroOutro"`
	TikTokRegion      string   `json:"tiktokRegion"`
	DefaultMode       Mode     `json:"defaultMode"`
}

var defaultSettings = Settings{
	Theme: "dark", AutoNext: true, Danmaku: true, DanmakuDensity: 1, DanmakuSize: 1,
	DanmakuOpacity: 0.85, DanmakuArea: 0.35, Subtitles: true, SubtitleBilingual: true,
	SubtitleSize: 1, SkipIntroOutro: true, DefaultMode: ModeTVBox, TikTokRegion: "US",
}

// settingsStore keeps Settings in a file, written whole on each change.
type settingsStore struct {
	path string
	mu   sync.Mutex
	s    Settings
}

func openSettings(path string) *settingsStore {
	st := &settingsStore{path: path, s: defaultSettings}
	if b, err := os.ReadFile(path); err == nil {
		_ = json.Unmarshal(b, &st.s) // a damaged file leaves the defaults
	}
	if st.s.TikTokRegion == "" { // saved empty before it had a default
		st.s.TikTokRegion = defaultSettings.TikTokRegion
	}
	return st
}

func (st *settingsStore) Get() Settings {
	st.mu.Lock()
	defer st.mu.Unlock()
	s := st.s
	s.DanmakuBlock = append([]string(nil), s.DanmakuBlock...)
	return s
}

// Patch applies the fields patch names over the current settings, saves,
// and returns the old and new.
func (st *settingsStore) Patch(patch []byte) (old, cur Settings, err error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	old = st.s
	next := st.s
	if err := json.Unmarshal(patch, &next); err != nil {
		return old, old, errBadRequest("设置格式不对：" + err.Error())
	}
	if next.DefaultMode != "" {
		if _, ok := parseMode(string(next.DefaultMode)); !ok {
			return old, old, errBadRequest("未知模式：" + string(next.DefaultMode))
		}
	}
	if err := st.write(next); err != nil {
		return old, old, err
	}
	st.s = next
	return old, next, nil
}

func (st *settingsStore) write(s Settings) error {
	if st.path == "" {
		return nil
	}
	b, err := json.MarshalIndent(s, "", "  ")
	if err != nil {
		return err
	}
	return writeFileAtomic(st.path, b)
}

func writeFileAtomic(path string, data []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		return errors.Join(err, os.Remove(tmp))
	}
	return nil
}
