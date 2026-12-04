package dev.margbug.mydouyin.tv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.margbug.mydouyin.tv.core.Mode
import dev.margbug.mydouyin.tv.core.ToastLevel
import dev.margbug.mydouyin.tv.core.WebLoginSite
import dev.margbug.mydouyin.tv.player.LongPlayerScreen
import dev.margbug.mydouyin.tv.player.ShortFeedScreen
import dev.margbug.mydouyin.tv.remote.Effect
import dev.margbug.mydouyin.tv.remote.ModalKind
import dev.margbug.mydouyin.tv.remote.RemoteState
import dev.margbug.mydouyin.tv.remote.UiIntent
import dev.margbug.mydouyin.tv.remote.KeyInput
import dev.margbug.mydouyin.tv.remote.KeyPhase
import dev.margbug.mydouyin.tv.remote.RemoteKey
import dev.margbug.mydouyin.tv.ui.theme.LocalAccent
import dev.margbug.mydouyin.tv.ui.theme.MyDouyinTvTheme
import dev.margbug.mydouyin.tv.ui.theme.TvColors
import dev.margbug.mydouyin.tv.ui.theme.TvDims
import dev.margbug.mydouyin.tv.ui.theme.accentOf

@Composable
fun AppRoot(vm: AppViewModel) {
    val isTv = LocalIsTv.current
    MyDouyinTvTheme(accentOf(vm.mode, vm.modeInfo())) {
        CompositionLocalProvider(LocalImageLoader provides vm.imageLoader, LocalCoverUrl provides vm::coverUrl) {
            Box(Modifier.fillMaxSize().background(TvColors.ground)) {
                when (val core = vm.core) {
                    CoreUi.Starting -> StatusMessage("正在启动 MyDouyin 内核…", Modifier.align(Alignment.Center))
                    is CoreUi.Missing -> CoreProblem(
                        "这个安装包没有带内核（libmydouyin_core.so）",
                        "用 scripts/build-android-tv.sh 不带 --skip-core 重新打包后再装。\n${core.reason}",
                        vm::startCore,
                    )
                    is CoreUi.Failed -> CoreProblem("内核启动失败", core.message, vm::startCore)
                    CoreUi.Ready -> ReadyRoot(vm)
                }
                ToastHost(vm.toast, Modifier.align(Alignment.BottomCenter).then(if (isTv) Modifier else Modifier.safeDrawingPadding()))
            }
        }
    }
}

@Composable
private fun CoreProblem(title: String, detail: String, retry: () -> Unit) {
    val focus = remember { FocusRequester() }
    Column(
        Modifier.fillMaxSize().padding(horizontal = if (LocalIsTv.current) 120.dp else 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = TvColors.text)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = TvColors.textDim, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 20.dp))
        PillButton("重试", retry, Modifier.focusRequester(focus))
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** Unwraps modals to the layer underneath them. */
private fun baseOf(state: RemoteState): RemoteState = if (state is RemoteState.Modal) baseOf(state.returnTo) else state

@Composable
private fun ReadyRoot(vm: AppViewModel) {
    val isTv = LocalIsTv.current
    val remote = vm.remote
    val base = baseOf(remote)
    val holder = rememberSaveableStateHolder()
    val railFocus = remember { FocusRequester() }
    val contentFocus = remember { FocusRequester() }

    if (isTv) LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { railFocus.requestFocus() }
        vm.focusEffects.collect { effect ->
            // The target layer may be composing in this very frame.
            withFrameNanos { }
            withFrameNanos { }
            when (effect) {
                Effect.FocusRail -> runCatching { railFocus.requestFocus() }
                // A feed still loading takes focus itself through FOCUS_FIRST; other panes take it here.
                Effect.FocusContent -> if (vm.page != Page.FEED) {
                    if (runCatching { contentFocus.requestFocus() }.getOrDefault(false) && vm.restoreFocusKey == FOCUS_FIRST) vm.restoreFocusKey = null
                }
                else -> Unit
            }
        }
    }

    val browseVisible = base is RemoteState.Browse || base is RemoteState.ModePicker
    if (browseVisible) {
        holder.SaveableStateProvider("browse") {
            BrowseLayout(vm, railFocus, contentFocus, blocked = remote !is RemoteState.Browse)
        }
    }
    if (remote is RemoteState.ModePicker) ModePickerOverlay(vm)
    if (base == RemoteState.DetailSheet) holder.SaveableStateProvider("detail") { DetailScreen(vm, blocked = remote is RemoteState.Modal) }
    if (base is RemoteState.LongPlayer) LongPlayerScreen(vm, base)
    if (base is RemoteState.ShortFeed) ShortFeedScreen(vm, base)
    if (remote is RemoteState.Modal) {
        when (remote.kind) {
            ModalKind.PHONE_REMOTE -> PhoneRemoteModal(vm)
            ModalKind.LOGIN -> LoginModal(vm)
        }
    }
    WebLoginDialog(vm)
}

@Composable
private fun BrowseLayout(vm: AppViewModel, railFocus: FocusRequester, contentFocus: FocusRequester, blocked: Boolean) {
    if (!LocalIsTv.current) {
        Row(Modifier.fillMaxSize().safeDrawingPadding()) {
            Rail(vm, railFocus)
            Box(Modifier.weight(1f).fillMaxSize().padding(start = 8.dp, end = 12.dp, top = 8.dp)) {
                ContentPane(vm)
            }
        }
        return
    }
    Box(
        Modifier.fillMaxSize().focusProperties {
            // While a modal or the mode picker is up, D-pad focus cannot wander into the page beneath.
            onEnter = { if (blocked) cancelFocusChange() }
        },
    ) {
        if (vm.page == Page.FEED && !vm.mode.vertical) HeroBackdrop(vm)
        Box(
            Modifier
                .fillMaxSize()
                .padding(start = TvDims.overscanH + TvDims.railCollapsed + TvDims.gap, end = TvDims.overscanH, top = TvDims.overscanV)
                .focusRequester(contentFocus)
                .focusRestorer()
                .onFocusChanged { if (it.hasFocus) vm.intent(UiIntent.FocusedContent) },
        ) {
            ContentPane(vm)
        }
        Rail(vm, railFocus)
    }
}

@Composable
private fun ContentPane(vm: AppViewModel) {
    val feedHolder = rememberSaveableStateHolder()
    when (vm.page) {
        Page.SEARCH -> SearchPane(vm)
        Page.HISTORY -> HistoryPane(vm)
        Page.SETTINGS -> SettingsPane(vm)
        Page.COMPANION -> CompanionPane(vm)
        Page.FEED -> when (val ch = vm.channels) {
            Load.Loading -> StatusMessage("加载中…")
            is Load.Failed -> ErrorPane(vm, ch.error) { vm.selectMode(vm.mode) }
            is Load.Ready -> {
                val tab = vm.currentChannel()
                if (tab == null) {
                    StatusMessage(if (ch.value.isEmpty()) "这个模式还没有频道" else "选择一个频道")
                } else {
                    feedHolder.SaveableStateProvider(vm.feedKey(vm.mode, tab.id)) { ChannelPane(vm, tab) }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ overlays

@Composable
private fun ModePickerOverlay(vm: AppViewModel) {
    val first = remember { FocusRequester() }
    val isTv = LocalIsTv.current
    OverlayFrame(Color(0xE6000000), { vm.onKey(KeyInput(RemoteKey.BACK, KeyPhase.DOWN)) }) {
        Column(
            modifier = if (isTv) Modifier else Modifier.pointerInput(Unit) { detectTapGestures {} },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("切换模式", style = MaterialTheme.typography.headlineSmall, color = TvColors.text)
            Text("模式会记住各自的浏览位置", style = MaterialTheme.typography.bodySmall, color = TvColors.textDim, modifier = Modifier.padding(top = 6.dp, bottom = 24.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.focusRestorer(first),
                contentPadding = PaddingValues(horizontal = if (isTv) 0.dp else 16.dp),
            ) {
                itemsIndexed(Mode.entries) { _, m ->
                    val info = vm.modeInfo(m)
                    val accent = accentOf(m, info)
                    CompositionLocalProvider(LocalAccent provides accent) {
                        TvSurface(
                            onClick = {
                                vm.selectMode(m)
                                vm.intent(UiIntent.ModeChosen)
                            },
                            modifier = Modifier.size(width = 112.dp, height = 150.dp).let { if (m == vm.mode) it.focusRequester(first) else it },
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                Image(painterResource(m.icon), null, Modifier.size(40.dp))
                                Column {
                                    Text(info.label, style = MaterialTheme.typography.titleSmall, color = TvColors.text)
                                    Text(info.name, style = MaterialTheme.typography.labelSmall, color = TvColors.textDim)
                                    Text(
                                        when {
                                            !info.ready -> "未就绪"
                                            info.needsProxy -> "需要代理"
                                            info.signedIn -> "已登录"
                                            info.needsLogin -> "需要登录"
                                            else -> "免登录"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (info.signedIn) TvColors.ok else TvColors.textFaint,
                                    )
                                }
                            }
                        }
                    }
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
private fun OverlayFrame(color: Color, onClose: () -> Unit, content: @Composable () -> Unit) {
    val isTv = LocalIsTv.current
    Box(Modifier.fillMaxSize().background(color), contentAlignment = Alignment.Center) {
        if (!isTv) {
            Box(Modifier.matchParentSize().pointerInput(onClose) { detectTapGestures { onClose() } })
        }
        Box(if (isTv) Modifier else Modifier.safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun ModalFrame(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    val close = remember { FocusRequester() }
    val isTv = LocalIsTv.current
    OverlayFrame(Color(0xEB000000), onClose) {
        Column(
            Modifier.width(620.dp).background(TvColors.surface, RoundedCornerShape(20.dp))
                .then(if (isTv) Modifier else Modifier.pointerInput(Unit) { detectTapGestures {} }.verticalScroll(rememberScrollState()))
                .padding(if (isTv) 28.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, color = TvColors.text)
            content()
            PillButton("关闭", onClose, Modifier.focusRequester(close))
        }
    }
    if (isTv) LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { close.requestFocus() }
    }
}

@Composable
private fun PhoneRemoteModal(vm: AppViewModel) {
    ModalFrame("手机扫码助手", vm::closeModal) {
        if (vm.remoteWebUrl.isEmpty()) {
            Text("内核没有开启局域网助手", color = TvColors.textDim)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                QrCode(vm.remoteWebUrl, 200.dp)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("用手机相机扫码（同一 Wi-Fi），无需装 App：", style = MaterialTheme.typography.bodyMedium, color = TvColors.text)
                    listOf("输入中文搜索词，电视直接出结果", "粘贴 BV 号、YouTube 链接、抖音分享口令直达播放", "粘贴 TVBox 订阅、网盘、直播源、代理地址", "导入各平台登录").forEach {
                        Text("· $it", style = MaterialTheme.typography.bodySmall, color = TvColors.textDim)
                    }
                    Text(vm.remoteWebUrl, style = MaterialTheme.typography.labelSmall, color = TvColors.textFaint)
                }
            }
        }
    }
}

@Composable
private fun LoginModal(vm: AppViewModel) {
    val login = vm.login ?: return
    val isTv = LocalIsTv.current
    ModalFrame("扫码登录 ${vm.modeInfo(login.mode).label}", vm::closeLogin) {
        when (val s = login.start) {
            Load.Loading -> Text("正在获取二维码…", color = TvColors.textDim)
            is Load.Failed -> Text(s.error.message, color = TvColors.danger)
            is Load.Ready -> {
                val q = s.value
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    QrCode(q.qrUrl.ifEmpty { q.verificationUrl }, 220.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.width(300.dp)) {
                        if (q.userCode.isNotEmpty()) {
                            Text("设备码", style = MaterialTheme.typography.labelMedium, color = TvColors.textDim)
                            Text(q.userCode, style = MaterialTheme.typography.displaySmall, color = LocalAccent.current)
                            if (q.verificationUrl.isNotEmpty()) Text(q.verificationUrl, style = MaterialTheme.typography.bodySmall, color = TvColors.textDim)
                        }
                        Text(q.hint.ifEmpty { "打开对应 App 扫一扫" }, style = MaterialTheme.typography.bodyMedium, color = TvColors.text)
                        Text(login.message.ifEmpty { "等待扫码…" }, style = MaterialTheme.typography.bodySmall, color = TvColors.textDim)
                    }
                }
                if (login.message.contains("过期")) PillButton("刷新二维码", { vm.startLogin(login.mode, preferWeb = !isTv) })
            }
        }
    }
}

@Composable
private fun ToastHost(toast: ToastUi?, modifier: Modifier) {
    AnimatedVisibility(toast != null, modifier.padding(bottom = if (LocalIsTv.current) 48.dp else 16.dp), enter = fadeIn(), exit = fadeOut()) {
        val t = toast ?: return@AnimatedVisibility
        Text(
            t.message,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            modifier = Modifier
                .background(
                    when (t.level) {
                        ToastLevel.ERROR -> Color(0xF0B3261E)
                        ToastLevel.WARN -> Color(0xF08A5A00)
                        ToastLevel.INFO -> Color(0xF02A2A30)
                    },
                    RoundedCornerShape(24.dp),
                )
                .padding(horizontal = 24.dp, vertical = 12.dp),
        )
    }
}

@Composable
fun ErrorPane(vm: AppViewModel, error: dev.margbug.mydouyin.tv.core.ErrorDetail, autoFocus: Boolean = false, retry: () -> Unit) {
    if (error.code == NEED_SOURCE) {
        StatusMessage(
            error.message.ifEmpty { "还没有添加片源" }, Modifier.fillMaxWidth().height(240.dp),
            "去片源管理", vm::openSources, autoFocus, secondLabel = "用手机添加", onSecond = vm::openPhoneRemote,
        )
        return
    }
    val isTv = LocalIsTv.current
    val webLogin = !isTv && WebLoginSite.forMode(vm.mode) != null
    val (label, action) = when (error.action) {
        dev.margbug.mydouyin.tv.core.ErrorAction.LOGIN -> (if (webLogin) "网页登录" else "扫码登录") to { vm.startLogin(vm.mode, preferWeb = !isTv) }
        dev.margbug.mydouyin.tv.core.ErrorAction.PROXY -> "用手机填写代理" to { vm.openPhoneRemote() }
        dev.margbug.mydouyin.tv.core.ErrorAction.COMPANION -> "连接桌面伴侣" to { vm.showPage(Page.COMPANION) }
        else -> "重试" to retry
    }
    StatusMessage(error.message.ifEmpty { "加载失败" }, Modifier.fillMaxWidth().height(240.dp), label, action, autoFocus)
}
