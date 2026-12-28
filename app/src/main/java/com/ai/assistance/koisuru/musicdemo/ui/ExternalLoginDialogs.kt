package com.ai.assistance.koisuru.musicdemo.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ai.assistance.koisuru.musicdemo.data.KugouQrPoll
import com.ai.assistance.koisuru.musicdemo.data.KugouQrSession
import com.ai.assistance.koisuru.musicdemo.data.KugouRepository
import com.ai.assistance.koisuru.musicdemo.data.QishuiRepository
import com.ai.assistance.koisuru.musicdemo.data.QishuiQrSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject

/**
 * Qishui login uses the official desktop passport QR flow. The QR is fetched
 * and polled by a hidden WebView hosted on api.qishui.com so the official
 * bdms.js security component can generate `a_bogus`/`msToken` and the browser
 * cookie jar receives the real qishui.com session cookies. The old
 * `music.douyin.com/login` page was the Douyin Music creator platform and did
 * not yield a Qishui session, which caused 1000006 on account endpoints.
 */

private const val QISHUI_LOGIN_PC = 0
private const val QISHUI_LOGIN_CAR = 1

@Composable
internal fun QishuiLoginDialog(
    repository: QishuiRepository,
    loading: Boolean,
    error: String?,
    onToken: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var method by remember { mutableIntStateOf(QISHUI_LOGIN_PC) } // PC 登录默认第一个
    var signerWindow by remember { mutableStateOf<QishuiSignerWindow?>(null) }
    val signer = signerWindow?.signer
    val context = LocalContext.current
    var session by remember { mutableStateOf<QishuiQrSession?>(null) }
    var verifyDecision by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf("PC 登录：点击开始后用汽水音乐 App 扫码登录") }
    var working by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    var requestJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        onDispose { requestJob?.cancel() }
    }
    DisposableEffect(method, context) {
        if (method == QISHUI_LOGIN_PC) {
            val activity = context.findLoginActivity()
            if (activity != null) {
                lateinit var created: QishuiSignerWindow
                created = QishuiSignerWindow(activity) {
                    scope.launch { created.signer.cancelSecondVerify() }
                }
                signerWindow = created
                onDispose {
                    if (signerWindow === created) signerWindow = null
                    created.close()
                }
            } else {
                message = "无法打开 PC 登录组件"
                onDispose { }
            }
        } else {
            onDispose { }
        }
    }
    LaunchedEffect(verifyDecision != null, signerWindow) {
        signerWindow?.setVerificationVisible(verifyDecision != null)
    }
    fun selectMode(next: Int) {
        if (working || next == method) return
        generation++
        requestJob?.cancel()
        session = null
        verifyDecision = null
        method = next
        message = if (next == QISHUI_LOGIN_PC) "PC 登录：点击开始后用汽水音乐 App 扫码登录"
        else "车机版：点击开始后用抖音扫一扫授权登录"
    }
    fun start() {
        if (working) return
        val currentMethod = method
        val bridge = signer
        if (currentMethod == QISHUI_LOGIN_PC && bridge == null) {
            message = "PC 登录组件正在加载，请稍候再试"
            return
        }
        working = true
        val currentGeneration = ++generation
        requestJob?.cancel()
        session = null
        verifyDecision = null
        message = "正在生成二维码…"
        requestJob = scope.launch {
            try {
                val next = if (currentMethod == QISHUI_LOGIN_PC) {
                    withContext(Dispatchers.IO) { repository.beginDesktopQrLogin(bridge!!) }
                } else {
                    withContext(Dispatchers.IO) { repository.beginQrLogin() }
                }
                if (generation != currentGeneration) return@launch
                session = next
                message = if (currentMethod == QISHUI_LOGIN_PC) {
                    "请使用汽水音乐 App 扫码，并在手机上确认登录"
                } else {
                    "请使用抖音扫一扫授权登录，并在手机上确认"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == currentGeneration) {
                    message = e.message ?: "汽水二维码加载失败"
                    working = false
                }
            }
        }
    }
    LaunchedEffect(session, signer, method, generation) {
        val current = session ?: return@LaunchedEffect
        val expectedGeneration = generation
        val currentMethod = method
        val bridge = signer
        if (currentMethod == QISHUI_LOGIN_PC && bridge == null) return@LaunchedEffect
        var nextDelayMs = if (currentMethod == QISHUI_LOGIN_PC) 3_000L else 1_000L
        while (isActive) {
            delay(nextDelayMs)
            try {
                var result = if (currentMethod == QISHUI_LOGIN_PC) {
                    withContext(Dispatchers.IO) { repository.pollDesktopQrLogin(current, bridge!!) }
                } else {
                    withContext(Dispatchers.IO) { repository.pollQrLogin(current) }
                }
                while (currentMethod == QISHUI_LOGIN_PC && result.state == "verify" && result.verification != null) {
                    val decision = runCatching { JSONObject(result.verification) }.getOrNull()
                    if (decision == null) {
                        message = "汽水二次验证数据无效，请重新扫码"
                        working = false
                        session = null
                        return@LaunchedEffect
                    }
                    verifyDecision = decision
                    message = "请完成汽水官方安全验证"
                    // Let the signer WebView expand over the login dialog first.
                    delay(400)
                    val expanded = withContext(Dispatchers.IO) {
                        repository.verifyDesktopSecond(bridge!!, current, decision)
                    }
                    verifyDecision = null
                    if (expanded == null) {
                        message = "已取消二次验证，请重新扫码"
                        working = false
                        session = null
                        return@LaunchedEffect
                    }
                    message = "验证已提交，正在确认登录…"
                    result = withContext(Dispatchers.IO) {
                        repository.resendDesktopQrLogin(current, bridge!!, expanded)
                    }
                }
                if (generation != expectedGeneration) return@LaunchedEffect
                message = result.message
                if (result.state == "done" && result.credential != null) {
                    working = true
                    onToken(result.credential)
                    return@LaunchedEffect
                }
                if (result.state in setOf("expired", "rejected", "error")) {
                    working = false
                    session = null
                    return@LaunchedEffect
                }
                nextDelayMs = if (currentMethod == QISHUI_LOGIN_PC) {
                    // Passport signed polling is rate-limited; qsyy effectively
                    // keeps signed polls about 15 seconds apart.
                    15_000L
                } else {
                    1_000L
                }
                if (result.state == "rate") message = "访问太频繁，正在等待后自动重试…"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == expectedGeneration) {
                    verifyDecision = null
                    message = e.message ?: "汽水扫码状态查询失败"
                    working = false
                    session = null
                }
                return@LaunchedEffect
            }
        }
    }
    ExternalLoginOverlay(
        title = "登录汽水音乐",
        subtitle = if (method == QISHUI_LOGIN_PC) "PC 登录：汽水音乐 App 扫码" else "车机版：抖音扫一扫授权",
        message = message,
        error = error,
        loading = loading || working,
        qrUrl = if (method == QISHUI_LOGIN_PC) session?.url else null,
        qrImageData = session?.imageData?.takeIf(String::isNotBlank),
        onRefresh = ::start,
        onDismiss = onDismiss,
        onStart = ::start,
        options = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("PC 登录", "车机版").forEachIndexed { index, title ->
                        Box(Modifier.weight(1f).musicGlass(MusicPillShape, raised = method == index)
                            .clickable(enabled = !loading && !working) { selectMode(index) }
                            .padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            Text(title, color = if (method == index) MusicAccent else MusicMuted)
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(18.dp)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        if (method == QISHUI_LOGIN_PC) "PC 登录（推荐）" else "车机版登录",
                        color = MusicInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (method == QISHUI_LOGIN_PC) {
                            "用汽水音乐 App 扫码并确认登录电脑端。\n" +
                                "• 完整账号与会员权益，可播放会员完整音轨，支持无损 / Hi-Res 等高音质\n" +
                                "• 支持喜欢歌曲、创建和修改歌单\n" +
                                "• 首次登录可能需要在手机上完成一次官方安全验证"
                        } else {
                            "用抖音 App 扫一扫授权车机端。\n" +
                                "• 可同步账号、歌单和基础播放\n" +
                                "• 不支持喜欢歌曲、创建或修改歌单\n" +
                                "• 会员完整音轨和高音质能力受限，部分歌曲可能只能试听"
                        },
                        color = MusicMuted, fontSize = 12.sp, lineHeight = 18.sp,
                    )
                }
            }
        },
    )
}

@Composable
internal fun KugouLoginDialog(
    repository: KugouRepository,
    loading: Boolean,
    error: String?,
    onToken: (String) -> Unit,
    onDismiss: () -> Unit,
    conceptPlayback: Boolean = false,
) {
    var session by remember { mutableStateOf<KugouQrSession?>(null) }
    var message by remember { mutableStateOf(if (conceptPlayback) "使用当前账号的酷狗概念版扫码授权" else "点击开始后，用酷狗音乐 App 扫码") }
    var working by remember { mutableStateOf(false) }
    var method by remember { mutableIntStateOf(0) }
    var generation by remember { mutableIntStateOf(0) }
    var requestJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    fun start() {
        if (working) return
        working = true
        val currentGeneration = ++generation
        requestJob?.cancel()
        session = null
        requestJob = scope.launch {
            try {
                val next = repository.beginQrLogin(conceptPlayback)
                if (generation != currentGeneration || method != 0) return@launch
                session = next
                message = if (conceptPlayback) "请用当前账号的酷狗概念版扫描二维码，并确认授权" else "请用酷狗音乐 App 扫描二维码，并在手机上确认"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "酷狗二维码加载失败" }
            finally { if (generation == currentGeneration) working = false }
        }
    }
    LaunchedEffect(session, method) {
        if (method != 0) return@LaunchedEffect
        val current = session ?: return@LaunchedEffect
        while (isActive) {
            try {
                val result: KugouQrPoll = repository.pollQrLogin(current)
                message = result.message
                if (result.state == "done" && result.credential != null) { onToken(result.credential); return@LaunchedEffect }
                if (result.state in setOf("expired", "rejected", "error")) { working = false; return@LaunchedEffect }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "酷狗扫码状态查询失败"; working = false; return@LaunchedEffect }
            delay(2_500)
        }
    }
    ExternalLoginDialog(title = if (conceptPlayback) "概念版会员授权" else "登录酷狗音乐",
        subtitle = if (conceptPlayback) "同步当前账号的高音质播放授权" else "同步账号、歌单和听歌记录", message = message, error = error,
        loading = loading || working, qrUrl = session?.url, qrImageData = session?.imageData,
        onRefresh = ::start, onDismiss = onDismiss, onStart = ::start,
        options = {
            if (conceptPlayback) {
                Text("请使用与当前酷狗账号相同的账号扫码，完成后自动重试所选音质。", color = MusicMuted, fontSize = 13.sp)
            } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("扫码", "手机号", "账号密码").forEachIndexed { index, title ->
                    Box(Modifier.weight(1f).musicGlass(MusicPillShape, raised = method == index)
                        .clickable(enabled = !loading) {
                            generation++
                            requestJob?.cancel()
                            session = null
                            working = false
                            method = index
                            message = "点击开始后，用酷狗音乐 App 扫码"
                        }.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        Text(title, color = if (method == index) MusicAccent else MusicMuted)
                    }
                }
            }
            }
        },
        form = if (method == 0) null else ({
            KugouAccountForm(repository, passwordLogin = method == 2, loading, onToken)
        }))
}

@Composable
private fun ExternalLoginDialog(
    title: String,
    subtitle: String,
    message: String,
    error: String?,
    loading: Boolean,
    qrUrl: String?,
    qrImageData: String? = null,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onStart: () -> Unit,
    options: @Composable () -> Unit = {},
    form: (@Composable () -> Unit)? = null,
    extraContent: (@Composable () -> Unit)? = null,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ExternalLoginSurface(
            title = title, subtitle = subtitle, message = message, error = error, loading = loading,
            qrUrl = qrUrl, qrImageData = qrImageData, onRefresh = onRefresh, onDismiss = onDismiss,
            onStart = onStart, options = options, form = form, extraContent = extraContent,
        )
    }
}

/**
 * Qishui desktop login hosts the signing WebView here. Compose Dialog creates a
 * second application window, and putting a WebView inside that window leaves
 * the dialog undrawn on some devices until the activity is paused/resumed.
 * Drawing this page directly in the activity window (same approach as qsyy)
 * keeps the QR visible immediately and lets the WebView expand for the
 * official second-verification page.
 */
@Composable
private fun ExternalLoginOverlay(
    title: String,
    subtitle: String,
    message: String,
    error: String?,
    loading: Boolean,
    qrUrl: String?,
    qrImageData: String? = null,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onStart: () -> Unit,
    options: @Composable () -> Unit = {},
    form: (@Composable () -> Unit)? = null,
    extraContent: (@Composable () -> Unit)? = null,
) {
    BackHandler(onBack = onDismiss)
    ExternalLoginSurface(
        title = title, subtitle = subtitle, message = message, error = error, loading = loading,
        qrUrl = qrUrl, qrImageData = qrImageData, onRefresh = onRefresh, onDismiss = onDismiss,
        onStart = onStart, options = options, form = form, extraContent = extraContent,
    )
}

@Composable
private fun ExternalLoginSurface(
    title: String,
    subtitle: String,
    message: String,
    error: String?,
    loading: Boolean,
    qrUrl: String?,
    qrImageData: String?,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onStart: () -> Unit,
    options: @Composable () -> Unit,
    form: (@Composable () -> Unit)?,
    extraContent: (@Composable () -> Unit)?,
) {
    val qrBitmap by produceState<Bitmap?>(null, qrImageData, qrUrl) {
        value = withContext(Dispatchers.Default) {
            decodeQrImage(qrImageData) ?: qrUrl?.let { url ->
                val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 640, 640,
                    mapOf(EncodeHintType.MARGIN to 2))
                val pixels = IntArray(matrix.width * matrix.height) { index ->
                    if (matrix[index % matrix.width, index / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
                Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
            }
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "关闭登录") }
                    Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (form == null) IconButton(onClick = onRefresh, enabled = !loading) { Icon(Icons.Rounded.Refresh, "刷新二维码") }
                }
                options()
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    when {
                        form != null -> form()
                        qrBitmap != null -> Image(qrBitmap!!.asImageBitmap(), "酷狗音乐登录二维码", Modifier.fillMaxWidth().padding(28.dp).aspectRatio(1f), contentScale = ContentScale.Fit)
                        qrImageData?.startsWith("http") == true -> coil.compose.AsyncImage(qrImageData,
                            "酷狗音乐登录二维码", Modifier.fillMaxWidth().padding(28.dp).aspectRatio(1f), contentScale = ContentScale.Fit)
                        else -> Text("开始后显示官方二维码", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (form == null) Text(message, color = MaterialTheme.colorScheme.primary)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (form == null) Button(onClick = onStart, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                    Text(if (qrUrl == null) "开始扫码登录" else "刷新二维码")
                }
                OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("取消") }
            }
            extraContent?.invoke()
        }
    }
}


private fun Context.findLoginActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val base = current.baseContext
        if (base === current) return null
        current = base
    }
    return current as? Activity
}

private fun decodeQrImage(value: String?): Bitmap? {
    if (value.isNullOrBlank()) return null
    return runCatching {
        val payload = value.substringAfter("base64,", value)
        val bytes = Base64.decode(payload, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

