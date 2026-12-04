package dev.margbug.mydouyin.tv.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import dev.margbug.mydouyin.tv.core.Aspect
import dev.margbug.mydouyin.tv.core.MediaCard
import dev.margbug.mydouyin.tv.ui.theme.LocalAccent
import dev.margbug.mydouyin.tv.ui.theme.TvColors
import dev.margbug.mydouyin.tv.ui.theme.TvDims

val LocalIsTv = staticCompositionLocalOf { true }

/** Coil loader bound to the running core; null until the core is up. */
val LocalImageLoader = staticCompositionLocalOf<ImageLoader?> { null }

/** Turns a card's cover into the URL to load (through the core's image proxy). */
val LocalCoverUrl = staticCompositionLocalOf<(MediaCard) -> String> { { it.cover } }

/**
 * TV pivot scrolling: the focused child is anchored [fraction] into the viewport
 * instead of hugging the edge, so the next items stay visible.
 */
@OptIn(ExperimentalFoundationApi::class)
class PivotSpec(private val fraction: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val target = containerSize * fraction - size / 2f
        val wanted = offset - target.coerceAtLeast(0f)
        // Small items near the start stay put rather than jittering.
        return if (offset >= 0 && offset + size <= containerSize && kotlin.math.abs(wanted) < size / 4) 0f else wanted
    }
}

/** The standard focusable TV surface: 1.06x scale, 2.5dp accent border and a soft accent glow. */
@Composable
fun TvSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    shape: RoundedCornerShape = RoundedCornerShape(10.dp),
    container: Color = TvColors.surface,
    focusedContainer: Color = TvColors.surfaceHigh,
    onFocus: ((Boolean) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    if (!LocalIsTv.current) {
        Box(
            modifier.clip(shape).background(container)
                .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick),
            content = content,
        )
        return
    }
    val accent = LocalAccent.current
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = if (onFocus != null) modifier.onFocusChanged { onFocus(it.isFocused) } else modifier,
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            focusedContainerColor = focusedContainer,
            pressedContainerColor = focusedContainer,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = TvDims.FOCUS_SCALE),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(TvDims.focusBorder, accent), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(),
        content = content,
    )
}

/** One-line title that starts a marquee after 600 ms of focus when it does not fit. */
@Composable
fun MarqueeText(text: String, focused: Boolean, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleSmall, color: Color = TvColors.text) {
    Text(
        text = text,
        style = style,
        color = color,
        maxLines = 1,
        overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
        modifier = if (focused) modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = TvDims.MARQUEE_DELAY_MS) else modifier,
    )
}

@Composable
fun Cover(url: String, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop, alpha: Float = 1f) {
    val loader = LocalImageLoader.current
    if (url.isBlank() || loader == null) {
        Box(modifier.background(TvColors.surfaceHigh))
        return
    }
    AsyncImage(
        model = url,
        imageLoader = loader,
        contentDescription = null,
        contentScale = contentScale,
        alpha = alpha,
        filterQuality = FilterQuality.Low,
        modifier = modifier,
    )
}

/** Card widths that give 4 landscape or 6 portrait cards per row inside the safe area. */
fun cardWidth(aspect: Aspect): Dp = when (aspect) {
    Aspect.LANDSCAPE -> 180.dp
    else -> 116.dp
}

/**
 * A poster/thumbnail card. [restoreFocus] asks it to take focus once it is composed again,
 * which is how focus survives the browse layer leaving composition under a player.
 */
@Composable
fun MediaCardView(
    card: MediaCard,
    aspect: Aspect,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Null fills the parent (grid cells). */
    width: Dp? = cardWidth(aspect),
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    restoreFocus: Boolean = false,
    onRestored: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val coverUrl = LocalCoverUrl.current(card)
    val isTv = LocalIsTv.current
    LaunchedEffect(isTv, restoreFocus) {
        if (isTv && restoreFocus) {
            runCatching { requester.requestFocus() }
            onRestored()
        }
    }
    Column(if (width != null) modifier.width(width) else modifier.fillMaxWidth()) {
        TvSurface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(aspect.ratio).focusRequester(requester),
            onFocus = {
                focused = it
                if (it) onFocused?.invoke()
            },
        ) {
            Cover(coverUrl, Modifier.fillMaxSize())
            if (card.badge.isNotEmpty() || card.isLive) {
                Text(
                    if (card.isLive) "● 直播" else card.badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                        .background(if (card.isLive) TvColors.danger else Color(0xAA000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (card.score.isNotEmpty()) {
                Text(
                    card.score,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFFFC53D),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                )
            }
            val progress = card.progressSec.toFloat() / card.durationSec.coerceAtLeast(1)
            if (card.progressSec > 0 && card.durationSec > 0) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x55FFFFFF))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(3.dp).background(LocalAccent.current))
                }
            }
        }
        MarqueeText(card.title, focused, Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp))
        val meta = card.subtitle.ifEmpty { card.author }
        if (meta.isNotEmpty()) {
            Text(meta, style = MaterialTheme.typography.bodySmall, color = TvColors.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp))
        }
    }
}

/** Pill-shaped text button; [selected] keeps the accent fill when not focused (tabs, toggles). */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    leading: String? = null,
    onFocus: ((Boolean) -> Unit)? = null,
) {
    val accent = LocalAccent.current
    TvSurface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        container = if (selected) accent.copy(alpha = 0.28f) else TvColors.surface,
        focusedContainer = if (selected) accent.copy(alpha = 0.5f) else TvColors.surfaceHigh,
        onFocus = onFocus,
    ) {
        Text(
            listOfNotNull(leading, text).joinToString(" "),
            style = MaterialTheme.typography.labelLarge,
            color = TvColors.text,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
        )
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = TvColors.text, modifier = modifier.padding(bottom = 10.dp))
}

/** Loading / empty / error placeholder; errors may offer one action. */
@Composable
fun StatusMessage(
    text: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    focusAction: Boolean = false,
    secondLabel: String? = null,
    onSecond: () -> Unit = {},
) {
    val requester = remember { FocusRequester() }
    Column(modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = TvColors.textDim)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (actionLabel != null) PillButton(actionLabel, onAction, Modifier.focusRequester(requester))
            if (secondLabel != null) PillButton(secondLabel, onSecond)
        }
    }
    if (actionLabel != null && focusAction) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
}

@Composable
fun KeyHint(keys: String, label: String) {
    if (!LocalIsTv.current) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            keys,
            style = MaterialTheme.typography.labelSmall,
            color = TvColors.text,
            modifier = Modifier.background(Color(0x33FFFFFF), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
        Text(" $label", style = MaterialTheme.typography.labelSmall, color = TvColors.textDim)
    }
}

/**
 * A QR code drawn with ZXing; dark modules on white so phones scan it from across the room.
 * A `data:image/...;base64,` [content] is already a QR image (Hongguo's login) and is shown as it is.
 */
@Composable
fun QrCode(content: String, size: Dp, modifier: Modifier = Modifier) {
    val bitmap = remember(content) { dataImage(content) ?: qrBitmap(content, 480) }
    Box(modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp)) {
        if (bitmap != null) Image(bitmap, null, Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
    }
}

private fun dataImage(content: String): ImageBitmap? {
    if (!content.startsWith("data:image/")) return null
    val bytes = runCatching { android.util.Base64.decode(content.substringAfter(","), android.util.Base64.DEFAULT) }.getOrNull() ?: return null
    return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}

fun qrBitmap(content: String, sizePx: Int): ImageBitmap? {
    if (content.isBlank()) return null
    val matrix = runCatching {
        QRCodeWriter().encode(
            content, BarcodeFormat.QR_CODE, sizePx, sizePx,
            mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
        )
    }.getOrNull() ?: return null
    val pixels = IntArray(matrix.width * matrix.height) { i ->
        if (matrix.get(i % matrix.width, i / matrix.width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Bottom scrim used behind hero text and player chrome. */
val BottomScrim = Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))

fun formatTime(sec: Long): String {
    val s = sec.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val ss = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%02d:%02d".format(m, ss)
}
