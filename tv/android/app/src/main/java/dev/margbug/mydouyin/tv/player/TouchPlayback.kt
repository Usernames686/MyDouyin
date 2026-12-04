package dev.margbug.mydouyin.tv.player

import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.margbug.mydouyin.tv.ui.PillButton
import dev.margbug.mydouyin.tv.ui.formatTime
import dev.margbug.mydouyin.tv.ui.theme.LocalAccent
import kotlin.math.roundToLong

@OptIn(UnstableApi::class)
@Composable
internal fun TouchPlayerSurface(pb: PlaybackController, modifier: Modifier, crop: Boolean = false) {
    AndroidView(
        factory = { context -> PlayerView(context).apply {
            useController = false
            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            setEnableComposeSurfaceSyncWorkaround(true)
        } },
        modifier = modifier,
        onRelease = { it.player = null },
        update = { view ->
            view.resizeMode = if (crop) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            view.player = pb.player
        },
    )
}

@Composable
internal fun TouchPlayerHeader(title: String, modifier: Modifier, onBack: () -> Unit) {
    Row(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PillButton("‹ 返回", onBack)
        if (title.isNotEmpty()) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun touchSeekPosition(fraction: Float, durationMs: Long): Long =
    (fraction.coerceIn(0f, 1f).toDouble() * durationMs.coerceAtLeast(0)).roundToLong()

@Composable
internal fun TouchSeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit) {
    var previewMs by remember { mutableStateOf<Long?>(null) }
    val seek by rememberUpdatedState(onSeek)
    val displayMs = previewMs ?: positionMs
    val fraction = (displayMs.toFloat() / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
    val accent = LocalAccent.current
    Canvas(
        Modifier.fillMaxWidth().height(48.dp)
            .semantics {
                contentDescription = "播放进度"
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                if (durationMs > 0) setProgress {
                    onSeek(touchSeekPosition(it, durationMs))
                    true
                }
            }
            .then(if (durationMs > 0) Modifier.pointerInput(durationMs) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val inset = 8.dp.toPx()
                    fun positionAt(x: Float) = touchSeekPosition((x - inset) / (size.width - 2 * inset).coerceAtLeast(1f), durationMs)
                    previewMs = positionAt(down.position.x)
                    try {
                        if (horizontalDrag(down.id) { change ->
                                previewMs = positionAt(change.position.x)
                                change.consume()
                            }
                        ) previewMs?.let(seek)
                    } finally {
                        previewMs = null
                    }
                }
            } else Modifier),
    ) {
        val inset = 8.dp.toPx()
        val start = Offset(inset, center.y)
        val end = Offset(size.width - inset, center.y)
        val thumb = Offset(inset + (end.x - inset) * fraction, center.y)
        drawLine(Color(0x66FFFFFF), start, end, 4.dp.toPx(), StrokeCap.Round)
        drawLine(accent, start, thumb, 4.dp.toPx(), StrokeCap.Round)
        drawCircle(accent, 7.dp.toPx(), thumb)
    }
    Text("${formatTime(displayMs / 1000)} / ${formatTime(durationMs / 1000)}", style = MaterialTheme.typography.labelLarge, color = Color.White)
}

internal fun shortFeedSwipeStep(dragPx: Float, thresholdPx: Float): Int? = when {
    dragPx <= -thresholdPx -> 1
    dragPx >= thresholdPx -> -1
    else -> null
}

@Composable
internal fun Modifier.shortFeedTouchGestures(
    pb: PlaybackController,
    sessionId: String?,
    onTap: () -> Unit,
    onStep: (Int) -> Unit,
): Modifier {
    val tap by rememberUpdatedState(onTap)
    val step by rememberUpdatedState(onStep)
    return pointerInput(sessionId) {
        var distance = 0f
        val threshold = 40.dp.toPx()
        detectVerticalDragGestures(
            onDragStart = { distance = 0f },
            onDragEnd = { shortFeedSwipeStep(distance, threshold)?.let(step) },
        ) { _, delta -> distance += delta }
    }.pointerInput(pb, sessionId) {
        var boosted = false
        detectTapGestures(
            onTap = { tap() },
            onLongPress = if (sessionId != null) {
                {
                    boosted = true
                    pb.setPlaybackSpeed(2f)
                }
            } else null,
            onPress = {
                try {
                    tryAwaitRelease()
                } finally {
                    if (boosted) {
                        boosted = false
                        pb.setPlaybackSpeed(1f)
                    }
                }
            },
        )
    }
}
