package com.ai.assistance.koisuru.musicdemo.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.Text

private const val MUSIC_LOGIN_URL = "https://music.163.com/m/login"
private const val MUSIC_COOKIE_ORIGIN = "https://music.163.com"
private val musicLoginCookieNames = setOf("MUSIC_U", "MUSIC_A", "__csrf", "NMTID", "os")

/** Only official music and account pages may replace the top-level login document. */
private fun isAllowedMusicLoginPage(uri: Uri): Boolean {
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.port !in listOf(-1, 443)) return false
    val host = uri.host?.lowercase().orEmpty()
    return host == "music.163.com" || host.endsWith(".music.163.com") ||
        host == "reg.163.com" || host.endsWith(".reg.163.com") ||
        host == "passport.163.com" || host == "login.163.com" || host == "id.163.com"
}

internal fun clearMusicWebLoginCookies() {
    val cookies = CookieManager.getInstance()
    for (name in musicLoginCookieNames) {
        for (domain in listOf("", "; Domain=music.163.com", "; Domain=.music.163.com")) {
            for (path in listOf("/", "/m", "/m/")) {
                cookies.setCookie(MUSIC_COOKIE_ORIGIN + path, "$name=; Max-Age=0; Path=$path$domain; Secure")
            }
        }
    }
    cookies.flush()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun LoginDialog(
    loading: Boolean,
    error: String?,
    onCookie: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var localError by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            webView?.apply {
                stopLoading()
                webChromeClient = null
                webViewClient = WebViewClient()
                removeAllViews()
                destroy()
            }
            webView = null
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "关闭登录") }
                    Column(Modifier.weight(1f)) {
                        Text("登录网易云音乐", style = MaterialTheme.typography.titleMedium)
                        Text("网易云移动登录页面", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { localError = null; webView?.loadUrl(MUSIC_LOGIN_URL) }, enabled = !loading) {
                        Icon(Icons.Rounded.Refresh, "重新加载登录页面")
                    }
                }
                if (progress in 0..99 || loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { context ->
                        WebView(context).apply {
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                javaScriptCanOpenWindowsAutomatically = false
                                setSupportMultipleWindows(false)
                                setGeolocationEnabled(false)
                                mediaPlaybackRequiresUserGesture = true
                                if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
                            }
                            val loginWebView = this
                            CookieManager.getInstance().apply {
                                setAcceptCookie(true)
                                setAcceptThirdPartyCookies(loginWebView, false)
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) { progress = newProgress }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                                    if (!request.isForMainFrame) return false
                                    return !isAllowedMusicLoginPage(request.url).also { allowed ->
                                        if (!allowed) localError = "已阻止离开网易云官方页面，请通过官网页面提供的入口登录。"
                                    }
                                }
                                @Deprecated("Legacy WebView callback")
                                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                                    url == null || !isAllowedMusicLoginPage(Uri.parse(url))

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    progress = 0
                                    if (url == null || !isAllowedMusicLoginPage(Uri.parse(url))) {
                                        view?.stopLoading()
                                        localError = "已阻止离开网易云官方登录页面。"
                                    }
                                }
                                override fun onPageFinished(view: WebView?, url: String?) { progress = 100 }
                                override fun onReceivedError(view: WebView?, request: WebResourceRequest, resourceError: WebResourceError) {
                                    if (request.isForMainFrame) localError = "官方登录页面加载失败，请检查网络后重新加载。"
                                }
                                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler, sslError: SslError?) {
                                    handler.cancel()
                                    localError = "登录页面的安全证书验证失败，已停止连接。"
                                }
                            }
                            webView = this
                            loadUrl(MUSIC_LOGIN_URL)
                        }
                    },
                )
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    (localError ?: error)?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("请在网易云移动登录页完成验证，再点击下方按钮。账号权限由网易云提供。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !loading,
                        onClick = {
                            val cookieManager = CookieManager.getInstance()
                            val cookie = listOf(MUSIC_COOKIE_ORIGIN, MUSIC_LOGIN_URL)
                                .flatMap { cookieManager.getCookie(it).orEmpty().split(';') }
                                .map(String::trim)
                                .distinctBy { it.substringBefore('=') }
                                .filter { it.substringBefore('=') in musicLoginCookieNames }.joinToString("; ")
                            if (cookie.split(';').none { it.trim().startsWith("MUSIC_U=") && it.substringAfter('=').isNotBlank() }) {
                                localError = "尚未读取到登录状态。请先在上方官方页面完成登录后重试。"
                            } else {
                                localError = null
                                onCookie(cookie)
                            }
                        },
                    ) { Text(if (loading) "正在验证账号并同步…" else "完成登录，同步歌单") }
                }
            }
        }
    }
}
