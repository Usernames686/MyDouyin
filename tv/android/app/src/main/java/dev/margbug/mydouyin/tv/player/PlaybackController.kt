package dev.margbug.mydouyin.tv.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.margbug.mydouyin.tv.core.CoreClient
import dev.margbug.mydouyin.tv.core.CoreJson
import dev.margbug.mydouyin.tv.core.DanmakuItem
import dev.margbug.mydouyin.tv.core.DanmakuMode
import dev.margbug.mydouyin.tv.core.DanmakuPage
import dev.margbug.mydouyin.tv.core.MediaCard
import dev.margbug.mydouyin.tv.core.PlayRequest
import dev.margbug.mydouyin.tv.core.PlaySession
import dev.margbug.mydouyin.tv.core.ProgressReport
import dev.margbug.mydouyin.tv.core.StreamType
import dev.margbug.mydouyin.tv.core.SubtitleTrack
import dev.margbug.mydouyin.tv.core.TvSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Owns the single ExoPlayer. TV SoCs allow one or two hardware decoders, so [suspend] (Activity
 * onStop) releases the player and its MediaCodecs outright, and [resume] (onStart) rebuilds it at
 * the saved position without the user noticing.
 */
@OptIn(UnstableApi::class)
class PlaybackController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val client: () -> CoreClient?,
    private val settings: () -> TvSettings,
    /** Playback reached the end (or the outro to skip): the owner picks what plays next. */
    private val onEnded: () -> Unit,
) {
    var player: ExoPlayer? by mutableStateOf(null)
        private set
    var session: PlaySession? by mutableStateOf(null)
        private set
    var request: PlayRequest? by mutableStateOf(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var error: String? by mutableStateOf(null)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var videoAspect by mutableFloatStateOf(16f / 9f)
        private set
    var cues: CueTrack? by mutableStateOf(null)
        private set
    var subtitleId: String? by mutableStateOf(null)
        private set

    val danmaku = DanmakuScheduler()
    private var resumeAtMs = 0L
    private var resumePlaying = true
    private var progressJob: Job? = null
    private var liveSocket: WebSocket? = null
    private val loadedSegments = HashSet<Int>()
    private var endedFired = false

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
        override fun onPlaybackStateChanged(state: Int) {
            buffering = state == Player.STATE_BUFFERING
            if (state == Player.STATE_ENDED) fireEnded()
        }
        override fun onPlayerError(e: PlaybackException) { error = "播放失败：${e.errorCodeName}" }
        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width > 0 && size.height > 0) videoAspect = size.width * size.pixelWidthHeightRatio / size.height
        }
    }

    /** The card the user opened; its author id and badge go into progress reports. */
    private var origin: MediaCard? = null

    /** Starts [session]. [startAtSec] overrides the session's resume point (handoff, route/quality switch). */
    fun open(session: PlaySession, request: PlayRequest, startAtSec: Int? = null, origin: MediaCard? = null) {
        reportProgress()
        this.session = session
        this.request = request
        if (origin != null && origin.source == session.source && origin.id == session.id) this.origin = origin
        else if (this.origin?.id != session.id) this.origin = null
        error = null
        endedFired = false
        videoAspect = session.aspectRatio.takeIf { it > 0f } ?: (16f / 9f)
        var start = if (session.isLive) 0 else (startAtSec ?: session.resumePositionSec)
        if (!session.isLive && settings().skipIntroOutro && session.skipIntroSec > 0 && start < session.skipIntroSec) start = session.skipIntroSec
        resumeAtMs = start * 1000L
        resumePlaying = true
        val p = player ?: build()
        prepare(p, session)
        loadOverlays(session)
        startProgressLoop()
    }

    fun close() {
        reportProgress()
        progressJob?.cancel()
        closeLive()
        player?.release()
        player = null
        session = null
        request = null
        origin = null
        cues = null
        danmaku.clear()
        speed = 1f
    }

    /** Activity onStop: free the decoders, remember where we were. */
    fun suspend() {
        val p = player ?: return
        resumeAtMs = p.currentPosition
        resumePlaying = p.playWhenReady
        reportProgress()
        progressJob?.cancel()
        closeLive()
        p.release()
        player = null
    }

    /** Activity onStart: rebuild the player if a session was open. */
    fun resume() {
        val s = session ?: return
        if (player != null) return
        prepare(build(), s)
        if (s.danmaku.mode == DanmakuMode.LIVE) openLiveDanmaku(s)
        startProgressLoop()
    }

    /** Reflects a like/collect/follow result in the open session. */
    fun updateActions(actions: dev.margbug.mydouyin.tv.core.PlayActions) {
        session = session?.copy(actions = actions)
    }

    fun togglePlayPause() { player?.let { it.playWhenReady = !it.playWhenReady } }
    fun playWhenReady(playing: Boolean) { player?.playWhenReady = playing }

    fun seekBy(seconds: Int) {
        val p = player ?: return
        val dur = p.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        p.seekTo((p.currentPosition + seconds * 1000L).coerceIn(0, dur))
    }

    fun seekTo(positionMs: Long) {
        if (session?.isLive != false) return
        val duration = durationMs()
        if (duration > 0) player?.seekTo(positionMs.coerceIn(0, duration))
    }

    fun setPlaybackSpeed(value: Float) {
        speed = value
        player?.setPlaybackSpeed(value)
    }

    fun positionMs(): Long = player?.currentPosition ?: resumeAtMs
    fun durationMs(): Long = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: ((session?.durationSec ?: 0) * 1000L)

    fun selectSubtitle(track: SubtitleTrack?) {
        subtitleId = track?.id
        cues = null
        if (track == null) return
        scope.launch {
            val text = runCatching { client()?.subtitleText(track.url) }.getOrNull() ?: return@launch
            if (subtitleId == track.id) cues = CueTrack(SubtitleParser.parse(text), track.bilingual)
        }
    }

    private fun build(): ExoPlayer {
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        val load = DefaultLoadControl.Builder()
            // Small buffers: 1.5–2 GB boxes share memory with the Go core and the poster wall.
            .setBufferDurationsMs(12_000, 30_000, 1_500, 2_500)
            .build()
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(load)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .also {
                it.addListener(listener)
                it.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                player = it
            }
    }

    private fun prepare(p: ExoPlayer, s: PlaySession) {
        p.setMediaSource(mediaSource(s), resumeAtMs)
        p.setPlaybackSpeed(speed)
        p.playWhenReady = resumePlaying
        p.prepare()
    }

    private fun mediaSource(s: PlaySession): MediaSource {
        // Streams come from the core's loopback media server: its client skips the system proxy.
        val core = checkNotNull(client()) { "core stopped" }
        val http = OkHttpDataSource.Factory(core.http).setDefaultRequestProperties(s.headers)
        val item = MediaItem.Builder().setUri(s.streamUrl).apply {
            when (s.streamKind) {
                StreamType.HLS -> setMimeType(MimeTypes.APPLICATION_M3U8)
                StreamType.DASH -> setMimeType(MimeTypes.APPLICATION_MPD)
                StreamType.PROGRESSIVE -> Unit
            }
            if (s.isLive) setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(4_000).build())
        }.build()
        val video = when (s.streamKind) {
            StreamType.HLS -> HlsMediaSource.Factory(http).setAllowChunklessPreparation(true).createMediaSource(item)
            StreamType.DASH -> DashMediaSource.Factory(http).createMediaSource(item)
            StreamType.PROGRESSIVE -> ProgressiveMediaSource.Factory(http).createMediaSource(item)
        }
        if (s.audioUrl.isEmpty()) return video
        val audio = ProgressiveMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(s.audioUrl))
        return MergingMediaSource(true, video, audio)
    }

    private fun loadOverlays(s: PlaySession) {
        danmaku.clear()
        loadedSegments.clear()
        closeLive()
        val prefs = settings()
        danmaku.density = prefs.danmakuDensity
        if (s.danmaku.supported && prefs.danmakuEnabled) {
            when (s.danmaku.mode) {
                DanmakuMode.VOD -> loadSegmentFor(resumeAtMs)
                DanmakuMode.LIVE -> openLiveDanmaku(s)
                DanmakuMode.NONE -> Unit
            }
        }
        val track = if (prefs.subtitlesEnabled) {
            s.subtitles.firstOrNull { it.bilingual == prefs.subtitlesBilingual } ?: s.subtitles.firstOrNull()
        } else {
            null
        }
        selectSubtitle(track)
    }

    /** VOD danmaku come in 6-minute segments (`seg` = position / 360 s). */
    private fun loadSegmentFor(positionMs: Long) {
        val s = session ?: return
        val seg = (positionMs / SEGMENT_MS).toInt()
        for (i in seg..seg + 1) {
            if (!loadedSegments.add(i)) continue
            scope.launch {
                val items = runCatching { client()?.danmaku(s.danmaku.endpoint, i) }.getOrNull() ?: run {
                    loadedSegments.remove(i)
                    return@launch
                }
                if (session?.sessionId == s.sessionId) danmaku.add(items)
            }
        }
    }

    private fun openLiveDanmaku(s: PlaySession) {
        val c = client() ?: return
        if (s.danmaku.wsEndpoint.isEmpty() || !settings().danmakuEnabled) return
        liveSocket = runCatching {
            c.danmakuSocket(s.danmaku.wsEndpoint, object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val items = parseLiveFrame(text)
                    if (items.isEmpty()) return
                    scope.launch(Dispatchers.Main) {
                        val now = SystemClock.uptimeMillis()
                        items.forEach { danmaku.pushLive(it, now) }
                    }
                }
            })
        }.getOrNull()
    }

    private fun closeLive() {
        liveSocket?.cancel()
        liveSocket = null
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(1_000)
                val p = player ?: continue
                val s = session ?: continue
                if (s.danmaku.mode == DanmakuMode.VOD && s.danmaku.supported) loadSegmentFor(p.currentPosition)
                // Skip the outro: treat reaching it like the end.
                val dur = durationMs()
                if (!s.isLive && settings().skipIntroOutro && s.skipOutroSec > 0 && dur > 0 &&
                    p.currentPosition >= dur - s.skipOutroSec * 1000L
                ) fireEnded()
                if (++ticks % 15 == 0 && p.isPlaying) reportProgress()
            }
        }
    }

    private fun fireEnded() {
        if (endedFired) return
        endedFired = true
        reportProgress(finished = true)
        onEnded()
    }

    private fun reportProgress(finished: Boolean = false) {
        val s = session ?: return
        val r = request ?: return
        if (s.isLive) return
        val c = client() ?: return
        val pos = (positionMs() / 1000).toInt()
        val dur = (durationMs() / 1000).toInt()
        val base = origin ?: MediaCard(source = s.source, id = s.id)
        val card = base.copy(
            title = s.title.ifEmpty { base.title },
            subtitle = s.subtitle.ifEmpty { base.subtitle },
            author = s.author.ifEmpty { base.author },
            cover = s.cover.ifEmpty { base.cover },
            isLive = s.isLive,
            isVertical = s.isVertical || base.isVertical,
            durationSec = dur,
            progressSec = pos,
            episode = if (s.episodes.isNotEmpty()) s.currentEpisodeIndex + 1 else base.episode,
            totalEpisodes = s.episodes.size.takeIf { it > 0 } ?: base.totalEpisodes,
        )
        val report = ProgressReport(
            sessionId = s.sessionId,
            source = s.source,
            id = s.id,
            episodeIndex = r.episodeIndex.takeIf { s.episodes.isEmpty() } ?: s.currentEpisodeIndex,
            ref = s.episodes.firstOrNull { it.index == s.currentEpisodeIndex }?.ref ?: 0,
            positionSec = pos,
            durationSec = dur,
            finished = finished,
            card = card,
        )
        scope.launch {
            runCatching { c.reportProgress(report) }.onFailure { Log.w("Playback", "progress report failed: ${it.message}") }
        }
    }

    companion object {
        const val SEGMENT_MS = 360_000L

        /** A live frame is one danmaku object or a `{items:[...]}` batch. */
        fun parseLiveFrame(text: String): List<DanmakuItem> =
            runCatching { listOf(CoreJson.decodeFromString(DanmakuItem.serializer(), text)) }.getOrNull()
                ?: runCatching { CoreJson.decodeFromString(DanmakuPage.serializer(), text).items }.getOrDefault(emptyList())
    }
}
