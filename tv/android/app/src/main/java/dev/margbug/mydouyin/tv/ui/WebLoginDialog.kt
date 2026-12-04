package dev.margbug.mydouyin.tv.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.margbug.mydouyin.tv.core.DESKTOP_CHROME_USER_AGENT
import dev.margbug.mydouyin.tv.ui.theme.TvColors

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebLoginDialog(vm: AppViewModel) {
    val login = vm.webLogin ?: return
    val site = login.site
    key(site) {
        var pageError by remember { mutableStateOf("") }
        Dialog(onDismissRequest = vm::closeWebLogin, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(
                Modifier.widthIn(max = 1000.dp).fillMaxWidth(0.95f).fillMaxHeight(0.94f)
                    .background(TvColors.surface, RoundedCornerShape(20.dp)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("登录 ${vm.modeInfo(site.mode).label}", style = MaterialTheme.typography.titleLarge, color = TvColors.text)
                Text("请在网页中登录并完成验证，然后点「完成登录」。", style = MaterialTheme.typography.bodyMedium, color = TvColors.textDim)
                AndroidView<View>(
                    factory = { context ->
                        val view = try {
                            WebView(context)
                        } catch (_: RuntimeException) {
                            pageError = "此设备没有可用的 WebView。"
                            null
                        }
                        view?.apply {
                            // AndroidView's default WRAP_CONTENT height makes WebView lay pages out at a 0px
                            // viewport height (100vh = 0), which pushed Douyin's centered login panel off the top.
                            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.userAgentString = DESKTOP_CHROME_USER_AGENT
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    if (!request.isForMainFrame || site.allowsNavigation(request.url.toString())) return false
                                    pageError = "请使用本站提供的登录方式。"
                                    return true
                                }

                                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                    if (!site.allowsNavigation(url)) {
                                        view.stopLoading()
                                        pageError = "请使用本站提供的登录方式。"
                                    } else {
                                        pageError = ""
                                    }
                                }

                                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                    if (request.isForMainFrame) pageError = "登录页打不开，请关闭后重试。"
                                }
                            }
                            loadUrl(site.loginUrl)
                        } ?: View(context)
                    },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    onRelease = { view ->
                        if (view is WebView) {
                            view.stopLoading()
                            view.webViewClient = WebViewClient()
                            view.destroy()
                        }
                    },
                    update = {},
                )
                val message = login.error.ifEmpty { pageError }
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium, color = TvColors.danger)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (login.importing) {
                        Text("正在导入登录状态…", style = MaterialTheme.typography.bodyMedium, color = TvColors.textDim)
                    } else {
                        PillButton("关闭", vm::closeWebLogin)
                        PillButton("完成登录", {
                            val cookies = runCatching { CookieManager.getInstance().getCookie(site.cookieUrl) }.getOrNull()
                            vm.finishWebLogin(cookies)
                        }, selected = true)
                    }
                }
            }
        }
    }
}
