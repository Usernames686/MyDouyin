package app

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"image"
	_ "image/gif"
	"image/jpeg"
	"image/png"

	"github.com/egoist/mygo/ui"
	"golang.org/x/image/draw"
)

// images loads pictures (covers, avatars) by address for the view, a few at
// a time, and keeps those shown lately: a grid scrolled far down lets the
// ones above go, and loads them again if they come back.
type images struct {
	fetch         func(url string) ([]byte, error)
	post          func(func()) // runs on the main thread, where get and sweep run
	m             map[string]*picture
	slots         chan struct{} // downloads at once
	decoding      chan struct{} // full-size source images being decoded at once
	cacheDir      string        // optional bounded disk cache of scaled cover bytes
	frame         int
	bytes         int
	releasePixels bool        // true on GPU windows: drop CPU pixels after GPU upload
	failed        func(error) // on the main thread, when a picture fails to load
	keep, budget  int         // past these many pictures or decoded bytes sweep evicts; 0 for keepPictures, pictureBudget
}

type picture struct {
	bmp      *ui.Bitmap
	loading  bool
	failed   bool // kept, so a broken address is not asked for every frame
	used     int  // the frame that last showed it
	drawn    int  // first frame (1-based) that returned bmp to the view
	released bool // ReleasePixels called after GPU upload
	bytes    int
}

const (
	keepPictures    = 48
	pictureBudget   = 12 << 20 // decoded pixels; GPU textures may hold another copy
	commentFullEdge = 1600
	wideCoverEdge   = 1760 // 精选's 16:9 cover, whole, for its big card
	pictureEdge     = 720
	coverEdge       = 640 // 精选's and 直播's covers whole: a card 2x wide needs about as much
	thumbEdge       = 320
	commentPicEdge  = 256
	avatarEdge      = 160
	emojiEdge       = 64
)

func newImages(fetch func(string) ([]byte, error), post func(func())) *images {
	return &images{fetch: fetch, post: post, m: map[string]*picture{}, slots: make(chan struct{}, 12), decoding: make(chan struct{}, 4)}
}

// get returns the picture at url decoded up to pictureEdge, nil while it loads
// or if it failed; asking starts the loading. A nil images has none, as in a
// test without a client.
func (im *images) get(url string) *ui.Bitmap {
	return im.getSized(url, pictureEdge)
}

// getSized returns the picture at url scaled to fit within maxEdge pixels on
// its longest side, keeping memory proportional to the display size.
func (im *images) getSized(url string, maxEdge int) *ui.Bitmap {
	return im.getKeyed(url, url, maxEdge)
}

// getFull returns the picture at url decoded up to commentFullEdge under a
// distinct cache key so a lightbox never reuses a 256px comment thumbnail.
func (im *images) getFull(url string) *ui.Bitmap {
	if url == "" {
		return nil
	}
	return im.getKeyed("@full:"+url, url, commentFullEdge)
}

func (im *images) getKeyed(key, url string, maxEdge int) *ui.Bitmap {
	if im == nil || url == "" {
		return nil
	}
	if maxEdge <= 0 {
		maxEdge = pictureEdge
	}
	p := im.m[key]
	if p == nil {
		select {
		case im.slots <- struct{}{}:
		default:
			return nil // the next redraw retries visible pictures; no unbounded map or queue
		}
		p = &picture{loading: true, used: im.frame}
		im.m[key] = p
		go im.load(key, url, p, maxEdge)
		return nil
	}
	p.used = im.frame
	if p.bmp == nil && !p.loading && !p.failed {
		select {
		case im.slots <- struct{}{}:
		default:
			return nil
		}
		p.loading = true
		go im.load(key, url, p, maxEdge)
		return nil
	}
	if p.bmp != nil && p.drawn == 0 {
		p.drawn = im.frame + 1
	}
	return p.bmp
}

// failedAt reports whether the picture asked for by key failed to load.
func (im *images) failedAt(key string) bool {
	if im == nil {
		return false
	}
	p := im.m[key]
	return p != nil && p.failed
}

func (im *images) load(key, url string, p *picture, maxEdge int) {
	var bmp *ui.Bitmap
	var encoded []byte
	var err error
	cacheDir := im.cacheDir
	if cached := readCoverCache(cacheDir, url, maxEdge); len(cached) > 0 {
		if b, derr := ui.DecodeBitmap(cached); derr == nil {
			bmp = b
		}
	}
	if bmp == nil {
		var raw []byte
		raw, err = im.fetch(url)
		if err == nil {
			im.decoding <- struct{}{}
			bmp, encoded, err = decodePictureEdgeBytes(raw, maxEdge)
			<-im.decoding
		}
	}
	<-im.slots
	im.post(func() {
		if im.m[key] != p {
			return
		}
		p.loading, p.bmp, p.failed = false, bmp, err != nil
		if err != nil && im.failed != nil {
			im.failed(err)
		}
		if bmp != nil {
			w, h := bmp.Size()
			p.bytes = w * h * 4
			im.bytes += p.bytes
		}
	})
	if err == nil {
		queueCoverWrite(cacheDir, url, maxEdge, encoded)
	}
}

// clear drops all cached pictures and resets accounted bytes so inactive modes
// or left photo albums release decoded bitmaps back to GC.
func (im *images) clear() {
	if im == nil {
		return
	}
	clear(im.m)
	im.bytes = 0
}

// sweep ends a frame: releases CPU pixels of bitmaps already uploaded to the
// GPU, and past keepPictures or pictureBudget evicts pictures not shown this frame.
func (im *images) sweep() {
	if im == nil {
		return
	}
	if im.releasePixels {
		for _, p := range im.m {
			if p.bmp != nil && !p.released && p.drawn > 0 && im.frame >= p.drawn {
				p.bmp.ReleasePixels()
				p.released = true
			}
		}
	}
	keep, budget := keepPictures, pictureBudget
	if im.keep > 0 {
		keep, budget = im.keep, im.budget
	}
	if len(im.m) > keep || im.bytes > budget {
		for url, p := range im.m {
			if !p.loading && p.used < im.frame {
				im.bytes -= p.bytes
				delete(im.m, url)
			}
		}
	}
	im.frame++
}

func decodePicture(data []byte) (*ui.Bitmap, error) {
	return decodePictureEdge(data, pictureEdge)
}

func decodePictureEdge(data []byte, maxEdge int) (*ui.Bitmap, error) {
	bmp, _, err := decodePictureEdgeBytes(data, maxEdge)
	return bmp, err
}

func decodePictureEdgeBytes(data []byte, maxEdge int) (*ui.Bitmap, []byte, error) {
	data = webPPreview(data)
	cfg, format, err := image.DecodeConfig(bytes.NewReader(data))
	if err != nil {
		rgba, nerr := decodeNativeImage(data, maxEdge)
		if nerr != nil {
			return nil, nil, err
		}
		var buf bytes.Buffer
		if isOpaqueRGBA(rgba) {
			err = jpeg.Encode(&buf, rgba, &jpeg.Options{Quality: 84})
		} else {
			err = png.Encode(&buf, rgba)
		}
		if err == nil {
			if bmp, derr := ui.DecodeBitmap(buf.Bytes()); derr == nil {
				return bmp, buf.Bytes(), nil
			}
		}
		return ui.NewBitmap(rgba), nil, nil
	}
	if cfg.Width <= 0 || cfg.Height <= 0 || int64(cfg.Width)*int64(cfg.Height) > 16<<20 {
		return nil, nil, fmt.Errorf("cover dimensions exceed limit: %dx%d", cfg.Width, cfg.Height)
	}
	if max(cfg.Width, cfg.Height) <= maxEdge && format != "heic" {
		bmp, derr := ui.DecodeBitmap(data)
		if derr != nil {
			return nil, nil, derr
		}
		return bmp, data, nil
	}
	img, _, err := image.Decode(bytes.NewReader(data))
	if err != nil {
		return nil, nil, err
	}
	w, h := cfg.Width, cfg.Height
	if max(w, h) > maxEdge {
		w, h = max(1, cfg.Width*maxEdge/max(cfg.Width, cfg.Height)), max(1, cfg.Height*maxEdge/max(cfg.Width, cfg.Height))
	}
	small := image.NewRGBA(image.Rect(0, 0, w, h))
	if w == img.Bounds().Dx() && h == img.Bounds().Dy() {
		draw.Copy(small, image.Point{}, img, img.Bounds(), draw.Src, nil)
	} else {
		draw.ApproxBiLinear.Scale(small, small.Bounds(), img, img.Bounds(), draw.Src, nil)
	}
	// Re-encode the downscaled image so ui.DecodeBitmap keeps only compact
	// compressed bytes and ReleasePixels can drop 100% of CPU RGBA pixels.
	var buf bytes.Buffer
	if format == "jpeg" || isOpaqueRGBA(small) {
		err = jpeg.Encode(&buf, small, &jpeg.Options{Quality: 82})
	} else {
		err = png.Encode(&buf, small)
	}
	if err == nil {
		if bmp, derr := ui.DecodeBitmap(buf.Bytes()); derr == nil {
			return bmp, buf.Bytes(), nil
		}
	}
	return ui.NewBitmap(small), nil, nil
}

// webPPreview rewrites the first frame of an animated WebP as a still WebP.
// The shared image cache keeps a single preview, as it does for a GIF.
func webPPreview(data []byte) []byte {
	const headerSize, frameHeaderSize = 30, 16
	if len(data) < headerSize || string(data[:4]) != "RIFF" || string(data[8:16]) != "WEBPVP8X" ||
		binary.LittleEndian.Uint32(data[16:20]) != 10 || data[20]&0x02 == 0 {
		return data
	}
	for chunks := data[headerSize:]; len(chunks) >= 8; {
		size := uint64(binary.LittleEndian.Uint32(chunks[4:8]))
		padded := size + size%2
		if padded > uint64(len(chunks)-8) {
			break
		}
		if string(chunks[:4]) == "ANMF" && size >= frameHeaderSize+8 {
			frame := chunks[8 : 8+size]
			imageData := frame[frameHeaderSize:]
			still := make([]byte, headerSize, headerSize+len(imageData))
			copy(still, data[:headerSize])
			still[20] = 0
			if string(imageData[:4]) == "ALPH" {
				still[20] = 0x10
			}
			copy(still[24:30], frame[6:12]) // the frame's dimensions, without its canvas offset
			still = append(still, imageData...)
			binary.LittleEndian.PutUint32(still[4:8], uint32(len(still)-8))
			return still
		}
		chunks = chunks[8+padded:]
	}
	return data
}

func isOpaqueRGBA(img *image.RGBA) bool {
	pix := img.Pix
	for i := 3; i < len(pix); i += 4 {
		if pix[i] != 0xff {
			return false
		}
	}
	return true
}
