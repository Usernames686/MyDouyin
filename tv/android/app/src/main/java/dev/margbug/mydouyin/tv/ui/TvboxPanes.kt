package dev.margbug.mydouyin.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.margbug.mydouyin.tv.core.ChannelKind
import dev.margbug.mydouyin.tv.core.LiveGroup
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.SourceEntry
import dev.margbug.mydouyin.tv.ui.theme.TvColors

/** Subscriptions, disks and live sources. Adding happens on the phone; the TV switches and prunes. */
@Composable
fun SourcesPane(vm: AppViewModel) {
    val isTv = LocalIsTv.current
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("片源管理", style = MaterialTheme.typography.headlineSmall, color = TvColors.text)
            Spacer(Modifier.width(16.dp))
            if (isTv) {
                KeyHint("OK", "启用")
                Spacer(Modifier.width(12.dp))
                KeyHint("长按 OK", "删除")
            } else Text("长按删除", style = MaterialTheme.typography.labelSmall, color = TvColors.textDim)
        }
        when (val s = vm.sources) {
            Load.Loading -> StatusMessage("加载中…")
            is Load.Failed -> ErrorPane(vm, s.error, retry = vm::refreshSources)
            is Load.Ready -> LazyColumn(Modifier.fillMaxSize().focusRestorer(), verticalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(top = 16.dp, bottom = 120.dp)) {
                item {
                    Row(
                        modifier = if (isTv) Modifier else Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PillButton("用手机添加订阅 / 网盘 / 直播", vm::openPhoneRemote, selected = true, leading = "📱")
                        PillButton("从电脑同步", { vm.showPage(Page.COMPANION) })
                    }
                }
                item { SourceRow("订阅", "sub", s.value.subscriptions, s.value.activeSubId, vm) { vm.activateSource(it.id) } }
                item { SourceRow("网盘", "disk", s.value.disks, "", vm) { vm.openDisk(it.id, it.name) } }
                item { SourceRow("直播源", "live", s.value.lives, "", vm) { vm.channels.valueOrNull?.firstOrNull { it.kind == ChannelKind.LIVE }?.let(vm::selectChannel) } }
                if (s.value.skippedType3.isNotEmpty()) item {
                    val names = s.value.skippedType3
                    Text(
                        "已跳过 ${names.size} 个安卓源（type-3）：${names.take(6).joinToString("、")}${if (names.size > 6) " 等" else ""}。" +
                            "电视单机不跑这类源，配对开着 MyTV 引擎的桌面伴侣后可用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TvColors.textDim,
                    )
                }
                item {
                    Text(
                        if (s.value.tmdbKey.isEmpty()) "TMDB Key 未设置：海报与评分来自片源本身" else "TMDB 已启用",
                        style = MaterialTheme.typography.bodySmall,
                        color = TvColors.textDim,
                    )
                }
            }
        }
    }
}

@Composable
private fun SourceRow(title: String, kind: String, list: List<SourceEntry>, activeId: String, vm: AppViewModel, onOpen: (SourceEntry) -> Unit) {
    Column {
        SectionTitle("$title · ${list.size}")
        if (list.isEmpty()) {
            Text("还没有$title", style = MaterialTheme.typography.bodySmall, color = TvColors.textFaint)
            return@Column
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(6.dp), modifier = Modifier.focusRestorer()) {
            items(list, key = { it.id }) { src ->
                val active = src.active || src.id == activeId
                TvSurface(
                    onClick = { onOpen(src) },
                    onLongClick = { vm.deleteSource(src.id, src.kind.ifEmpty { kind }) },
                    modifier = Modifier.size(width = 220.dp, height = 78.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text((if (active) "✓ " else "") + src.name.ifEmpty { src.id }, style = MaterialTheme.typography.titleSmall, color = TvColors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(src.url, style = MaterialTheme.typography.labelSmall, color = TvColors.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** OpenList / WebDAV browser. Back goes up one folder (handled in [AppViewModel.onKey]). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiskPane(vm: AppViewModel) {
    val d = vm.disk
    if (d == null) {
        val disks = vm.sources.valueOrNull?.disks.orEmpty()
        Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
            Text("网盘", style = MaterialTheme.typography.headlineSmall, color = TvColors.text)
            when {
                vm.sources is Load.Loading -> StatusMessage("加载中…")
                disks.isEmpty() -> StatusMessage("还没有网盘。用手机扫码助手添加 OpenList / WebDAV。", actionLabel = "打开手机扫码助手", onAction = vm::openPhoneRemote)
                else -> LazyColumn(Modifier.focusRestorer(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 16.dp)) {
                    items(disks, key = { it.id }) { disk ->
                        ListRow("🗄", disk.name.ifEmpty { disk.id }, disk.url) { vm.openDisk(disk.id, disk.name) }
                    }
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        Text("${d.sourceName} ${d.path.last()}", style = MaterialTheme.typography.titleLarge, color = TvColors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val upLabel = if (d.path.size > 1) "上一级" else "网盘列表"
        if (LocalIsTv.current) KeyHint("返回", upLabel) else PillButton(upLabel, { vm.diskUp() }, leading = "‹")
        when (val e = d.entries) {
            Load.Loading -> StatusMessage("加载中…")
            is Load.Failed -> ErrorPane(vm, e.error) { vm.openDisk(d.sourceId, d.sourceName) }
            is Load.Ready -> if (e.value.isEmpty()) {
                StatusMessage("空文件夹")
            } else {
                CompositionLocalProvider(LocalBringIntoViewSpec provides PivotSpec(0.4f)) {
                    LazyColumn(Modifier.fillMaxSize().focusRestorer(), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(top = 12.dp, bottom = 120.dp, end = 120.dp)) {
                        items(e.value, key = { it.path }) { entry ->
                            ListRow(
                                if (entry.isDir) "📁" else if (entry.isVideo) "🎬" else "📄",
                                entry.name,
                                if (entry.isDir) "" else formatSize(entry.size),
                                enabled = entry.isDir || entry.isVideo,
                            ) { vm.diskEnter(entry) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ListRow(icon: String, title: String, meta: String, enabled: Boolean = true, onClick: () -> Unit) {
    TvSurface(onClick = { if (enabled) onClick() }, modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(10.dp)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(icon, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) TvColors.text else TvColors.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = TvColors.textDim, maxLines = 1)
        }
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    else -> "${bytes / 1024} KB"
}

/** MyTV live: groups on the left, channels on the right; OK tunes in. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LivePane(vm: AppViewModel) {
    when (val g = vm.liveGroups) {
        Load.Loading -> StatusMessage("加载直播频道…")
        is Load.Failed -> ErrorPane(vm, g.error, retry = vm::refreshLiveGroups)
        is Load.Ready -> {
            val groups = g.value
            if (groups.isEmpty()) {
                StatusMessage("还没有直播源。用手机扫码助手粘贴 M3U 地址。", actionLabel = "打开手机扫码助手", onAction = vm::openPhoneRemote)
                return
            }
            var selected by rememberSaveable { mutableIntStateOf(0) }
            val groupIndex = if (selected in groups.indices) selected else 0
            if (!LocalIsTv.current) {
                Column(Modifier.fillMaxSize().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(groups, key = { i, it -> "${it.name}#$i" }) { i, group ->
                            PillButton("${group.name} ${group.channels.size}", { selected = i }, selected = i == groupIndex)
                        }
                    }
                    LiveChannelGrid(vm, groups, groupIndex, Modifier.fillMaxSize())
                }
                return
            }
            Row(Modifier.fillMaxSize().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                LazyColumn(Modifier.width(170.dp).fillMaxHeight().focusRestorer(), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(4.dp)) {
                    itemsIndexed(groups, key = { i, it -> "${it.name}#$i" }) { i, grp ->
                        PillButton("${grp.name} ${grp.channels.size}", { selected = i }, Modifier.fillMaxWidth(), selected = i == selected, onFocus = { if (it) selected = i })
                    }
                }
                LiveChannelGrid(vm, groups, groupIndex, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LiveChannelGrid(vm: AppViewModel, groups: List<LiveGroup>, group: Int, modifier: Modifier) {
    val isTv = LocalIsTv.current
    BoxWithConstraints(modifier) {
        val columns = if (isTv) 3 else tabletColumns(maxWidth - 8.dp, 164.dp, 12.dp)
        CompositionLocalProvider(LocalBringIntoViewSpec provides PivotSpec(0.4f)) {
            LazyVerticalGrid(
                GridCells.Fixed(columns),
                Modifier.fillMaxSize().focusRestorer(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = if (isTv) 120.dp else 20.dp),
            ) {
                itemsIndexed(groups[group].channels, key = { i, channel -> "${channel.id}#$i" }) { i, channel ->
                    TvSurface(
                        onClick = { vm.playTvboxLive(groups, group, i) },
                        modifier = Modifier.fillMaxWidth().height(64.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (channel.logo.isNotEmpty()) Cover(vm.client?.imageUrl(channel.logo, Mode.TVBOX) ?: channel.logo, Modifier.size(width = 56.dp, height = 36.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                            Spacer(Modifier.width(10.dp))
                            Text(channel.name, style = MaterialTheme.typography.titleSmall, color = TvColors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
