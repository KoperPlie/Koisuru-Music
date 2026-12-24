package com.ai.assistance.koisuru.musicdemo.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.ai.assistance.koisuru.musicdemo.MainActivity
import com.ai.assistance.koisuru.musicdemo.MusicPluginNavigation
import com.ai.assistance.koisuru.musicdemo.data.QqRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Hosts Tencent OAuth and validates the fixed y.qq.com callback before returning the code. */
class QqOAuthActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private lateinit var status: TextView
    private lateinit var title: TextView
    private lateinit var progress: ProgressBar
    private var completed = false

    private val initialUrl get() = intent.getStringExtra(EXTRA_URL).orEmpty().ifBlank { intent.data?.toString().orEmpty() }
    private val state get() = intent.getStringExtra(EXTRA_STATE)
        ?: getSharedPreferences(PENDING_PREFS, MODE_PRIVATE).getString(KEY_STATE, "").orEmpty()
    private val loginType get() = if (intent.hasExtra(EXTRA_LOGIN_TYPE)) intent.getIntExtra(EXTRA_LOGIN_TYPE, 1)
        else getSharedPreferences(PENDING_PREFS, MODE_PRIVATE).getInt(KEY_LOGIN_TYPE, 1)
    private val pluginNavigationSession get() = if (intent.hasExtra(EXTRA_PLUGIN_NAVIGATION_SESSION)) {
        intent.getStringExtra(EXTRA_PLUGIN_NAVIGATION_SESSION)
    } else getSharedPreferences(PENDING_PREFS, MODE_PRIVATE).getString(KEY_PLUGIN_NAVIGATION_SESSION, null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback = intent.data
        if (intent.action == Intent.ACTION_VIEW && callback != null) {
            when {
                isOAuthCallback(callback) -> {
                    handleExternalCallback(callback)
                    return
                }
                !isPtloginJump(callback) -> {
                    finish()
                    return
                }
            }
        }
        if (!isValidStart()) {
            finish()
            return
        }
        getSharedPreferences(PENDING_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_STATE, state).putInt(KEY_LOGIN_TYPE, loginType)
            .putString(KEY_PLUGIN_NAVIGATION_SESSION, pluginNavigationSession).apply()
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.setDecorFitsSystemWindows(true)
        buildLayout()
        configureWebView()
        if (savedInstanceState == null) webView.loadUrl(initialUrl) else webView.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.data?.let { uri ->
            if (intent.action != Intent.ACTION_VIEW) return@let
            when {
                isOAuthCallback(uri) -> handleExternalCallback(uri)
                isPtloginJump(uri) && ::webView.isInitialized -> {
                    webView.visibility = android.view.View.VISIBLE
                    status.text = "正在继续腾讯登录"
                    webView.loadUrl(uri.toString())
                }
            }
        }
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else closeLogin()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        setContentView(root)
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(5), dp(12), dp(5)) }
        header.addView(Button(this).apply { text = "返回"; isAllCaps = false; setOnClickListener { closeLogin() } }, LinearLayout.LayoutParams(dp(62), dp(44)))
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        title = textView("QQ 音乐授权", 16f, Color.rgb(27, 34, 32), true)
        status = textView("准备连接腾讯授权页面", 12f, Color.rgb(103, 119, 112), false)
        column.addView(title); column.addView(status)
        header.addView(column, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply { text = "刷新"; isAllCaps = false; setOnClickListener { completed = false; webView.loadUrl(initialUrl) } }, LinearLayout.LayoutParams(dp(62), dp(44)))
        root.addView(header)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(progress, LinearLayout.LayoutParams.MATCH_PARENT, dp(3))
        webView = WebView(this).apply { setBackgroundColor(Color.WHITE) }
        root.addView(webView, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    @Suppress("SetJavaScriptEnabled")
    private fun configureWebView() {
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(webView, true) }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            defaultTextEncodingName = "UTF-8"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, value: Int) { progress.progress = value }
            override fun onReceivedTitle(view: WebView?, value: String?) { if (!value.isNullOrBlank()) title.text = value }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                return handleNavigation(request.url)
            }
            @Deprecated("Legacy WebView callback")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = url?.let { handleNavigation(Uri.parse(it)) } ?: true
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                status.text = "正在加载授权页面"
                url?.let { val uri = Uri.parse(it); if (isOAuthCallback(uri)) completeCallback(uri) }
            }
            override fun onPageFinished(view: WebView?, url: String?) { if (!completed) status.text = "页面已就绪" }
        }
    }

    private fun handleNavigation(uri: Uri): Boolean {
        if (isOAuthCallback(uri)) { completeCallback(uri); return true }
        if (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) return false
        if (uri.scheme.equals("wtloginmqq", true) || uri.toString().contains("wtloginmqq", true)) {
            val target = if (uri.scheme.equals("intent", true)) runCatching { Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).data }.getOrNull() else uri
            target?.let {
                for (pkg in listOf("com.tencent.mobileqq", "com.tencent.tim")) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, it).setPackage(pkg)); status.text = "已打开手机 QQ"; return true }
                }
            }
        }
        return true
    }

    private fun isOAuthCallback(uri: Uri): Boolean {
        if (!uri.host.equals("y.qq.com", true) || uri.path != "/portal/wx_redirect.html") return false
        if (uri.scheme !in listOf("https", "http")) return false
        if (uri.getQueryParameter("state") != state) return false
        val code = uri.getQueryParameter("code").orEmpty()
        return code.isNotBlank() && code.length <= 2048 && code.none(Char::isISOControl)
    }

    private fun isPtloginJump(uri: Uri): Boolean =
        uri.host.equals("ssl.ptlogin2.qq.com", true) &&
            uri.path == "/jump" &&
            uri.scheme in listOf("https", "http")

    private fun completeCallback(uri: Uri) {
        if (completed || !isOAuthCallback(uri)) return
        completed = true
        getSharedPreferences(PENDING_PREFS, MODE_PRIVATE).edit().clear().apply()
        status.text = "授权完成，正在返回应用"
        setResult(RESULT_OK, Intent().putExtra(EXTRA_CODE, uri.getQueryParameter("code")).putExtra(EXTRA_LOGIN_TYPE, loginType))
        finish()
    }

    private fun handleExternalCallback(uri: Uri) {
        val returnSession = pluginNavigationSession
        buildLayout()
        webView.visibility = android.view.View.GONE
        status.text = "正在验证授权并返回应用"
        lifecycleScope.launch {
            try {
                val repository = QqRepository(applicationContext)
                val code = uri.getQueryParameter("code").orEmpty()
                val credential = if (loginType == 2) repository.exchangeWechatOAuthCode(code) else repository.exchangeOAuthCode(code)
                repository.saveCredential(credential)
                getSharedPreferences(PENDING_PREFS, MODE_PRIVATE).edit().clear().apply()
                if (!MusicPluginNavigation.returnFromQq(returnSession)) {
                    startActivity(Intent(this@QqOAuthActivity, MainActivity::class.java).putExtra(EXTRA_OPEN_QQ_PLATFORM, true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
                finish()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { status.text = failure.message ?: "授权回传失败，请重试" }
        }
    }

    private fun closeLogin() { getSharedPreferences(PENDING_PREFS, MODE_PRIVATE).edit().clear().apply(); finish() }
    private fun isValidStart(): Boolean = initialUrl.startsWith("https://") && state.length == 32 && loginType in 1..2
    private fun textView(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply { text = value; textSize = size; setTextColor(color); if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_CODE = "qq_oauth_code"
        const val EXTRA_LOGIN_TYPE = "qq_oauth_login_type"
        const val EXTRA_OPEN_QQ_PLATFORM = "open_qq_music_platform"
        private const val EXTRA_URL = "qq_oauth_url"
        private const val EXTRA_STATE = "qq_oauth_state"
        private const val EXTRA_PLUGIN_NAVIGATION_SESSION = "qq_oauth_plugin_navigation_session"
        private const val PENDING_PREFS = "qq_oauth_pending_login"
        private const val KEY_STATE = "state"
        private const val KEY_LOGIN_TYPE = "login_type"
        private const val KEY_PLUGIN_NAVIGATION_SESSION = "plugin_navigation_session"

        fun createIntent(context: Context, url: String, state: String, loginType: Int): Intent = Intent(context, QqOAuthActivity::class.java)
            .putExtra(EXTRA_URL, url).putExtra(EXTRA_STATE, state).putExtra(EXTRA_LOGIN_TYPE, loginType)
            .putExtra(EXTRA_PLUGIN_NAVIGATION_SESSION, MusicPluginNavigation.sessionFor(context))

        /** Reopens an in-progress OAuth page when the system browser role receives Tencent's ptlogin jump. */
        fun createPtloginContinuationIntent(context: Context, uri: Uri): Intent? {
            val pending = context.getSharedPreferences(PENDING_PREFS, Context.MODE_PRIVATE)
            val openLoginData = uri.getQueryParameter("pt_openlogin_data").orEmpty()
            val parsed = openLoginData.takeIf(String::isNotBlank)?.let {
                runCatching { Uri.parse("https://oauth.invalid/?$it") }.getOrNull()
            }
            val state = parsed?.getQueryParameter("state").orEmpty()
                .ifBlank { pending.getString(KEY_STATE, "").orEmpty() }
            if (state.length != 32 || state.any(Char::isWhitespace)) return null
            val redirect = parsed?.getQueryParameter("redirect_uri").orEmpty()
            val loginType = redirect.takeIf(String::isNotBlank)?.let {
                runCatching { Uri.parse(it).getQueryParameter("login_type")?.toIntOrNull() }.getOrNull()
            }?.takeIf { it in 1..2 } ?: pending.getInt(KEY_LOGIN_TYPE, 1)
            return Intent(context, QqOAuthActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(uri)
                .putExtra(EXTRA_URL, uri.toString())
                .putExtra(EXTRA_STATE, state)
                .putExtra(EXTRA_LOGIN_TYPE, loginType)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }
}
