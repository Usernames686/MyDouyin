package dev.margbug.mydouyin.tv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.margbug.mydouyin.tv.core.Aspect
import dev.margbug.mydouyin.tv.core.ChannelKind
import dev.margbug.mydouyin.tv.core.ChannelTab
import dev.margbug.mydouyin.tv.core.FeedPage
import dev.margbug.mydouyin.tv.core.MediaCard
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.Shelf
import dev.margbug.mydouyin.tv.ui.theme.TvColors

@OptIn(ExperimentalFoundationApi::class)
private val ColumnPivot = PivotSpec(0.42f)

@OptIn(ExperimentalFoundationApi::class)
private val RowPivot = PivotSpec(0.2f)

/** What a channel shows depends on its kind (contract §5 ChannelTab). */
@Composable
fun ChannelPane(vm: AppViewModel, tab: ChannelTab) {
    when {
        tab.kind == ChannelKind.SOURCES -> SourcesPane(vm)
        tab.kind == ChannelKind.DISK -> DiskPane(vm)
        tab.kind == ChannelKind.LIVE && vm.mode == Mode.TVBOX -> LivePane(vm)
        else -> FeedPane(vm, tab)
    }
}

@Composable
private fun FeedPane(vm: AppViewModel, tab: ChannelTab) {
    val key = vm.feedKey(vm.mode, tab.id)
    val state = vm.feeds[key] ?: return StatusMessage("加载中…")
    when (val load = state.load) {
        Load.Loading -> StatusMessage("加载中…")
        is Load.Failed -> ErrorPane(vm, load.error) { vm.reloadFeed() }
        is Load.Ready -> {
            val page = load.value
            val asGrid = tab.kind == ChannelKind.GRID || tab.kind == ChannelKind.SHORT_FEED || tab.kind == ChannelKind.LIVE ||
                page.shelves.isEmpty()
            if (asGrid) GridFeed(vm, key, tab, page, state) else ShelvesFeed(vm, key, page)
        }
    }
}

/** Faded poster behind the hero header; it follows the debounced focused card. */
@Composable
fun HeroBackdrop(vm: AppViewModel) {
    val hero = vm.hero ?: return
    Crossfade(hero, label = "backdrop") { card ->
        Box(Modifier.fillMaxSize()) {
            Cover(LocalCoverUrl.current(card), Modifier.fillMaxWidth(0.68f).fillMaxHeight(0.62f).align(Alignment.TopEnd), alpha = 0.55f)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0.25f to Color.Black, 0.6f to Color(0x99000000), 1f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 0.62f to Color.Black)))
        }
    }
}

@Composable
private fun HeroHeader(card: MediaCard?) {
    Column(Modifier.fillMaxWidth().height(176.dp).padding(top = 8.dp, end = 280.dp), verticalArrangement = Arrangement.Bottom) {
        if (card == null) return@Column
        Text(card.title, style = MaterialTheme.typography.headlineMedium, color = TvColors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val meta = listOf(card.score.takeIf { it.isNotEmpty() }?.let { "★ $it" }, card.badge, card.author, card.subtitle)
            .filter { !it.isNullOrEmpty() }.joinToString("  ·  ")
        if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = TvColors.textDim, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
        if (card.progressSec > 0) {
            Text(
                "看到 ${formatTime(card.progressSec.toLong())}" + if (card.totalEpisodes > 0) " · 第 ${card.episode.coerceAtLeast(1)}/${card.totalEpisodes} 集" else "",
                style = MaterialTheme.typography.labelMedium,
                color = TvColors.text,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** Horizontal modes: hero header plus rows; vertical modes: rows of 9:16 covers. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelvesFeed(vm: AppViewModel, key: String, page: FeedPage) {
    val isTv = LocalIsTv.current
    val horizontal = !vm.mode.vertical
    val continueRow = vm.history.valueOrNull?.filter { it.source == vm.mode && it.progressSec > 0 }.orEmpty()
    val shelves = buildList {
        if (horizontal && continueRow.isNotEmpty()) add(Shelf("continue", "继续观看", Aspect.LANDSCAPE, continueRow.take(20)))
        addAll(page.shelves.filter { it.items.isNotEmpty() })
        if (page.items.isNotEmpty()) add(Shelf("all", "全部", page.items.first().aspect, page.items))
    }
    Column(Modifier.fillMaxSize()) {
        if (isTv && horizontal) HeroHeader(vm.hero ?: page.hero ?: shelves.firstOrNull()?.items?.firstOrNull())
        CompositionLocalProvider(LocalBringIntoViewSpec provides ColumnPivot) {
            LazyColumn(
                Modifier.fillMaxSize().focusRestorer(),
                contentPadding = PaddingValues(top = 12.dp, bottom = if (isTv) 120.dp else 20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                itemsIndexed(shelves, key = { _, s -> s.id }) { row, shelf -> ShelfRow(vm, key, shelf, first = row == 0) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfRow(vm: AppViewModel, key: String, shelf: Shelf, first: Boolean) {
    val aspect = if (vm.mode.vertical && shelf.aspect == Aspect.LANDSCAPE) Aspect.VERTICAL else shelf.aspect
    Column {
        SectionTitle(shelf.title)
        CompositionLocalProvider(LocalBringIntoViewSpec provides RowPivot) {
            LazyRow(
                Modifier.focusRestorer(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 6.dp),
            ) {
                itemsIndexed(shelf.items, key = { i, c -> "${c.source.id}:${c.id}:$i" }) { i, card ->
                    val focusKey = "$key/${shelf.id}/${card.id}/$i"
                    MediaCardView(
                        card = card,
                        aspect = aspect,
                        onClick = { vm.openCard(card, shelf.items, if (shelf.id == "all") key else null) },
                        onFocused = { vm.onCardFocused(card, focusKey) },
                        restoreFocus = vm.restoreFocusKey == focusKey || (first && i == 0 && vm.restoreFocusKey == FOCUS_FIRST),
                        onRestored = { vm.restoreFocusKey = null },
                    )
                }
            }
        }
    }
}

/** Filterable, paging grid: 4 landscape or 6 portrait cards per row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridFeed(vm: AppViewModel, key: String, tab: ChannelTab, page: FeedPage, state: FeedState) {
    val items = page.items.ifEmpty { page.shelves.flatMap { it.items } }
    val aspect = when {
        vm.mode.vertical -> Aspect.VERTICAL
        items.isNotEmpty() -> items.first().aspect
        else -> Aspect.LANDSCAPE
    }
    val isTv = LocalIsTv.current
    val mode = vm.mode
    Column(Modifier.fillMaxSize()) {
        if (page.filters.isNotEmpty()) {
            Column(Modifier.padding(bottom = 8.dp).focusRestorer(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                page.filters.forEach { group ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(group.label, style = MaterialTheme.typography.labelMedium, color = TvColors.textDim, modifier = Modifier.width(56.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp, horizontal = 4.dp)) {
                            items(group.options, key = { it.value }) { opt ->
                                val selected = (state.filter[group.key] ?: group.options.first().value) == opt.value
                                PillButton(opt.label, { vm.setFilter(group.key, opt.value) }, selected = selected)
                            }
                        }
                    }
                }
            }
        }
        if (items.isEmpty()) {
            StatusMessage("这里还没有内容")
            return@Column
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = if (isTv) {
                if (aspect == Aspect.LANDSCAPE) 4 else 6
            } else tabletColumns(maxWidth - 12.dp, cardWidth(aspect), 16.dp)
            val grid = rememberLazyGridState()
            if (!isTv && page.hasMore) {
                LaunchedEffect(grid, key, page.nextCursor, columns, items.size) {
                    snapshotFlow {
                        val layout = grid.layoutInfo
                        layout.totalItemsCount == items.size && nearGridEnd(layout.visibleItemsInfo.lastOrNull()?.index, items.size, columns)
                    }.collect { nearEnd ->
                        if (nearEnd) vm.loadMore(mode, tab.id)
                    }
                }
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides ColumnPivot) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxSize().focusRestorer(),
                    state = grid,
                    contentPadding = PaddingValues(top = 10.dp, bottom = if (isTv) 120.dp else 20.dp, start = 6.dp, end = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    itemsIndexed(items, key = { i, c -> "${c.source.id}:${c.id}:$i" }) { i, card ->
                        val focusKey = "$key/grid/${card.id}/$i"
                        MediaCardView(
                            card = card,
                            aspect = aspect,
                            width = null,
                            onClick = { vm.openCard(card, items, key) },
                            onFocused = {
                                vm.onCardFocused(card, focusKey)
                                if (isTv && nearGridEnd(i, items.size, columns)) vm.loadMore(mode, tab.id)
                            },
                            restoreFocus = vm.restoreFocusKey == focusKey || (i == 0 && vm.restoreFocusKey == FOCUS_FIRST),
                            onRestored = { vm.restoreFocusKey = null },
                        )
                    }
                }
            }
        }
    }
}

internal fun tabletColumns(width: Dp, cardWidth: Dp, spacing: Dp): Int =
    ((width + spacing) / (cardWidth + spacing)).toInt().coerceAtLeast(1)

internal fun nearGridEnd(lastVisible: Int?, total: Int, columns: Int): Boolean =
    lastVisible != null && total > 0 && lastVisible >= total - columns * 2
