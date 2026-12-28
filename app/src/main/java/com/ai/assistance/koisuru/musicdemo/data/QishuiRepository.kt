package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Log
import com.ai.assistance.koisuru.musicdemo.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.UUID

data class QishuiQrSession(
    val token: String,
    val url: String,
    val imageData: String = "",
    val isFrontier: Boolean = false,
    val deviceId: String = "",
    val installId: String = "",
    val msToken: String = "",
    val portraitId: String = "",
    val sourceInfo: String = "",
    val carState: String = "",
    val carExpiresAt: Long = 0L,
)
data class QishuiQrPoll(val state: String, val message: String = "", val credential: String? = null, val verification: String? = null)
private data class QishuiSignedRequest(val url: String, val headers: Map<String, String>, val deviceId: String = "")
private data class QishuiStreamCandidate(
    val url: String,
    val quality: String,
    val bitrate: Int,
    val size: Long = 0L,
    val encrypted: Boolean = false,
    val spade: String = "",
    val codec: String = "",
)
private data class QishuiStreamPayload(
    val candidates: List<QishuiStreamCandidate>,
    val totalDurationMs: Long,
    val returnedDurationMs: Long?,
    val previewStartMs: Long,
)

/**
 * Bridge to the official Qishui passport web login running in a hidden WebView.
 * Passport QR login must be issued from a browser context so the official
 * bdms.js security component can inject `a_bogus` / `msToken` and keep the
 * resulting qishui.com session cookies.
 */
interface QishuiPassportBridge {
    suspend fun initialize(): String
    suspend fun request(
        method: String,
        path: String,
        params: Map<String, String>,
        headers: Map<String, String>,
        body: String?,
    ): JSONObject
    suspend fun cookieHeader(): String
    suspend fun navigate(url: String): Boolean
    suspend fun verifySecond(decision: JSONObject, generalParams: JSONObject): Boolean
    suspend fun cancelSecondVerify()
    fun close()
}

/** Android adapter for the public/catalog part of the Qishui desktop protocol. */
class QishuiRepository(context: Context) : MusicRepository {
    private val store = PlatformCredentialStore(context, "qishui_music_credentials_v3", "koisuru_music_qishui_v3", "koisuru-music:qishui:v3")
    private val car = QishuiCarProtocol()
    private val carLock = Any()
    @Volatile private var carSession: JSONObject? = null
    private val devicePreferences = context.getSharedPreferences("qishui_music_device_v1", Context.MODE_PRIVATE)
    private val deviceId = persistedDigits("device_id", 16)
    private val installId = persistedDigits("install_id", 15)
    private val cdid = devicePreferences.getString("cdid", null) ?: UUID.randomUUID().toString().also {
        devicePreferences.edit().putString("cdid", it).apply()
    }
    private val passportPortraitId = devicePreferences.getString("passport_portrait_id", null) ?: UUID.randomUUID().toString().also {
        devicePreferences.edit().putString("passport_portrait_id", it).apply()
    }
    private val accountPreferences = context.getSharedPreferences("qishui_music_account_v1", Context.MODE_PRIVATE)
    private val signerPreferences = context.getSharedPreferences("qishui_music_signer_v1", Context.MODE_PRIVATE)
    private val signerDeviceLock = Mutex()
    @Volatile private var signerDeviceId: String? = signerPreferences.getString("device_id", null)
    private val cookies = mutableMapOf<String, MutableList<Cookie>>()
    private val tracks = linkedMapOf<Long, JSONObject>()
    private val playlistsById = linkedMapOf<Long, JSONObject>()
    private val audioCacheDir = File(context.applicationContext.cacheDir, "qishui_audio")
    private val listeningStore = ListeningStore(context.applicationContext)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .cookieJar(object : CookieJar {
            override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(cookies) {
                cookies.values.flatten().filter { it.matches(url) }.distinctBy { Triple(it.name, it.domain, it.path) }
            }
            override fun saveFromResponse(url: HttpUrl, values: List<Cookie>) {
                synchronized(cookies) {
                    values.forEach { value ->
                        val bucket = cookies.getOrPut(value.domain.removePrefix(".")) { mutableListOf() }
                        bucket.removeAll { it.name == value.name && it.domain == value.domain && it.path == value.path }
                        if (value.expiresAt > System.currentTimeMillis() && value.value.isNotEmpty()) bucket += value
                    }
                    persistCookies()
                }
            }
        }).build()
    private val signerClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val signedApiClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    // No CookieJar: web track_v2 needs the exact filtered web-session cookie.
    private val webClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val audioClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    override val hasSession: Boolean get() = runCatching {
        val carActive = synchronized(carLock) {
            val session = carSession
            session != null && session.optString("ticket").isNotBlank() &&
                session.optLong("expiresAt", 0L) > System.currentTimeMillis() / 1000
        }
        if (carActive) return@runCatching true
        val value = storedCookieHeader()
        SESSION_COOKIE_NAMES.any { name ->
            value.split(';').asSequence().map { it.trim() }.any { pair ->
                pair.substringBefore('=', "").trim() == name && pair.substringAfter('=', "").isNotBlank()
            }
        }
    }.getOrDefault(false)
    override val searchPageSize: Int get() = 20

    init {
        restoreCookies()
        restoreCarSession()
    }

    private fun isCarSession(): Boolean = synchronized(carLock) {
        val session = carSession ?: return@synchronized false
        session.optString("ticket").isNotBlank() &&
            session.optLong("expiresAt", 0L) > System.currentTimeMillis() / 1000
    }

    private fun carSessionCopy(): JSONObject? = synchronized(carLock) {
        carSession?.let { JSONObject(it.toString()) }
    }

    private fun restoreCarSession() {
        val raw = runCatching { store.read() }.getOrNull() ?: return
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (root.optString("mode") != "car") return
        val session = root.optJSONObject("car_session") ?: return
        if (session.optString("ticket").isBlank() || session.optString("privateKey").isBlank()) return
        synchronized(carLock) { carSession = JSONObject(session.toString()) }
    }

    private fun persistCarSession(session: JSONObject) {
        synchronized(carLock) { carSession = JSONObject(session.toString()) }
        store.save(JSONObject().put("mode", "car").put("car_session", session).toString())
    }

    private fun updateCarSession(session: JSONObject) {
        runCatching { persistCarSession(session) }
    }

    override fun saveCredential(value: String) {
        val trimmed = value.trim()
        val parsedJson = if (trimmed.startsWith("{")) runCatching { JSONObject(trimmed) }.getOrNull() else null
        val car = parsedJson?.let {
            when {
                it.optString("mode") == "car" -> it.optJSONObject("car_session") ?: it
                it.has("ticket") && it.has("privateKey") -> it
                it.has("car_session") -> it.optJSONObject("car_session")
                else -> null
            }
        }
        if (car != null) {
            require(car.optString("ticket").isNotBlank() && car.optString("privateKey").isNotBlank()) {
                "汽水车机登录凭据不完整，请重新扫码"
            }
            val expiresAt = car.optLong("expiresAt", 0L)
            require(expiresAt > System.currentTimeMillis() / 1000) { "汽水车机登录已过期，请重新扫码" }
            accountPreferences.edit().clear().apply()
            persistCarSession(car)
            synchronized(cookies) { cookies.clear() }
            car.optJSONObject("profile")?.let { cacheProfileAccount(it) }
            return
        }
        val cookie = when {
            trimmed.startsWith("{") -> parsedJson?.optString("cookie")?.ifBlank { parsedJson.optString("cookies") }.orEmpty()
            else -> trimmed
        }.trim()
        require(cookie.isNotBlank()) { "汽水音乐登录没有返回会话凭据" }
        accountPreferences.edit().clear().apply()
        val parsed = cookie.split(';').mapNotNull { part ->
            val pair = part.trim().split('=', limit = 2)
            if (pair.size == 2 && pair[0].isNotBlank()) pair[0].trim() to pair[1].trim() else null
        }.toMap().toMutableMap()
        if (parsed["sessionid"].isNullOrBlank() && !parsed["sessionid_ss"].isNullOrBlank()) {
            parsed["sessionid"] = parsed.getValue("sessionid_ss")
        }
        require(SESSION_COOKIE_NAMES.any { !parsed[it].isNullOrBlank() }) {
            "汽水音乐登录会话不完整，请重新扫码"
        }
        synchronized(carLock) { carSession = null }
        store.save(JSONObject().put("cookie", parsed.entries.joinToString("; ") { "${it.key}=${it.value}" }).toString())
        synchronized(cookies) {
            cookies.clear()
            parsed.forEach { (name, value) -> cookies.getOrPut("qishui.com") { mutableListOf() } += Cookie.Builder().name(name).value(value).domain("qishui.com").path("/").build() }
        }
    }

    private fun cacheProfileAccount(profile: JSONObject) {
        val idText = first(profile, "id", "uid", "user_id", "userId")
        if (idText.isBlank() || idText == "0") return
        val name = first(profile, "nickname", "nick_name", "name", "screen_name", "display_name")
            .ifBlank { "汽水音乐用户" }
        val avatar = firstUrl(profile, "medium_avatar_url", "larger_avatar_url", "avatar_url", "thumb_avatar_url")
        saveCachedAccount(Account(stableId("qishui-account:$idText"), name, avatar))
    }

    override fun clearSession() {
        store.clear()
        accountPreferences.edit().clear().apply()
        synchronized(carLock) { carSession = null }
        synchronized(cookies) { cookies.clear() }
        tracks.clear()
        playlistsById.clear()
    }

    suspend fun beginQrLogin(): QishuiQrSession = withContext(Dispatchers.IO) {
        val qr = car.createQr()
        QishuiQrSession(
            token = qr.upstreamToken,
            url = qr.deepLink,
            imageData = qr.imageData,
            carState = qr.state,
            carExpiresAt = qr.expiresAt,
        )
    }

    /**
     * Desktop/PC Passport QR login, based on mygo-music-qishui, qsyy and
     * libresoda/sodam. The QR is rendered locally from the official PC
     * `scan_login` route and scanned with the Qishui Music app; polling runs
     * through the official bdms.js security page in a hidden WebView.
     */
    suspend fun beginDesktopQrLogin(bridge: QishuiPassportBridge): QishuiQrSession = withContext(Dispatchers.IO) {
        bridge.initialize()
        val seed = QishuiQrSession(
            token = "",
            url = "",
            deviceId = randomDigits(16),
            installId = randomDigits(15),
            msToken = "",
            portraitId = "${UUID.randomUUID()}.login",
            sourceInfo = "",
        )
        val params = passportSessionParams(
            seed,
            linkedMapOf(
                "next" to API,
                "need_logo" to "false",
                "need_short_url" to "false",
                "is_frontier" to "false",
            ),
        )
        val json = passportRequest(bridge, seed, "GET", "/passport/web/get_qrcode/", params, null)
        val data = json.optJSONObject("data") ?: json
        val errorCode = firstInt(data, "error_code")
        val token = first(data, "token")
        val indexUrl = first(data, "qrcode_index_url", "qrcode_url", "url")
        val description = first(data, "description", "message", "status_msg")
            .ifBlank { first(json, "message") }
        if (errorCode != 0 || token.isBlank() || indexUrl.isBlank()) {
            throw MusicApiException(
                "汽水桌面版二维码生成失败${if (description.isBlank()) "" else "：$description"}" +
                    if (errorCode != 0) "（错误码 $errorCode）" else "",
                errorCode.takeIf { it != 0 },
            )
        }
        seed.copy(
            token = token,
            url = scanLoginUrl(token),
            imageData = "",
            isFrontier = data.optBoolean("is_frontier", false),
        )
    }

    suspend fun pollDesktopQrLogin(session: QishuiQrSession, bridge: QishuiPassportBridge): QishuiQrPoll = withContext(Dispatchers.IO) {
        val params = passportSessionParams(session)
        val form = formEncode(
            linkedMapOf(
                "need_logo" to "false",
                "need_short_url" to "false",
                "is_frontier" to if (session.isFrontier) "true" else "false",
                "token" to session.token,
                "is_new_login" to "1",
                "next" to API,
            ),
        )
        val json = passportRequest(bridge, session, "POST", "/passport/web/check_qrconnect/", params, form)
        handleDesktopQrResponse(bridge, session, json)
    }

    private suspend fun handleDesktopQrResponse(
        bridge: QishuiPassportBridge,
        session: QishuiQrSession,
        json: JSONObject,
    ): QishuiQrPoll {
        val data = json.optJSONObject("data") ?: json
        val status = first(data, "status", "state").lowercase()
        val errorCode = firstInt(data, "error_code")
        val description = first(data, "description", "message", "status_msg")
            .ifBlank { first(json, "message") }
        val confirmed = status in setOf("3", "confirmed", "success") ||
            data.optBoolean("logged_in", false) ||
            data.has("session_cookie") || json.has("session_cookie") ||
            data.optJSONObject("auth")?.optString("sessionid").orEmpty().isNotBlank()
        Log.d(
            "QishuiQr",
            "desktop poll status=$status error=$errorCode description=$description confirmed=$confirmed " +
                "dataKeys=${data.keys().asSequence().toList()} hasBiz=${data.opt("biz_params") != null}",
        )
        return when {
            errorCode == 2046 -> QishuiQrPoll(
                state = "verify",
                message = "请完成汽水官方安全验证",
                verification = data.toString(),
            )
            errorCode == 2 || status in setOf("expired", "expire", "timeout") ->
                QishuiQrPoll("expired", "二维码已过期，请刷新")
            confirmed -> {
                var cookie = mergeCookieHeader(bridge.cookieHeader(), extractPassportCookies(json, data))
                if (!hasQishuiLoginCookie(cookie)) {
                    val redirect = first(data, "redirect_url", "redirectUrl")
                        .ifBlank { first(json, "redirect_url", "redirectUrl") }
                    if (redirect.isNotBlank()) {
                        runCatching { bridge.navigate(redirect) }
                        cookie = mergeCookieHeader(bridge.cookieHeader(), extractPassportCookies(json, data))
                    }
                }
                if (hasQishuiLoginCookie(cookie)) {
                    QishuiQrPoll("done", "登录成功", JSONObject().put("cookie", cookie).toString())
                } else {
                    QishuiQrPoll("error", "登录成功但未收到汽水会话，请重新扫码")
                }
            }
            status in setOf("scanned", "2") -> QishuiQrPoll("scanned", "已扫码，请在汽水音乐 App 中确认登录")
            status in setOf("cancelled", "canceled", "rejected", "denied") -> QishuiQrPoll("rejected", "登录被取消")
            errorCode == 7 || description.contains("频繁") -> QishuiQrPoll("rate", "访问太频繁，正在等待后自动重试…")
            errorCode != 0 -> QishuiQrPoll("error", description.ifBlank { "汽水桌面版扫码失败（$errorCode）" })
            else -> QishuiQrPoll("waiting", "请使用汽水音乐 App 扫码")
        }
    }

    suspend fun verifyDesktopSecond(
        bridge: QishuiPassportBridge,
        session: QishuiQrSession,
        decision: JSONObject,
    ): JSONObject? = withContext(Dispatchers.IO) {
        val expanded = prepareDesktopVerification(bridge, session, decision)
        val general = JSONObject()
            .put("device_id", session.deviceId)
            .put("install_id", session.installId)
            .put("did", session.deviceId)
            .put("iid", session.installId)
            .put("device_platform", "PC")
            .put("version_code", "3.5.2")
        Log.d("QishuiQr", "starting second verify keys=${expanded.keys().asSequence().toList()}")
        val verified = bridge.verifySecond(expanded, general)
        Log.d("QishuiQr", "second verify result=$verified")
        if (verified) expanded else null
    }

    suspend fun resendDesktopQrLogin(
        session: QishuiQrSession,
        bridge: QishuiPassportBridge,
        decision: JSONObject,
    ): QishuiQrPoll = withContext(Dispatchers.IO) {
        val params = passportSessionParams(session, linkedMapOf("isResend" to "true"))
        val bodyParams = linkedMapOf(
            "need_logo" to "false",
            "need_short_url" to "false",
            "is_frontier" to if (session.isFrontier) "true" else "false",
            "token" to session.token,
            "is_new_login" to "1",
            "next" to API,
        )
        businessParams(decision.opt("biz_params")).forEach { (key, value) -> bodyParams[key] = value }
        val form = formEncode(bodyParams)
        val json = passportRequest(bridge, session, "POST", "/passport/web/check_qrconnect/", params, form)
        handleDesktopQrResponse(bridge, session, json)
    }

    private suspend fun prepareDesktopVerification(
        bridge: QishuiPassportBridge,
        session: QishuiQrSession,
        decision: JSONObject,
    ): JSONObject {
        if (!first(decision, "verify_from").equals("verify_center", true)) return decision
        val body = linkedMapOf<String, String>()
        body["aid"] = "386088"
        val keys = decision.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == "is_login") continue
            val value = decision.opt(key)
            when (value) {
                null, JSONObject.NULL -> {}
                is JSONObject, is JSONArray -> body[key] = value.toString()
                is String, is Number, is Boolean -> body[key] = value.toString()
            }
        }
        body["device_id"] = session.deviceId
        body["install_id"] = session.installId
        body["device_platform"] = "PC"
        body["version_code"] = "3.5.2"
        val form = formEncode(body)
        val params = passportSessionParams(session)
        val root = passportRequest(bridge, session, "POST", "/passport/safe/pack_verify_ways_data/", params, form)
        val statusCode = firstInt(root, "status_code", "error_code")
        val data = root.optJSONObject("data")
        val dataCode = data?.let { firstInt(it, "error_code", "status_code") } ?: 0
        if (statusCode != 0 || dataCode != 0) {
            val code = if (statusCode != 0) statusCode else dataCode
            throw MusicApiException("汽水二次验证方式获取失败（错误码 $code）", code)
        }
        val packet = data ?: root
        return JSONObject(decision.toString()).apply {
            val packetKeys = packet.keys()
            while (packetKeys.hasNext()) {
                val key = packetKeys.next()
                put(key, packet.opt(key))
            }
        }
    }

    private fun businessParams(raw: Any?): LinkedHashMap<String, String> {
        val out = linkedMapOf<String, String>()
        if (raw == null || raw == JSONObject.NULL) return out
        val obj: JSONObject? = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull() ?: runCatching {
                val map = linkedMapOf<String, String>()
                raw.split('&').forEach { pair ->
                    val index = pair.indexOf('=')
                    if (index > 0) {
                        val key = java.net.URLDecoder.decode(pair.substring(0, index), "UTF-8")
                        val value = java.net.URLDecoder.decode(pair.substring(index + 1), "UTF-8")
                        map[key] = value
                    }
                }
                JSONObject(map)
            }.getOrNull()
            else -> null
        } ?: return out
        val jsonObject = obj ?: return out
        val keys = jsonObject.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key in setOf("__proto__", "constructor", "prototype", "token", "next")) continue
            val value = jsonObject.opt(key)
            if (value == null || value == JSONObject.NULL) continue
            val text = when (value) {
                is JSONObject, is JSONArray -> value.toString()
                is String, is Number, is Boolean -> value.toString()
                else -> ""
            }
            if (key.length <= 128 && text.length <= 16384) out[key] = text
        }
        return out
    }

    suspend fun pollQrLogin(session: QishuiQrSession): QishuiQrPoll = withContext(Dispatchers.IO) {
        val qr = QishuiCarProtocol.Qr(
            state = session.carState,
            upstreamToken = session.token,
            expiresAt = session.carExpiresAt,
            imageData = session.imageData,
            deepLink = session.url,
        )
        val result = car.pollQr(qr)
        when (result.status) {
            "new" -> QishuiQrPoll("waiting", "请使用抖音扫一扫授权登录汽水音乐")
            "scanned" -> QishuiQrPoll("scanned", "已扫码，请在手机上确认授权")
            "expired" -> QishuiQrPoll("expired", "二维码已过期，请刷新")
            "refused" -> QishuiQrPoll("rejected", "登录授权被拒绝")
            "confirmed" -> {
                val sessionJson = result.session ?: return@withContext QishuiQrPoll("error", "登录成功但没有拿到会话")
                result.profile?.let { cacheProfileAccount(it) }
                QishuiQrPoll("done", "登录成功", sessionJson.toString())
            }
            else -> QishuiQrPoll("waiting", "等待抖音扫码授权")
        }
    }

    private fun passportSessionParams(
        session: QishuiQrSession,
        extra: Map<String, String> = emptyMap(),
    ): LinkedHashMap<String, String> {
        val params = linkedMapOf(
            "passport_jssdk_version" to "2.4.13",
            "passport_jssdk_type" to "normal",
            "is_from_ttaccountsdk" to "1",
            "aid" to "386088",
            "language" to "zh",
            "account_sdk_source" to "web",
            "account_sdk_source_info" to "",
            "p_js_v" to "2.4.13",
            "p_js_t" to "pro",
            "p_zt" to "3.3.5",
            "p_ver" to "1.0.29",
            "request_host" to "app://resources",
            "p_bd" to "1.0.0.41",
            "biz_trace_id" to (System.currentTimeMillis() + SecureRandom().nextInt(1000)).toString(),
            "is_new_login" to "1",
            "is_from_iesaccountsaas" to "1",
            "device_id" to session.deviceId,
            "install_id" to session.installId,
            "did" to session.deviceId,
            "iid" to session.installId,
            "device_platform" to "PC",
            "version_code" to "3.3.0",
        )
        params.putAll(extra)
        return params
    }

    private suspend fun passportRequest(
        bridge: QishuiPassportBridge,
        session: QishuiQrSession,
        method: String,
        path: String,
        params: Map<String, String>,
        body: String?,
    ): JSONObject {
        val csrfToken = parseCookiePairs(bridge.cookieHeader())["passport_csrf_token"].orEmpty()
        val headers = passportRequestHeaders(csrfToken, body)
        val result = bridge.request(method, path, params, headers, body)
        val status = result.optInt("status", 0)
        val responseUrl = first(result, "responseURL").toHttpUrlOrNull()
        val aBogus = responseUrl?.queryParameter("a_bogus").orEmpty()
        Log.d(
            "QishuiQr",
            "passport $method $path status=$status aBogusLen=${aBogus.length} " +
                "urlLen=${responseUrl?.toString()?.length ?: 0} csrf=${csrfToken.isNotBlank()}",
        )
        if (aBogus.length != 44) {
            throw MusicApiException("汽水安全签名生成失败（a_bogus 缺失），请检查网络后重试")
        }
        val text = first(result, "body")
        if (status !in 200..299 && text.isBlank()) {
            throw MusicApiException("汽水登录请求失败（HTTP $status）", status)
        }
        return runCatching { JSONObject(text) }.getOrElse {
            throw MusicApiException("汽水登录返回格式无法读取", cause = it)
        }
    }

    private fun passportRequestHeaders(
        csrfToken: String,
        body: String?,
    ): Map<String, String> {
        val headers = linkedMapOf(
            "Accept" to "application/json, text/javascript",
            "bd-ticket-guard-version" to "2",
            "bd-ticket-guard-iteration-version" to "2",
            "bd-ticket-guard-ree-public-key" to
                "BAnIxKL96Jby5x+Um9i7HZ2c8O6lfZJRxm6yk73Mqcr06l2qIw2iqu2Mtm3U/6OI98usukA9dqxUlsctVWK9rKA=",
            "bd-ticket-guard-server-cert-sn" to "0",
        )
        if (csrfToken.isNotBlank()) headers["x-tt-passport-csrf-token"] = csrfToken
        if (body != null) {
            headers["Content-Type"] = "application/x-www-form-urlencoded"
            headers["x-ss-stub"] = md5Hex(body).uppercase()
        }
        return headers
    }

    private fun scanLoginUrl(token: String): String {
        val base = "https://bff-pc.qishui.com/light/invoke/scan_login".toHttpUrlOrNull()
            ?: return "https://bff-pc.qishui.com/light/invoke/scan_login?token=$token"
        return base.newBuilder()
            .setQueryParameter("token", token)
            .setQueryParameter("os", "Windows")
            .setQueryParameter("computer_name", "Koisuru Music")
            .build()
            .toString()
    }

    private fun formEncode(values: Map<String, String>): String =
        values.entries.joinToString("&") { (key, value) ->
            "${queryEscape(key)}=${queryEscape(value)}"
        }

    private fun queryEscape(value: String): String {
        val out = StringBuilder(value.length)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xff
            when {
                code in 'A'.code..'Z'.code || code in 'a'.code..'z'.code ||
                    code in '0'.code..'9'.code || code == '-'.code || code == '_'.code ||
                    code == '.'.code || code == '~'.code -> out.append(code.toChar())
                code == ' '.code -> out.append('+')
                else -> out.append('%').append("%02X".format(code))
            }
        }
        return out.toString()
    }

    private fun extractPassportCookies(json: JSONObject, data: JSONObject): Map<String, String> {
        val out = linkedMapOf<String, String>()
        fun readCookieText(value: Any?) {
            when (value) {
                is String -> if (value.isNotBlank()) {
                    parseCookiePairs(value).forEach { (name, cookieValue) -> out[name] = cookieValue }
                }
                is JSONObject -> {
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val raw = value.optString(key).trim()
                        if (raw.isNotBlank() && !raw.contains(';')) out[key.trim()] = raw
                    }
                }
                is JSONArray -> for (index in 0 until value.length()) readCookieText(value.opt(index))
            }
        }
        readCookieText(json.opt("cookie"))
        readCookieText(json.opt("cookies"))
        readCookieText(data.opt("cookie"))
        readCookieText(data.opt("cookies"))
        readCookieText(data.opt("session_cookie"))
        readCookieText(json.opt("session_cookie"))
        val auth = data.optJSONObject("auth") ?: json.optJSONObject("auth")
        for (source in listOf(data, json, auth)) {
            if (source == null) continue
            for (key in listOf("sessionid", "session_id", "sessionid_ss")) {
                val value = source.optString(key).trim()
                if (value.isNotBlank() && !value.contains(';')) {
                    out[if (key == "session_id") "sessionid" else key] = value
                }
            }
        }
        return out
    }

    private fun parseCookiePairs(header: String): LinkedHashMap<String, String> {
        val out = linkedMapOf<String, String>()
        header.split(';').forEach { part ->
            val index = part.indexOf('=')
            if (index > 0) {
                val name = part.substring(0, index).trim()
                val value = part.substring(index + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) out[name] = value
            }
        }
        return out
    }

    private fun mergeCookieHeader(base: String, extra: Map<String, String>): String {
        val merged = parseCookiePairs(base)
        extra.forEach { (name, value) -> if (name.isNotBlank() && value.isNotBlank()) merged[name] = value }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun hasQishuiLoginCookie(header: String): Boolean {
        val pairs = parseCookiePairs(header)
        return !pairs["sessionid"].isNullOrBlank() || !pairs["sessionid_ss"].isNullOrBlank()
    }

    private fun randomHex(bytes: Int): String {
        val data = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
        return data.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun newMsToken(): String {
        val random = ByteArray(88).also { SecureRandom().nextBytes(it) }
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(random) + "=="
    }

    private fun randomDigits(length: Int): String {
        val random = SecureRandom()
        return buildString {
            append(random.nextInt(9) + 1)
            repeat(length - 1) { append(random.nextInt(10)) }
        }
    }

    override suspend fun account(): Account {
        val carSession = carSessionCopy()
        if (carSession != null) {
            val profile = withContext(Dispatchers.IO) { car.fetchProfile(carSession) }
            val idText = first(profile, "id", "uid", "user_id", "userId")
            if (idText.isBlank() || idText == "0") throw MusicApiException("汽水车机账号资料无效", 401)
            val updated = JSONObject(carSession.toString()).put("userId", idText).put("profile", profile)
            updateCarSession(updated)
            val name = first(profile, "nickname", "nick_name", "name", "screen_name", "display_name")
                .ifBlank { "汽水音乐用户" }
            val avatar = firstUrl(profile, "medium_avatar_url", "larger_avatar_url", "avatar_url", "thumb_avatar_url")
            return Account(stableId("qishui-account:$idText"), name, avatar).also { saveCachedAccount(it) }
        }
        // The official desktop clients read the account from the unsigned PC
        // endpoint (`/luna/pc/me?aid=386088`) with only the session Cookie.
        val lunaResult = runCatching {
            requestJson("$API/luna/pc/me", requireSession = true)
        }
        Log.d("QishuiApi", "account luna/me ok=${lunaResult.isSuccess} err=${lunaResult.exceptionOrNull()?.message}")
        val roots = mutableListOf<JSONObject>()
        lunaResult.getOrNull()?.let(roots::add)
        if (roots.isEmpty()) {
            runCatching {
                requestJson(
                    PASSPORT_ACCOUNT_URL,
                    requireSession = true,
                )
            }.onSuccess(roots::add)
        }
        val profile = roots.asSequence().mapNotNull(::profileObject).firstOrNull()
        if (profile == null) {
            val failure = lunaResult.exceptionOrNull()
            if (failure is MusicApiException && failure.code in setOf(401, 1000016)) throw failure
            cachedAccount()?.let { return it }
            cookieAccount()?.let { return it.also(::saveCachedAccount) }
            throw MusicApiException("汽水音乐已收到登录 Cookie，但没有返回用户资料，请重新登录", 401, failure)
        }
        val idText = first(profile, "id", "uid", "user_id", "userId")
        if (idText.isBlank() || idText == "0") throw MusicApiException("汽水音乐登录会话无法验证用户资料", 401)
        val id = stableId("qishui-account:$idText")
        val name = first(profile, "nickname", "nick_name", "name", "screen_name", "display_name")
            .ifBlank { "汽水音乐用户" }
        val avatar = firstUrl(profile, "larger_avatar_url", "avatar_url", "medium_avatar_url", "avatar", "url_avatar", "image_url")
        return Account(id, name, avatar).also { saveCachedAccount(it) }
    }

    override suspend fun recommended(): List<Playlist> {
        if (isCarSession()) {
            return runCatching { playlists(account().id).take(8) }.getOrDefault(emptyList())
        }
        val result = runCatching {
            requestJson("$API/luna/pc/discover", body = JSONObject(), requireSession = hasSession)
        }.getOrNull()
        val rows = collectObjects(result, "playlists", "playlist", "resources", "items", "data")
        val parsed = rows.mapNotNull(::parsePlaylist).distinctBy { it.id }
        return if (parsed.isNotEmpty()) parsed else if (hasSession) playlists(account().id).take(8) else emptyList()
    }

    override suspend fun dailyPlaylists(): List<Playlist> {
        if (isCarSession()) {
            return runCatching { playlists(account().id).take(8) }.getOrDefault(emptyList())
        }
        val root = runCatching {
            requestJson("$API/luna/pc/discover", body = JSONObject(), requireSession = hasSession)
        }.getOrNull()
        val discovered = collectObjects(root, "playlists", "playlist", "resources", "items", "data")
            .mapNotNull(::parsePlaylist).distinctBy { it.id }
        return if (discovered.isNotEmpty()) discovered.take(8)
        else if (hasSession) runCatching { playlists(account().id).take(8) }.getOrDefault(emptyList())
        else emptyList()
    }

    override suspend fun dailyTracks(): List<Track> {
        if (isCarSession()) {
            return runCatching { search("热门", 0).take(30) }.getOrDefault(emptyList())
        }
        val rows = runCatching { feedSongTab() }.getOrNull()
        val parsed = collectObjects(rows, "media", "tracks", "songs", "items", "data").mapNotNull(::parseTrack).distinctBy { it.id }
        return if (parsed.isNotEmpty()) parsed else search("热门", 0).take(30)
    }

    override suspend fun likedIds(userId: Long): Set<Long> {
        if (isCarSession()) {
            val lists = runCatching { playlists(userId) }.getOrDefault(emptyList())
            val liked = lists.firstOrNull { it.isFavorites } ?: return emptySet()
            return runCatching { playlistTracks(liked.id).mapTo(linkedSetOf()) { it.id } }.getOrDefault(emptySet())
        }
        val lists = runCatching { playlists(userId) }.getOrDefault(emptyList())
        val liked = lists.firstOrNull { it.isFavorites }
        if (liked != null) return playlistTracks(liked.id).mapTo(linkedSetOf()) { it.id }
        val root = requestJson("$API/luna/pc/me/collection/mixed", query = mapOf("cursor" to "", "count" to "50"), requireSession = true)
        return collectObjects(root, "mixed_collections", "items", "tracks", "media", "media_resources")
            .mapNotNull(::parseTrack).mapTo(linkedSetOf()) { it.id }
    }

    private fun requireWritableSession() {
        if (isCarSession()) {
            throw MusicApiException("汽水车机扫码登录暂不支持修改喜欢、歌单和收藏操作，请使用汽水音乐 App")
        }
    }

    override suspend fun setLiked(trackId: Long, liked: Boolean) {
        requireWritableSession()
        val native = trackDocument(trackId).optString("id")
        if (native.isBlank()) throw MusicApiException("汽水歌曲标识已过期，请重新搜索")
        requestJson("$API/luna/pc/me/collection/media${if (liked) "" else "/delete"}", body = JSONObject().put("media", JSONArray().put(JSONObject().put("type", "track").put("id", native))).put("scene", ""), requireSession = true)
    }

    override suspend fun addTrack(playlistId: Long, trackId: Long) = playlistMutation(playlistId, trackId, true)
    override suspend fun removeTrack(playlistId: Long, trackId: Long) = playlistMutation(playlistId, trackId, false)

    private suspend fun playlistMutation(playlistId: Long, trackId: Long, add: Boolean) {
        requireWritableSession()
        val playlist = playlistsById[playlistId] ?: throw MusicApiException("请先刷新汽水音乐歌单")
        val pid = first(playlist, "id"); val tid = first(trackDocument(trackId), "id")
        requestJson("$API/luna/pc/me/playlist/media/${if (add) "append" else "delete"}", body = JSONObject().put("playlist_id", pid).put("media", JSONArray().put(JSONObject().put("id", tid).put("type", "track"))), requireSession = true)
    }

    override suspend fun createPlaylist(name: String, isPrivate: Boolean): Playlist {
        requireWritableSession()
        val root = requestJson("$API/luna/pc/me/playlist", body = JSONObject().put("name", name.trim()), requireSession = true)
        val raw = root.optJSONObject("playlist") ?: root.optJSONObject("data")?.optJSONObject("playlist") ?: root
        return parsePlaylist(raw) ?: throw MusicApiException("汽水音乐没有返回新歌单")
    }
    override suspend fun renamePlaylist(playlistId: Long, name: String) { requireWritableSession(); requestJson("$API/luna/pc/me/playlist/update", body = JSONObject().put("playlist_id", nativePlaylistId(playlistId)).put("name", name.trim()), requireSession = true) }
    override suspend fun deletePlaylist(playlistId: Long) { requireWritableSession(); requestJson("$API/luna/pc/me/playlist/delete", body = JSONObject().put("playlist_ids", JSONArray().put(nativePlaylistId(playlistId))), requireSession = true) }
    override suspend fun setPlaylistSubscribed(playlistId: Long, subscribed: Boolean) { requireWritableSession(); requestJson("$API/luna/pc/me/collection/playlist${if (subscribed) "" else "/delete"}", body = JSONObject().put("playlist_ids", JSONArray().put(nativePlaylistId(playlistId))), requireSession = true) }

    private fun carRows(data: JSONObject, mixed: Boolean): List<JSONObject> {
        val names = if (mixed) arrayOf("mixed_collections", "collection_list", "items")
        else arrayOf("playlists", "playlist_list", "items")
        for (name in names) {
            val array = data.optJSONArray(name)
            if (array != null) return array.objects()
        }
        return emptyList()
    }

    private fun parseCarPlaylist(row: JSONObject, mixed: Boolean, ownerId: Long): Playlist? {
        val entity = row.optJSONObject("entity") ?: row
        val explicitType = first(entity, "item_type").ifBlank { first(row, "item_type") }.lowercase()
        if (mixed) {
            if (explicitType.isNotBlank() && explicitType != "playlist") return null
            if (explicitType.isBlank()) {
                val hasPlaylist = row.has("playlist") || entity.has("playlist")
                val hasOther = row.has("album") || row.has("artist") || entity.has("album") || entity.has("artist")
                if (hasOther && !hasPlaylist) return null
            }
        }
        val item = row.optJSONObject("playlist") ?: entity.optJSONObject("playlist") ?: entity
        val base = item.optJSONObject("base_info") ?: item
        val native = first(base, "id", "playlist_id", "collection_id")
            .ifBlank { first(entity, "id") }
            .ifBlank { first(item, "id") }
        if (native.isBlank()) return null
        val id = stableId("qishui-playlist:$native")
        playlistsById[id] = JSONObject(item.toString()).put("id", native)
        val title = first(base, "title", "public_title", "name")
            .ifBlank { first(item, "title", "public_title", "name") }
            .ifBlank { "未命名歌单" }
        val cover = firstUrl(item.optJSONObject("display_info"), "url_cover", "cover_url")
            .ifBlank { firstUrl(base, "url_cover", "cover_url") }
            .ifBlank { firstUrl(item, "url_cover", "cover_url") }
        val statsCount = firstInt(item.optJSONObject("stats"), "media_count", "track_count")
            .takeIf { it > 0 }
            ?: firstInt(item.optJSONObject("resource_cnt"), "media_count", "track_cnt", "track_count").takeIf { it > 0 }
            ?: firstInt(item, "count_tracks", "track_count", "song_count")
            ?: firstInt(base, "count_tracks", "track_count")
        val typeInt = item.optInt("type", base.optInt("type", 0))
        val favorite = typeInt == 1 || title.equals("我喜欢的音乐", true) ||
            title.equals("Liked", true) || title.contains("我喜欢的音乐")
        val owner = base.optJSONObject("owner") ?: item.optJSONObject("owner") ?: base.optJSONObject("creator")
        val ownerIdText = first(owner, "id", "uid", "user_id")
            .ifBlank { first(item, "owner_id", "creator_id", "user_id") }
        val creatorId = if (ownerIdText.isNotBlank()) stableId("qishui-account:$ownerIdText")
        else if (!mixed) ownerId else 0L
        return Playlist(
            id = id,
            name = if (favorite) "我喜欢的音乐" else title,
            coverUrl = cover,
            trackCount = statsCount.coerceAtLeast(0),
            creatorId = creatorId,
            subscribed = mixed,
            isFavorites = favorite,
        )
    }

    private suspend fun carPlaylists(userId: Long): List<Playlist> {
        val session = carSessionCopy() ?: return emptyList()
        val ownRows = mutableListOf<JSONObject>()
        var cursor = ""
        val seen = mutableSetOf("")
        for (page in 0 until 50) {
            val root = withContext(Dispatchers.IO) { car.fetchLibrary(session, false, cursor, 50) }
            val data = root.optJSONObject("data") ?: root
            ownRows += carRows(data, false)
            val hasMore = data.optBoolean("has_more", false)
            val next = first(data, "next_cursor", "cursor")
            if (!hasMore || next.isBlank() || !seen.add(next)) break
            cursor = next
        }
        val own = ownRows.mapNotNull { parseCarPlaylist(it, false, userId) }.distinctBy { it.id }
        val saved = runCatching {
            val mixedRows = mutableListOf<JSONObject>()
            var mixedCursor = ""
            val seenMixed = mutableSetOf("")
            for (page in 0 until 20) {
                val root = withContext(Dispatchers.IO) { car.fetchLibrary(session, true, mixedCursor, 50) }
                val data = root.optJSONObject("data") ?: root
                mixedRows += carRows(data, true)
                val hasMore = data.optBoolean("has_more", false)
                val next = first(data, "next_cursor", "cursor")
                if (!hasMore || next.isBlank() || !seenMixed.add(next)) break
                mixedCursor = next
            }
            mixedRows.mapNotNull { parseCarPlaylist(it, true, userId) }.map { it.copy(subscribed = true) }
        }.getOrDefault(emptyList())
        val merged = LinkedHashMap<Long, Playlist>()
        saved.forEach { merged[it.id] = it }
        own.forEach { playlist ->
            if (!merged.containsKey(playlist.id) || playlist.creatorId == userId || playlist.isFavorites) merged[playlist.id] = playlist
        }
        return merged.values.toList()
    }

    override suspend fun playlists(userId: Long): List<Playlist> {
        if (isCarSession()) return carPlaylists(userId)
        val ownRows = mutableListOf<JSONObject>()
        val cursors = mutableSetOf<String>("")
        var cursor = ""
        for (pageIndex in 0 until 50) {
            val root = requestJson(
                "$API/luna/pc/me/playlist",
                query = mapOf("cursor" to cursor, "count" to "50"),
                requireSession = true,
            )
            val page = root.optJSONArray("playlists")?.objects().orEmpty()
                .ifEmpty { collectObjects(root, "playlists", "items", "data") }
            Log.d(
                "QishuiApi",
                "pc playlist page=$pageIndex keys=${root.keys().asSequence().toList()} " +
                    "size=${page.size} status=${apiErrorCode(root)}",
            )
            ownRows += page
            val hasMore = root.optBoolean("has_more", false)
            val next = first(root, "next_cursor", "cursor")
            if (!hasMore || next.isBlank() || !cursors.add(next)) break
            cursor = next
        }
        val own = ownRows.mapNotNull(::parsePlaylist).distinctBy { it.id }
        val saved = runCatching {
            val mixed = requestJson("$API/luna/pc/me/collection/mixed", query = mapOf("cursor" to "", "count" to "50"), requireSession = true)
            Log.d(
                "QishuiApi",
                "pc mixed keys=${mixed.keys().asSequence().toList()} status=${apiErrorCode(mixed)}",
            )
            collectObjects(mixed, "mixed_collections", "items", "playlists", "playlist")
                .mapNotNull(::parsePlaylist)
                .map { it.copy(subscribed = true) }
        }.onFailure { Log.d("QishuiApi", "pc mixed failed: ${it.message}") }.getOrDefault(emptyList())
        val merged = LinkedHashMap<Long, Playlist>()
        saved.forEach { merged[it.id] = it }
        own.forEach { playlist ->
            if (!merged.containsKey(playlist.id) || playlist.creatorId == userId || playlist.isFavorites) merged[playlist.id] = playlist
        }
        return merged.values.toList()
    }

    override suspend fun playlistTracks(id: Long): List<Track> {
        val result = mutableListOf<Track>()
        val cursors = mutableSetOf<String>("")
        var cursor = ""
        if (isCarSession()) {
            val nativeId = nativePlaylistId(id)
            for (pageIndex in 0 until 50) {
                val root = withContext(Dispatchers.IO) { car.publicPlaylistDetail(nativeId, cursor, 100) }
                result += collectObjects(root, "media_resources", "media", "tracks", "songs", "items", "data").mapNotNull(::parseTrack)
                val hasMore = root.optBoolean("has_more", false)
                val next = first(root, "next_cursor", "cursor")
                if (!hasMore || next.isBlank() || !cursors.add(next)) break
                cursor = next
            }
            return result.distinctBy { it.id }
        }
        for (pageIndex in 0 until 50) {
            val root = requestJson(
                "$API/luna/pc/playlist/detail",
                query = mapOf("playlist_id" to nativePlaylistId(id), "cursor" to cursor, "count" to "100"),
                requireSession = hasSession,
            )
            result += collectObjects(root, "media_resources", "media", "tracks", "songs", "items", "data").mapNotNull(::parseTrack)
            val hasMore = root.optBoolean("has_more", false)
            val next = first(root, "next_cursor", "cursor")
            if (!hasMore || next.isBlank() || !cursors.add(next)) break
            cursor = next
        }
        return result.distinctBy { it.id }
    }

    override suspend fun resolveArtwork(track: Track): Track = track

    override suspend fun listeningRecords(userId: Long, ranking: Boolean): List<ListeningRecord> {
        if (isCarSession()) return emptyList()
        if (ranking) {
            // Qishui does not expose a personal listening-rank endpoint; rank by
            // this device's play counts for the current Qishui account.
            return withContext(Dispatchers.IO) { listeningStore.loadFrequent(userId) }
        }
        val tracks = linkedMapOf<Long, Track>()
        var cursor = ""
        var mediaCount = 0
        val seenCursors = mutableSetOf("")
        var pages = 0
        while (pages < 3) {
            pages++
            val root = requestJson(
                "$API/luna/pc/me/recently-played-media",
                query = linkedMapOf(
                    "cursor" to cursor,
                    "count" to "100",
                    "media_type" to "",
                    "scene" to "",
                ),
                requireSession = true,
            )
            val data = root.optJSONObject("data") ?: root
            val media = data.optJSONArray("media")
                ?: root.optJSONArray("media")
                ?: data.optJSONArray("items")
                ?: JSONArray()
            mediaCount += media.length()
            for (index in 0 until media.length()) {
                val item = media.optJSONObject(index) ?: continue
                parseTrack(item)?.let { tracks.putIfAbsent(it.id, it) }
            }
            val hasMoreFlag = if (data.has("has_more")) data.optBoolean("has_more") else root.optBoolean("has_more", false)
            val next = first(data, "next_cursor", "cursor").ifBlank { first(root, "next_cursor", "cursor") }
            val hasMore = hasMoreFlag || (next.isNotBlank() && next != "0")
            if (!hasMore || next.isBlank() || !seenCursors.add(next)) break
            cursor = next
        }
        Log.d("QishuiApi", "recent played pages=$pages media=$mediaCount tracks=${tracks.size}")
        return tracks.values.map { ListeningRecord(it) }
    }

    override suspend fun reportPlayed(trackId: Long) {
        if (isCarSession()) return
        val native = runCatching { first(trackDocument(trackId), "id", "track_id", "media_id") }.getOrNull().orEmpty()
        if (native.isBlank()) return
        runCatching {
            requestJson(
                "$API/luna/pc/me/recently-played-media",
                body = JSONObject().put(
                    "media",
                    JSONArray().put(JSONObject().put("type", "track").put("id", native)),
                ),
                requireSession = true,
            )
        }.onFailure { Log.d("QishuiApi", "report played failed track=$native: ${it.message}") }
    }

    override suspend fun suggestions(query: String): SearchSuggestions {
        val root = withContext(Dispatchers.IO) { car.carSuggest(query, stableId(query).toString()) }
        val terms = collectObjects(root, "sugs", "suggestions", "items")
            .map { first(it, "suggestion", "word", "name", "title", "content") }
            .filter(String::isNotBlank).distinct()
        return SearchSuggestions(terms, search(query, 0).take(6))
    }

    private suspend fun feedSongTab(): JSONObject = requestJson(
        "$API/luna/pc/feed/song-tab",
        body = JSONObject()
            .put("is_first_request", true)
            .put("played_media", JSONArray())
            .put("is_did_first_request", false)
            .put("feed_counts", JSONObject().put("mix_session_count", 1)),
        requireSession = hasSession,
    )

    override suspend fun search(query: String, offset: Int): List<Track> {
        val root = withContext(Dispatchers.IO) { car.carSearch("track", query, offset) }
        val data = root.optJSONObject("data") ?: root
        val groups = data.optJSONArray("result_groups")
        val rows = mutableListOf<JSONObject>()
        if (groups != null) {
            for (index in 0 until groups.length()) {
                val group = groups.optJSONObject(index) ?: continue
                val array = group.optJSONArray("data") ?: continue
                for (itemIndex in 0 until array.length()) {
                    array.optJSONObject(itemIndex)?.let(rows::add)
                }
            }
        }
        if (rows.isEmpty()) rows += collectObjects(data, "result_groups", "data", "items", "tracks", "songs")
        return rows.mapNotNull(::parseTrack).distinctBy { it.id }
    }

    override suspend fun searchArtists(query: String, offset: Int): List<MusicArtist> {
        val root = withContext(Dispatchers.IO) { car.carSearch("artist", query, offset) }
        val data = root.optJSONObject("data") ?: root
        return collectObjects(data, "result_groups", "artists", "items", "data").mapNotNull { raw ->
            val artist = raw.optJSONObject("entity")?.optJSONObject("artist")
                ?: raw.optJSONObject("artist") ?: raw
            val base = artist.optJSONObject("base_info") ?: artist
            val id = first(base, "id", "artist_id"); val name = first(base, "name", "artist_name", "simple_display_name")
            if (id.isBlank() || name.isBlank()) null else MusicArtist(
                id, name,
                firstUrl(artist, "url_avatar", "avatar_url", "medium_avatar_url", "avatar")
                    .ifBlank { firstUrl(base, "url_avatar", "avatar_url", "medium_avatar_url", "avatar") },
                MusicPlatform.QISHUI, id,
            )
        }.distinctBy { it.id }
    }

    override suspend fun searchAlbums(query: String, offset: Int): List<MusicAlbum> {
        if (query.isBlank()) return emptyList()
        // First try the PC album endpoint (available on some accounts/builds).
        val pcAlbums = runCatching { searchAlbumsPc(query, offset) }.getOrElse {
            Log.d("QishuiApi", "album pc search failed: ${it.message}")
            emptyList()
        }
        if (pcAlbums.isNotEmpty()) return pcAlbums
        // The public PC album search currently often returns empty_search; the
        // car track search reliably carries album ids/names/covers, so derive
        // album results from matching tracks as a fallback.
        val tracks = runCatching { search(query, offset) }.getOrElse {
            Log.d("QishuiApi", "album track fallback failed: ${it.message}")
            emptyList()
        }
        val albums = tracks.mapNotNull { track ->
            val albumId = track.albumId.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val albumName = track.album.takeIf(String::isNotBlank) ?: return@mapNotNull null
            MusicAlbum(
                id = albumId,
                name = albumName,
                artist = track.artists,
                coverUrl = track.coverUrl,
                platform = MusicPlatform.QISHUI,
                sourceId = albumId,
            )
        }.distinctBy { it.id }
        Log.d("QishuiApi", "album fallback tracks=${tracks.size} albums=${albums.size}")
        return albums
    }

    private suspend fun searchAlbumsPc(query: String, offset: Int): List<MusicAlbum> {
        val root = requestJson(
            "$API/luna/pc/search/album",
            query = mapOf(
                "q" to query,
                "cursor" to offset.coerceAtLeast(0).toString(),
                "search_id" to UUID.randomUUID().toString(),
                "search_method" to "input",
                "debug_params" to "",
                "from_search_id" to "",
                "search_scene" to "",
            ),
        )
        val data = root.optJSONObject("data") ?: root
        val groups = data.optJSONArray("result_groups") ?: root.optJSONArray("result_groups")
        val rows = mutableListOf<JSONObject>()
        if (groups != null) {
            for (index in 0 until groups.length()) {
                val group = groups.optJSONObject(index) ?: continue
                val groupId = first(group, "id", "group_id").lowercase()
                if (groupId.isNotBlank() && groupId != "album" && groupId != "albums") continue
                val array = group.optJSONArray("data") ?: continue
                for (itemIndex in 0 until array.length()) {
                    array.optJSONObject(itemIndex)?.let(rows::add)
                }
            }
        }
        if (rows.isEmpty()) {
            rows += collectObjects(data, "albums", "album", "items", "result_groups")
        }
        val parsed = rows.mapNotNull { raw ->
            val album = raw.optJSONObject("entity")?.optJSONObject("album")
                ?: raw.optJSONObject("album")
                ?: raw
            val base = album.optJSONObject("base_info") ?: album
            val id = first(base, "id", "album_id")
            val name = first(base, "name", "album_name", "title")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            val artists = (album.optJSONArray("artists") ?: base.optJSONArray("artists"))
                ?.objects()?.mapNotNull { row ->
                    val artist = row.optJSONObject("artist") ?: row
                    first(artist, "name", "artist_name").takeIf(String::isNotBlank)
                }?.joinToString(" / ").orEmpty()
                .ifBlank { first(album, "artist_name", "artist") }
                .ifBlank { first(base, "artist_name", "artist") }
            MusicAlbum(
                id = id,
                name = name,
                artist = artists,
                coverUrl = firstUrl(album, "url_cover", "cover_url", "cover")
                    .ifBlank { firstUrl(base, "url_cover", "cover_url", "cover") },
                trackCount = firstInt(album, "track_count", "song_count", "count_tracks", "count"),
                platform = MusicPlatform.QISHUI,
                sourceId = id,
            )
        }.distinctBy { it.id }
        Log.d(
            "QishuiApi",
            "album search keys=${root.keys().asSequence().toList()} dataKeys=${data.keys().asSequence().toList()} " +
                "groups=${groups?.length()} rows=${rows.size} parsed=${parsed.size}",
        )
        return parsed
    }

    override suspend fun artistDetails(artist: MusicArtist): CatalogDetails {
        val root = requestJson("$API/luna/pc/artists/${artist.sourceId}", query = mapOf("locate_item_id" to ""))
        val info = root.optJSONObject("artist_info") ?: root.optJSONObject("artist") ?: root
        val profile = info.optJSONObject("artist_profile") ?: info
        val trackRows = LinkedHashMap<String, Track>()
        fun addTracks(rows: List<JSONObject>) {
            rows.mapNotNull(::parseTrack).forEach { track -> trackRows.putIfAbsent(track.sourceId, track) }
        }
        addTracks(root.optJSONArray("hot_tracks")?.objects().orEmpty())
        addTracks(collectObjects(root, "tracks", "songs", "items"))
        runCatching {
            requestJson(
                "$API/luna/pc/artists/${artist.sourceId}/tracks",
                query = mapOf("cursor" to "", "count" to "50", "sort_type" to "0"),
            ).optJSONArray("tracks")?.objects().orEmpty()
        }.getOrDefault(emptyList()).let(::addTracks)

        val albums = mutableListOf<MusicAlbum>()
        fun addAlbums(rows: List<JSONObject>) {
            rows.forEach { raw ->
                val row = raw.optJSONObject("album") ?: raw
                val base = row.optJSONObject("base_info") ?: row
                val id = first(base, "id", "album_id")
                val name = first(base, "name", "album_name")
                if (id.isBlank() || name.isBlank()) return@forEach
                val albumArtist = row.optJSONArray("artists")?.objects()?.mapNotNull { value ->
                    val a = value.optJSONObject("artist") ?: value
                    first(a, "name", "artist_name").takeIf(String::isNotBlank)
                }?.joinToString(" / ").orEmpty().ifBlank { first(row, "artist_name", "artist") }.ifBlank { artist.name }
                albums += MusicAlbum(
                    id = id,
                    name = name,
                    artist = albumArtist,
                    coverUrl = firstUrl(row, "url_cover", "cover_url", "cover").ifBlank { firstUrl(base, "url_cover", "cover_url", "cover") },
                    trackCount = firstInt(row, "count_tracks", "track_count", "song_count").takeIf { it > 0 }
                        ?: firstInt(base, "count_tracks", "track_count", "song_count"),
                    platform = MusicPlatform.QISHUI,
                    sourceId = id,
                )
            }
        }
        addAlbums(root.optJSONArray("hot_albums")?.objects().orEmpty())
        runCatching {
            requestJson(
                "$API/luna/pc/artists/${artist.sourceId}/albums",
                query = mapOf("cursor" to "", "count" to "50"),
            ).optJSONArray("albums")?.objects().orEmpty()
        }.getOrDefault(emptyList()).let(::addAlbums)

        val intro = first(profile, "intro", "description", "desc", "signature")
            .ifBlank { first(info, "intro", "description", "desc") }
        val occupations = profile.optJSONObject("career")?.optJSONArray("occupations")
            ?.let { array -> (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.joinToString(" / ") }
            .orEmpty()
        val nationality = first(profile, "nationality", "country", "region")
        val countTracks = firstInt(info, "count_tracks", "track_count").takeIf { it > 0 } ?: trackRows.size
        val countAlbums = firstInt(info, "count_albums", "album_count").takeIf { it > 0 } ?: albums.size
        val collected = info.optJSONObject("stats")?.let { firstLong(it, "count_collected") } ?: 0L
        val infoRows = buildList {
            if (occupations.isNotBlank()) add("职业" to occupations)
            if (nationality.isNotBlank()) add("国家/地区" to nationality)
            if (countTracks > 0) add("歌曲" to "$countTracks 首")
            if (countAlbums > 0) add("专辑" to "$countAlbums 张")
            if (collected > 0) add("收藏" to "%,d".format(collected))
        }
        val avatar = firstUrl(info, "url_avatar", "avatar_url", "medium_avatar_url", "avatar")
            .ifBlank { firstUrl(info.optJSONObject("user"), "medium_avatar_url", "avatar_url", "thumb_avatar_url") }
            .ifBlank { artist.imageUrl }
        return CatalogDetails(
            title = first(profile, "full_display_name", "name").ifBlank { first(info, "full_display_name", "name", "simple_display_name").ifBlank { artist.name } },
            imageUrl = avatar,
            tracks = trackRows.values.toList(),
            subtitle = "${artist.platform.displayName} · 歌手",
            description = intro,
            albums = albums.distinctBy { it.id },
            infoRows = infoRows,
        )
    }

    override suspend fun albumDetails(album: MusicAlbum): CatalogDetails {
        val root = requestJson("$API/luna/pc/albums/${album.sourceId}", query = mapOf("ignore_tracks" to "false"))
        val profile = root.optJSONObject("album_info") ?: root.optJSONObject("album") ?: root
        val tracks = collectObjects(root, "tracks", "songs", "items").mapNotNull(::parseTrack)
        val albumArtist = profile.optJSONArray("artists")?.objects()?.mapNotNull { value ->
            val a = value.optJSONObject("artist") ?: value
            first(a, "name", "artist_name").takeIf(String::isNotBlank)
        }?.joinToString(" / ").orEmpty().ifBlank { first(profile, "artist_name", "artist") }
        val intro = first(profile, "intro", "description", "desc")
        val release = firstLong(profile, "release_date")
        val infoRows = buildList {
            val artistText = albumArtist.ifBlank { album.artist }
            if (artistText.isNotBlank()) add("歌手" to artistText)
            if (tracks.isNotEmpty()) add("歌曲" to "${tracks.size} 首")
            if (release > 0L) {
                val date = runCatching {
                    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                        .format(java.util.Date(if (release > 10_000_000_000L) release else release * 1000L))
                }.getOrNull()
                if (!date.isNullOrBlank()) add("发行时间" to date)
            }
        }
        return CatalogDetails(
            title = first(profile, "name", "album_name").ifBlank { album.name },
            imageUrl = firstUrl(profile, "url_cover", "cover_url", "cover").ifBlank { album.coverUrl },
            tracks = tracks,
            subtitle = albumArtist.ifBlank { album.artist.ifBlank { "${album.platform.displayName} · 专辑" } },
            description = intro,
            infoRows = infoRows,
        )
    }

    override suspend fun stream(id: Long, quality: Quality): Stream = withContext(Dispatchers.IO) {
        val native = first(trackDocument(id), "id", "track_id", "media_id")
        if (native.isBlank()) throw MusicApiException("汽水歌曲标识已过期，请重新搜索")
        val cookie = if (isCarSession()) "" else currentCookieHeader().ifBlank { storedCookieHeader() }

        // Some tracks have no SEO page at all (H5 seo_track returns 1000091
        // "SEO页面歌曲未知"). Treat that as "no H5 payload" and continue with
        // the signed PC track_v2 endpoint instead of aborting playback.
        val h5Payload = runCatching { car.h5SeoTrack(native, cookie.takeIf(String::isNotBlank)) }
            .onFailure { Log.d("QishuiApi", "h5 seo_track failed track=$native: ${it.message}") }
            .getOrNull()
            ?.let(::parseStreamPayload)
        val h5Candidates = h5Payload?.candidates
            ?.filter { !it.encrypted }
            ?.ifEmpty { h5Payload.candidates }
            .orEmpty()
        var h5Chosen: QishuiStreamCandidate? = null
        if (h5Payload != null && h5Candidates.isNotEmpty()) {
            val chosen = chooseDirectCandidate(h5Candidates, quality)
            h5Chosen = chosen
            val h5Trial = isTrialPayload(h5Payload, chosen)
            if (!h5Trial && !chosen.encrypted) {
                return@withContext streamFromPayload(native, h5Payload, chosen, quality, "h5", chosen.url)
            }
        }

        // Desktop/Passport sessions can use the signed PC track_v2 endpoint:
        // it returns full, member-authorized streams (CENC encrypted) even for
        // VIP tracks and tracks missing from the SEO page.
        if (cookie.isNotBlank()) {
            val signedRoot = fetchSignedTrackV2(native)
            val signedPayload = signedRoot?.let(::parseStreamPayload)
            if (signedPayload != null && signedPayload.candidates.isNotEmpty()) {
                val candidates = signedPayload.candidates
                Log.d(
                    "QishuiApi",
                    "stream source=track_v2-signed candidates=${candidates.size} " +
                        "encrypted=${candidates.count { it.encrypted }} " +
                        "withSpade=${candidates.count { it.spade.isNotBlank() }} " +
                        "qualities=${candidates.map { it.quality }} codecs=${candidates.map { it.codec }} " +
                        "sizes=${candidates.map { it.size }} bitrates=${candidates.map { it.bitrate }}",
                )
                val attempts = buildList {
                    add(chooseTrackV2Candidate(candidates, quality))
                    if (quality.rank > Quality.HIGH.rank) add(chooseTrackV2Candidate(candidates, Quality.HIGH))
                }
                val tried = mutableSetOf<String>()
                for (v2Chosen in attempts) {
                    if (!tried.add(v2Chosen.url)) continue
                    val v2Trial = isTrialPayload(signedPayload, v2Chosen)
                    Log.d(
                        "QishuiApi",
                        "track_v2 chosen requested=${quality.name} quality=${v2Chosen.quality} codec=${v2Chosen.codec} " +
                            "bitrate=${v2Chosen.bitrate} size=${v2Chosen.size} trial=$v2Trial " +
                            "encrypted=${v2Chosen.encrypted} spadeLen=${v2Chosen.spade.length}",
                    )
                    if (v2Trial) continue
                    val playable = if (v2Chosen.encrypted) {
                        runCatching { decryptQishuiAudio(native, v2Chosen) }
                            .onFailure { Log.d("QishuiApi", "qishui decrypt failed quality=${v2Chosen.quality}: ${it.message}") }
                            .getOrNull()
                    } else v2Chosen.url
                    if (playable != null) {
                        return@withContext streamFromPayload(
                            native, signedPayload, v2Chosen, quality, "track_v2-signed", playable,
                        )
                    }
                }
            }
        }

        val fallbackPayload = h5Payload
        val fallbackChosen = h5Chosen
        if (fallbackPayload != null && fallbackChosen != null) {
            return@withContext streamFromPayload(
                native, fallbackPayload, fallbackChosen, quality, "h5", fallbackChosen.url,
            )
        }
        throw MusicApiException("汽水音乐没有返回可播放地址（可能歌曲下架、版权受限或账号无权益）")
    }

    private fun chooseDirectCandidate(
        candidates: List<QishuiStreamCandidate>,
        quality: Quality,
    ): QishuiStreamCandidate {
        val chosen = if (quality == Quality.STANDARD || quality == Quality.HIGHER) {
            candidates.minByOrNull { it.bitrate }
        } else {
            candidates.maxByOrNull { it.bitrate }
        }
        return chosen ?: candidates.first()
    }

    private fun chooseTrackV2Candidate(
        candidates: List<QishuiStreamCandidate>,
        quality: Quality,
    ): QishuiStreamCandidate {
        fun isFlacLike(c: QishuiStreamCandidate): Boolean {
            val codec = c.codec.lowercase()
            val q = c.quality.lowercase()
            return codec.contains("flac") || codec.contains("alac") ||
                q.contains("lossless") || q.contains("hi_res") || q.contains("hires")
        }
        fun isSpatial(c: QishuiStreamCandidate): Boolean {
            val q = c.quality.lowercase()
            return q.contains("spatial") || q.contains("sky")
        }
        fun isHiRes(c: QishuiStreamCandidate): Boolean {
            val q = c.quality.lowercase()
            return q.contains("hi_res") || q.contains("hires") || q.contains("hi-res")
        }
        fun isLossless(c: QishuiStreamCandidate): Boolean {
            val codec = c.codec.lowercase()
            val q = c.quality.lowercase()
            return (q.contains("lossless") || codec.contains("flac")) && !isSpatial(c)
        }
        fun isAacLike(c: QishuiStreamCandidate): Boolean {
            val codec = c.codec.lowercase()
            return codec.isBlank() || codec.contains("aac") || codec.contains("mp4") ||
                codec.contains("m4a") || codec.contains("mp3")
        }
        val preferred = candidates.filter { !isFlacLike(it) && !isSpatial(it) && isAacLike(it) }
            .ifEmpty { candidates.filter { !isFlacLike(it) && !isSpatial(it) } }
            .ifEmpty { candidates.filter { !isFlacLike(it) } }
            .ifEmpty { candidates }
        val highestAac = preferred.filter { it.quality.contains("highest") || it.quality.contains("exhigh") }
            .maxByOrNull { it.bitrate }
            ?: preferred.filter { it.quality.contains("higher") }.maxByOrNull { it.bitrate }
            ?: preferred.maxByOrNull { it.bitrate }
            ?: candidates.first()
        val hiRes = candidates.filter(::isHiRes).maxByOrNull { it.bitrate }
        val lossless = candidates.filter(::isLossless).maxByOrNull { it.bitrate }
        val spatial = candidates.filter(::isSpatial).maxByOrNull { it.bitrate }
        return when (quality) {
            Quality.STANDARD -> preferred.minByOrNull { it.bitrate } ?: candidates.minByOrNull { it.bitrate } ?: candidates.first()
            Quality.HIGHER -> preferred.filter { it.quality.contains("higher") }.minByOrNull { it.bitrate }
                ?: preferred.minByOrNull { it.bitrate } ?: candidates.first()
            Quality.LOSSLESS -> lossless ?: hiRes ?: highestAac
            Quality.HIRES -> hiRes ?: lossless ?: highestAac
            Quality.SKY -> spatial ?: hiRes ?: highestAac
            else -> highestAac
        }
    }

    private fun isTrialPayload(payload: QishuiStreamPayload, chosen: QishuiStreamCandidate): Boolean {
        val total = payload.totalDurationMs
        val streamMs = if (chosen.size > 0 && chosen.bitrate > 0) {
            chosen.size.toDouble() * 8.0 / chosen.bitrate * 1000.0
        } else 0.0
        val previewBySize = total > 30_000 && streamMs > 0.0 && streamMs + 1_500 < total
        val returned = payload.returnedDurationMs
        val previewByDuration = returned != null && total > 0 && returned + 1_500 < total
        return previewBySize || previewByDuration
    }

    private fun streamFromPayload(
        native: String,
        payload: QishuiStreamPayload,
        chosen: QishuiStreamCandidate,
        quality: Quality,
        via: String,
        url: String,
    ): Stream {
        val totalDuration = payload.totalDurationMs
        val streamSeconds = if (chosen.size > 0 && chosen.bitrate > 0) {
            chosen.size.toDouble() * 8.0 / chosen.bitrate
        } else 0.0
        val returnedDuration = payload.returnedDurationMs
        val isTrial = isTrialPayload(payload, chosen)
        val bitrateKbps = chosen.bitrate.takeIf { it > 0 }?.let { it / 1000 }
        val q = chosen.quality.lowercase()
        val codec = chosen.codec.lowercase()
        val qualityLabel = when {
            q.contains("lossless") || codec.contains("flac") -> "无损"
            q.contains("hi_res") || q.contains("hires") || q.contains("hi-res") -> "Hi-Res"
            q.contains("spatial") || q.contains("sky") -> "沉浸环绕声"
            q.contains("highest") || q.contains("exhigh") -> "极高"
            q.contains("higher") -> "较高"
            else -> "标准"
        } + (bitrateKbps?.let { " · $it kbps" } ?: "")
        val level = when {
            q.contains("lossless") || codec.contains("flac") -> Quality.LOSSLESS
            q.contains("hi_res") || q.contains("hires") || q.contains("hi-res") -> Quality.HIRES
            q.contains("spatial") || q.contains("sky") -> Quality.SKY
            chosen.bitrate >= 256_000 || q.contains("highest") || q.contains("exhigh") -> Quality.HIGH
            q.contains("higher") -> Quality.HIGHER
            else -> Quality.STANDARD
        }
        Log.d(
            "QishuiApi",
            "stream track=$native via=$via candidates=${payload.candidates.size} " +
                "chosenQuality=${chosen.quality} codec=${chosen.codec} bitrate=${chosen.bitrate} " +
                "size=${chosen.size} streamSec=${"%.1f".format(streamSeconds)} totalMs=$totalDuration " +
                "returnedMs=$returnedDuration trial=$isTrial local=${url.startsWith("file:")}",
        )
        return Stream(
            url = url,
            quality = qualityLabel + if (isTrial) " · 试听" else "",
            qualityLevel = level,
            trialDurationMs = if (isTrial) {
                returnedDuration ?: streamSeconds.takeIf { it > 0.0 }?.times(1000.0)?.toLong()
            } else null,
            trialStartMs = if (isTrial) payload.previewStartMs.coerceAtLeast(0L) else 0L,
        )
    }

    private suspend fun decryptQishuiAudio(
        trackId: String,
        candidate: QishuiStreamCandidate,
    ): String = withContext(Dispatchers.IO) {
        if (candidate.spade.isBlank()) throw MusicApiException("汽水加密音频缺少密钥")
        audioCacheDir.mkdirs()
        val file = File(audioCacheDir, "${trackId}_${candidate.bitrate}_${candidate.size}.m4a")
        // Written atomically from a .tmp sibling, so any existing file is complete.
        if (file.isFile && file.length() > 0) {
            return@withContext Uri.fromFile(file).toString()
        }
        val key = QishuiAudioDecryptor.decodeSpadeA(candidate.spade)
        val request = Request.Builder().url(candidate.url)
            .header("User-Agent", "LunaPC/3.7.0(452316191)")
            .header("Accept-Encoding", "identity")
            .get()
            .build()
        fun download(): ByteArray = audioClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw MusicApiException("汽水音频下载失败（HTTP ${response.code}）", response.code)
            val bytes = response.body?.bytes() ?: throw MusicApiException("汽水音频内容为空")
            if (bytes.isEmpty() || bytes.size > 128 * 1024 * 1024) throw MusicApiException("汽水音频大小异常")
            bytes
        }
        val encrypted = runCatching { download() }.getOrElse { firstError ->
            Log.d("QishuiApi", "qishui download retry track=$trackId error=${firstError.message}")
            download()
        }
        Log.d("QishuiApi", "qishui download track=$trackId bytes=${encrypted.size} expected=${candidate.size} spadeLen=${candidate.spade.length}")
        val plain = QishuiAudioDecryptor.decryptMp4(encrypted, key)
        val tmp = File(audioCacheDir, "${file.name}.tmp")
        tmp.writeBytes(plain)
        if (!tmp.renameTo(file)) {
            file.writeBytes(plain)
            tmp.delete()
        }
        Log.d("QishuiApi", "qishui decrypted track=$trackId bytes=${plain.size} file=${file.length()}")
        Uri.fromFile(file).toString()
    }

    private fun webSessionCookie(header: String): String {
        val wanted = listOf(
            "sessionid", "sessionid_ss", "sid_guard", "sid_tt", "uid_tt", "uid_tt_ss",
            "ssid_ucp_v1", "sid_ucp_v1", "passport_csrf_token", "ttwid", "odin_tt", "n_mh",
            "passport_assist_user", "session_tlb_tag", "uid",
        )
        val pairs = parseCookiePairs(header).toMutableMap()
        if (pairs["sessionid"].isNullOrBlank() && !pairs["sessionid_ss"].isNullOrBlank()) {
            pairs["sessionid"] = pairs.getValue("sessionid_ss")
        }
        return wanted.mapNotNull { name -> pairs[name]?.takeIf(String::isNotBlank)?.let { "$name=$it" } }
            .joinToString("; ")
    }

    private suspend fun fetchSignedTrackV2(trackId: String): JSONObject? {
        val body = JSONObject()
            .put("track_id", trackId)
            .put("media_type", "track")
            .put("queue_type", "favorite_track_playlist")
            .put("scene_name", "library")
        return runCatching {
            requestJson(
                "$API/luna/pc/track_v2",
                query = mapOf("track_id" to trackId, "media_type" to "track"),
                body = body,
                requireSession = true,
            )
        }.onFailure {
            Log.d("QishuiApi", "track_v2 signed failed: ${it.message}")
        }.getOrNull()?.also { json ->
            val player = json.optJSONObject("track_player") ?: json.optJSONObject("data")?.optJSONObject("track_player")
            Log.d(
                "QishuiApi",
                "track_v2 signed keys=${json.keys().asSequence().toList()} " +
                    "playerKeys=${player?.keys()?.asSequence()?.toList()} " +
                    "err=${apiErrorCode(json)}",
            )
        }
    }

    private fun parseStreamPayload(root: JSONObject): QishuiStreamPayload {
        val data = root.optJSONObject("data")
        val player = root.optJSONObject("track_player") ?: data?.optJSONObject("track_player")
        val seoTrack = root.optJSONObject("seo_track")?.optJSONObject("track")
        val track = player?.optJSONObject("track") ?: seoTrack ?: root.optJSONObject("track") ?: data?.optJSONObject("track")
        val videoModel = parseJsonObject(player?.opt("video_model") ?: root.opt("video_model") ?: data?.opt("video_model"))
        val candidates = mutableListOf<QishuiStreamCandidate>()
        val seen = mutableSetOf<String>()
        fun addCandidate(
            rawUrl: String?,
            quality: String,
            bitrate: Int,
            size: Long,
            encrypted: Boolean,
            spade: String,
            codec: String = "",
        ) {
            var url = rawUrl?.trim().orEmpty()
            if (url.isEmpty()) return
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                val decoded = runCatching {
                    String(Base64.decode(url, Base64.DEFAULT), Charsets.UTF_8)
                }.getOrNull().orEmpty()
                if (!decoded.startsWith("http://") && !decoded.startsWith("https://")) return
                url = decoded
            }
            if (seen.add(url)) {
                candidates += QishuiStreamCandidate(url, quality, bitrate, size, encrypted, spade, codec)
            }
        }
        fun walkVideo(value: Any?, depth: Int = 0) {
            if (depth > 8 || value == null) return
            when (value) {
                is JSONArray -> for (i in 0 until value.length()) walkVideo(value.opt(i), depth + 1)
                is JSONObject -> {
                    val main = first(value, "main_url").ifBlank { first(value, "backup_url") }
                    if (main.isNotBlank()) {
                        val meta = value.optJSONObject("video_meta") ?: JSONObject()
                        val info = value.optJSONObject("encrypt_info") ?: JSONObject()
                        val encRaw = info.opt("encrypt")
                        val spade = first(info, "spade_a")
                        val encrypted = spade.isNotBlank() || when (encRaw) {
                            is Boolean -> encRaw
                            is Number -> encRaw.toInt() != 0
                            is String -> encRaw == "1" || encRaw.equals("true", true)
                            else -> false
                        }
                        addCandidate(
                            main,
                            first(meta, "quality").lowercase(),
                            firstInt(meta, "bitrate", "real_bitrate"),
                            firstLong(meta, "size", "file_size"),
                            encrypted,
                            spade,
                            first(meta, "codec_type", "codec").lowercase(),
                        )
                    }
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val child = value.opt(keys.next())
                        if (child is JSONObject || child is JSONArray) walkVideo(child, depth + 1)
                    }
                }
            }
        }
        walkVideo(videoModel)
        val playLists = listOfNotNull(
            track?.optJSONObject("audio_info")?.optJSONArray("play_info_list"),
            track?.optJSONArray("play_info_list"),
            player?.optJSONObject("track")?.optJSONObject("audio_info")?.optJSONArray("play_info_list"),
            player?.optJSONObject("track")?.optJSONArray("play_info_list"),
        )
        playLists.forEach { array ->
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                addCandidate(
                    first(item, "main_play_url", "main_url", "backup_url", "backup_play_url"),
                    first(item, "quality").lowercase(),
                    firstInt(item, "bitrate", "real_bitrate"),
                    firstLong(item, "size", "file_size"),
                    false,
                    "",
                    first(item, "codec_type", "format", "codec").lowercase(),
                )
            }
        }
        val base = track?.optJSONObject("base_info") ?: track
        val totalDuration = firstLong(base, "duration", "duration_ms", "duration_millisecond")
            .let { if (it in 1..10_000) it * 1000 else it }
        val preview = track?.optJSONObject("preview") ?: track?.optJSONObject("audition_info")
        val previewDuration = preview?.let {
            firstLong(it, "duration", "duration_ms").takeIf { value -> value > 0 }
        }
        val previewStart = preview?.let { firstLong(it, "start", "start_time_ms") } ?: 0L
        val videoDuration = videoModel?.let {
            val raw = it.optDouble("video_duration", 0.0)
            if (raw > 0.0) {
                if (raw > 10_000.0) raw.toLong() else (raw * 1000.0).toLong()
            } else null
        }
        return QishuiStreamPayload(
            candidates = candidates,
            totalDurationMs = totalDuration,
            returnedDurationMs = videoDuration ?: previewDuration,
            previewStartMs = previewStart,
        )
    }

    private fun parseJsonObject(value: Any?): JSONObject? {
        var current = value
        repeat(3) {
            when (current) {
                is JSONObject -> return current
                is String -> {
                    val text = current
                    current = runCatching { JSONObject(text) }.getOrNull()
                }
                else -> return null
            }
        }
        return current as? JSONObject
    }

    override suspend fun supportedQualities(id: Long): List<Quality> = withContext(Dispatchers.IO) {
        val basic = listOf(Quality.STANDARD, Quality.HIGHER, Quality.HIGH)
        if (isCarSession()) return@withContext basic
        val native = runCatching { first(trackDocument(id), "id", "track_id", "media_id") }.getOrNull().orEmpty()
        if (native.isBlank()) return@withContext basic
        val cookie = currentCookieHeader().ifBlank { storedCookieHeader() }
        if (cookie.isBlank()) return@withContext basic
        val root = runCatching { fetchSignedTrackV2(native) }.getOrNull() ?: return@withContext basic
        val payload = runCatching { parseStreamPayload(root) }.getOrNull() ?: return@withContext basic
        val options = payload.candidates.mapNotNull(::qualityForCandidate).distinct().sortedBy { it.rank }
        Log.d("QishuiApi", "supportedQualities track=$native options=${options.map { it.name }}")
        options.ifEmpty { basic }
    }

    private fun qualityForCandidate(candidate: QishuiStreamCandidate): Quality? {
        val q = candidate.quality.lowercase()
        val codec = candidate.codec.lowercase()
        return when {
            q.contains("lossless") || codec.contains("flac") -> Quality.LOSSLESS
            q.contains("hi_res") || q.contains("hires") || q.contains("hi-res") -> Quality.HIRES
            q.contains("spatial") || q.contains("sky") -> Quality.SKY
            q.contains("highest") || q.contains("exhigh") -> Quality.HIGH
            q.contains("higher") -> Quality.HIGHER
            q.contains("medium") || q.contains("standard") || q.contains("low") -> Quality.STANDARD
            candidate.bitrate > 0 && candidate.bitrate <= 96_000 -> Quality.STANDARD
            candidate.bitrate > 0 && candidate.bitrate <= 192_000 -> Quality.HIGHER
            candidate.bitrate > 0 -> Quality.HIGH
            else -> null
        }
    }

    override suspend fun lyrics(id: Long): List<LyricLine> {
        val native = first(trackDocument(id), "id")
        val cookie = if (isCarSession()) "" else currentCookieHeader().ifBlank { storedCookieHeader() }
        val root = withContext(Dispatchers.IO) {
            runCatching { car.h5SeoTrack(native, cookie.takeIf(String::isNotBlank)) }
                .onFailure { Log.d("QishuiApi", "h5 lyrics failed track=$native: ${it.message}") }
                .getOrNull()
                ?.takeIf { it.optJSONObject("lyric") != null }
                ?: if (cookie.isNotBlank()) {
                    runCatching { fetchSignedTrackV2(native) }.getOrNull()
                } else null
        }
        val lyric = root?.optJSONObject("lyric") ?: root?.optJSONObject("seo_track")?.optJSONObject("lyric")
        val content = lyric?.optString("content").orEmpty()
        return parseLyrics(content, qishuiTranslation(lyric))
    }

    private fun qishuiTranslation(lyric: JSONObject?): String {
        if (lyric == null) return ""
        val translations = lyric.optJSONObject("translations")
        if (translations != null) {
            val preferred = listOf("cn", "zh", "zh-CN", "zh_cn", "zh-Hans", "zh-hans", "zh-Hant", "tlyric")
            preferred.forEach { key ->
                val value = translations.optString(key).takeIf(String::isNotBlank)
                if (value != null) return value
            }
            val keys = translations.keys()
            while (keys.hasNext()) {
                val value = translations.optString(keys.next()).takeIf(String::isNotBlank)
                if (value != null) return value
            }
        }
        val direct = lyric.optString("translation", lyric.optString("translated"))
        if (direct.isNotBlank()) return direct
        return lyric.optJSONObject("translation")?.let { obj ->
            listOf("cn", "zh", "zh-CN", "content", "text").firstNotNullOfOrNull { key ->
                obj.optString(key).takeIf(String::isNotBlank)
            }.orEmpty()
        }.orEmpty()
    }

    private suspend fun requestJson(
        url: String,
        query: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
        requireSession: Boolean = false,
        useCookie: Boolean = true,
    ): JSONObject = withContext(Dispatchers.IO) {
        if (requireSession && !hasSession) throw MusicApiException("请先登录汽水音乐", 401)
        val parsedUrl = url.toHttpUrlOrNull() ?: throw MusicApiException("汽水音乐请求地址无效")
        val path = parsedUrl.encodedPath
        val passportPath = path.startsWith("/passport/")
        val mobilePath = isMobileCatalogPath(path)
        val publicPcPath = isPublicPcCatalogPath(path)
        val pcApiPath = parsedUrl.host == "api.qishui.com" && !passportPath && !mobilePath
        val method = if (body != null) "POST" else "GET"
        val signedRequest = requiresApplicationSignature(path, method)
        val signerId = if (signedRequest) ensureSignerDeviceId() else null
        val common = when {
            passportPath -> passportQuery()
            mobilePath -> mobileQuery()
            publicPcPath -> pcQuery(signed = true)
            signedRequest -> pcQuery(signed = true, signerId = signerId)
            else -> pcQuery(signed = false)
        }
        val targetUrl = buildTargetUrl(parsedUrl, common, query)
        val bodyText = body?.toString().orEmpty()

        fun buildRequest(requestUrl: String, signed: Boolean): Request {
            val builder = Request.Builder().url(requestUrl)
            val headers = linkedMapOf<String, String>()
            headers["User-Agent"] = when {
                signed || publicPcPath -> PC_APP_USER_AGENT
                passportPath || mobilePath -> requestUserAgent(path)
                pcApiPath -> PC_GET_USER_AGENT
                else -> USER_AGENT
            }
            headers["Accept"] = if (passportPath) "application/json, text/javascript" else "application/json"
            if (passportPath) {
                val traceId = UUID.randomUUID().toString().replace("-", "")
                headers["Referer"] = "https://music.douyin.com/"
                headers["x-tt-passport-verify-portrait"] = passportPortraitId
                headers["x-tt-passport-trace-id"] = common["biz_trace_id"].orEmpty()
                headers["x-tt-trace-id"] = "00-$traceId-${traceId.take(16)}-01"
                csrfToken().takeIf(String::isNotBlank)?.let { headers["x-tt-passport-csrf-token"] = it }
            } else if (pcApiPath) {
                // libresoda sends x-luna-* on every PC App request, including
                // unsigned Cookie GETs; omitting them makes playlist requests
                // fail with 1000006 / ERR_REQUEST_FORBIDDEN.
                if (signed || publicPcPath) {
                    // The public signer signs URL + every header, so nothing may
                    // be added later by OkHttp (e.g. a transparent gzip header).
                    headers["Accept-Encoding"] = "identity"
                }
                headers["x-luna-background-type"] = "foreground"
                headers["x-luna-is-background-req"] = "0"
                headers["x-luna-is-local-user"] = if (publicPcPath || path == "/luna/pc/track_v2") "0" else "1"
            }
            val sendCookie = useCookie && !publicPcPath
            if (sendCookie) {
                requestUrl.toHttpUrlOrNull()?.let { cookieHeaderFor(it) }
                    ?.takeIf(String::isNotBlank)?.let { headers["Cookie"] = it }
            }
            if (body != null) {
                headers["Content-Type"] = "application/json; charset=utf-8"
                headers["X-SS-STUB"] = md5Hex(bodyText).uppercase()
            }
            headers.forEach { (name, value) -> builder.header(name, value) }
            if (body != null) builder.post(bodyText.toRequestBody("application/json; charset=utf-8".toMediaType()))
            else builder.get()
            return builder.build()
        }

        fun readResponse(request: Request): JSONObject {
            val signed = request.headers.names().any(::isSignerHeader)
            val activeClient = if (signed) signedApiClient else client
            activeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw MusicApiException("汽水音乐请求失败（HTTP ${response.code}）", response.code)
                val raw = response.body?.string().orEmpty()
                return runCatching { JSONObject(raw) }
                    .getOrElse { throw MusicApiException("汽水音乐返回格式无法读取", cause = it) }
            }
        }

        val initialRequest = buildRequest(targetUrl.toString(), signedRequest)
        val request = if (signedRequest) attachApplicationSignature(initialRequest, bodyText) else initialRequest
        var json = readResponse(request)
        if (!signedRequest && !passportPath && !mobilePath && !publicPcPath && method == "GET" && apiErrorCode(json) == 1000006) {
            // Some private GET endpoints (history / mixed collections) accept an
            // app signature on top of the Cookie. Retry once with the full
            // 3.7.0 signed request when the unsigned request asks for it.
            val retryId = ensureSignerDeviceId()
            val retryUrl = buildTargetUrl(parsedUrl, pcQuery(signed = true, signerId = retryId), query)
            val retryRequest = attachApplicationSignature(buildRequest(retryUrl, true), bodyText)
            json = readResponse(retryRequest)
        }

        val code = apiErrorCode(json)
        if (code != null && code != 0) {
            val message = first(json, "message", "msg", "error")
                .ifBlank { first(json.optJSONObject("data"), "message", "msg", "error") }
                .ifBlank { first(json.optJSONObject("status_info"), "status_msg", "message", "msg") }
            val detail = message.ifBlank { if (code == 1000006) "接口签名校验未通过" else "" }
            Log.d("QishuiApi", "request failed method=${method} path=$path code=$code detail=$detail")
            throw MusicApiException(
                "汽水音乐接口拒绝请求${if (detail.isBlank()) "" else "：$detail"}（错误码 $code，接口 $path）",
                code,
            )
        }
        if (json.optString("message").equals("error", true)) throw MusicApiException("汽水音乐接口拒绝请求", 400)
        json
    }

    private fun buildTargetUrl(parsedUrl: HttpUrl, common: Map<String, String>, query: Map<String, String>): String =
        parsedUrl.newBuilder().apply {
            (common + query).forEach { (key, value) -> setQueryParameter(key, value) }
        }.build().toString()

    private fun isMobileCatalogPath(path: String): Boolean = path == "/luna/search/track" ||
        path == "/luna/search/artist" || path == "/luna/search/album"

    private fun isPublicPcCatalogPath(path: String): Boolean =
        path.matches(Regex("^/luna/pc/artists/\\d{1,32}(?:/(?:tracks|albums))?$")) ||
            path.matches(Regex("^/luna/pc/albums/\\d{1,32}$")) ||
            path.matches(Regex("^/luna/pc/(?:search/(?:artist|album|playlist)|sug)$"))

    private fun requiresApplicationSignature(path: String, method: String): Boolean {
        if (path == "/luna/pc/track_v2") return true
        if (path == "/luna/pc/me/recently-played-media") return true
        if (isMobileCatalogPath(path) || isPublicPcCatalogPath(path) || path.startsWith("/passport/")) return false
        // Official clients only sign app writes and feed/discover requests.
        // Account, playlist, playlist detail, collection and history GETs work
        // with the session Cookie alone (mygo/qsyy/libresoda behavior).
        return method != "GET" && path.startsWith("/luna/")
    }

    private fun pcQuery(signed: Boolean, signerId: String? = null): Map<String, String> {
        val id = if (signed) signerId.orEmpty().ifBlank { deviceId } else deviceId
        return mapOf(
            "aid" to "386088",
            "app_name" to "luna_pc",
            "region" to "cn",
            "geo_region" to "cn",
            "os_region" to "cn",
            "sim_region" to "",
            "device_id" to id,
            "cdid" to "",
            "iid" to installId,
            "version_name" to if (signed) "3.7.0" else "3.3.0",
            "version_code" to if (signed) "30070000" else "30030000",
            "channel" to "official",
            "build_mode" to "master",
            "network_carrier" to "",
            "ac" to "wifi",
            "tz_name" to "Asia/Shanghai",
            "resolution" to "",
            "device_platform" to "windows",
            "device_type" to "Windows",
            "os_version" to if (signed) "Windows 10" else "Windows 11",
            "fp" to id,
        )
    }

    private suspend fun ensureSignerDeviceId(): String = signerDeviceLock.withLock {
        signerDeviceId?.takeIf { it.matches(Regex("\\d{16}")) }?.let { return@withLock it }
        val headers = linkedMapOf(
            "User-Agent" to PC_APP_USER_AGENT,
            "Content-Type" to "application/json; charset=utf-8",
            "Accept" to "application/json",
            "Accept-Encoding" to "identity",
            "x-luna-background-type" to "foreground",
            "x-luna-is-background-req" to "0",
            "x-luna-is-local-user" to "0",
        )
        val probe = signApplicationRequest(
            url = "$API/luna/pc/track_v2?aid=386088&app_name=luna_pc&device_platform=windows",
            body = "",
            headers = headers,
            method = "POST",
        )
        val id = probe.deviceId.takeIf { it.matches(Regex("\\d{16}")) }
            ?: throw MusicApiException("汽水签名服务没有返回有效设备标识，无法签署账号歌单请求")
        signerDeviceId = id
        signerPreferences.edit().putString("device_id", id).apply()
        id
    }

    private suspend fun attachApplicationSignature(request: Request, body: String): Request {
        val headers = linkedMapOf<String, String>()
        request.headers.names().forEach { name -> headers[name] = request.header(name).orEmpty() }
        val signed = signApplicationRequest(request.url.toString(), body, headers, request.method)
        if (signed.deviceId.isNotBlank() && signed.deviceId != signerDeviceId) {
            throw MusicApiException("汽水签名服务设备标识发生变化，请重新同步账号")
        }
        return request.newBuilder().url(signed.url).apply {
            signed.headers.forEach { (name, value) -> header(name, value) }
        }.build()
    }

    private suspend fun signApplicationRequest(
        url: String,
        body: String,
        headers: Map<String, String>,
        method: String,
    ): QishuiSignedRequest {
        val payload = JSONObject()
            .put("url", url)
            .put("method", method)
            .put("body", body)
            .put("ts_ms", System.currentTimeMillis())
            .put("headers", JSONObject().apply { headers.forEach { (name, value) -> put(name, value) } })
            .toString()
        var lastStatus = 0
        repeat(2) { attempt ->
            val request = Request.Builder()
                .url(SIGNER_URL)
                .header("Authorization", "Bearer $SIGNER_TOKEN")
                .header("Accept", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            signerClient.newCall(request).execute().use { response ->
                lastStatus = response.code
                val raw = response.body?.string().orEmpty()
                if ((response.code == 429 || response.code == 503) && attempt == 0) {
                    delay(1_000)
                    return@repeat
                }
                if (!response.isSuccessful) {
                    throw MusicApiException("汽水签名服务请求失败（HTTP ${response.code}）", response.code)
                }
                val root = runCatching { JSONObject(raw) }.getOrElse {
                    throw MusicApiException("汽水签名服务返回格式无法读取", cause = it)
                }
                if (root.optBoolean("ok", true).not()) {
                    val code = first(root, "code")
                    if (attempt == 0 && (code.equals("BUSY", true) || code.equals("RATE_LIMITED", true))) {
                        val waitMs = (root.optLong("retry_after_seconds", 1L).coerceIn(0L, 2L) * 1_000L).coerceAtLeast(200L)
                        delay(waitMs)
                        return@repeat
                    }
                    val hint = when {
                        code.equals("UNAUTHORIZED", true) -> "签名服务鉴权失败"
                        code.equals("RATE_LIMITED", true) -> "签名服务限流，请稍后重试"
                        code.equals("BUSY", true) -> "签名服务繁忙，请稍后重试"
                        else -> "签名服务拒绝请求"
                    }
                    throw MusicApiException(hint)
                }
                val signedHeaders = linkedMapOf<String, String>()
                val nestedHeaders = root.optJSONObject("headers")
                if (nestedHeaders != null) {
                    val keys = nestedHeaders.keys()
                    while (keys.hasNext()) {
                        val name = keys.next()
                        val value = nestedHeaders.optString(name).trim()
                        if (isSignerHeader(name) && value.isNotEmpty() && !value.contains('\r') && !value.contains('\n')) {
                            signedHeaders[name.lowercase()] = value
                        }
                    }
                }
                val rootKeys = root.keys()
                while (rootKeys.hasNext()) {
                    val name = rootKeys.next()
                    if (!isSignerHeader(name)) continue
                    val value = root.optString(name).trim()
                    if (value.isNotEmpty() && !value.contains('\r') && !value.contains('\n')) {
                        signedHeaders[name.lowercase()] = value
                    }
                }
                if (signedHeaders.isEmpty()) throw MusicApiException("汽水签名服务没有返回可用签名头")
                val signedUrl = appendSignerQuery(url, first(root, "ms_token", "msToken"), first(root, "a_bogus", "aBogus"))
                return QishuiSignedRequest(signedUrl, signedHeaders, first(root, "device_id", "deviceId"))
            }
        }
        throw MusicApiException("汽水签名服务繁忙（HTTP $lastStatus）")
    }

    private fun isSignerHeader(name: String): Boolean =
        name.equals("x-helios", true) || name.equals("x-medusa", true) || name.equals("x-neptune", true)

    private fun appendSignerQuery(url: String, msToken: String, aBogus: String): String {
        if (msToken.isBlank() && aBogus.isBlank()) return url
        val builder = url.toHttpUrlOrNull()?.newBuilder() ?: return url
        if (msToken.isNotBlank()) builder.setQueryParameter("msToken", msToken)
        if (aBogus.isNotBlank()) builder.setQueryParameter("a_bogus", aBogus)
        return builder.build().toString()
    }

    private fun passportQuery(): Map<String, String> = mapOf(
        "aid" to "386088",
        "passport_jssdk_version" to "2.4.13",
        "passport_jssdk_type" to "normal",
        "is_from_ttaccountsdk" to "1",
        "language" to "zh",
        "account_sdk_source" to "web",
        "p_js_v" to "2.4.13",
        "p_js_t" to "pro",
        "p_zt" to "3.3.5",
        "p_ver" to "1.0.29",
        "request_host" to "https://api.qishui.com",
        "p_bd" to "1.0.0.41",
        "biz_trace_id" to UUID.randomUUID().toString().replace("-", "").take(8),
        "is_new_login" to "1",
        "is_from_iesaccountsaas" to "1",
        "device_id" to deviceId,
        "install_id" to installId,
        "did" to deviceId,
        "iid" to installId,
        "device_platform" to "PC",
        "version_code" to "3.5.2",
        "account_sdk_source_info" to "00",
    )

    private fun mobileQuery(): Map<String, String> = mapOf(
        "device_platform" to "android",
        "os" to "android",
        "ssmix" to "a",
        "channel" to "xiaomi_8478_64",
        "aid" to "386088",
        "app_name" to "luna",
        "version_code" to "100198030",
        "version_name" to "19.8.0",
        "manifest_version_code" to "100198030",
        "update_version_code" to "100198030",
        "hybrid_version_code" to "100198030",
        "resolution" to "1080*1920",
        "dpi" to "480",
        "device_type" to Build.MODEL.ifBlank { "Android" },
        "device_brand" to Build.MANUFACTURER.ifBlank { "Android" },
        "device_model" to Build.MODEL.ifBlank { "Android" },
        "language" to "zh",
        "os_api" to Build.VERSION.SDK_INT.toString(),
        "os_version" to Build.VERSION.RELEASE.orEmpty().ifBlank { "15" },
        "ac" to "wifi",
        "tz_name" to "Asia/Shanghai",
        "tz_offset" to "28800",
        "package" to "com.luna.music",
        "luna_apk_type" to "normal_apk",
        "output_device_type" to "Phone",
        "need_personal_recommend" to "1",
        "is_teen_mode" to "0",
        "is_car_play" to "0",
        "sim_region" to "cn",
        "android_device_type" to "default",
        "device_id" to deviceId,
        "iid" to installId,
        "cdid" to cdid,
        "_rticket" to System.currentTimeMillis().toString(),
    )

    private fun requestUserAgent(path: String): String = when {
        isMobileCatalogPath(path) ->
            "com.luna.music/100198030 (Linux; U; Android ${Build.VERSION.RELEASE.orEmpty().ifBlank { "15" }}; zh_CN; ${Build.MODEL.ifBlank { "Android" }}; Build/${Build.ID};tt-ok/3.12.13.19)"
        path.startsWith("/passport/") ->
            "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE.orEmpty().ifBlank { "15" }}) AppleWebKit/537.36 Chrome/136.0.0.0 Mobile Safari/537.36"
        else -> PC_GET_USER_AGENT
    }

    private suspend fun requestText(url: String, useCookie: Boolean): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).apply { if (useCookie) currentCookieHeader().takeIf(String::isNotBlank)?.let { header("Cookie", it) } }.get().build()
        client.newCall(request).execute().use { it.body?.string().orEmpty() }
    }

    private fun restoreCookies() {
        val raw = runCatching { store.read() }.getOrNull() ?: return
        val header = storedCookieHeader(raw)
        val parsed = header.split(';').mapNotNull { part -> part.trim().split('=', limit = 2).takeIf { it.size == 2 } }
            .associate { it[0].trim() to it[1].trim() }.toMutableMap()
        if (parsed["sessionid"].isNullOrBlank() && !parsed["sessionid_ss"].isNullOrBlank()) parsed["sessionid"] = parsed.getValue("sessionid_ss")
        parsed.forEach { (name, value) ->
            runCatching { cookies.getOrPut("qishui.com") { mutableListOf() } += Cookie.Builder().name(name).value(value).domain("qishui.com").path("/").build() }
        }
    }
    private fun saveCachedAccount(account: Account) {
        accountPreferences.edit()
            .putLong("id", account.id)
            .putString("nickname", account.nickname)
            .putString("avatar", account.avatarUrl)
            .apply()
    }
    private fun cachedAccount(): Account? {
        val id = accountPreferences.getLong("id", 0L)
        val name = accountPreferences.getString("nickname", null).orEmpty()
        if (id <= 0L || name.isBlank()) return null
        return Account(id, name, accountPreferences.getString("avatar", null).orEmpty())
    }
    private fun cookieAccount(): Account? {
        val header = currentCookieHeader()
        val id = header.split(';').asSequence()
            .map { it.trim() }
            .firstOrNull { it.substringBefore('=').trim() in setOf("uid", "uid_tt", "uid_tt_ss") }
            ?.substringAfter('=', "")
            ?.trim()
            ?.takeIf { it.isNotBlank() && it != "0" }
            ?: return null
        return Account(stableId("qishui-account:$id"), "汽水音乐用户", "")
    }
    private fun persistCookies() {
        val value = currentCookieHeader()
        if (value.isNotBlank() && SESSION_COOKIE_NAMES.any { name -> value.split(';').any { it.trim().substringBefore('=', "").trim() == name } }) {
            runCatching { store.save(JSONObject().put("cookie", value).toString()) }
        }
    }
    private fun storedCookieHeader(raw: String? = null): String {
        val value = raw ?: store.read().orEmpty()
        if (value.isBlank()) return ""
        return runCatching { JSONObject(value).optString("cookie") }
            .getOrDefault(value)
            .trim()
    }
    private fun persistedDigits(key: String, length: Int): String {
        val saved = devicePreferences.getString(key, null)
        if (saved != null && saved.matches(Regex("[1-9]\\d{${length - 1}}"))) return saved
        val value = randomDigits(length)
        devicePreferences.edit().putString(key, value).apply()
        return value
    }
    private fun currentCookieHeader(): String = synchronized(cookies) { cookies.values.flatten().filter { it.domain.endsWith("qishui.com") }.distinctBy { it.name }.joinToString("; ") { "${it.name}=${it.value}" } }
    private fun cookieHeaderFor(url: HttpUrl): String = synchronized(cookies) {
        cookies.values.flatten()
            .filter { it.matches(url) }
            .distinctBy { Triple(it.name, it.domain, it.path) }
            .joinToString("; ") { "${it.name}=${it.value}" }
    }
    private fun csrfToken(): String = synchronized(cookies) {
        cookies.values.flatten().firstOrNull { it.name == "passport_csrf_token" || it.name == "passport_csrf_token_default" }?.value.orEmpty()
    }
    private fun apiErrorCode(root: JSONObject): Int? {
        fun read(value: Any?): Int? = when (value) {
            is Number -> value.toInt()
            is String -> value.toIntOrNull()
            else -> null
        }
        val direct = listOf("status_code", "error_code", "code").firstNotNullOfOrNull { key -> if (root.has(key)) read(root.opt(key)) else null }
        if (direct != null) return direct
        val data = root.optJSONObject("data")
        val nested = data?.let { listOf("status_code", "error_code", "code").firstNotNullOfOrNull { key -> if (it.has(key)) read(it.opt(key)) else null } }
        if (nested != null) return nested
        val status = root.optJSONObject("status_info")
        return status?.let {
            listOf("status_code", "code", "error_code").firstNotNullOfOrNull { key ->
                if (it.has(key)) read(it.opt(key)) else null
            }
        }
    }

    private fun parseTrack(value: JSONObject): Track? {
        val entity = value.optJSONObject("entity") ?: value
        val wrapped = entity.optJSONObject("track_wrapper")?.optJSONObject("track")
        val track = wrapped ?: entity.optJSONObject("track") ?: value.optJSONObject("track") ?: value
        val base = track.optJSONObject("base_info") ?: track
        val native = first(base, "id", "track_id", "media_id").takeIf(String::isNotBlank) ?: return null
        val id = stableId("qishui-track:$native")
        tracks[id] = JSONObject(track.toString()).apply {
            // Car/search responses keep the real id inside base_info; store it
            // at the top level too so playback/like/mutations can find it.
            if (first(this, "id", "track_id", "media_id").isBlank()) put("id", native)
        }

        val related = track.optJSONObject("related_info")
        val artistArray = related?.optJSONArray("artist_links")
            ?: track.optJSONArray("artists")
            ?: track.optJSONArray("artist")
        val artists = artistArray.objects().mapNotNull { row ->
            val artist = row.optJSONObject("artist") ?: row
            first(artist, "name", "artist_name").takeIf(String::isNotBlank)
        }.joinToString(" / ").ifBlank { first(base, "artist_name", "artist") }
        val artistIds = artistArray.objects().mapNotNull { row ->
            val artist = row.optJSONObject("artist") ?: row
            first(artist, "id", "artist_id").takeIf(String::isNotBlank)
        }

        val album = related?.optJSONObject("album_link")?.let { it.optJSONObject("album") ?: it }
            ?: track.optJSONObject("album")
            ?: track.optJSONObject("album_info")
        val albumId = first(album, "id", "album_id").ifBlank { first(base, "album_id") }
        val duration = firstLong(base, "duration_ms", "duration", "duration_millisecond")
            .let { if (it in 1..10000) it * 1000 else it }
        val cover = firstUrl(track, "display_info", "cover_url", "url_cover")
            .ifBlank { firstUrl(album, "cover_url", "url_cover", "cover") }
            .ifBlank { firstUrl(base, "cover_url", "url_cover") }
        val title = first(base, "name", "title", "track_name").ifBlank { "未命名歌曲" }
        val albumName = first(album, "name", "album_name").ifBlank { first(base, "album_name", "album") }
        // Qishui capabilities are resolved per track from signed track_v2;
        // a fixed HIGH cap here made the quality sheet stop at 极高 without
        // ever calling supportedQualities().
        return Track(id, title, artists, albumName, cover, duration, null, native, artistIds, albumId)
    }
    private fun parsePlaylist(value: JSONObject): Playlist? {
        val playlist = value.optJSONObject("playlist") ?: value.optJSONObject("entity")?.optJSONObject("playlist") ?: value
        val native = first(playlist, "id", "playlist_id", "collection_id").takeIf(String::isNotBlank) ?: return null
        val id = stableId("qishui-playlist:$native")
        playlistsById[id] = JSONObject(playlist.toString())
        val owner = playlist.optJSONObject("owner") ?: playlist.optJSONObject("creator")
        val ownerId = first(owner, "id", "uid", "user_id")
            .ifBlank { first(playlist, "owner_id", "creator_id", "user_id") }
        val creatorId = ownerId.takeIf(String::isNotBlank)?.let { stableId("qishui-account:$it") } ?: 0L
        val title = first(playlist, "title", "public_title", "name").ifBlank { "未命名歌单" }
        val count = firstInt(playlist, "count_tracks", "track_count", "song_count")
            .takeIf { it > 0 }
            ?: playlist.optJSONObject("resource_cnt")?.let { firstInt(it, "track_cnt", "count") }?.coerceAtLeast(0)
            ?: 0
        val favorite = playlist.optInt("type", 0) == 1 || playlist.optBoolean("is_favorite", false) || title.equals("我喜欢", true) || title.equals("Liked", true)
        return Playlist(id, if (favorite) "我喜欢的音乐" else title, firstUrl(playlist, "url_cover", "cover_url", "cover"), count, creatorId,
            subscribed = playlist.optBoolean("is_collected", false) || playlist.optBoolean("saved", false), isFavorites = favorite)
    }
    private fun nativePlaylistId(id: Long): String = first(playlistsById[id], "id", "playlist_id").ifBlank { id.toString() }
    private fun trackDocument(id: Long): JSONObject = tracks[id]?.let { JSONObject(it.toString()) } ?: throw MusicApiException("歌曲标识已过期，请重新搜索")
    private fun collectObjects(root: JSONObject?, vararg names: String): List<JSONObject> {
        if (root == null || names.isEmpty()) return emptyList()
        val result = mutableListOf<JSONObject>()
        val seen = mutableSetOf<String>()
        fun add(value: JSONObject?) {
            if (value == null) return
            val key = value.toString()
            if (seen.add(key)) result += value
        }
        fun visit(value: Any?, depth: Int) {
            if (depth > 6 || value == null) return
            when (value) {
                is JSONArray -> for (index in 0 until value.length()) visit(value.opt(index), depth + 1)
                is JSONObject -> {
                    names.forEach { name ->
                        when (val child = value.opt(name)) {
                            is JSONArray -> for (index in 0 until child.length()) add(child.optJSONObject(index))
                            is JSONObject -> add(child)
                        }
                    }
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        when (val child = value.opt(key)) {
                            is JSONObject, is JSONArray -> visit(child, depth + 1)
                        }
                    }
                }
            }
        }
        visit(root, 0)
        return result
    }
    private fun parseLyrics(content: String, translation: String): List<LyricLine> {
        if (content.isBlank()) return emptyList()
        val rows = content.lineSequence().mapNotNull { line ->
            val match = Regex("^\\[(\\d+),(\\d+)](.*)$").find(line.trim())
            if (match != null) {
                val start = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val duration = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                val body = match.groupValues[3]
                val words = Regex("<(\\d+),(\\d+),(\\d+)>([^<]*)").findAll(body).mapNotNull { w ->
                    val at = start + (w.groupValues[1].toLongOrNull() ?: 0L); val len = w.groupValues[2].toLongOrNull() ?: 0L; val text = w.groupValues[4]
                    if (text.isBlank() || len <= 0) null else LyricWord(at, at + len, text)
                }.toList()
                LyricLine(start, start + duration, Regex("<\\d+,\\d+,\\d+>").replace(body, "").trim(), words) to (duration > 0L)
            } else {
                val lrc = Regex("^\\[(\\d+):(\\d{1,2})(?:[.:](\\d{1,3}))?](.*)$").find(line.trim()) ?: return@mapNotNull null
                val start = (lrc.groupValues[1].toLong() * 60 + lrc.groupValues[2].toLong()) * 1000 + lrc.groupValues[3].padEnd(3, '0').take(3).toLongOrNull().orZero()
                LyricLine(start, start + 5000, lrc.groupValues[4].trim()) to false
            }
        }.filter { it.first.text.isNotBlank() }.sortedBy { it.first.startMs }.toList()
        val lyricRows = rows.map { it.first }
        val translatedRows = parseTranslationRows(translation)
        val withTranslation = if (translatedRows.isEmpty()) lyricRows else lyricRows.map { line ->
            val closest = translatedRows.minByOrNull { kotlin.math.abs(it.first - line.startMs) }
            val translationText = closest?.takeIf { kotlin.math.abs(it.first - line.startMs) <= 500L }?.second.orEmpty()
            line.copy(translation = translationText)
        }
        return withTranslation.mapIndexed { index, line ->
            if (rows[index].second) line else {
                line.copy(endMs = withTranslation.getOrNull(index + 1)?.startMs?.coerceAtLeast(line.startMs + 500) ?: line.endMs)
            }
        }
    }

    private fun parseTranslationRows(translation: String): List<Pair<Long, String>> {
        if (translation.isBlank()) return emptyList()
        val rows = mutableListOf<Pair<Long, String>>()
        translation.lineSequence().forEach { raw ->
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty()) return@forEach
            val karaoke = Regex("^\\[(\\d+),(\\d+)](.*)$").find(line)
            if (karaoke != null) {
                val start = karaoke.groupValues[1].toLongOrNull() ?: return@forEach
                val body = karaoke.groupValues[3]
                val text = Regex("<\\d+,\\d+,\\d+>").replace(body, "").trim()
                if (text.isNotBlank()) rows += start to text
                return@forEach
            }
            val stamps = Regex("\\[(\\d+):(\\d{1,2})(?:[.:](\\d{1,3}))?]").findAll(line).toList()
            if (stamps.isEmpty()) return@forEach
            val last = stamps.last()
            val text = line.substring(last.range.last + 1).trim()
            if (text.isBlank()) return@forEach
            stamps.forEach { stamp ->
                val start = (stamp.groupValues[1].toLong() * 60 + stamp.groupValues[2].toLong()) * 1000 +
                    stamp.groupValues[3].padEnd(3, '0').take(3).toLongOrNull().orZero()
                rows += start to text
            }
        }
        return rows.sortedBy { it.first }
    }

    private fun Long?.orZero() = this ?: 0L
    private fun first(value: JSONObject?, vararg keys: String): String {
        if (value == null) return ""
        keys.forEach { key ->
            val raw = value.opt(key)
            val text = when (raw) {
                is String, is Number, is Boolean -> raw.toString()
                else -> ""
            }.trim()
            if (text.isNotBlank() && !text.equals("null", true)) return text
        }
        return ""
    }
    private fun firstInt(value: JSONObject?, vararg keys: String): Int {
        val text = first(value, *keys)
        return text.toIntOrNull()?.coerceAtLeast(0) ?: 0
    }
    private fun firstLong(value: JSONObject?, vararg keys: String): Long {
        val text = first(value, *keys)
        return text.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    }
    private fun firstUrl(value: JSONObject?, vararg keys: String): String {
        if (value == null) return ""
        keys.forEach { key ->
            val raw = value.opt(key)
            val url = when (raw) {
                is JSONObject -> imageDescriptorUrl(raw).ifBlank {
                    firstUrl(raw, "url_cover", "cover_url", "avatar_url", "medium_avatar_url", "larger_avatar_url", "image_url")
                }
                is JSONArray -> (0 until raw.length()).asSequence().mapNotNull { index ->
                    raw.optString(index).takeIf(String::isNotBlank)
                }.map(::normalizeUrl).firstOrNull().orEmpty()
                is String -> normalizeUrl(raw)
                else -> ""
            }
            if (url.isNotBlank()) return url
        }
        return ""
    }
    private fun imageDescriptorUrl(value: JSONObject): String {
        val urls = value.optJSONArray("urls") ?: value.optJSONArray("url_list") ?: value.optJSONArray("urlList")
        val base = (0 until (urls?.length() ?: 0)).asSequence().mapNotNull { index ->
            urls?.optString(index)?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("//") }
        }.firstOrNull().orEmpty()
        if (base.isBlank()) return normalizeUrl(value.optString("url"))
        val uri = value.optString("uri").takeIf(String::isNotBlank).orEmpty()
        var result = normalizeUrl(if (uri.isNotBlank() && !base.contains(uri)) base + uri else base)
        if (result.isBlank()) return ""
        if (!result.contains('~')) {
            val prefix = value.optString("template_prefix").takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,64}")) }
            result += if (prefix != null) "~$prefix-crop-center:400:400.jpg" else "~c5_400x400.jpg"
        }
        return result
    }
    private fun normalizeUrl(value: String): String = when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("http://") -> value.replaceFirst("http://", "https://")
        value.startsWith("https://") -> value
        else -> ""
    }
    private fun profileObject(root: JSONObject): JSONObject? {
        val candidates = listOf(
            root.optJSONObject("my_info"),
            root.optJSONObject("user"),
            root.optJSONObject("user_info"),
            root.optJSONObject("account"),
            root.optJSONObject("me"),
            root.optJSONObject("data")?.optJSONObject("my_info"),
            root.optJSONObject("data")?.optJSONObject("user"),
            root.optJSONObject("data")?.optJSONObject("user_info"),
            root.optJSONObject("data")?.optJSONObject("account"),
            root.optJSONObject("data")?.optJSONObject("me"),
            root.optJSONObject("data"),
            root,
        )
        return candidates.firstOrNull { candidate ->
            first(candidate, "id", "uid", "user_id", "userId").isNotBlank() ||
                first(candidate, "nickname", "nick_name", "name", "screen_name").isNotBlank()
        }
    }
    private fun md5Hex(value: String): String =
        MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun stableId(value: String): Long { val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()); return (ByteBuffer.wrap(digest, 0, 8).long and Long.MAX_VALUE).coerceAtLeast(1) }
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    companion object {
        const val API = "https://api.qishui.com"
        private const val PASSPORT_ACCOUNT_URL = "$API/passport/account/info/v2/"
        private const val SIGNER_URL = "https://signer.lingchuanbio.com/sign"
        private const val SIGNER_TOKEN = "b356ad402bc31ee9e5a99cfdbf41eaa39961a562251c3359"
        private const val PC_APP_USER_AGENT = "LunaPC/3.7.0(452316191)"
        private const val PC_GET_USER_AGENT = "LunaPC/3.3.0(359450208)"
        private const val QISHUI_SIGNER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "SodaMusic/3.2.1 Chrome/136.0.7103.59 Electron/36.4.0-rs.22.release.main.1 " +
                "TTElectron/36.4.0-rs.22.release.main.1 Safari/537.36"
        private val SESSION_COOKIE_NAMES = setOf("sessionid", "sessionid_ss")
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/136 Mobile Safari/537.36"
    }
}
