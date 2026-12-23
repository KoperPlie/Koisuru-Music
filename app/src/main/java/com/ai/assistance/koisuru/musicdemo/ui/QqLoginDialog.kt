package com.ai.assistance.koisuru.musicdemo.ui

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ai.assistance.koisuru.musicdemo.data.PtloginQrPoll
import com.ai.assistance.koisuru.musicdemo.data.QqRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private enum class QqLoginEntry(val title: String) {
    SCAN("扫码登录"),
    OAUTH("OAuth 登录"),
}

private enum class QqLoginMethod(val title: String) {
    QQ_STANDARD("标准 OAuth"),
    QQ_MOBILE("手机 OAuth"),
    QQ_QR("QQ 扫码"),
    WECHAT_QR("微信扫码"),
}

@Composable
private fun QqLoginOptionCard(
    title: String,
    description: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val background = if (selected) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceVariant
    val titleColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = modifier.heightIn(min = 58.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        color = background,
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(title, color = titleColor, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(
                description,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun QqLoginDialog(
    repository: QqRepository,
    loading: Boolean,
    error: String?,
    onToken: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedEntry by remember { mutableStateOf<QqLoginEntry?>(null) }
    var selectedMethod by remember { mutableStateOf<QqLoginMethod?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var qrsig by remember { mutableStateOf("") }
    var qrPollingJob by remember { mutableStateOf<Job?>(null) }
    var browserMessage by remember { mutableStateOf<String?>(null) }

    val browserRoleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            browserMessage = if (roleManager?.isRoleHeld(RoleManager.ROLE_BROWSER) == true) {
                "已将 Koisuru Music 设为系统浏览器"
            } else {
                "系统没有切换默认浏览器，请在系统设置中确认"
            }
        }
    }

    fun openDefaultBrowserSettings() {
        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
            .onFailure { browserMessage = "无法打开默认应用设置" }
    }

    fun requestBrowserRole() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            openDefaultBrowserSettings()
            return
        }
        val roleManager = context.getSystemService(RoleManager::class.java)
        when {
            roleManager?.isRoleHeld(RoleManager.ROLE_BROWSER) == true -> {
                browserMessage = "Koisuru Music 已是系统浏览器"
            }
            roleManager?.isRoleAvailable(RoleManager.ROLE_BROWSER) == true -> {
                browserRoleLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
            }
            else -> openDefaultBrowserSettings()
        }
    }

    val oauthLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        working = false
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val data = result.data ?: return@rememberLauncherForActivityResult
        val code = data.getStringExtra(QqOAuthActivity.EXTRA_CODE).orEmpty()
        val loginType = data.getIntExtra(QqOAuthActivity.EXTRA_LOGIN_TYPE, 1)
        if (code.isBlank()) {
            message = "腾讯授权没有返回授权码，请重新登录"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            try {
                val credential = if (loginType == 2) repository.exchangeWechatOAuthCode(code)
                else repository.exchangeOAuthCode(code)
                onToken(credential)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = failure.message ?: "QQ 音乐授权失败，请重试"
            }
        }
    }

    fun launchOAuth(method: QqLoginMethod) {
        val loginType = if (method == QqLoginMethod.WECHAT_QR) 2 else 1
        val state = repository.newOAuthState()
        selectedMethod = method
        working = true
        message = null
        val url = if (method == QqLoginMethod.WECHAT_QR) repository.wechatAuthorizationUrl(state)
        else repository.authorizationUrl(state, method == QqLoginMethod.QQ_MOBILE, loginType)
        oauthLauncher.launch(QqOAuthActivity.createIntent(context, url, state, loginType))
    }

    fun pollQr(sig: String) {
        if (sig.isBlank() || qrPollingJob?.isActive == true) return
        qrsig = sig
        working = true
        qrPollingJob = scope.launch {
            try {
                while (isActive) {
                    val next: PtloginQrPoll = repository.pollPtloginQr(sig)
                    message = next.message
                    when (next.state) {
                        "done" -> {
                            val credential = repository.exchangePtloginCredential(next.callbackUrl, sig)
                            onToken(credential)
                            return@launch
                        }
                        "refresh", "error" -> {
                            working = false
                            return@launch
                        }
                    }
                    delay(2_000)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = failure.message ?: "QQ 扫码登录失败，请刷新二维码重试"
                working = false
            }
        }
    }

    fun cancelLogin() {
        qrPollingJob?.cancel()
        onDismiss()
    }

    DisposableEffect(Unit) {
        onDispose { qrPollingJob?.cancel() }
    }

    Dialog(
        onDismissRequest = ::cancelLogin,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::cancelLogin) { Icon(Icons.Rounded.Close, "关闭登录") }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("登录 QQ 音乐", style = MaterialTheme.typography.titleMedium)
                        Text("登录页面由腾讯提供", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(
                        onClick = { selectedMethod?.let { method -> if (method == QqLoginMethod.QQ_QR) message = "请重新选择 QQ 扫码" else launchOAuth(method) } },
                        enabled = selectedMethod != null && !loading && !working,
                    ) { Icon(Icons.Rounded.Refresh, "重新准备登录") }
                }
                Text("选择登录方式", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QqLoginOptionCard(
                        QqLoginEntry.SCAN.title,
                        "QQ 或微信扫码",
                        selectedEntry == QqLoginEntry.SCAN,
                        Modifier.weight(1f),
                        onClick = { selectedEntry = QqLoginEntry.SCAN; selectedMethod = null; message = null },
                    )
                    QqLoginOptionCard(
                        QqLoginEntry.OAUTH.title,
                        "账号授权登录",
                        selectedEntry == QqLoginEntry.OAUTH,
                        Modifier.weight(1f),
                        onClick = { selectedEntry = QqLoginEntry.OAUTH; selectedMethod = null; message = null },
                    )
                }
                val methods = when (selectedEntry) {
                    QqLoginEntry.SCAN -> listOf(QqLoginMethod.QQ_QR, QqLoginMethod.WECHAT_QR)
                    QqLoginEntry.OAUTH -> listOf(QqLoginMethod.QQ_MOBILE, QqLoginMethod.QQ_STANDARD)
                    null -> emptyList()
                }
                if (methods.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        methods.forEach { method ->
                            QqLoginOptionCard(
                                method.title,
                                when (method) {
                                    QqLoginMethod.QQ_QR -> "使用手机 QQ 扫描"
                                    QqLoginMethod.WECHAT_QR -> "使用微信扫描"
                                    QqLoginMethod.QQ_MOBILE -> "移动版授权页"
                                    QqLoginMethod.QQ_STANDARD -> "标准授权页"
                                },
                                selectedMethod == method,
                                Modifier.weight(1f),
                                enabled = !loading && !working,
                                onClick = {
                                    if (method == QqLoginMethod.QQ_QR) {
                                        selectedMethod = method
                                        message = "正在加载 QQ 登录二维码"
                                    } else {
                                        launchOAuth(method)
                                    }
                                },
                            )
                        }
                    }
                }
                if (working || loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (selectedMethod == QqLoginMethod.QQ_QR) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { viewContext -> createQrWebView(viewContext, repository, ::pollQr) },
                            update = { view -> if (view.url.isNullOrBlank()) view.loadUrl(repository.ptloginQrUrl()) },
                        )
                    } else {
                        Text(
                            when (selectedMethod) {
                                QqLoginMethod.QQ_MOBILE, QqLoginMethod.QQ_STANDARD, QqLoginMethod.WECHAT_QR -> "授权页面已打开，完成后会返回应用"
                                null -> "先选择扫码登录或 OAuth 登录"
                                QqLoginMethod.QQ_QR -> "正在准备二维码"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                browserMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = ::openDefaultBrowserSettings, modifier = Modifier.weight(1f)) {
                        Text("默认浏览器设置")
                    }
                    OutlinedButton(onClick = ::requestBrowserRole, modifier = Modifier.weight(1f)) {
                        Text("设为默认浏览器")
                    }
                }
                OutlinedButton(onClick = ::cancelLogin, modifier = Modifier.fillMaxWidth()) { Text("取消") }
            }
        }
    }
}

private fun createQrWebView(
    context: Context,
    repository: QqRepository,
    onQrReady: (String) -> Unit,
): WebView {
    val webView = WebView(context)
    webView.settings.javaScriptEnabled = true
    webView.settings.domStorageEnabled = true
    webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    cookieManager.setAcceptThirdPartyCookies(webView, true)
    webView.webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
            val cookie = cookieManager.getCookie("https://xui.ptlogin2.qq.com").orEmpty()
            val value = cookie.split(';').firstOrNull { it.trim().startsWith("qrsig=") }
                ?.substringAfter('=')?.trim().orEmpty()
            if (value.isNotBlank()) onQrReady(value)
        }
        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) = Unit
    }
    webView.loadUrl(repository.ptloginQrUrl())
    return webView
}
