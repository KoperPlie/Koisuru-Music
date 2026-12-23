package com.ai.assistance.koisuru.musicdemo.ui

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.ai.assistance.koisuru.musicdemo.data.MusicApiException
import com.ai.assistance.koisuru.musicdemo.data.QishuiPassportBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

private const val QISHUI_SIGNER_URL = "https://api.qishui.com/__qishui_signer__"
private const val QISHUI_GLUE_PATH = "/security/sdk-glue.js"
private const val QISHUI_SIGNER_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "SodaMusic/3.2.1 Chrome/136.0.7103.59 Electron/36.4.0-rs.22.release.main.1 " +
        "TTElectron/36.4.0-rs.22.release.main.1 Safari/537.36"

private val QISHUI_COOKIE_ORIGINS = listOf(
    "https://api.qishui.com",
    "https://bff-pc.qishui.com",
    "https://www.qishui.com",
    "https://passport.qishui.com",
    "https://qishui.douyin.com",
)

private val QISHUI_COOKIE_NAMES = setOf(
    "sessionid", "sessionid_ss", "sid_guard", "sid_tt", "uid_tt", "uid_tt_ss",
    "ssid_ucp_v1", "sid_ucp_v1", "passport_csrf_token", "passport_csrf_token_default",
    "ttwid", "odin_tt", "n_mh", "passport_assist_user", "session_tlb_tag", "uid",
    "is_staff_user", "has_biz_token",
)

/**
 * Runs the official Qishui passport page in a hidden WebView. The page is
 * served at `https://api.qishui.com/__qishui_signer__` by intercepting the
 * request, so it shares the real Qishui origin and cookie jar. The bundled
 * official sdk-glue loads bdms.js from the ByteDance CDN and signs passport
 * XHRs with `a_bogus` / `msToken`, mirroring qsyy's working Android WebView
 * passport poller.
 */
class QishuiWebSigner(context: Context) : QishuiPassportBridge {
    private val assets = context.applicationContext.assets
    val webView: WebView = createSignerWebView(context)
    private val requestIds = AtomicLong(0)
    @Volatile private var closed = false
    @Volatile private var verifyUsed = false
    private var navigationDone: CompletableDeferred<Unit>? = null

    @SuppressLint("SetJavaScriptEnabled")
    private fun createSignerWebView(context: Context): WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.userAgentString = QISHUI_SIGNER_UA
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) settings.safeBrowsingEnabled = true
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(this, true)
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                Log.d(
                    "QishuiQr",
                    "console ${message.messageLevel()} ${message.message()} @${message.lineNumber()}",
                )
                return true
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url ?: return null
                if (url.host == "api.qishui.com" && url.path?.startsWith("/__qishui_signer__") == true) {
                    val bytes = qishuiSignerHtml().toByteArray(Charsets.UTF_8)
                    return WebResourceResponse(
                        "text/html",
                        "utf-8",
                        200,
                        "OK",
                        mapOf(
                            "Cache-Control" to "no-store",
                            "Content-Type" to "text/html; charset=utf-8",
                        ),
                        ByteArrayInputStream(bytes),
                    )
                }
                if (url.path == QISHUI_GLUE_PATH || url.path == "/security/react.js" || url.path == "/security/react-dom.js") {
                    val assetName = when (url.path) {
                        "/security/react.js" -> "qishui_react.js"
                        "/security/react-dom.js" -> "qishui_react_dom.js"
                        else -> "qishui_sdk_glue.js"
                    }
                    return WebResourceResponse(
                        "application/javascript",
                        "utf-8",
                        200,
                        "OK",
                        mapOf(
                            "Cache-Control" to "no-store",
                            "Content-Type" to "application/javascript; charset=utf-8",
                        ),
                        assets.open(assetName),
                    )
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase()
                return scheme != null && scheme != "http" && scheme != "https"
            }

            @Deprecated("Legacy WebView callback")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val scheme = url?.let { Uri.parse(it).scheme?.lowercase() }
                return scheme != null && scheme != "http" && scheme != "https"
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                navigationDone?.complete(Unit)
            }
        }
        loadUrl(QISHUI_SIGNER_URL)
    }

    override suspend fun initialize(): String = withContext(Dispatchers.Main) {
        check(!closed) { "汽水登录组件已关闭" }
        clearQishuiCookies()
        val href = evalJs("location.href || ''")
        if (verifyUsed) {
            verifyUsed = false
            webView.loadUrl(QISHUI_SIGNER_URL)
            delay(300)
        } else if ((href.startsWith("http://") || href.startsWith("https://")) && !href.startsWith(QISHUI_SIGNER_URL)) {
            // A previous login attempt may have navigated to the confirmation
            // redirect. Bring the signer page back before issuing a new QR.
            webView.loadUrl(QISHUI_SIGNER_URL)
            delay(300)
        }
        val deadline = SystemClock.uptimeMillis() + 25_000
        var ready = false
        while (SystemClock.uptimeMillis() < deadline) {
            ready = evalJs("(window.bdms && typeof window.bdms === 'object') ? '1' : '0'") == "1"
            if (ready) break
            delay(200)
        }
        if (!ready) throw MusicApiException("汽水安全组件加载超时，请检查网络后重试")
        Log.d(
            "QishuiQr",
            "glue ready href=${evalJs("location.href || ''")} " +
                "ua=${evalJs("navigator.userAgent || ''")}",
        )
        delay(300)
        "ready"
    }

    override suspend fun request(
        method: String,
        path: String,
        params: Map<String, String>,
        headers: Map<String, String>,
        body: String?,
    ): JSONObject = withContext(Dispatchers.Main) {
        check(!closed) { "汽水登录组件已关闭" }
        val id = "qs${requestIds.incrementAndGet()}"
        val jsonParams = JSONObject().apply { params.forEach { (key, value) -> put(key, value) } }
        val jsonHeaders = JSONObject().apply { headers.forEach { (key, value) -> put(key, value) } }
        val spec = JSONObject()
            .put("method", method)
            .put("path", path)
            .put("params", jsonParams)
            .put("headers", jsonHeaders)
            .put("body", body ?: JSONObject.NULL)
            .put("timeout", 20_000)
        Log.d("QishuiQr", "bridge request $method $path params=${params.keys.toList()} headers=${headers.keys.toList()}")
        evalJs("window.__qsCall(${JSONObject.quote(id)}, $spec); '1'")
        val deadline = SystemClock.uptimeMillis() + 25_000
        while (SystemClock.uptimeMillis() < deadline) {
            val raw = evalJs("(window.__qsPending && window.__qsPending[${JSONObject.quote(id)}]) || ''")
            if (raw.isNotBlank()) {
                val wrapped = runCatching { JSONObject(raw) }.getOrElse {
                    throw MusicApiException("汽水登录组件返回格式异常", cause = it)
                }
                if (!wrapped.optBoolean("ok", false)) {
                    val error = wrapped.optString("error").ifBlank { "网络错误" }
                    Log.d("QishuiQr", "bridge request failed: $error")
                    throw MusicApiException("汽水登录请求失败：$error")
                }
                return@withContext wrapped.optJSONObject("value")
                    ?: throw MusicApiException("汽水登录组件没有返回响应")
            }
            delay(100)
        }
        throw MusicApiException("汽水登录请求超时，请检查网络后重试")
    }

    private fun clearQishuiCookies() {
        val cookieManager = CookieManager.getInstance()
        val names = linkedSetOf<String>()
        QISHUI_COOKIE_ORIGINS.forEach { origin ->
            cookieManager.getCookie(origin).orEmpty().split(';').forEach { part ->
                val name = part.substringBefore('=', "").trim()
                if (name in QISHUI_COOKIE_NAMES) names += name
            }
        }
        if (names.isEmpty()) return
        val expired = "Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
        val origins = QISHUI_COOKIE_ORIGINS + "https://qishui.com"
        origins.forEach { origin ->
            names.forEach { name ->
                listOf("", "Domain=.qishui.com; ", "Domain=qishui.com; ").forEach { domain ->
                    runCatching { cookieManager.setCookie(origin, "$name=; $domain$expired") }
                }
            }
        }
        cookieManager.flush()
        Log.d("QishuiQr", "cleared old qishui web cookies: $names")
    }

    override suspend fun cookieHeader(): String = withContext(Dispatchers.Main) {
        val cookieManager = CookieManager.getInstance()
        cookieManager.flush()
        val collected = linkedMapOf<String, String>()
        QISHUI_COOKIE_ORIGINS.forEach { origin ->
            cookieManager.getCookie(origin).orEmpty().split(';').forEach { part ->
                val index = part.indexOf('=')
                if (index > 0) {
                    val name = part.substring(0, index).trim()
                    val value = part.substring(index + 1).trim()
                    if (name in QISHUI_COOKIE_NAMES && value.isNotEmpty() && !collected.containsKey(name)) {
                        collected[name] = value
                    }
                }
            }
        }
        collected.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    override suspend fun navigate(url: String): Boolean = withContext(Dispatchers.Main) {
        if (closed) return@withContext false
        val done = CompletableDeferred<Unit>()
        navigationDone = done
        webView.loadUrl(url)
        val finished = withTimeoutOrNull(12_000) { done.await() }
        navigationDone = null
        finished != null
    }

    override suspend fun verifySecond(decision: JSONObject, generalParams: JSONObject): Boolean = withContext(Dispatchers.Main) {
        check(!closed) { "汽水登录组件已关闭" }
        verifyUsed = true
        val id = "qv${requestIds.incrementAndGet()}"
        val spec = JSONObject().put("decision", decision).put("generalParams", generalParams)
        evalJs("window.__qsCallVerify(${JSONObject.quote(id)}, $spec); '1'")
        val deadline = SystemClock.uptimeMillis() + 300_000
        while (SystemClock.uptimeMillis() < deadline) {
            val raw = evalJs("(window.__qsPending && window.__qsPending[${JSONObject.quote(id)}]) || ''")
            if (raw.isNotBlank()) {
                val wrapped = runCatching { JSONObject(raw) }.getOrElse {
                    throw MusicApiException("汽水安全验证组件返回格式异常", cause = it)
                }
                if (!wrapped.optBoolean("ok", false)) {
                    val error = wrapped.optString("error").ifBlank { "安全验证页面加载失败" }
                    Log.d("QishuiQr", "second verify failed: $error")
                    throw MusicApiException("汽水安全验证失败：$error")
                }
                val value = wrapped.optJSONObject("value")
                return@withContext value?.optBoolean("status", false) == true
            }
            delay(150)
        }
        throw MusicApiException("汽水安全验证超时，请重新扫码")
    }

    override suspend fun cancelSecondVerify() {
        withContext(Dispatchers.Main) {
            runCatching { evalJs("if (window.__qsCancelVerify) window.__qsCancelVerify(); '1'") }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        webView.post {
            runCatching { webView.stopLoading() }
            runCatching { webView.destroy() }
        }
    }

    private suspend fun evalJs(script: String): String = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            try {
                webView.evaluateJavascript(script) { raw ->
                    if (!continuation.isActive) return@evaluateJavascript
                    val decoded = runCatching { JSONTokener(raw).nextValue() }.getOrNull()
                    val value = when (decoded) {
                        is String -> decoded
                        is Boolean, is Number -> decoded.toString()
                        null -> ""
                        else -> raw.orEmpty()
                    }
                    continuation.resume(value)
                }
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(error))
            }
        }
    }
}

private fun qishuiSignerHtml(): String = """
<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=5,user-scalable=yes"><title>Qishui Signer</title>
<style>html,body{margin:0;padding:0;min-height:100%;background:#fff;color:#222;font-family:system-ui,sans-serif}#verify-root{min-height:100vh}#qr{display:none}</style>
</head><body>
<div id="verify-root"></div>
<script src="/security/react.js"></script>
<script src="/security/react-dom.js"></script>
<script>
window.ucSecondVerifyReact = window.React;
window.ucSecondVerifyReactDom = window.ReactDOM;
</script>
<script src="/security/sdk-glue.js"></script>
<script>
window._SdkGlueInit({
  self: { aid: 386088, pageId: 24554 },
  bdms: { aid: 386088, paths: ['/passport', '/luna'] }
});
window.__qsXhr = function (method, url, headers, body, timeout) {
  return new Promise(function (resolve, reject) {
    try {
      var xhr = new XMLHttpRequest();
      xhr.open(method || 'GET', url, true);
      xhr.withCredentials = true;
      var hs = headers || {};
      Object.keys(hs).forEach(function (k) {
        if (/^(cookie|user-agent|host|content-length|origin|referer)$/i.test(k)) return;
        try { xhr.setRequestHeader(k, String(hs[k])); } catch (e) {}
      });
      xhr.timeout = timeout || 20000;
      xhr.onload = function () {
        resolve({
          status: xhr.status,
          body: xhr.responseText,
          responseURL: xhr.responseURL,
          headers: xhr.getAllResponseHeaders()
        });
      };
      xhr.onerror = function () { reject(new Error('XMLHttpRequest network error')); };
      xhr.ontimeout = function () { reject(new Error('XMLHttpRequest timeout')); };
      xhr.send(body == null ? null : body);
    } catch (e) { reject(e); }
  });
};
window.__qsRequest = function (spec) {
  return new Promise(function (resolve, reject) {
    try {
      var url = new URL(spec.path, 'https://api.qishui.com');
      var params = spec.params || {};
      Object.keys(params).forEach(function (k) {
        if (params[k] != null) url.searchParams.set(k, String(params[k]));
      });
      window.__qsXhr(
        spec.method || 'GET',
        url.toString(),
        spec.headers || {},
        spec.body == null ? null : spec.body,
        spec.timeout || 20000
      ).then(function (v) { resolve(v); }, function (e) { reject(e); });
    } catch (e) { reject(e); }
  });
};
window.__qsCall = function (id, spec) {
  window.__qsPending = window.__qsPending || {};
  window.__qsRequest(spec).then(function (value) {
    window.__qsPending[id] = JSON.stringify({ ok: true, value: value });
  }, function (error) {
    window.__qsPending[id] = JSON.stringify({ ok: false, error: String(error && error.message || error) });
  });
  return true;
};
window.__qsVerify = function (decision, generalParams) {
  return new Promise(function (resolve, reject) {
    try {
      if (!decision.url) throw new Error('missing-verification-resource');
      var url = new URL(decision.url);
      var roots = ['qishui.com', 'zijieapi.com', 'yhgfb-cn-static.com', 'bytetos.com', 'bytescm.com', 'bytegoofy.com', 'bytedance.com'];
      if (url.protocol !== 'https:' || url.username || url.password ||
          !roots.some(function (root) { return url.hostname === root || url.hostname.endsWith('.' + root); })) {
        throw new Error('unsupported-verification-resource');
      }
      var eventParams = decision.event_params || {};
      if (typeof eventParams === 'string') eventParams = JSON.parse(eventParams);
      url.searchParams.set('aid', '386088');
      url.searchParams.set('verify_reason', String(eventParams.verify_reason || ''));
      url.searchParams.set('verify_scene', String(eventParams.verify_scene || ''));
      window.${"$$"}account_verify_portrait_id = decision.verify_portrait_id || '';
      function invoke() {
        if (typeof window.ucWebSecondVerify !== 'function') {
          reject(new Error('verification-entry-missing'));
          return;
        }
        var finished = false;
        var complete = function (value) {
          if (finished) return;
          finished = true;
          window.__qsVerifyFinish = null;
          resolve({ status: value && value.status === true });
        };
        window.__qsVerifyFinish = complete;
        window.ucWebSecondVerify(Object.assign({}, decision, {
          aid: 386088,
          isNewVerifyUI: true,
          generalParams: generalParams,
          event_params: eventParams,
          verifyFinishCallback: complete,
          newSecondVerifyWebOptions: { host: 'https://api.qishui.com', verifyAppName: '汽水音乐移动端' },
          newSecondVerificationCall: { reportAppLog: function () {} },
          monitorTime: { startTime: Date.now(), fetchEndTime: Date.now(), scriptLoadStartTime: 0, scriptLoadEndTime: Date.now(), renderStartTime: Date.now() },
          fun: decision.verify_from === 'verify_center' ? 'verify_center' : 'verify',
          uc_account_verify_version: '1.0.29'
        }));
      }
      if (typeof window.ucWebSecondVerify === 'function') {
        invoke();
        return;
      }
      var script = document.createElement('script');
      script.src = url.href;
      script.crossOrigin = 'anonymous';
      var timer = setTimeout(function () {
        script.remove();
        reject(new Error('verification-load-timeout'));
      }, 20000);
      script.onload = function () {
        clearTimeout(timer);
        invoke();
      };
      script.onerror = function () {
        clearTimeout(timer);
        reject(new Error('verification-load-failed'));
      };
      document.head.appendChild(script);
    } catch (e) {
      reject(e);
    }
  });
};
window.__qsCallVerify = function (id, spec) {
  window.__qsPending = window.__qsPending || {};
  window.__qsVerify(spec.decision, spec.generalParams).then(function (value) {
    window.__qsPending[id] = JSON.stringify({ ok: true, value: value });
  }, function (error) {
    window.__qsPending[id] = JSON.stringify({ ok: false, error: String(error && error.message || error) });
  });
  return true;
};
window.__qsCancelVerify = function () {
  if (typeof window.__qsVerifyFinish === 'function') window.__qsVerifyFinish({ status: false });
};
</script>
</body></html>
""".trimIndent()
