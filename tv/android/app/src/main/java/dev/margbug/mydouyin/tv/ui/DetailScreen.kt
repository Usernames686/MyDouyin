package dev.margbug.mydouyin.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.margbug.mydouyin.tv.core.Aspect
import dev.margbug.mydouyin.tv.core.Detail
import dev.margbug.mydouyin.tv.core.InteractAction
import dev.margbug.mydouyin.tv.remote.KeyInput
import dev.margbug.mydouyin.tv.remote.KeyPhase
import dev.margbug.mydouyin.tv.remote.RemoteKey
import dev.margbug.mydouyin.tv.ui.theme.TvColors
import dev.margbug.mydouyin.tv.ui.theme.TvDims

const val EPISODES_PER_GROUP = 30

/** Rich detail: resume CTA, routes, grouped episodes and related titles. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(vm: AppViewModel, blocked: Boolean) {
    val ui = vm.detail ?: return
    val det = ui.load.valueOrNull
    val card = det?.card ?: ui.card
    val isTv = LocalIsTv.current
    val play = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color.Black).focusProperties { onEnter = { if (blocked) cancelFocusChange() } }) {
        Cover(LocalCoverUrl.current(card), Modifier.fillMaxWidth(0.62f).fillMaxHeight(0.75f).align(Alignment.TopEnd), alpha = 0.5f)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0.3f to Color.Black, 0.75f to Color(0x80000000), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 0.8f to Color.Black)))
        CompositionLocalProvider(LocalBringIntoViewSpec provides PivotSpec(0.4f)) {
            LazyColumn(
                modifier = if (isTv) Modifier.fillMaxSize().padding(start = TvDims.overscanH + 24.dp, end = TvDims.overscanH)
                else Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = if (isTv) TvDims.overscanV + 24.dp else 8.dp, bottom = if (isTv) 120.dp else 20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (!isTv) item("back") {
                    PillButton("返回", { vm.onKey(KeyInput(RemoteKey.BACK, KeyPhase.DOWN)) }, leading = "‹")
                }
                item("head") {
                    Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(card.title, style = MaterialTheme.typography.displaySmall, color = TvColors.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val meta = listOfNotNull(
                            card.score.takeIf { it.isNotEmpty() }?.let { "★ $it" },
                            det?.year?.takeIf { it.isNotEmpty() },
                            det?.area?.takeIf { it.isNotEmpty() },
                            card.badge.takeIf { it.isNotEmpty() },
                        ) + det?.tags.orEmpty().take(4)
                        if (meta.isNotEmpty()) Text(meta.joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium, color = TvColors.textDim)
                        if (det != null && det.description.isNotEmpty()) {
                            Text(det.description, style = MaterialTheme.typography.bodyMedium, color = TvColors.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                        if (det != null && det.actors.isNotEmpty()) {
                            Text("主演：" + det.actors.take(6).joinToString(" / "), style = MaterialTheme.typography.bodySmall, color = TvColors.textDim, maxLines = 1)
                        }
                    }
                }
                when (val load = ui.load) {
                    Load.Loading -> item("loading") { StatusMessage("加载详情…") }
                    is Load.Failed -> item("error") { ErrorPane(vm, load.error, autoFocus = true) { vm.openDetail(ui.card) } }
                    is Load.Ready -> detailBody(vm, ui, load.value, play)
                }
            }
        }
    }
    if (isTv) LaunchedEffect(det != null) {
        if (det != null) {
            withFrameNanos { }
            runCatching { play.requestFocus() }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.detailBody(vm: AppViewModel, ui: DetailUi, det: Detail, play: FocusRequester) {
    val route = det.routes.firstOrNull { it.id == ui.routeId } ?: det.routes.firstOrNull()
    val episodes = route?.episodes.orEmpty()
    val resumeEp = episodes.firstOrNull { it.index == det.resumeEpisodeIndex }
    item("actions") {
        val modifier = if (LocalIsTv.current) Modifier.focusRestorer() else Modifier.horizontalScroll(rememberScrollState())
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = modifier) {
            val canResume = det.resumePositionSec > 0 && resumeEp != null
            PillButton(
                if (canResume) "继续播放 ${resumeEp.title.ifEmpty { "第${resumeEp.index + 1}集" }} ${formatTime(det.resumePositionSec.toLong())}" else "播放",
                { vm.playFromDetail(resumeEp?.index ?: episodes.firstOrNull()?.index ?: 0, resume = canResume) },
                Modifier.focusRequester(play),
                selected = true,
                leading = "▶",
            )
            if (canResume) PillButton("从头播放", { vm.playFromDetail(episodes.firstOrNull()?.index ?: 0, resume = false) })
            if (det.canCollect) PillButton(if (det.collected) "已收藏" else "收藏", { vm.toggleDetailAction(InteractAction.COLLECT) }, selected = det.collected, leading = if (det.collected) "★" else "☆")
            if (det.canFollow) PillButton(if (det.followed) "已追" else "追剧", { vm.toggleDetailAction(InteractAction.FOLLOW) }, selected = det.followed)
        }
    }
    if (det.routes.size > 1) {
        item("routes") {
            Column {
                SectionTitle("线路")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp), modifier = Modifier.focusRestorer()) {
                    items(det.routes, key = { it.id }) { r ->
                        PillButton("${r.name.ifEmpty { r.id }} (${r.episodes.size})", { vm.selectRoute(r.id) }, selected = r.id == route?.id)
                    }
                }
            }
        }
    }
    if (episodes.size > 1) {
        val groups = (episodes.size + EPISODES_PER_GROUP - 1) / EPISODES_PER_GROUP
        item("episodes") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("选集 · 共 ${episodes.size} 集")
                if (groups > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp), modifier = Modifier.focusRestorer()) {
                        items((0 until groups).toList()) { g ->
                            val from = g * EPISODES_PER_GROUP + 1
                            val to = minOf(episodes.size, (g + 1) * EPISODES_PER_GROUP)
                            PillButton("$from-$to", { vm.selectEpisodeGroup(g) }, selected = g == ui.group)
                        }
                    }
                }
                val shown = episodes.drop(ui.group * EPISODES_PER_GROUP).take(EPISODES_PER_GROUP)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(4.dp), modifier = Modifier.focusRestorer()) {
                    itemsIndexed(shown, key = { _, e -> e.index }) { _, ep ->
                        PillButton(
                            ep.title.ifEmpty { "第${ep.index + 1}集" },
                            { vm.playFromDetail(ep.index, resume = ep.index == det.resumeEpisodeIndex && det.resumePositionSec > 0) },
                            selected = ep.index == det.resumeEpisodeIndex && det.resumePositionSec > 0,
                        )
                    }
                }
            }
        }
    }
    if (det.related.isNotEmpty()) {
        item("related") {
            Column {
                SectionTitle("相关推荐")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 10.dp, horizontal = 6.dp), modifier = Modifier.focusRestorer()) {
                    items(det.related, key = { "${it.source.id}:${it.id}" }) { c ->
                        MediaCardView(c, if (c.aspect == Aspect.LANDSCAPE) Aspect.LANDSCAPE else Aspect.POSTER, onClick = { vm.openDetail(c) })
                    }
                }
            }
        }
    }
}
