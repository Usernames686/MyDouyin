package dev.margbug.mydouyin.tv.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ViewModule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.margbug.mydouyin.tv.remote.UiIntent
import dev.margbug.mydouyin.tv.ui.theme.LocalAccent
import dev.margbug.mydouyin.tv.ui.theme.TvColors
import dev.margbug.mydouyin.tv.ui.theme.TvDims

/**
 * The collapsible left rail: 64dp of icons that widens to 210dp with labels while it holds focus.
 * Top: search, history, mode capsule. Middle: the mode's channels. Bottom: phone remote, companion, settings.
 */
@Composable
fun Rail(vm: AppViewModel, requester: FocusRequester, modifier: Modifier = Modifier) {
    val isTv = LocalIsTv.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val width by animateDpAsState(if (expanded) TvDims.railExpanded else TvDims.railCollapsed, tween(TvDims.FOCUS_ANIM_MS), label = "rail")
    val interaction = if (isTv) Modifier
        .focusRequester(requester)
        .focusRestorer()
        .onFocusChanged {
            expanded = it.hasFocus
            if (it.hasFocus) vm.intent(UiIntent.FocusedRail)
        }
        .focusProperties {
            onEnter = {
                if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange()
            }
        }
        .focusGroup()
    else Modifier
    val overscanH = if (isTv) TvDims.overscanH else 0.dp
    val overscanV = if (isTv) TvDims.overscanV else 4.dp
    fun contentSelected() {
        if (!isTv) {
            expanded = false
            vm.intent(UiIntent.FocusedContent)
        }
    }
    fun openPage(page: Page) {
        vm.showPage(page)
        contentSelected()
    }
    Box(
        modifier
            .fillMaxHeight()
            .width(overscanH + width)
            .background(
                if (expanded) Brush.horizontalGradient(listOf(Color(0xF7000000), Color(0xF0000000), Color(0xCC000000)))
                else Brush.horizontalGradient(listOf(Color(0xCC000000), Color.Transparent)),
            )
            .padding(start = overscanH, top = overscanV, bottom = overscanV)
            .then(interaction),
    ) {
        Column(Modifier.width(width).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!isTv) {
                RailItem(Icons.Outlined.Menu, if (expanded) "收起导航" else "展开导航", expanded) { expanded = !expanded }
            }
            RailItem(Icons.Outlined.Search, "搜索", expanded, selected = vm.page == Page.SEARCH) { openPage(Page.SEARCH) }
            RailItem(Icons.Outlined.History, "继续观看", expanded, selected = vm.page == Page.HISTORY) { openPage(Page.HISTORY) }
            ModeCapsule(vm, expanded)
            Box(Modifier.padding(vertical = 4.dp, horizontal = 12.dp).fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))
            val channels = vm.channels.valueOrNull.orEmpty()
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(channels, key = { it.id }) { tab ->
                    RailItem(
                        icon = Icons.Outlined.Movie,
                        label = tab.title,
                        expanded = expanded,
                        selected = vm.page == Page.FEED && vm.channelId == tab.id,
                        glyph = tab.title.take(1),
                    ) {
                        vm.selectChannel(tab)
                        contentSelected()
                    }
                }
            }
            RailItem(Icons.Outlined.QrCode2, "手机扫码助手", expanded) { vm.openPhoneRemote() }
            RailItem(
                Icons.Outlined.Computer,
                when {
                    vm.companion.online -> "伴侣 · ${vm.companion.peerName}"
                    vm.companion.paired -> "伴侣离线"
                    else -> "桌面伴侣"
                },
                expanded,
                selected = vm.page == Page.COMPANION,
                dot = when {
                    vm.companion.online -> TvColors.ok
                    vm.companion.paired -> Color(0xFFFFB020)
                    else -> null
                },
            ) { openPage(Page.COMPANION) }
            RailItem(Icons.Outlined.Settings, "设置", expanded, selected = vm.page == Page.SETTINGS) { openPage(Page.SETTINGS) }
        }
    }
}

@Composable
private fun ModeCapsule(vm: AppViewModel, expanded: Boolean) {
    val info = vm.modeInfo()
    RailItem(
        icon = Icons.Outlined.ViewModule,
        label = "${info.name} · 切换模式",
        expanded = expanded,
        dot = LocalAccent.current,
    ) { vm.intent(UiIntent.OpenModePicker) }
}

@Composable
private fun RailItem(
    icon: ImageVector,
    label: String,
    expanded: Boolean,
    selected: Boolean = false,
    dot: Color? = null,
    glyph: String? = null,
    onClick: () -> Unit,
) {
    val accent = LocalAccent.current
    val isTv = LocalIsTv.current
    val touchLabel = if (isTv) Modifier else Modifier.semantics { contentDescription = label }
    TvSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(if (isTv) 38.dp else 46.dp).then(touchLabel),
        shape = RoundedCornerShape(12.dp),
        container = if (selected) accent.copy(alpha = 0.22f) else Color.Transparent,
        focusedContainer = TvColors.surfaceHigh,
    ) {
        Row(Modifier.padding(horizontal = if (isTv) 10.dp else 20.dp).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (glyph != null) {
                    Text(glyph, style = MaterialTheme.typography.labelLarge, color = if (selected) accent else TvColors.text)
                } else {
                    Image(icon, null, colorFilter = ColorFilter.tint(if (selected) accent else TvColors.text), modifier = Modifier.size(22.dp))
                }
                if (dot != null) Box(Modifier.align(Alignment.TopEnd).size(7.dp).background(dot, CircleShape))
            }
            if (expanded) {
                Spacer(Modifier.width(12.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = TvColors.text, maxLines = 1)
            }
        }
    }
}
