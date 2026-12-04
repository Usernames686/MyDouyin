package dev.margbug.mydouyin.tv.player

import android.os.SystemClock
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.margbug.mydouyin.tv.core.Comment
import dev.margbug.mydouyin.tv.core.InteractAction
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.PlayActions
import dev.margbug.mydouyin.tv.core.PlaySession
import dev.margbug.mydouyin.tv.core.TvSettings
import dev.margbug.mydouyin.tv.remote.KeyInput
import dev.margbug.mydouyin.tv.remote.KeyPhase
import dev.margbug.mydouyin.tv.remote.LongPhase
import dev.margbug.mydouyin.tv.remote.RemoteKey
import dev.margbug.mydouyin.tv.remote.RemoteState
import dev.margbug.mydouyin.tv.remote.ShortPhase
import dev.margbug.mydouyin.tv.remote.UiIntent
import dev.margbug.mydouyin.tv.ui.AppViewModel
import dev.margbug.mydouyin.tv.ui.BottomScrim
import dev.margbug.mydouyin.tv.ui.Cover
import dev.margbug.mydouyin.tv.ui.KeyHint
import dev.margbug.mydouyin.tv.ui.Load
import dev.margbug.mydouyin.tv.ui.LocalCoverUrl
import dev.margbug.mydouyin.tv.ui.LocalIsTv
import dev.margbug.mydouyin.tv.ui.PillButton
import dev.margbug.mydouyin.tv.ui.StatusMessage
import dev.margbug.mydouyin.tv.ui.formatTime
import dev.margbug.mydouyin.tv.ui.theme.LocalAccent
import dev.margbug.mydouyin.tv.ui.theme.TvColors
import dev.margbug.mydouyin.tv.ui.theme.TvDims
import kotlinx.coroutines.delay

private val SIDE_PANEL = 320.dp

/** Hardware-decoded video on a SurfaceView; Compose overlays draw above its hole. */
@Composable
fun PlayerSurface(pb: PlaybackController, modifier: Modifier = Modifier) {
    val player = pb.player
    AndroidView(factory = { SurfaceView(it) }, modifier = modifier, update = { view -> player?.setVideoSurfaceView(view) })
    DisposableEffect(player) { onDispose { runCatching { player?.clearVideoSurface() } } }
}

/** Canvas danmaku in the top [TvSettings.danmakuArea] of the video; only draw invalidates per frame. */
@Composable
fun DanmakuLayer(pb: PlaybackController, settings: TvSettings, live: Boolean, modifier: Modifier = Modifier) {
    if (!settings.danmakuEnabled) return
    val session = pb.session ?: return
    if (!session.danmaku.supported) return
    var bullets by remember { mutableStateOf(emptyList<Bullet>()) }
    var now by remember { mutableLongStateOf(0L) }
    val measurer = rememberTextMeasurer(cacheSize = 256)
    LaunchedEffect(session.sessionId, live) {
        while (true) {
            withFrameMillis { }
            val pos = if (live) SystemClock.uptimeMillis() else pb.positionMs()
            now = pos
            bullets = pb.danmaku.tick(pos)
        }
    }
    val baseSp = 22f * settings.danmakuFontScale
    Canvas(modifier.fillMaxWidth().fillMaxHeight(settings.danmakuArea).clipToBounds()) {
        val lineH = baseSp.sp.toPx() * 1.45f
        pb.danmaku.laneCount = (size.height / lineH).toInt().coerceAtLeast(1)
        bullets.forEach { b ->
            val layout: TextLayoutResult = measurer.measure(
                b.text,
                TextStyle(
                    color = Color(b.color).copy(alpha = settings.danmakuOpacity),
                    fontSize = (baseSp * (b.size / 25f).coerceIn(0.7f, 1.6f)).sp,
                    fontWeight = FontWeight.Medium,
                    shadow = Shadow(Color.Black.copy(alpha = 0.85f), Offset(1.5f, 1.5f), 3f),
                ),
            )
            val w = layout.size.width.toFloat()
            val x = when (b.kind) {
                BulletKind.SCROLL -> size.width - (now - b.startMs).toFloat() / pb.danmaku.scrollMs * (size.width + w)
                else -> (size.width - w) / 2f
            }
            drawText(layout, topLeft = Offset(x, b.lane * lineH))
        }
    }
}

/** Current subtitle lines, bilingual when the setting allows. */
@Composable
fun SubtitleLayer(pb: PlaybackController, settings: TvSettings, modifier: Modifier = Modifier) {
    val cues = pb.cues ?: return
    if (!settings.subtitlesEnabled) return
    var lines by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(cues, settings.subtitlesBilingual) {
        while (true) {
            lines = cues.linesAt(pb.positionMs(), settings.subtitlesBilingual)
            delay(100)
        }
    }
    if (lines.isEmpty()) return
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        lines.forEachIndexed { i, line ->
            Text(
                line,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    fontSize = (if (i == 0) 24f else 18f).times(settings.subtitleFontScale).sp,
                    color = if (i == 0) Color.White else Color(0xFFE5E5EA),
                    fontWeight = FontWeight.Medium,
                    shadow = Shadow(Color.Black, Offset(2f, 2f), 4f),
                ),
            )
        }
    }
}

/** Chrome is shown on any key and hides 4 s later while playing. */
@Composable
private fun rememberChromeVisible(vm: AppViewModel, pinned: Boolean): Boolean {
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(vm.playerKeyTick, pinned, vm.playback.isPlaying) {
        visible = true
        if (!pinned && vm.playback.isPlaying) {
            delay(4_000)
            visible = false
        }
    }
    return visible
}

// ------------------------------------------------------------------ long video

@Composable
fun LongPlayerScreen(vm: AppViewModel, state: RemoteState.LongPlayer) {
    if (!LocalIsTv.current) {
        TouchLongPlayer(vm, state)
        return
    }
    val pb = vm.playback
    val session = pb.session
    val root = remember { FocusRequester() }
    val phase = state.phase
    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(root).focusable()) {
        PlayerSurface(pb, Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(pb.videoAspect.coerceIn(0.3f, 3f), matchHeightConstraintsFirst = true))
        DanmakuLayer(pb, vm.settings, state.live, Modifier.align(Alignment.TopCenter).padding(top = TvDims.overscanV))
        SubtitleLayer(pb, vm.settings, Modifier.align(Alignment.BottomCenter).padding(bottom = if (phase == LongPhase.BottomDrawer) 230.dp else 64.dp, start = 96.dp, end = 96.dp))
        if (session == null) {
            StatusMessage("正在解析播放地址…", Modifier.align(Alignment.Center))
        } else {
            if (pb.buffering) Text("缓冲中…", color = TvColors.textDim, modifier = Modifier.align(Alignment.Center))
            pb.error?.let { Text(it, color = TvColors.danger, modifier = Modifier.align(Alignment.Center).padding(top = 60.dp)) }
            val chrome = rememberChromeVisible(vm, pinned = phase != LongPhase.Playing || !pb.isPlaying)
            AnimatedVisibility(chrome && phase !is LongPhase.ChannelList && phase != LongPhase.BottomDrawer, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                PlayerChrome(vm, session, state)
            }
            when (phase) {
                LongPhase.BottomDrawer -> BottomDrawer(vm, session, Modifier.align(Alignment.BottomCenter))
                LongPhase.ChannelList -> ChannelList(vm, Modifier.align(Alignment.CenterStart))
                else -> Unit
            }
        }
    }
    LaunchedEffect(phase == LongPhase.Playing || phase is LongPhase.SeekPreview) {
        if (phase == LongPhase.Playing || phase is LongPhase.SeekPreview) {
            withFrameNanos { }
            runCatching { root.requestFocus() }
        }
    }
}

@Composable
private fun rememberPlaybackPosition(pb: PlaybackController, sessionId: String): Long {
    var pos by remember { mutableLongStateOf(0L) }
    LaunchedEffect(sessionId) {
        while (true) {
            pos = pb.positionMs()
            delay(250)
        }
    }
    return pos
}

@Composable
private fun TouchLongPlayer(vm: AppViewModel, state: RemoteState.LongPlayer) {
    val pb = vm.playback
    val session = pb.session
    val phase = state.phase
    val showPanel = phase == LongPhase.BottomDrawer || phase == LongPhase.ChannelList
    var chrome by rememberSaveable { mutableStateOf(true) }
    var activeTab by rememberSaveable { mutableStateOf<DrawerTab?>(null) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        TouchPlayerSurface(pb, Modifier.matchParentSize())
        DanmakuLayer(pb, vm.settings, state.live, Modifier.align(Alignment.TopCenter))
        SubtitleLayer(pb, vm.settings, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()
            .padding(bottom = if (showPanel) 180.dp else if (chrome) 132.dp else 16.dp, start = 16.dp, end = 16.dp))
        if (!showPanel && vm.remote is RemoteState.LongPlayer) {
            Box(Modifier.matchParentSize().pointerInput(pb) {
                detectTapGestures(onTap = { chrome = !chrome }, onDoubleTap = { pb.togglePlayPause() })
            })
        }
        if (session == null) {
            StatusMessage("正在解析播放地址…", Modifier.align(Alignment.Center))
        } else {
            if (pb.buffering) Text("缓冲中…", color = TvColors.textDim, modifier = Modifier.align(Alignment.Center))
            pb.error?.let { Text(it, color = TvColors.danger, modifier = Modifier.align(Alignment.Center).padding(top = 60.dp)) }
            when (phase) {
                LongPhase.BottomDrawer -> BottomDrawer(vm, session, Modifier.align(Alignment.BottomCenter), activeTab)
                LongPhase.ChannelList -> ChannelList(vm, Modifier.align(Alignment.CenterStart))
                else -> if (chrome) TouchLongControls(vm, session, Modifier.align(Alignment.BottomCenter)) { tab ->
                    activeTab = tab
                    vm.onKey(KeyInput(RemoteKey.MENU))
                }
            }
        }
        if (chrome || showPanel || session == null) {
            TouchPlayerHeader(session?.title.orEmpty(), Modifier.align(Alignment.TopCenter)) { vm.onKey(KeyInput(RemoteKey.BACK)) }
        }
    }
}

@Composable
private fun TouchLongControls(vm: AppViewModel, s: PlaySession, modifier: Modifier, openTab: (DrawerTab) -> Unit) {
    val pb = vm.playback
    Column(
        modifier.fillMaxWidth().background(BottomScrim)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp, top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!s.isLive) {
            TouchSeekBar(rememberPlaybackPosition(pb, s.sessionId), pb.durationMs(), pb::seekTo)
        } else {
            Text("● 直播中", color = TvColors.danger, style = MaterialTheme.typography.titleSmall)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { PillButton(if (pb.isPlaying) "暂停" else "播放", pb::togglePlayPause, Modifier.heightIn(min = 48.dp)) }
            if (s.isLive && vm.liveList != null) {
                item { PillButton("频道列表", { vm.onKey(KeyInput(RemoteKey.UP)) }, Modifier.heightIn(min = 48.dp)) }
            }
            items(drawerTabs(s)) { tab ->
                PillButton(tab.label, { openTab(tab) }, Modifier.heightIn(min = 48.dp))
            }
        }
    }
}

@Composable
private fun PlayerChrome(vm: AppViewModel, s: PlaySession, state: RemoteState.LongPlayer) {
    val pb = vm.playback
    val pos = rememberPlaybackPosition(pb, s.sessionId)
    val dur = pb.durationMs()
    val preview = (state.phase as? LongPhase.SeekPreview)?.offsetSec
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                .padding(horizontal = TvDims.overscanH, vertical = TvDims.overscanV),
        ) {
            Text(s.title, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOf(s.subtitle, s.author).filter { it.isNotEmpty() }.joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = TvColors.textDim)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(BottomScrim)
                .padding(start = TvDims.overscanH, end = TvDims.overscanH, bottom = TvDims.overscanV, top = 40.dp),
        ) {
            if (s.isLive) {
                Text("● 直播中", color = TvColors.danger, style = MaterialTheme.typography.titleSmall)
            } else {
                val shown = if (preview != null) (pos + preview * 1000L).coerceIn(0, dur.coerceAtLeast(0)) else pos
                if (preview != null) {
                    Text(
                        "${if (preview >= 0) "+" else ""}${preview}s → ${formatTime(shown / 1000)}",
                        style = MaterialTheme.typography.headlineSmall,
                        color = LocalAccent.current,
                    )
                }
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(4.dp).background(Color(0x44FFFFFF), RoundedCornerShape(2.dp))) {
                    Box(Modifier.fillMaxWidth((shown.toFloat() / dur.coerceAtLeast(1)).coerceIn(0f, 1f)).height(4.dp).background(LocalAccent.current, RoundedCornerShape(2.dp)))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${formatTime(shown / 1000)} / ${formatTime(dur / 1000)}", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    if (pb.speed != 1f) Text("  ${pb.speed}×", style = MaterialTheme.typography.labelLarge, color = LocalAccent.current)
                    if (!pb.isPlaying) Text("  ❚❚ 已暂停", style = MaterialTheme.typography.labelLarge, color = TvColors.textDim)
                }
            }
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                if (s.isLive) {
                    KeyHint("OK / ↑", "频道列表")
                    KeyHint("CH±", "换台")
                } else {
                    KeyHint("← →", "快退快进 · 按住加速")
                    KeyHint("OK", "暂停")
                    if (s.episodes.size > 1) KeyHint("CH±", "上下集")
                }
                KeyHint("↓ / 菜单", "选集 画质 倍速 字幕 弹幕")
            }
        }
    }
}

private enum class DrawerTab(val label: String) { EPISODES("选集"), ROUTES("线路"), QUALITY("画质"), SPEED("倍速"), SUBTITLES("字幕"), DANMAKU("弹幕"), SKIP("片头片尾"), INTERACT("互动") }

private fun drawerTabs(s: PlaySession) = buildList {
    if (s.episodes.size > 1) add(DrawerTab.EPISODES)
    if (s.routes.size > 1) add(DrawerTab.ROUTES)
    if (s.qualities.isNotEmpty()) add(DrawerTab.QUALITY)
    if (!s.isLive) add(DrawerTab.SPEED)
    if (s.subtitles.isNotEmpty()) add(DrawerTab.SUBTITLES)
    if (s.danmaku.supported) add(DrawerTab.DANMAKU)
    if (s.skipIntroSec > 0 || s.skipOutroSec > 0) add(DrawerTab.SKIP)
    if (s.actions.canLike || s.actions.canCollect || s.actions.canFollow) add(DrawerTab.INTERACT)
}

@Composable
private fun BottomDrawer(vm: AppViewModel, s: PlaySession, modifier: Modifier, initialTab: DrawerTab? = null) {
    val isTv = LocalIsTv.current
    val pb = vm.playback
    val tabs = drawerTabs(s)
    var tab by rememberSaveable { mutableStateOf(initialTab ?: tabs.firstOrNull() ?: DrawerTab.SPEED) }
    val first = remember { FocusRequester() }
    fun picked() = vm.intent(UiIntent.PickedFromList)
    val padding = if (isTv) {
        Modifier.padding(start = TvDims.overscanH, end = TvDims.overscanH, bottom = TvDims.overscanV, top = 36.dp)
    } else {
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 36.dp)
    }
    Column(
        modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF2000000), Color.Black))).then(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp), modifier = if (isTv) Modifier.focusRestorer(first) else Modifier) {
            items(tabs) { t ->
                PillButton(t.label, { tab = t }, if (isTv && t == tabs.first()) Modifier.focusRequester(first) else Modifier, selected = t == tab, onFocus = { if (it) tab = t })
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp), modifier = if (isTv) Modifier.focusRestorer() else Modifier) {
            when (tab) {
                DrawerTab.EPISODES -> items(s.episodes, key = { it.index }) { ep ->
                    PillButton(ep.title.ifEmpty { "第${ep.index + 1}集" }, { vm.playEpisode(ep.index); picked() }, selected = ep.index == s.currentEpisodeIndex)
                }
                DrawerTab.ROUTES -> items(s.routes, key = { it.id }) { r -> PillButton(r.name, { vm.switchRoute(r.id); picked() }, selected = r.active) }
                DrawerTab.QUALITY -> items(s.qualities, key = { it.id }) { q -> PillButton(q.label, { vm.switchQuality(q.id); picked() }, selected = q.active) }
                DrawerTab.SPEED -> items(listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)) { sp ->
                    PillButton("${sp}×", { pb.setPlaybackSpeed(sp); picked() }, selected = pb.speed == sp)
                }
                DrawerTab.SUBTITLES -> {
                    item { PillButton("关闭", { vm.updateSettings { it.copy(subtitlesEnabled = false) }; pb.selectSubtitle(null) }, selected = pb.subtitleId == null) }
                    items(s.subtitles, key = { it.id }) { t ->
                        PillButton(t.label, { vm.updateSettings { it.copy(subtitlesEnabled = true) }; pb.selectSubtitle(t) }, selected = pb.subtitleId == t.id)
                    }
                    item { PillButton(if (vm.settings.subtitlesBilingual) "双语：开" else "双语：关", { vm.updateSettings { it.copy(subtitlesBilingual = !it.subtitlesBilingual) } }) }
                }
                DrawerTab.DANMAKU -> {
                    item { PillButton(if (vm.settings.danmakuEnabled) "弹幕：开" else "弹幕：关", { vm.updateSettings { it.copy(danmakuEnabled = !it.danmakuEnabled) } }, selected = vm.settings.danmakuEnabled) }
                    items(listOf(0.3f to "稀疏", 0.6f to "适中", 1f to "密集")) { (d, label) ->
                        PillButton(label, { vm.updateSettings { it.copy(danmakuDensity = d) }; pb.danmaku.density = d }, selected = vm.settings.danmakuDensity == d)
                    }
                    items(listOf(0.25f, 0.35f, 0.5f, 1f)) { a ->
                        PillButton("区域 ${(a * 100).toInt()}%", { vm.updateSettings { it.copy(danmakuArea = a) } }, selected = vm.settings.danmakuArea == a)
                    }
                }
                DrawerTab.SKIP -> item {
                    PillButton(
                        "跳过片头 ${s.skipIntroSec}s / 片尾 ${s.skipOutroSec}s：" + if (vm.settings.skipIntroOutro) "开" else "关",
                        { vm.updateSettings { it.copy(skipIntroOutro = !it.skipIntroOutro) } },
                        selected = vm.settings.skipIntroOutro,
                    )
                }
                DrawerTab.INTERACT -> {
                    if (s.actions.canLike) item { PillButton("点赞 ${s.actions.likeCount}", { vm.interact(InteractAction.LIKE) }, leading = "♥") }
                    if (s.source == Mode.BILI) {
                        item { PillButton("投币", { vm.interact(InteractAction.COIN) }) }
                        item { PillButton("一键三连", { vm.interact(InteractAction.TRIPLE) }) }
                    }
                    if (s.actions.canCollect) item { PillButton("收藏", { vm.interact(InteractAction.COLLECT) }, leading = "★") }
                    if (s.actions.canFollow) item { PillButton("关注 ${s.author}", { vm.interact(InteractAction.FOLLOW) }) }
                }
            }
        }
    }
    if (isTv) LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
}

@Composable
private fun ChannelList(vm: AppViewModel, modifier: Modifier) {
    val live = vm.liveList ?: return
    val isTv = LocalIsTv.current
    val first = remember { FocusRequester() }
    var group by rememberSaveable { mutableStateOf(live.groups.indexOfFirst { g -> g.second.any { it == live.flat.getOrNull(live.index) } }.coerceAtLeast(0)) }
    val padding = if (isTv) {
        Modifier.padding(start = TvDims.overscanH, top = TvDims.overscanV, bottom = TvDims.overscanV, end = 64.dp)
    } else {
        Modifier.safeDrawingPadding().padding(start = 16.dp, top = 60.dp, bottom = 16.dp, end = 16.dp)
    }
    Row(
        modifier.fillMaxHeight().background(Brush.horizontalGradient(listOf(Color(0xF5000000), Color(0xE0000000), Color.Transparent))).then(padding),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (live.groups.size > 1) {
            LazyColumn(Modifier.width(if (isTv) 140.dp else 108.dp).then(if (isTv) Modifier.focusRestorer() else Modifier), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(live.groups) { i, g ->
                    PillButton(g.first.ifEmpty { "全部" }, { group = i }, Modifier.fillMaxWidth(), selected = i == group, onFocus = { if (it) group = i })
                }
            }
        }
        val offset = live.groups.take(group).sumOf { it.second.size }
        val channels = live.groups.getOrNull(group)?.second.orEmpty()
        LazyColumn(Modifier.width(240.dp).then(if (isTv) Modifier.focusRestorer() else Modifier), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(channels) { i, ch ->
                val flat = offset + i
                PillButton(
                    "${flat + 1}  ${ch.title}",
                    { vm.playLiveChannel(flat); vm.intent(UiIntent.PickedFromList) },
                    Modifier.fillMaxWidth().let { if (isTv && flat == live.index) it.focusRequester(first) else it },
                    selected = flat == live.index,
                )
            }
        }
    }
    if (isTv) LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
}

// ------------------------------------------------------------------ vertical stage

/**
 * The golden 3-part stage for 9:16 video on a 16:9 screen: video centred at full height, a dim
 * ambient glow of its cover on both sides (or OLED black), and a context panel on the right that
 * expands into comments, the drama's episode list or bilingual captions.
 */
@Composable
fun ShortFeedScreen(vm: AppViewModel, state: RemoteState.ShortFeed) {
    if (!LocalIsTv.current) {
        TouchShortFeed(vm, state)
        return
    }
    val pb = vm.playback
    val session = pb.session
    val card = vm.shortQueue?.current
    val root = remember { FocusRequester() }
    var cleanScreen by remember { mutableStateOf(false) }
    val coverUrl = card?.let { LocalCoverUrl.current(it) } ?: session?.cover.orEmpty()
    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(root).focusable()) {
        if (!vm.settings.oledPureBlack && coverUrl.isNotEmpty()) {
            Cover(coverUrl, Modifier.fillMaxSize().blur(48.dp), alpha = 0.32f)
            Box(Modifier.fillMaxSize().background(Color(0x66000000)))
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
        // 9:16 sits centred between two side columns. Anything wider fills the screen and its panels
        // float over its edges (#86): a column kept beside it left the video small even when cleared.
        val aspect = pb.videoAspect.coerceIn(0.4f, 2.4f)
        val portrait = aspect <= 1f
        val stageW = if (portrait) minOf(maxHeight * aspect, maxWidth - SIDE_PANEL * 2) else minOf(maxHeight * aspect, maxWidth)
        val stageH = stageW / aspect
        val docked = state.phase == ShortPhase.ACTION_DOCK
        val buttons = remember(session?.actions, cleanScreen) { shortFeedButtons(session?.actions, cleanScreen) }
        val drawer = state.phase == ShortPhase.SIDE_DRAWER && session != null
        // The info panel shows on a key, an episode change or a pause, and leaves after 4s of play.
        val chrome = rememberChromeVisible(vm, pinned = docked || drawer)
        val panelShown = drawer || (chrome && !cleanScreen)
        val dock: @Composable () -> Unit = { if (docked) ActionDock(vm, buttons) { cleanScreen = !cleanScreen } }
        val panel: @Composable () -> Unit = { if (drawer) SideDrawer(vm, session) else InfoPanel(vm, session, buttons) }
        val stage: @Composable (Modifier) -> Unit = { modifier ->
            ShortVideoStage(vm, coverUrl, state.phase == ShortPhase.SPEED_2X, modifier)
        }
        if (portrait) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) { dock() }
                stage(Modifier.width(stageW).height(stageH))
                Box(Modifier.weight(1f).fillMaxHeight().padding(end = TvDims.overscanH, start = 24.dp, top = TvDims.overscanV, bottom = TvDims.overscanV)) {
                    FadingPanel(panelShown, Modifier.fillMaxSize()) { panel() }
                }
            }
        } else {
            Box(Modifier.fillMaxSize()) {
                stage(Modifier.align(Alignment.Center).width(stageW).height(stageH))
                if (docked) {
                    Box(
                        Modifier.align(Alignment.CenterStart).fillMaxHeight()
                            .background(Brush.horizontalGradient(listOf(Color(0xE6000000), Color.Transparent)))
                            .padding(start = TvDims.overscanH, end = 48.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) { dock() }
                }
                FadingPanel(panelShown, Modifier.align(Alignment.CenterEnd).fillMaxHeight()) {
                    Box(
                        Modifier.fillMaxHeight().width(SIDE_PANEL + TvDims.overscanH + 48.dp)
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                            .padding(start = 48.dp, end = TvDims.overscanH, top = TvDims.overscanV, bottom = TvDims.overscanV),
                    ) { panel() }
                }
            }
        }
        }
    }
    LaunchedEffect(state.phase == ShortPhase.FEED_PLAYING || state.phase == ShortPhase.SPEED_2X) {
        if (state.phase == ShortPhase.FEED_PLAYING || state.phase == ShortPhase.SPEED_2X) {
            withFrameNanos { }
            runCatching { root.requestFocus() }
        }
    }
}

@Composable
private fun TouchShortFeed(vm: AppViewModel, state: RemoteState.ShortFeed) {
    val pb = vm.playback
    val session = pb.session
    val card = vm.shortQueue?.current
    val coverUrl = card?.let { LocalCoverUrl.current(it) } ?: session?.cover.orEmpty()
    val drawer = state.phase == ShortPhase.SIDE_DRAWER && session != null
    var chrome by rememberSaveable { mutableStateOf(true) }
    var clean by rememberSaveable { mutableStateOf(false) }
    val showControls = !drawer && (chrome || state.phase == ShortPhase.ACTION_DOCK)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val portrait = maxHeight >= maxWidth
        if (!portrait && !vm.settings.oledPureBlack && coverUrl.isNotEmpty()) {
            Cover(coverUrl, Modifier.matchParentSize().blur(48.dp), alpha = 0.32f)
            Box(Modifier.matchParentSize().background(Color(0x66000000)))
        }
        val aspect = pb.videoAspect.coerceIn(0.4f, 2.4f)
        val width = minOf(maxWidth, maxHeight * aspect)
        val stage = if (portrait) Modifier.matchParentSize() else Modifier.align(Alignment.Center).width(width).height(width / aspect)
        ShortVideoStage(vm, coverUrl, pb.speed == 2f, stage, crop = portrait, raisedSubtitles = showControls)
        if (state.phase == ShortPhase.FEED_PLAYING && vm.remote is RemoteState.ShortFeed) {
            Box(Modifier.matchParentSize().shortFeedTouchGestures(
                pb, session?.sessionId,
                onTap = { chrome = !chrome },
                onStep = { step -> vm.onKey(KeyInput(if (step > 0) RemoteKey.DOWN else RemoteKey.UP)) },
            ))
        }
        if (drawer) {
            Box(Modifier.align(Alignment.CenterEnd).safeDrawingPadding().padding(start = 12.dp, end = 12.dp, top = 64.dp, bottom = 12.dp).widthIn(max = 360.dp)) {
                SideDrawer(vm, session)
            }
        } else if (showControls) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(BottomScrim)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp, end = 16.dp, top = 32.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!clean) ShortInfo(session, card?.author.orEmpty(), card?.title.orEmpty())
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { PillButton(if (pb.isPlaying) "暂停" else "播放", pb::togglePlayPause, Modifier.heightIn(min = 48.dp)) }
                    if (session != null) {
                        item {
                            val label = when {
                                session.episodes.size > 1 -> "选集"
                                session.source == Mode.TIKTOK && pb.cues != null -> "双语文案"
                                else -> "评论"
                            }
                            PillButton(label, { vm.onKey(KeyInput(RemoteKey.RIGHT, KeyPhase.UP)) }, Modifier.heightIn(min = 48.dp))
                        }
                    }
                    items(shortFeedButtons(session?.actions, clean)) { button ->
                        PillButton(
                            button.text,
                            {
                                if (button.action == null) {
                                    clean = !clean
                                    chrome = !clean
                                    if (state.phase == ShortPhase.ACTION_DOCK) vm.intent(UiIntent.PickedFromList)
                                } else vm.interact(button.action)
                            },
                            Modifier.heightIn(min = 48.dp),
                            leading = button.icon,
                            selected = button.selected,
                        )
                    }
                }
            }
        }
        if (showControls || drawer || session == null) {
            TouchPlayerHeader("", Modifier.align(Alignment.TopCenter)) { vm.onKey(KeyInput(RemoteKey.BACK)) }
        }
    }
}

@Composable
private fun ShortVideoStage(
    vm: AppViewModel,
    coverUrl: String,
    boosted: Boolean,
    modifier: Modifier,
    crop: Boolean = false,
    raisedSubtitles: Boolean = false,
) {
    val isTv = LocalIsTv.current
    val pb = vm.playback
    val session = pb.session
    val card = vm.shortQueue?.current
    Box(modifier) {
        if (isTv) PlayerSurface(pb, Modifier.fillMaxSize()) else TouchPlayerSurface(pb, Modifier.matchParentSize(), crop)
        val danmakuInset = if (isTv) TvDims.overscanV else 0.dp
        DanmakuLayer(pb, vm.settings, session?.isLive == true, Modifier.align(Alignment.TopCenter).padding(top = danmakuInset))
        val subtitleInset = if (isTv) 56.dp else if (raisedSubtitles) 144.dp else 24.dp
        SubtitleLayer(pb, vm.settings, Modifier.align(Alignment.BottomCenter)
            .then(if (isTv) Modifier else Modifier.safeDrawingPadding()).padding(bottom = subtitleInset, start = 12.dp, end = 12.dp))
        if (session == null || (card != null && session.id != card.id && session.episodes.size <= 1)) {
            if (coverUrl.isNotEmpty()) Cover(coverUrl, Modifier.fillMaxSize(), alpha = 0.6f)
            Text("加载中…", color = Color.White, modifier = Modifier.align(Alignment.Center))
        }
        if (boosted) {
            Text(
                "▶▶ 2× 倍速中",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).then(if (isTv) Modifier else Modifier.safeDrawingPadding())
                    .padding(top = if (isTv) 40.dp else 64.dp).background(Color(0x99000000), RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        pb.error?.let { Text(it, color = TvColors.danger, modifier = Modifier.align(Alignment.Center)) }
    }
}

/** Outside any Row or Column, so it takes the plain AnimatedVisibility, not a scoped one. */
@Composable
private fun FadingPanel(shown: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(shown, modifier, enter = fadeIn(), exit = fadeOut()) { content() }
}

@Composable
private fun InfoPanel(vm: AppViewModel, s: PlaySession?, buttons: List<DockButton>) {
    val card = vm.shortQueue?.current
    Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Bottom) {
        ShortInfo(s, card?.author.orEmpty(), card?.title.orEmpty())
        Spacer(Modifier.height(28.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            KeyHint("↑ ↓", if (s != null && s.episodes.size > 1) "上下集" else "上下条")
            KeyHint("按住 →", "2 倍速")
            KeyHint("→", when {
                s != null && s.episodes.size > 1 -> "选集"
                s?.source == Mode.TIKTOK -> "双语文案"
                else -> "评论"
            })
            KeyHint("← / 菜单", buttons.joinToString(" ") { it.label })
        }
    }
}

@Composable
private fun ShortInfo(s: PlaySession?, fallbackAuthor: String, fallbackTitle: String) {
    val author = s?.author?.ifEmpty { null } ?: fallbackAuthor
    if (author.isNotEmpty()) Text("@$author", style = MaterialTheme.typography.titleMedium, color = Color.White)
    Text(s?.title ?: fallbackTitle, style = MaterialTheme.typography.bodyLarge, color = TvColors.text,
        maxLines = if (LocalIsTv.current) 5 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
    if (s != null && s.episodes.size > 1) {
        Text("第 ${s.currentEpisodeIndex + 1} / ${s.episodes.size} 集", style = MaterialTheme.typography.titleSmall, color = LocalAccent.current, modifier = Modifier.padding(top = 8.dp))
    }
    if (s != null && (s.actions.likeCount > 0 || s.actions.commentCount > 0)) {
        Text("♥ ${s.actions.likeCount}   💬 ${s.actions.commentCount}", style = MaterialTheme.typography.bodySmall, color = TvColors.textDim, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun SideDrawer(vm: AppViewModel, s: PlaySession) {
    val isTv = LocalIsTv.current
    val first = remember { FocusRequester() }
    val listModifier = if (isTv) Modifier.focusRestorer(first) else Modifier
    Column(Modifier.fillMaxSize().background(Color(0xE6101014), RoundedCornerShape(16.dp)).padding(16.dp)) {
        when {
            s.episodes.size > 1 -> {
                Text("选集 · 共 ${s.episodes.size} 集", style = MaterialTheme.typography.titleMedium, color = TvColors.text, modifier = Modifier.padding(bottom = 10.dp))
                // The panel is 250–330dp wide depending on the video's shape: let the cell count follow.
                LazyVerticalGrid(GridCells.Adaptive(52.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(4.dp), modifier = listModifier) {
                    items(s.episodes, key = { it.index }) { ep ->
                        EpisodeCell(
                            ep.index + 1,
                            ep.index == s.currentEpisodeIndex,
                            if (isTv && ep.index == s.currentEpisodeIndex) Modifier.focusRequester(first) else Modifier,
                        ) { vm.playEpisode(ep.index); vm.intent(UiIntent.PickedFromList) }
                    }
                }
            }
            s.source == Mode.TIKTOK && vm.playback.cues != null -> {
                Text("双语文案", style = MaterialTheme.typography.titleMedium, color = TvColors.text, modifier = Modifier.padding(bottom = 10.dp))
                val cues = vm.playback.cues?.all.orEmpty()
                LazyColumn(listModifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(cues) { i, cue ->
                        PillButton(cue.lines.joinToString("\n"), { vm.playback.seekBy(((cue.startMs - vm.playback.positionMs()) / 1000).toInt()) }, if (isTv && i == 0) Modifier.focusRequester(first) else Modifier)
                    }
                }
            }
            else -> {
                LaunchedEffect(s.sessionId) { vm.loadComments() }
                Text("评论 ${s.actions.commentCount.takeIf { it > 0 } ?: ""}", style = MaterialTheme.typography.titleMedium, color = TvColors.text, modifier = Modifier.padding(bottom = 10.dp))
                when (val c = vm.comments) {
                    null, Load.Loading -> Text("加载评论…", color = TvColors.textDim)
                    is Load.Failed -> Text(c.error.message, color = TvColors.textDim)
                    is Load.Ready -> if (c.value.isEmpty()) {
                        Text("还没有评论", color = TvColors.textDim)
                    } else {
                        LazyColumn(listModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(c.value, key = { _, it -> it.id }) { i, comment -> CommentRow(comment, if (isTv && i == 0) Modifier.focusRequester(first) else Modifier) }
                        }
                    }
                }
            }
        }
    }
    if (isTv) LaunchedEffect(vm.comments is Load.Ready, s.sessionId) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
}

@Composable
private fun EpisodeCell(number: Int, current: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val accent = LocalAccent.current
    dev.margbug.mydouyin.tv.ui.TvSurface(
        onClick = onClick,
        modifier = modifier.height(44.dp),
        shape = RoundedCornerShape(10.dp),
        container = if (current) accent.copy(alpha = 0.3f) else TvColors.surfaceHigh,
    ) {
        Text("$number", style = MaterialTheme.typography.labelLarge, color = TvColors.text, modifier = Modifier.align(Alignment.Center))
    }
}

@Composable
private fun CommentRow(c: Comment, modifier: Modifier) {
    dev.margbug.mydouyin.tv.ui.TvSurface(onClick = {}, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("${c.author}  ·  ${c.timeText}", style = MaterialTheme.typography.labelMedium, color = TvColors.textDim)
            Text(c.text, style = MaterialTheme.typography.bodyMedium, color = TvColors.text, modifier = Modifier.padding(top = 4.dp))
            if (c.likeCount > 0 || c.replyCount > 0) Text("♥ ${c.likeCount}   回复 ${c.replyCount}", style = MaterialTheme.typography.labelSmall, color = TvColors.textFaint, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

internal data class DockButton(
    val label: String,
    val action: InteractAction? = null,
    val icon: String? = null,
    val selected: Boolean = false,
    val text: String = label,
)

internal fun shortFeedButtons(actions: PlayActions?, clean: Boolean) = buildList {
    if (actions?.canLike == true) {
        val text = if (actions.likeCount > 0) "点赞 ${actions.likeCount}" else "点赞"
        add(DockButton("点赞", InteractAction.LIKE, "♥", actions.liked, text))
    }
    if (actions?.canCollect == true) add(DockButton("收藏", InteractAction.COLLECT, "★", actions.collected))
    if (actions?.canFollow == true) add(DockButton("关注", InteractAction.FOLLOW, "+", actions.followed))
    add(DockButton(if (clean) "显示信息" else "清屏"))
}

@Composable
private fun ActionDock(vm: AppViewModel, buttons: List<DockButton>, toggleClean: () -> Unit) {
    val first = remember { FocusRequester() }
    Column(Modifier.padding(end = 24.dp).width(160.dp).focusRestorer(first), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        buttons.forEachIndexed { index, button ->
            PillButton(
                button.text,
                { if (button.action == null) toggleClean() else vm.interact(button.action) },
                if (index == 0) Modifier.fillMaxWidth().focusRequester(first) else Modifier.fillMaxWidth(),
                leading = button.icon,
                selected = button.selected,
            )
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
}
