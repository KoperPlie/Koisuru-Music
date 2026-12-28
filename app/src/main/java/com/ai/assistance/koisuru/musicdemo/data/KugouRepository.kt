package com.ai.assistance.koisuru.musicdemo.data

import android.app.ActivityManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.text.Html
import android.util.Base64
import com.ai.assistance.koisuru.musicdemo.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.Inflater
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class KugouQrSession(val key: String, val url: String, val imageData: String? = null,
    val conceptPlayback: Boolean = false, val accountId: Long = 0)
data class KugouQrPoll(val state: String, val message: String = "", val credential: String? = null)
data class KugouLoginAccount(val userId: String, val nickname: String, val avatarUrl: String)
data class KugouLoginResult(val credential: String? = null, val accounts: List<KugouLoginAccount> = emptyList())

private data class KugouSession(val userId: Long, val token: String, val mid: String, val dfid: String, val revision: Long,
    val concept: Boolean = false)
private data class KugouPlaylistRef(val playlist: Playlist, val raw: JSONObject, val listId: Long?,
    val globalId: String, val inLibrary: Boolean, val type: Int, val totalVersion: Long)
private data class KugouQualityResource(val hash: String, val albumId: String, val albumAudioId: String)

/** Native adapter for KuGouMusicApi's standard-app protocol and response contracts. */
class KugouRepository(context: Context) : MusicRepository {
    private val appContext = context.applicationContext
    private val store = PlatformCredentialStore(appContext, "kugou_music_credentials_v1", "koisuru_music_kugou_v1", "koisuru-music:kugou:v1")
    private val device = appContext.getSharedPreferences("kugou_music_device_v1", Context.MODE_PRIVATE)
    private val mid = device.getString("mid", null) ?: BigInteger(KugouProtocol.md5(KugouProtocol.randomString(32)), 16).toString().also {
        device.edit().putString("mid", it).apply()
    }
    @Volatile
    private var dfid = device.getString("dfid", null) ?: KugouProtocol.randomString(24).also {
        device.edit().putString("dfid", it).apply()
    }
    private val revision = AtomicLong()
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS).build()
    private val tracks = ConcurrentHashMap<Long, JSONObject>()
    private val playlistsById = ConcurrentHashMap<Long, KugouPlaylistRef>()
    private val playlistFileIds = ConcurrentHashMap<Pair<Long, Long>, Long>()
    private val qualityResources = ConcurrentHashMap<Long, Map<Quality, KugouQualityResource>>()
    private val libraryLock = Mutex()
    private val editLock = Mutex()
    private val tokenRefreshLock = Mutex()
    private val deviceRegistrationLock = Mutex()
    private var libraryCache = emptyList<Playlist>()
    private var libraryLoadedAt = 0L
    private var libraryRevision = -1L
    private val recommendationLock = Mutex()
    private var recommendationCache = emptyList<Playlist>()
    private var recommendationLoadedAt = 0L
    private var recommendationRevision = -1L

    override val hasSession: Boolean get() = store.hasCredential
    override val searchPageSize: Int get() = 30

    @Synchronized
    fun saveConceptPlaybackCredential(value: String) {
        val current = session(requireLogin = true)
        val authorized = JSONObject(value)
        require(number(authorized, "userid", "user_id") == current.userId) { "请使用当前酷狗账号完成概念版授权" }
        require(first(authorized, "token").isNotBlank()) { "酷狗概念版没有返回播放授权，请重新扫码" }
        val saved = JSONObject(requireNotNull(store.read()))
        saved.put("concept_playback", JSONObject().put("userid", current.userId)
            .put("token", first(authorized, "token"))
            .put("mid", first(authorized, "mid").ifBlank { current.mid })
            .put("dfid", first(authorized, "dfid").ifBlank { current.dfid }))
        store.save(saved.toString())
    }

    @Synchronized
    override fun saveCredential(value: String) {
        val saved = if (value.trim().startsWith("{")) JSONObject(value) else JSONObject().apply {
            value.split(';').forEach { part ->
                val pair = part.trim().split('=', limit = 2)
                if (pair.size == 2) put(pair[0], pair[1])
            }
        }
        require(first(saved, "token").isNotBlank() && first(saved, "userid", "user_id").toLongOrNull()?.let { it > 0 } == true) {
            "酷狗登录凭据不完整，请重新登录"
        }
        saved.put("userid", first(saved, "userid", "user_id"))
        if (first(saved, "mid").isBlank()) saved.put("mid", mid)
        if (first(saved, "dfid").isBlank()) saved.put("dfid", dfid)
        val previous = runCatching { store.read()?.let(::JSONObject) }.getOrNull()
        if (first(previous, "userid") == first(saved, "userid")) {
            previous?.optJSONObject("concept_playback")?.let { saved.put("concept_playback", it) }
        }
        store.save(saved.toString())
        revision.incrementAndGet()
        clearCaches()
    }

    @Synchronized
    override fun clearSession() {
        store.clear()
        revision.incrementAndGet()
        clearCaches()
    }

    private fun clearCaches() {
        tracks.clear()
        playlistsById.clear()
        playlistFileIds.clear()
        qualityResources.clear()
        libraryLoadedAt = 0
        recommendationLoadedAt = 0
    }

    suspend fun beginQrLogin(conceptPlayback: Boolean = false): KugouQrSession {
        registerDeviceIfNeeded()
        val current = session(requireLogin = conceptPlayback).copy(concept = conceptPlayback)
        val appId = if (conceptPlayback) KugouProtocol.CONCEPT_APP_ID else KugouProtocol.APP_ID
        val root = requestJson("https://login-user.kugou.com/v2/qrcode", params = mapOf(
            "appid" to "1001", "type" to "1", "plat" to "4", "srcappid" to "2919",
            "qrcode_txt" to "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=$appId&"),
            web = true, includeSession = false, session = current)
        val data = root.optJSONObject("data") ?: root
        val key = first(data, "qrcode", "key", "qrcode_key")
        if (key.isBlank()) throw MusicApiException("酷狗没有返回二维码，请刷新重试")
        return KugouQrSession(key, "https://h5.kugou.com/apps/loginQRCode/html/index.html?qrcode=${Uri.encode(key)}",
            first(data, "qrcode_img", "base64", "qrcode_base64").takeIf(String::isNotBlank), conceptPlayback, current.userId)
    }

    suspend fun pollQrLogin(session: KugouQrSession): KugouQrPoll {
        val current = this.session(requireLogin = session.conceptPlayback).copy(concept = session.conceptPlayback)
        if (session.conceptPlayback && current.userId != session.accountId) throw CancellationException("酷狗账号已切换")
        val root = requestJson("https://login-user.kugou.com/v2/get_userinfo_qrcode", params = mapOf(
            "plat" to "4", "appid" to if (session.conceptPlayback) KugouProtocol.CONCEPT_APP_ID else KugouProtocol.APP_ID,
            "srcappid" to "2919", "qrcode" to session.key),
            web = true, includeSession = false, session = current)
        val data = root.optJSONObject("data") ?: root
        return when (data.optInt("status", -1)) {
            0 -> KugouQrPoll("expired", "二维码已过期，请刷新")
            1 -> KugouQrPoll("waiting", if (session.conceptPlayback) "请使用当前账号的酷狗概念版扫码" else "请使用酷狗音乐扫码")
            2 -> KugouQrPoll("scanned", "已扫码，请在酷狗音乐中确认")
            4 -> {
                if (session.conceptPlayback && number(data, "userid", "user_id") != session.accountId) {
                    throw MusicApiException("扫码账号与当前酷狗账号不同，请切换到同一账号后重新授权")
                }
                KugouQrPoll("done", if (session.conceptPlayback) "会员播放授权成功" else "登录成功", loginCredential(data))
            }
            else -> KugouQrPoll("waiting", "等待酷狗确认登录")
        }
    }

    suspend fun sendPhoneCode(phone: String) {
        require(phone.matches(Regex("1\\d{10}"))) { "请输入正确的手机号" }
        registerDeviceIfNeeded()
        requestJson("https://login.user.kugou.com/v7/send_mobile_code",
            body = JSONObject().put("businessid", 5).put("mobile", phone).put("plat", 3), includeSession = false)
    }

    suspend fun loginWithPhone(phone: String, code: String, userId: String? = null): KugouLoginResult {
        require(phone.matches(Regex("1\\d{10}")) && code.isNotBlank()) { "请输入手机号和验证码" }
        registerDeviceIfNeeded()
        val now = System.currentTimeMillis()
        val key = KugouProtocol.randomString(16).lowercase()
        val body = JSONObject().put("plat", 1).put("support_multi", 1).put("t1", 0).put("t2", 0)
            .put("t3", "MCwwLDAsMCwwLDAsMCwwLDA=").put("clienttime_ms", now)
            .put("mobile", phone.take(2) + "*****" + phone.takeLast(1)).put("key", KugouProtocol.parameterKey(now))
            .put("pk", KugouProtocol.rsa(JSONObject().put("clienttime_ms", now).put("key", key)))
            .put("params", KugouProtocol.loginParameters(JSONObject().put("mobile", phone).put("code", code), key))
        if (userId != null) body.put("userid", userId.toLong())
        val root = requestJson("https://loginserviceretry.kugou.com/v7/login_by_verifycode", body = body,
            headers = mapOf("support-calm" to "1", "User-Agent" to "Android16-1070-11440-130-0-LOGIN-wifi"),
            includeSession = false, checkStatus = false)
        val accounts = objects(root, "data", "info_list").mapNotNull { raw ->
            val id = first(raw, "userid", "user_id")
            if (id.toLongOrNull()?.let { it > 0 } != true) null else KugouLoginAccount(id,
                first(raw, "nickname", "username").ifBlank { "酷狗账号 $id" }, image(raw, "pic", "avatar"))
        }
        if (root.optInt("error_code") == 34175 && accounts.isNotEmpty()) {
            return KugouLoginResult(accounts = accounts)
        }
        validate(root)
        return KugouLoginResult(credential = decodeLogin(root, key))
    }

    suspend fun loginWithPassword(username: String, password: String): String {
        require(username.isNotBlank() && password.isNotBlank()) { "请输入账号和密码" }
        registerDeviceIfNeeded()
        val now = System.currentTimeMillis()
        val key = KugouProtocol.randomString(16).lowercase()
        val body = JSONObject().put("plat", 1).put("support_multi", 1).put("clienttime_ms", now)
            .put("t1", PASSWORD_T1).put("t2", PASSWORD_T2).put("t3", "MCwwLDAsMCwwLDAsMCwwLDA=")
            .put("dev", android.os.Build.MODEL).put("username", username.trim())
            .put("params", KugouProtocol.loginParameters(JSONObject().put("pwd", password).put("code", "").put("clienttime_ms", now), key))
            .put("pk", KugouProtocol.rsa(JSONObject().put("clienttime_ms", now).put("key", key)))
        val root = requestJson("$API/v9/login_by_pwd", body = body, router = "login.user.kugou.com", includeSession = false)
        return decodeLogin(root, key)
    }

    private fun decodeLogin(root: JSONObject, key: String): String {
        val data = root.optJSONObject("data") ?: root
        val encrypted = first(data, "secu_params")
        if (encrypted.isNotBlank()) {
            val decoded = KugouProtocol.loginResponse(encrypted, key)
            if (decoded.startsWith("{")) merge(data, JSONObject(decoded)) else data.put("token", decoded)
        }
        return loginCredential(data)
    }

    private fun loginCredential(data: JSONObject): String {
        if (first(data, "token").isBlank() || first(data, "userid", "user_id").toLongOrNull()?.let { it > 0 } != true) {
            throw MusicApiException("酷狗授权尚未返回完整会话，请完成验证后重新登录", 401)
        }
        return JSONObject(data.toString()).put("userid", first(data, "userid", "user_id"))
            .put("mid", mid).put("dfid", dfid).toString()
    }

    private suspend fun registerDeviceIfNeeded() = deviceRegistrationLock.withLock {
        if (device.getBoolean("dfid_registered", false) && dfid.isNotBlank()) return@withLock

        val session = session()
        val aes = KugouProtocol.randomString(6).lowercase()
        val digest = KugouProtocol.md5(aes)
        val aesKey = digest.take(16)
        val aesIv = digest.takeLast(16)
        val encryptedDeviceInfo = Base64.encodeToString(
            KugouProtocol.aes(deviceRegistrationPayload().toString().toByteArray(Charsets.UTF_8), aesKey, aesIv),
            Base64.NO_WRAP,
        )
        val params = linkedMapOf(
            "dfid" to "-",
            "mid" to session.mid,
            "uuid" to "-",
            "appid" to KugouProtocol.APP_ID,
            "clientver" to KugouProtocol.CLIENT_VERSION,
            "clienttime" to (System.currentTimeMillis() / 1000).toString(),
            "part" to "1",
            "platid" to "1",
            "p" to KugouProtocol.rsa(JSONObject()
                .put("aes", aes)
                .put("uid", session.userId)
                .put("token", session.token), padded = true),
        )
        if (session.token.isNotBlank()) {
            params["token"] = session.token
            params["userid"] = session.userId.toString()
        }
        params["signature"] = KugouProtocol.signature(params, encryptedDeviceInfo)
        val url = "https://userservice.kugou.com/risk/v3/r_register_dev".toHttpUrlOrNull()!!
            .newBuilder().apply { params.forEach { (key, value) -> setQueryParameter(key, value) } }.build()
        val request = requestBuilder(url.toString(), params)
            .post(encryptedDeviceInfo.toRequestBody("application/x-www-form-urlencoded; charset=utf-8".toMediaType()))
            .build()
        val raw = execute(request, session)
        val plain = if (raw.toString(Charsets.UTF_8).trimStart().startsWith("{")) {
            raw
        } else {
            KugouProtocol.aes(raw, aesKey, aesIv, decrypt = true)
        }
        val response = parseResponse(plain).also(::validate)
        val registeredDfid = first(response.optJSONObject("data"), "dfid")
        if (registeredDfid.isBlank()) throw MusicApiException("酷狗没有返回已注册设备标识，请在酷狗官方应用完成验证后重试")
        dfid = registeredDfid
        check(device.edit().putString("dfid", registeredDfid).putBoolean("dfid_registered", true).commit()) {
            "酷狗设备注册信息无法保存，请重试"
        }
    }

    private fun deviceRegistrationPayload(): JSONObject {
        val memoryInfo = ActivityManager.MemoryInfo()
        (appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(memoryInfo)
        val internalStorage = StatFs(appContext.filesDir.absolutePath)
        val externalStorage = appContext.getExternalFilesDir(null)?.let { StatFs(it.absolutePath) } ?: internalStorage
        val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryLevel = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it >= 0 } ?: 100
        val batteryStatus = when {
            batteryManager?.isCharging == true -> BatteryManager.BATTERY_STATUS_CHARGING
            batteryManager != null -> BatteryManager.BATTERY_STATUS_DISCHARGING
            else -> BatteryManager.BATTERY_STATUS_UNKNOWN
        }
        val sensors = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val deviceId = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()

        return JSONObject()
            .put("availableRamSize", memoryInfo.availMem)
            .put("availableRomSize", internalStorage.availableBytes)
            .put("availableSDSize", externalStorage.availableBytes)
            .put("basebandVer", "")
            .put("batteryLevel", batteryLevel)
            .put("batteryStatus", batteryStatus)
            .put("brand", Build.BRAND)
            .put("buildSerial", "unknown")
            .put("device", Build.DEVICE)
            .put("imei", "")
            .put("imsi", "")
            .put("manufacturer", Build.MANUFACTURER)
            .put("uuid", deviceId.ifBlank { mid })
            .put("accelerometer", sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null)
            .put("accelerometerValue", "")
            .put("gravity", sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY) != null)
            .put("gravityValue", "")
            .put("gyroscope", sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null)
            .put("gyroscopeValue", "")
            .put("light", sensors?.getDefaultSensor(Sensor.TYPE_LIGHT) != null)
            .put("lightValue", "")
            .put("magnetic", sensors?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null)
            .put("magneticValue", "")
            .put("orientation", sensors?.getDefaultSensor(Sensor.TYPE_ORIENTATION) != null)
            .put("orientationValue", "")
            .put("pressure", sensors?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null)
            .put("pressureValue", "")
            .put("step_counter", sensors?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null)
            .put("step_counterValue", "")
            .put("temperature", sensors?.getDefaultSensor(Sensor.TYPE_AMBIENT_TEMPERATURE) != null)
            .put("temperatureValue", "")
    }

    override suspend fun account(): Account {
        try {
            return loadAccount(session(requireLogin = true))
        } catch (error: MusicApiException) {
            if (error.code != 401) throw error
        }
        refreshToken()
        return loadAccount(session(requireLogin = true))
    }

    private suspend fun loadAccount(session: KugouSession): Account {
        val now = System.currentTimeMillis() / 1000
        val root = requestJson("$API/v3/get_my_info", params = mapOf("plat" to "1"),
            body = JSONObject().put("visit_time", now).put("usertype", 1)
                .put("p", KugouProtocol.rsa(JSONObject().put("token", session.token).put("clienttime", now)))
                .put("userid", session.userId), router = "usercenter.kugou.com", session = session)
        val data = root.optJSONObject("data") ?: root.optJSONObject("userinfo") ?: root
        val profile = data.optJSONObject("userinfo") ?: data.optJSONObject("info") ?: data
        val name = first(profile, "nickname", "nick_name", "username", "userName", "name")
        if (name.isBlank()) throw MusicApiException("酷狗账号资料未返回昵称，请重新登录或刷新资料")
        return Account(session.userId, text(name), image(profile, "pic", "userPic", "avatar", "headurl", "userpic"))
    }

    private suspend fun refreshToken() = tokenRefreshLock.withLock {
        val session = session(requireLogin = true)
        val now = System.currentTimeMillis()
        val key = KugouProtocol.randomString(16).lowercase()
        val p3 = KugouProtocol.aes(JSONObject().put("clienttime", now / 1000).put("token", session.token)
            .toString().toByteArray(Charsets.UTF_8), "90b8382a1bb4ccdcf063102053fd75b8", "f063102053fd75b8")
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val body = JSONObject().put("dfid", session.dfid).put("p3", p3).put("plat", 1).put("t1", 0).put("t2", 0)
            .put("t3", "MCwwLDAsMCwwLDAsMCwwLDA=")
            .put("pk", KugouProtocol.rsa(JSONObject().put("clienttime_ms", now).put("key", key)))
            .put("params", KugouProtocol.loginParameters(JSONObject(), key)).put("userid", session.userId.toString()).put("clienttime_ms", now)
        val root = requestJson("$API/v5/login_by_token", body = body, router = "login.user.kugou.com", session = session)
        val credential = JSONObject(decodeLogin(root, key))
        if (first(credential, "userid").toLongOrNull() != session.userId) throw MusicApiException("酷狗刷新会话返回了不同账号，请重新登录", 401)
        synchronized(this) {
            verifySession(session)
            credential.put("mid", session.mid).put("dfid", session.dfid)
            JSONObject(requireNotNull(store.read())).optJSONObject("concept_playback")?.let {
                credential.put("concept_playback", it)
            }
            store.save(credential.toString())
            revision.incrementAndGet()
            libraryLoadedAt = 0
            recommendationLoadedAt = 0
            qualityResources.clear()
        }
    }

    override suspend fun recommended(): List<Playlist> = recommendationLock.withLock {
        val session = session()
        if (recommendationRevision == session.revision && recommendationLoadedAt > 0 &&
            SystemClock.elapsedRealtime() - recommendationLoadedAt < 15_000) return@withLock recommendationCache
        val now = System.currentTimeMillis() / 1000
        val body = JSONObject().put("appid", 1005).put("mid", session.mid).put("clientver", 20489)
            .put("platform", "android").put("clienttime", now).put("userid", session.userId)
            .put("module_id", 1).put("page", 1).put("pagesize", 30).put("key", KugouProtocol.parameterKey(now))
            .put("req_multi", 1).put("retrun_min", 5).put("return_special_falg", 1)
            .put("special_recommend", JSONObject().put("withtag", 1).put("withsong", 1).put("sort", 1)
                .put("ugc", 1).put("is_selected", 0).put("withrecommend", 1).put("area_code", 1).put("categoryid", 0))
        val root = requestJson("$API/v2/special_recommend", body = body, router = "specialrec.service.kugou.com", session = session)
        val result = objects(root, "special_recommend", "special_list", "specials", "list", "info", "data").mapNotNull {
            parsePlaylist(it, session, inLibrary = false)
        }.distinctBy { it.id }
        recommendationCache = result
        recommendationRevision = session.revision
        recommendationLoadedAt = SystemClock.elapsedRealtime()
        result
    }

    override suspend fun dailyPlaylists(): List<Playlist> {
        session(requireLogin = true)
        return recommended().take(12)
    }

    override suspend fun dailyTracks(): List<Track> {
        val session = session(requireLogin = true)
        val root = requestJson("$API/everyday_song_recommend", params = mapOf("platform" to "android"),
            post = true, router = "everydayrec.service.kugou.com", session = session)
        return objects(root, "song_list", "songlist", "songs", "data", "list").mapNotNull(::parseTrack).distinctBy { it.id }
    }

    override suspend fun playlists(userId: Long): List<Playlist> = libraryLock.withLock {
        val session = session(requireLogin = true)
        if (session.userId != userId) throw CancellationException("酷狗账号已切换")
        if (libraryRevision == session.revision && libraryLoadedAt > 0 &&
            SystemClock.elapsedRealtime() - libraryLoadedAt < 5_000) return@withLock libraryCache
        val all = linkedMapOf<Long, Playlist>()
        var expectedVersion: String? = null
        var loadedRows = 0
        var page = 1
        while (true) {
            val root = requestJson("$API/v8/get_all_list", params = mapOf("plat" to "1"),
                body = JSONObject().put("userid", session.userId.toString()).put("token", session.token)
                    .put("total_ver", 0).put("type", 2).put("page", page).put("pagesize", 100),
                router = "cloudlist.service.kugou.com", session = session)
            val rows = objects(root, "info", "list", "lists", "data")
            val data = root.optJSONObject("data") ?: root
            val versionText = first(data, "total_ver").ifBlank { first(root, "total_ver") }
            if (expectedVersion != null && versionText.isNotBlank() && expectedVersion != versionText) {
                throw MusicApiException("酷狗歌单在同步期间发生变化，请重新刷新")
            }
            if (versionText.isNotBlank()) expectedVersion = versionText
            val version = versionText.toLongOrNull() ?: 0L
            val parsed = rows.mapNotNull { parsePlaylist(it, session, inLibrary = true, totalVersion = version) }
            val before = all.size
            parsed.forEach { all[it.id] = it }
            loadedRows += rows.size
            val total = first(data, "count", "total").toIntOrNull()
            if (total != null && loadedRows >= total) break
            if (rows.isEmpty() || (total == null && rows.size < 100)) break
            if (all.size == before) throw MusicApiException("酷狗歌单分页未向后推进，请重新同步")
            page++
        }
        verifySession(session)
        libraryCache = all.values.toList()
        libraryRevision = session.revision
        libraryLoadedAt = SystemClock.elapsedRealtime()
        libraryCache
    }

    override suspend fun playlistTracks(id: Long): List<Track> {
        val session = session()
        val list = playlistRef(id)
        if (list.inLibrary && session.userId == 0L) throw MusicApiException("请先登录酷狗音乐", 401)
        val all = linkedMapOf<Long, Track>()
        val fileIds = linkedMapOf<Pair<Long, Long>, Long>()
        var listVersion: String? = null
        var loadedRows = 0
        var page = 1
        while (true) {
            val root = if (list.inLibrary) {
                requestJson("$API/v4/get_list_all_file_v3", body = JSONObject().put("listid", list.listId)
                    .put("userid", session.userId.toString()).put("type", list.type).put("page", page).put("pagesize", 300)
                    .put("area_code", 1).put("allplatform", 1).put("show_cover", 1).put("token", session.token),
                    router = "cloudlist.service.kugou.com", session = session)
            } else {
                if (list.globalId.isBlank()) throw MusicApiException("酷狗公开歌单缺少全局标识，请刷新推荐")
                requestJson("$API/pubsongs/v2/get_other_list_file_nofilt", params = mapOf(
                    "global_collection_id" to list.globalId, "begin_idx" to ((page - 1) * 300).toString(),
                    "pagesize" to "300", "area_code" to "1", "plat" to "1", "type" to "1", "mode" to "1",
                    "personal_switch" to "1", "extend_fields" to "abtags,hot_cmt,popularization"), session = session)
            }
            val rows = objects(root, "info", "files", "songs", "data", "list")
            val data = root.optJSONObject("data") ?: root
            val nextVersion = first(data.optJSONObject("list_info"), "list_ver").ifBlank { first(data, "list_ver") }
            if (listVersion != null && nextVersion.isNotBlank() && listVersion != nextVersion) {
                throw MusicApiException("酷狗歌单歌曲在同步期间发生变化，请刷新歌单")
            }
            if (nextVersion.isNotBlank()) listVersion = nextVersion
            val before = all.size
            rows.forEach { raw ->
                parseTrack(raw)?.let { track ->
                    all[track.id] = track
                    number(raw, "fileid", "file_id").takeIf { it > 0 }?.let { fileIds[id to track.id] = it }
                }
            }
            loadedRows += rows.size
            val total = first(data, "count", "total").toIntOrNull()
            if (total != null && loadedRows >= total) break
            if (rows.isEmpty() || (total == null && rows.size < 300)) break
            if (all.size == before) throw MusicApiException("酷狗歌单歌曲分页未向后推进，请刷新歌单")
            page++
        }
        verifySession(session)
        playlistFileIds.keys.removeAll { it.first == id }
        playlistFileIds.putAll(fileIds)
        if (listVersion != null) playlistsById[id] = list.copy(raw = JSONObject(list.raw.toString()).put("list_ver", listVersion))
        return all.values.toList()
    }

    override suspend fun likedIds(userId: Long): Set<Long> {
        val favorites = playlists(userId).firstOrNull { it.isFavorites } ?: return emptySet()
        return playlistTracks(favorites.id).mapTo(linkedSetOf()) { it.id }
    }

    override suspend fun setLiked(trackId: Long, liked: Boolean) {
        val session = session(requireLogin = true)
        val favorites = playlists(session.userId).firstOrNull { it.isFavorites }
            ?: throw MusicApiException("酷狗账号没有返回「我喜欢的音乐」，请刷新账号歌单")
        if (liked) addTrack(favorites.id, trackId) else removeTrack(favorites.id, trackId)
    }

    override suspend fun addTrack(playlistId: Long, trackId: Long) = editLock.withLock {
        val session = session(requireLogin = true)
        val list = refreshedEditablePlaylist(playlistId, session)
        val track = trackDocument(trackId)
        val filename = first(track, "filename").ifBlank {
            listOf(first(track, "singername"), first(track, "name")).filter(String::isNotBlank).joinToString(" - ")
        }
        val resource = JSONObject().put("number", 1).put("name", filename)
            .put("hash", first(track, "hash")).put("size", number(track, "filesize", "size"))
            .put("sort", 0).put("timelen", number(track, "timelength")).put("bitrate", 0)
            .put("album_id", number(track, "album_id")).put("mixsongid", number(track, "mixsongid", "album_audio_id"))
        requestJson("$API/cloudlist.service/v6/add_song", params = writeQuery(session),
            body = JSONObject().put("userid", session.userId.toString()).put("token", session.token).put("listid", list.listId)
                .put("list_ver", number(list.raw, "list_ver")).put("type", 0).put("slow_upload", 1)
                .put("scene", "false;null").put("data", JSONArray().put(resource)), session = session)
        libraryLoadedAt = 0
    }

    override suspend fun removeTrack(playlistId: Long, trackId: Long) = editLock.withLock {
        val session = session(requireLogin = true)
        refreshedEditablePlaylist(playlistId, session)
        playlistTracks(playlistId)
        val list = editablePlaylist(playlistId, session)
        val fileId = playlistFileIds[playlistId to trackId]
            ?: throw MusicApiException("歌曲已从酷狗歌单移出，请刷新歌单")
        requestJson("$API/v4/delete_songs", body = JSONObject().put("listid", list.listId)
            .put("userid", session.userId.toString()).put("token", session.token).put("type", 0)
            .put("list_ver", number(list.raw, "list_ver")).put("data", JSONArray().put(JSONObject().put("fileid", fileId))),
            router = "cloudlist.service.kugou.com", session = session)
        playlistFileIds.remove(playlistId to trackId)
        libraryLoadedAt = 0
    }

    override suspend fun createPlaylist(name: String, isPrivate: Boolean): Playlist = editLock.withLock {
        val session = session(requireLogin = true)
        val title = checkedName(name)
        val root = requestJson("$API/cloudlist.service/v5/add_list", params = writeQuery(session),
            body = JSONObject().put("userid", session.userId.toString()).put("token", session.token).put("total_ver", 0)
                .put("name", title).put("type", 0).put("source", 1).put("is_pri", if (isPrivate) 1 else 0)
                .put("list_create_gid", "").put("from_shupinmv", 0), session = session)
        libraryLoadedAt = 0
        val data = root.optJSONObject("data") ?: root
        val created = JSONObject(data.toString()).put("name", title).put("type", 0)
        parsePlaylist(created, session, inLibrary = true)
            ?: playlists(session.userId).firstOrNull { it.name == title && !it.subscribed }
            ?: throw MusicApiException("酷狗已接收创建请求，请刷新歌单确认结果")
    }

    override suspend fun renamePlaylist(playlistId: Long, name: String) = editLock.withLock {
        val session = session(requireLogin = true)
        val list = refreshedEditablePlaylist(playlistId, session)
        if (list.playlist.isFavorites) throw MusicApiException("酷狗系统喜欢歌单无法改名")
        val raw = JSONObject(list.raw.toString())
        if (!raw.has("tags") || !raw.has("intro")) {
            if (list.globalId.isBlank()) throw MusicApiException("酷狗未返回完整歌单资料，请刷新歌单后重试")
            val detail = requestJson("$API/v3/get_list_info", body = JSONObject()
                .put("data", JSONArray().put(JSONObject().put("global_collection_id", list.globalId)))
                .put("userid", session.userId.toString()).put("token", session.token), router = "pubsongs.kugou.com", session = session)
            val info = objects(detail, "data", "info", "list").firstOrNull()
                ?: throw MusicApiException("酷狗未返回完整歌单资料，请稍后重试")
            info.keys().forEach { if (!raw.has(it)) raw.put(it, info.opt(it)) }
        }
        val tags = raw.opt("tags").let { if (it is JSONArray) (0 until it.length()).joinToString(",") { i -> it.optString(i) } else first(raw, "tags") }
        val body = JSONObject().put("total_ver", list.totalVersion).put("listid", list.listId).put("type", list.type)
            .put("sort", number(raw, "sort")).put("tags", tags)
            .put("intro", first(raw, "intro", "description")).put("name", checkedName(name))
        cloudRequest("/v1/modify_list", body, session)
        libraryLoadedAt = 0
    }

    override suspend fun deletePlaylist(playlistId: Long) = editLock.withLock {
        val session = session(requireLogin = true)
        val list = refreshedEditablePlaylist(playlistId, session)
        if (list.playlist.isFavorites) throw MusicApiException("酷狗系统喜欢歌单无法删除")
        deleteCloudPlaylist(list, session)
    }

    override suspend fun setPlaylistSubscribed(playlistId: Long, subscribed: Boolean) = editLock.withLock {
        val session = session(requireLogin = true)
        val list = playlistRef(playlistId)
        if (list.playlist.canAdd(Account(session.userId, "", ""))) throw MusicApiException("此歌单属于当前酷狗账号")
        if (!subscribed) {
            val saved = playlists(session.userId).mapNotNull { playlistsById[it.id] }.firstOrNull {
                it.type == 1 && (it.playlist.id == playlistId || (list.globalId.isNotBlank() && it.globalId == list.globalId))
            } ?: throw MusicApiException("酷狗收藏列表中已没有此歌单，请刷新")
            deleteCloudPlaylist(saved, session)
        } else {
            val creator = number(list.raw, "list_create_userid", "create_user_id", "userid", "suid")
            val original = number(list.raw, "list_create_listid", "specialid", "listid")
            if (creator <= 0 || original <= 0) throw MusicApiException("酷狗歌单缺少收藏来源信息，请重新打开歌单")
            requestJson("$API/cloudlist.service/v5/add_list", body = JSONObject().put("userid", session.userId.toString())
                .put("token", session.token).put("total_ver", 0).put("name", list.playlist.name).put("type", 1)
                .put("source", 1).put("is_pri", 0).put("list_create_userid", creator).put("list_create_listid", original)
                .put("list_create_gid", list.globalId).put("from_shupinmv", 0), session = session)
            libraryLoadedAt = 0
        }
    }

    private suspend fun deleteCloudPlaylist(list: KugouPlaylistRef, session: KugouSession) {
        val body = JSONObject().put("listid", list.listId).put("total_ver", list.totalVersion).put("type", list.type)
        cloudRequest("/v2/delete_list", body, session, encodeBase64 = true)
        libraryLoadedAt = 0
        playlistsById.remove(list.playlist.id)
    }

    override suspend fun listeningRecords(userId: Long, ranking: Boolean): List<ListeningRecord> {
        val session = session(requireLogin = true)
        if (session.userId != userId) throw CancellationException("酷狗账号已切换")
        val result = linkedMapOf<Long, ListeningRecord>()
        var cursor = ""
        val seen = mutableSetOf<String>()
        do {
            val root = if (ranking) {
                val now = System.currentTimeMillis() / 1000
                requestJson("https://listenservice.kugou.com/v2/get_list", params = mapOf("clienttime" to now.toString(), "plat" to "0"),
                    body = JSONObject().put("t_userid", session.userId.toString()).put("userid", session.userId.toString())
                        .put("list_type", 1).put("area_code", 1).put("cover", 2)
                        .put("p", KugouProtocol.rsa(JSONObject().put("clienttime", now).put("token", session.token))), session = session)
            } else {
                val body = JSONObject().put("token", session.token).put("userid", session.userId.toString())
                    .put("source_classify", "app").put("to_subdivide_sr", 1)
                if (cursor.isNotBlank()) body.put("bp", cursor)
                requestJson("$API/playhistory/v1/get_songs", body = body, session = session)
            }
            objects(root, "songs", "song_list", "songlist", "info", "lists", "list", "data").forEach { raw ->
                parseTrack(raw)?.let { track ->
                    val count = number(raw, "pc", "listen_count", "play_count", "playcount", "count").toInt().takeIf { it > 0 }
                    result.remove(track.id)
                    result[track.id] = ListeningRecord(track, if (ranking) count else null)
                }
            }
            val data = root.optJSONObject("data") ?: root
            val next = first(data, "bp", "next_bp")
            val hasMore = data.optBoolean("has_more", data.optInt("has_more") == 1)
            cursor = if (!ranking && (hasMore || !data.has("has_more")) && next.isNotBlank()) next else ""
            if (cursor.isNotBlank() && !seen.add(cursor)) throw MusicApiException("酷狗播放历史分页未向后推进，请重新同步")
        } while (cursor.isNotBlank())
        return if (ranking) result.values.toList() else result.values.toList().asReversed()
    }

    override suspend fun reportPlayed(trackId: Long) {
        val session = session(requireLogin = true)
        val track = trackDocument(trackId)
        val mixSongId = number(track, "album_audio_id", "mixsongid", "MixSongID", "audio_id")
        if (mixSongId <= 0) return

        val now = System.currentTimeMillis() / 1000
        val historyItem = JSONObject()
            .put("mxid", mixSongId)
            .put("ot", now)
            .put("pc", 1)
            .put("op", 1)
        val body = JSONObject()
            .put("userid", session.userId)
            .put("token", session.token)
            .put("songs", JSONArray().put(historyItem))
        requestJson("$API/playhistory/v1/upload_songs", params = mapOf("plat" to "3"), body = body, session = session)
    }

    override suspend fun suggestions(query: String): SearchSuggestions = coroutineScope {
        if (query.isBlank()) return@coroutineScope SearchSuggestions(emptyList(), emptyList())
        val songs = async {
            try { search(query, 0).take(6) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { emptyList() }
        }
        val terms = try {
            val root = requestJson("$API/v2/getSearchTip", params = mapOf("keyword" to query, "MusicTipCount" to "10",
                "AlbumTipCount" to "5", "CorrectTipCount" to "5", "MVTipCount" to "0", "radiotip" to "0"), router = "searchtip.kugou.com")
            objects(root, "RecordDatas", "word", "tips", "data", "list").map {
                text(first(it, "HintInfo", "hintinfo", "name", "word", "keyword", "title"))
            }.filter(String::isNotBlank).distinct()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { emptyList() }
        SearchSuggestions(terms, songs.await())
    }

    override suspend fun search(query: String, offset: Int): List<Track> {
        val root = searchRequest(query, "song", offset, 30)
        return objects(root, "info", "songs", "lists", "list", "data").mapNotNull(::parseTrack).distinctBy { it.id }
    }

    override suspend fun searchArtists(query: String, offset: Int): List<MusicArtist> =
        objects(searchRequest(query, "author", offset, 30), "info", "authors", "lists", "list", "data").mapNotNull(::parseArtist).distinctBy { it.id }

    override suspend fun searchAlbums(query: String, offset: Int): List<MusicAlbum> =
        objects(searchRequest(query, "album", offset, 20), "info", "albums", "lists", "list", "data").mapNotNull(::parseAlbum).distinctBy { it.id }

    private suspend fun searchRequest(query: String, type: String, offset: Int, size: Int): JSONObject {
        val params = linkedMapOf("keyword" to query.trim(), "page" to (offset.coerceAtLeast(0) / size + 1).toString(),
            "pagesize" to size.toString(), "platform" to "AndroidFilter", "iscorrection" to "1")
        if (type == "song") params.putAll(mapOf("privilegefilter" to "0", "area_code" to "1", "dopicfull" to "1"))
        if (type == "album") params["category"] = "1"
        val version = if (type == "song") "v2" else "v1"
        return requestJson("$API/$version/search/$type", params = params, router = "complexsearch.kugou.com")
    }

    override suspend fun artistDetails(artist: MusicArtist): CatalogDetails {
        val authorId = validKugouId(artist.sourceId)
            ?: throw MusicApiException("酷狗歌手编号无效，请重新打开歌手信息")
        val resolvedArtist = artist.copy(sourceId = authorId)
        val profile = loadArtistProfile(resolvedArtist)
        val all = pagedTracks { page -> requestJson("$API/openapi/kmr/v2/audio_group/author", params = mapOf(
            "author_id" to authorId, "area_code" to "all", "sort" to "1", "page" to page.toString(),
            "pagesize" to "100", "replace_api_version" to "1", "mvdata_need" to "1", "show_audio_honor" to "1",
            "show_audio_tag" to "1", "replace_need" to "1"), headers = mapOf("kg-tid" to "36")) }

        val albums = mutableListOf<MusicAlbum>()
        try {
            val albumRoot = requestJson(
                "$API/kmr/v1/author/albums",
                body = JSONObject()
                    .put("author_id", authorId)
                    .put("pagesize", 30)
                    .put("page", 1)
                    .put("sort", 1)
                    .put("category", 1)
                    .put("area_code", "all"),
                router = "openapi.kugou.com",
                headers = mapOf("kg-tid" to "36"),
            )
            objects(albumRoot, "albums", "info", "lists", "list", "data").forEach { raw ->
                val album = raw.optJSONObject("album_info") ?: raw
                parseAlbum(album)?.let { parsed ->
                    albums += parsed.copy(artist = artistNames(album).ifBlank { resolvedArtist.name })
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { /* Albums are optional for the artist page. */ }

        val introValue = profile.opt("long_intro")
            ?: profile.opt("intro")
            ?: profile.opt("profile")
            ?: profile.opt("singer_intro")
        val intro = when (introValue) {
            is JSONArray -> buildList {
                for (index in 0 until introValue.length()) {
                    when (val item = introValue.opt(index)) {
                        is JSONObject -> text(first(item, "content", "text", "intro")).takeIf(String::isNotBlank)?.let(::add)
                        is String -> text(item).takeIf(String::isNotBlank)?.let(::add)
                    }
                }
            }.joinToString("\n\n")
            is JSONObject -> text(first(introValue, "content", "text", "intro", "description"))
            is String -> text(introValue)
            else -> ""
        }.ifBlank { text(first(profile, "intro", "long_intro", "description")) }

        val infoRows = buildList {
            number(profile, "songcount", "song_count", "audio_count", "AudioCount", "song_num")
                .takeIf { it > 0 }?.let { add("歌曲" to "%,d 首".format(it)) }
            number(profile, "albumcount", "album_count", "AlbumCount", "album_num")
                .takeIf { it > 0 }?.let { add("专辑" to "%,d 张".format(it)) }
            number(profile, "mvcount", "mv_count", "VideoCount", "mv_num")
                .takeIf { it > 0 }?.let { add("MV" to "%,d 部".format(it)) }
            number(profile, "fanscount", "fans_count", "FansNum", "fansnums", "fans_num")
                .takeIf { it > 0 }?.let { add("粉丝" to "%,d".format(it)) }
            first(profile, "birthday").takeIf(String::isNotBlank)?.let { add("生日" to it) }
        }

        return CatalogDetails(
            title = artistNames(profile).ifBlank { resolvedArtist.name },
            imageUrl = image(profile, "sizable_avatar", "avatar", "imgurl", "pic", "headurl", "image_url").ifBlank { resolvedArtist.imageUrl },
            tracks = all,
            subtitle = "${resolvedArtist.platform.displayName} · 歌手",
            description = intro,
            albums = albums.distinctBy { it.id },
            infoRows = infoRows,
        )
    }

    override suspend fun albumDetails(album: MusicAlbum): CatalogDetails {
        val albumId = validKugouId(album.sourceId)
            ?: throw MusicApiException("酷狗专辑编号无效，请从歌曲信息中重新打开专辑")
        val detail = requestJson("$API/kmr/v2/albums", body = JSONObject()
            .put("data", JSONArray().put(JSONObject().put("album_id", albumId))).put("is_buy", 0)
            .put("fields", "album_id,album_name,publish_date,sizable_cover,intro,language,is_publish,heat,type,quality,authors,exclusive,author_name,trans_param"),
            router = "openapi.kugou.com", headers = mapOf("kg-tid" to "255"))
        val profile = profileObject(detail)
        val tracks = pagedTracks(pageSize = 30) { page -> requestJson("$API/v1/album_audio/lite", body = JSONObject()
            .put("album_id", albumId).put("is_buy", "").put("page", page).put("pagesize", 30),
            router = "openapi.kugou.com", headers = mapOf("kg-tid" to "255")) }
        val albumArtist = artistNames(profile).ifBlank { album.artist }
        val publishDate = first(profile, "publish_date", "publishDate", "publishtime", "publish_time")
        val infoRows = buildList {
            if (albumArtist.isNotBlank()) add("歌手" to albumArtist)
            if (tracks.isNotEmpty()) add("歌曲" to "${tracks.size} 首")
            if (publishDate.isNotBlank()) add("发行时间" to publishDate)
        }
        return CatalogDetails(text(first(profile, "album_name", "AlbumName", "albumname", "name")).ifBlank { album.name },
            image(profile, "sizable_cover", "album_sizable_cover", "cover", "imgurl", "img", "pic").ifBlank { album.coverUrl }, tracks,
            subtitle = albumArtist,
            description = text(first(profile, "intro", "description")),
            infoRows = infoRows)
    }

    private suspend fun loadArtistProfile(artist: MusicArtist): JSONObject {
        val mobileProfile = try {
            val root = requestJson("$API/mobiles/api/v3/singer/info", params = mapOf(
                "singerid" to artist.sourceId,
                "version" to "1",
                "srcappid" to "2919",
                "clienttime" to System.currentTimeMillis().toString(),
                "with_listener_index" to "1",
                "with_long_intro" to "1",
                "with_res_tag" to "0",
            ), web = true, includeSession = false)
            profileObject(root)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        if (mobileProfile != null && mobileProfile.length() > 0) return mobileProfile

        val legacy = try {
            requestJson("$API/kmr/v3/author", body = JSONObject().put("author_id", artist.sourceId),
                router = "openapi.kugou.com", headers = mapOf("kg-tid" to "36"))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        return legacy?.let(::profileObject) ?: JSONObject()
    }

    private fun profileObject(root: JSONObject): JSONObject {
        var profile = root.optJSONObject("data")
            ?: root.optJSONArray("data")?.optJSONObject(0)
            ?: root
        repeat(4) {
            val nested = listOf("info", "author", "singer", "singer_info", "singerinfo", "list")
                .firstNotNullOfOrNull { key ->
                    profile.optJSONObject(key) ?: profile.optJSONArray(key)?.optJSONObject(0)
                } ?: return profile
            profile = nested
        }
        return profile
    }

    private fun artistObjects(raw: JSONObject): List<JSONObject> {
        val rows = mutableListOf<JSONObject>()
        val objectKeys = listOf(
            "authors", "Authors", "author_list", "authorList", "singers", "Singers", "singer_list", "singerList",
            "artists", "Artists", "artist_list", "artistList", "SingerInfo", "singerinfo",
        )
        rows += objects(raw, *objectKeys.toTypedArray())
        for (key in listOf("author", "singer", "artist", "author_info", "singer_info", "artist_info")) {
            val nested = raw.optJSONObject(key) ?: continue
            if (first(nested, "author_name", "AuthorName", "artist_name", "ArtistName", "singername", "SingerName", "name").isNotBlank()) {
                rows += nested
            } else {
                rows += objects(nested, "authors", "author_list", "singers", "singer_list", "list", "items")
            }
        }
        return rows.distinctBy(JSONObject::toString)
    }

    private fun artistNames(raw: JSONObject?): String {
        if (raw == null) return ""
        val names = artistObjects(raw).map { author ->
            text(first(author, "author_name", "AuthorName", "artist_name", "ArtistName", "singername", "singer_name", "SingerName", "name"))
        }.filter(String::isNotBlank).distinct()
        return names.joinToString(" / ").ifBlank {
            text(first(raw, "author_name", "AuthorName", "artist_name", "ArtistName", "singername", "singer_name", "SingerName",
                "artists", "artist", "singer", "author"))
        }
    }

    private suspend fun pagedTracks(pageSize: Int = 100, load: suspend (Int) -> JSONObject): List<Track> {
        val all = linkedMapOf<Long, Track>()
        var page = 1
        while (true) {
            val root = load(page)
            val rows = objects(root, "audios", "songs", "info", "lists", "list", "data")
            val before = all.size
            rows.mapNotNull(::parseTrack).forEach { all[it.id] = it }
            if (rows.size < pageSize) return all.values.toList()
            if (all.size == before) throw MusicApiException("酷狗歌曲分页未向后推进，请重新加载")
            page++
        }
    }

    override suspend fun resolveArtwork(track: Track): Track {
        val raw = tracks[track.id] ?: JSONObject().put("hash", track.sourceId).put("name", track.title)
            .put("singername", track.artists).put("album_id", track.albumId).put("timelength", track.durationMs)
        tracks.putIfAbsent(track.id, raw)
        val root = requestJson("https://expendablekmr.kugou.com/v2/author_image/audio", params = mapOf(
            "appid" to KugouProtocol.APP_ID, "clientver" to KugouProtocol.CLIENT_VERSION, "count" to "1",
            "data" to JSONArray().put(JSONObject().put("audio_id", number(raw, "audio_id"))
                .put("hash", first(raw, "hash")).put("album_audio_id", number(raw, "album_audio_id"))
                .put("filename", "${track.artists} - ${track.title}")).toString(),
            "isCdn" to "1", "publish_time" to "1", "show_authors" to "1"), clearDefaults = true, includeSession = false)
        val item = objects(root, "data", "info", "list").firstOrNull() ?: return track
        val enriched = JSONObject(raw.toString())
        fillMissing(enriched, item)
        val existingAlbum = enriched.optJSONObject("album_info") ?: enriched.optJSONObject("albuminfo")
        val resolvedAlbum = item.optJSONObject("album_info") ?: item.optJSONObject("albuminfo")
        if (resolvedAlbum != null) {
            if (existingAlbum == null) enriched.put("album_info", JSONObject(resolvedAlbum.toString()))
            else fillMissing(existingAlbum, resolvedAlbum)
        }
        val parsed = parseTrack(enriched) ?: track
        val cover = parsed.coverUrl.ifBlank {
            image(item, "sizable_cover", "album_sizable_cover", "imgurl", "cover", "pic", "image")
                .ifBlank { image(resolvedAlbum, "sizable_cover", "cover", "imgurl", "pic", "image") }
        }
        return parsed.copy(
            title = parsed.title.ifBlank { track.title },
            artists = parsed.artists.ifBlank { track.artists },
            album = parsed.album.ifBlank { track.album },
            coverUrl = cover.ifBlank { track.coverUrl },
        )
    }

    override suspend fun supportedQualities(id: Long): List<Quality> {
        qualityResources[id]?.let { return it.keys.sortedBy(Quality::rank) }
        val session = session()
        val track = trackDocument(id)
        val hash = first(track, "hash").lowercase()
        val resource = JSONObject().put("type", "audio").put("page_id", 0)
            .put("hash", hash).put("album_id", number(track, "album_id"))
        val root = requestJson("$API/v2/get_res_privilege/lite", body = JSONObject().put("appid", 1005).put("area_code", 1)
            .put("behavior", "play").put("clientver", 20489).put("need_hash_offset", 1).put("relate", 1)
            .put("support_verify", 1).put("resource", JSONArray().put(resource)).put("qualities", JSONArray(
                listOf("128", "320", "flac", "high", "viper_atmos", "viper_tape", "viper_clear", "super", "multitrack"))),
            checkStatus = false,
            router = "media.store.kugou.com", session = session)
        val resources = root.optJSONArray("data")?.let { data ->
            (0 until data.length()).mapNotNull { data.optJSONObject(it) }
        }.orEmpty().ifEmpty {
            objects(root, "data", "info", "list")
        }
        val document = resources.firstOrNull { first(it, "hash").equals(hash, ignoreCase = true) }
            ?: resources.singleOrNull() ?: return emptyList()
        val albumId = validKugouId(first(document, "album_id"), first(track, "album_id")) ?: "0"
        val albumAudioId = validKugouId(first(document, "album_audio_id", "mixsongid"),
            first(track, "album_audio_id", "mixsongid")) ?: "0"
        val trans = document.optJSONObject("trans_param")
        // Every quality record can contain its own empty relate_goods array.
        // Read the direct records so that those empty arrays cannot hide them.
        val variants = buildList {
            add(document)
            val goods = document.optJSONArray("relate_goods")
            if (goods != null) for (index in 0 until goods.length()) {
                goods.optJSONObject(index)?.let(::add)
            }
        }
        val entries = variants.mapNotNull { variant ->
            val quality = qualityFromGood(variant) ?: return@mapNotNull null
            val variantHash = first(variant, "hash", "Hash", "filehash").takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            // need_ogg=1 uses the OGG resource for 128/320 when supplied.
            // Viper resources can have level=0 and still carry a valid hash.
            val playbackHash = when (quality) {
                Quality.STANDARD -> first(trans, "ogg_128_hash")
                Quality.HIGH -> first(trans, "ogg_320_hash")
                else -> ""
            }.ifBlank { variantHash }.lowercase()
            quality to KugouQualityResource(playbackHash,
                validKugouId(first(variant, "album_id"), albumId) ?: "0",
                validKugouId(first(variant, "album_audio_id", "mixsongid"), albumAudioId) ?: "0")
        }.distinctBy { it.first }
        if (entries.isNotEmpty()) synchronized(this) {
            verifySession(session)
            qualityResources[id] = entries.toMap()
        }
        return entries.map { it.first }.sortedBy(Quality::rank)
    }

    override suspend fun restoreTrack(track: Track) {
        if (tracks.containsKey(track.id)) return
        if (track.sourceId.isNotBlank()) {
            tracks[track.id] = JSONObject().put("hash", track.sourceId).put("name", track.title)
                .put("singername", track.artists).put("album_id", track.albumId).put("timelength", track.durationMs)
                .put("album_audio_id", track.sourceAudioId)
            return
        }
        search("${track.title} ${track.artists}", 0)
        if (!tracks.containsKey(track.id)) throw MusicApiException("此条旧播放记录缺少酷狗歌曲标识，请在搜索结果中重新选择歌曲")
    }

    override suspend fun stream(id: Long, quality: Quality): Stream {
        val session = playbackSession()
        val track = trackDocument(id)
        val hash = first(track, "hash_original", "hash").lowercase()
        if (hash.isBlank()) throw MusicApiException("酷狗歌曲缺少播放标识，请重新搜索")
        try {
            supportedQualities(id)
        } catch (error: CancellationException) {
            throw error
        } catch (error: MusicApiException) {
            if (error.code == 401 || error.code == 429) throw error
        } catch (_: IOException) {
            // Metadata failure must still allow the normal tracker request.
        }
        verifySession(session)
        val known = qualityResources[id].orEmpty()
        val originalResource = KugouQualityResource(hash, number(track, "album_id").toString(),
            number(track, "album_audio_id", "mixsongid").toString())
        val userAuthorization: String
        if (session.token.isNotBlank()) {
            val verify = requestJson("$API/v1/user_verify", params = mapOf("module_id" to "51"),
                router = "trackercdngz.kugou.com", session = session)
            userAuthorization = first(verify.optJSONObject("data"), "auth")
            if (userAuthorization.isBlank()) throw MusicApiException("酷狗未返回播放授权，请重新登录", 401)
        } else userAuthorization = ""
        val options = QUALITY_CODES.keys.filter { candidate -> candidate.rank <= quality.rank && (known.isEmpty() || candidate in known) }
            .sortedByDescending { it.rank }.ifEmpty { listOf(Quality.STANDARD) }
        var lastError: MusicApiException? = null
        var qualityFailure: String? = null
        for (candidate in options) {
            try {
                val resource = known[candidate] ?: originalResource
                // The song authorization is bound to the selected quality's
                // hash and album_audio_id, including each fallback candidate.
                var authorization = ""
                var openTime = "0"
                if (userAuthorization.isNotBlank()) {
                    val authorized = requestJson("$API/v1/authorization", params = mapOf("authorization" to userAuthorization,
                        "module_id" to "51", "album_audio_id" to resource.albumAudioId, "clientver" to "11561", "hash" to resource.hash),
                        router = "trackercdngz.kugou.com", session = session)
                    authorization = first(authorized.optJSONObject("data"), "auth")
                    openTime = first(authorized.optJSONObject("data"), "open_time").ifBlank { "0" }
                    if (authorization.isBlank() && openTime == "0") {
                        throw MusicApiException("酷狗未授权${candidate.labelFor(MusicPlatform.KUGOU)}，请检查此歌曲的账号权益")
                    }
                }
                val params = linkedMapOf("album_id" to resource.albumId, "area_code" to "1", "module" to "",
                    "hash" to resource.hash, "ssa_flag" to "is_fromtrack", "version" to "11430",
                    "page_id" to if (session.concept) "967177915" else "151369488",
                    "quality" to QUALITY_CODES.getValue(candidate), "album_audio_id" to resource.albumAudioId,
                    "behavior" to "play", "pid" to if (session.concept) "411" else "2",
                    "cmd" to "26", "clientver" to "11561", "pidversion" to "3001", "cdnBackup" to "1",
                    "ppage_id" to if (session.concept) "356753938,823673182,967485191" else "463467626,350369493,788954147",
                    "key" to KugouProtocol.streamKey(resource.hash, session.mid, session.userId.toString(), session.concept))
                val signedIn = authorization.isNotBlank() || openTime != "0"
                if (signedIn) params.putAll(mapOf("need_m" to "0", "need_ogg" to "1", "ptype" to "0", "mtype" to "0",
                    "module_id" to "51", "auth" to authorization, "open_time" to openTime))
                else params["IsFreePart"] = "1"
                val root = requestJson(if (signedIn) "$API/tracker/v5/url" else "$API/v5/url", params = params,
                    router = if (signedIn) "" else "trackercdn.kugou.com", session = session)
                val data = root.optJSONObject("data") ?: root
                val url = playableUrl(data)
                if (url.isBlank()) throw MusicApiException("酷狗未返回${candidate.labelFor(MusicPlatform.KUGOU)}资源，请检查歌曲版权和账号权益")
                val actual = qualityFromCode(first(data, "quality", "quality_type")) ?: candidate
                val trial = data.optJSONObject("free_part_info")
                val trialStart = number(trial, "start_time", "start").takeIf { it > 0 }?.times(1000) ?: 0L
                val trialEnd = number(trial, "end_time", "end").takeIf { it > 0 }?.times(1000)
                val trialDuration = trialEnd?.minus(trialStart)?.takeIf { it > 0 }
                val fallbackReason = if (actual.rank < quality.rank) {
                    qualityFailure ?: "酷狗当前未返回${quality.labelFor(MusicPlatform.KUGOU)}资源"
                } else null
                return Stream(url, actual.labelFor(MusicPlatform.KUGOU) + if (trialDuration != null) " · 试听" else "",
                    actual, trialDuration, trialStart, fallbackReason)
            } catch (error: MusicApiException) {
                if (error.code == 401 || error.code == 429 || error.code in 500..599) throw error
                if (qualityFailure == null) qualityFailure = error.message
                lastError = error
            }
        }
        throw lastError ?: MusicApiException("酷狗没有返回当前账号可播放的音质")
    }

    private fun playableUrl(data: JSONObject): String {
        for (key in listOf("url", "backupUrl", "backup_url", "play_url", "playurl")) {
            val value = data.opt(key)
            val urls = if (value is JSONArray) (0 until value.length()).map { value.optString(it) } else listOf(value as? String ?: "")
            // KuGou audio CDNs can serve signed HTTP URLs without a matching
            // HTTPS endpoint. Preserve the transport chosen by the tracker.
            urls.map { if (it.startsWith("//")) "https:$it" else it }
                .firstOrNull { it.startsWith("https://") || it.startsWith("http://") }?.let { return it }
        }
        return ""
    }

    override suspend fun lyrics(id: Long): List<LyricLine> {
        val track = trackDocument(id)
        val title = first(track, "name", "filename")
        val keyword = listOf(title, first(track, "singername")).filter(String::isNotBlank).joinToString(" ")
        val duration = number(track, "timelength").takeIf { it > 0 }?.toString() ?: "-1"
        val albumAudioId = number(track, "album_audio_id").takeIf { it > 0 }?.toString()
        val hash = first(track, "hash_original", "hash")
        val hashVariants = listOf(hash, hash.uppercase(), hash.lowercase())
            .filter(String::isNotBlank)
            .distinct()

        val artist = first(track, "singername")
        val searchFailures = mutableListOf<String>()
        val downloadFailures = mutableListOf<String>()
        val indexedParams = linkedMapOf(
            "album_audio_id" to "0",
            "appid" to KugouProtocol.APP_ID,
            "clientver" to KugouProtocol.CLIENT_VERSION,
            "duration" to "0",
            "hash" to hashVariants.firstOrNull().orEmpty(),
            "keyword" to "",
            "lrctxt" to "1",
            "man" to "no",
        )
        var foundCandidate = false
        for (hashVariant in hashVariants) {
            val hashParams = indexedParams + ("hash" to hashVariant)
            val indexedCandidates = searchLyricCandidates("https://lyrics.kugou.com/v1/search", hashParams, searchFailures)
            foundCandidate = foundCandidate || indexedCandidates.isNotEmpty()
            downloadLyrics(indexedCandidates, title, artist, downloadFailures)?.let { return it }
        }

        val legacyParams = linkedMapOf(
            "ver" to "1",
            "man" to "yes",
            "client" to "mobi",
            "keyword" to keyword,
            "duration" to duration,
            "lrctxt" to "1",
        )
        albumAudioId?.let { legacyParams["album_audio_id"] = it }
        val durationVariants = listOf(duration, "-1").distinct()
        for (hashVariant in hashVariants) {
            for (durationVariant in durationVariants) {
                val hashParams = legacyParams + mapOf("hash" to hashVariant, "duration" to durationVariant)
                val legacyCandidates = searchLyricCandidates("https://krcs.kugou.com/search", hashParams, searchFailures)
                foundCandidate = foundCandidate || legacyCandidates.isNotEmpty()
                downloadLyrics(legacyCandidates, title, artist, downloadFailures)?.let { return it }
            }
        }

        for (durationVariant in durationVariants) {
            val keywordParams = legacyParams + ("duration" to durationVariant)
            val keywordCandidates = searchLyricCandidates("https://krcs.kugou.com/search", keywordParams, searchFailures)
            foundCandidate = foundCandidate || keywordCandidates.isNotEmpty()
            downloadLyrics(keywordCandidates, title, artist, downloadFailures)?.let { return it }
        }

        downloadLyricsFromIndexedHashes(keyword, title, artist, searchFailures, downloadFailures)?.let { return it }

        val keywordParams = indexedParams.toMutableMap().apply {
            this["hash"] = ""
            this["keyword"] = keyword
        }
        val keywordIndexedCandidates = searchLyricCandidates("https://lyrics.kugou.com/v1/search", keywordParams, searchFailures)
        foundCandidate = foundCandidate || keywordIndexedCandidates.isNotEmpty()
        downloadLyrics(keywordIndexedCandidates, title, artist, downloadFailures)?.let { return it }
        if (foundCandidate) {
            val detail = downloadFailures.firstOrNull()
            throw MusicApiException(detail?.let { "酷狗歌词下载失败，$it" } ?: "酷狗找到了歌词候选，但歌词内容无法下载或解析")
        }
        val searchFailure = searchFailures.firstOrNull()
        throw MusicApiException(searchFailure?.let { "酷狗歌词搜索请求失败，$it" } ?: "酷狗歌词搜索没有返回候选，请检查网络后重试")
    }

    private suspend fun downloadLyricsFromIndexedHashes(
        keyword: String,
        title: String,
        artist: String,
        searchFailures: MutableList<String>,
        downloadFailures: MutableList<String>,
    ): List<LyricLine>? {
        val root = try {
            requestJson("https://mobileservice.kugou.com/api/v3/lyric/search", params = mapOf(
                "version" to "9108",
                "highlight" to "1",
                "keyword" to keyword,
                "plat" to "0",
                "pagesize" to "20",
                "area_code" to "1",
                "page" to "1",
                "with_res_tag" to "1",
            ), clearDefaults = true, includeSession = false, checkStatus = false, sign = false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            searchFailures.add(error.message ?: "移动端歌词索引搜索失败")
            return null
        }

        val rows = objects(root, "info", "data", "list")
            .sortedWith(compareByDescending<JSONObject> {
                first(it, "filename", "FileName").contains(title, ignoreCase = true)
            }.thenByDescending {
                first(it, "singername", "SingerName").equals(artist, ignoreCase = true)
            })
        for (row in rows.take(12)) {
            val hashes = listOf(
                first(row, "hash", "FileHash", "filehash", "audio_hash"),
                first(row, "320hash", "HQFileHash", "HQHash", "hash_320"),
                first(row, "sqhash", "SQHash", "SQFileHash", "ResFileHash"),
            ).filter(String::isNotBlank).distinct()
            val durationValue = number(row, "duration", "timelength", "timelen", "Duration")
            val duration = when {
                durationValue <= 0 -> "-1"
                durationValue < 10_000 -> (durationValue * 1000).toString()
                else -> durationValue.toString()
            }
            val rowKeyword = first(row, "filename", "FileName").ifBlank { keyword }
            for (hash in hashes) {
                val params = linkedMapOf(
                    "ver" to "1",
                    "man" to "yes",
                    "client" to "mobi",
                    "keyword" to rowKeyword,
                    "duration" to duration,
                    "hash" to hash,
                    "lrctxt" to "1",
                )
                val candidates = searchLyricCandidates("https://krcs.kugou.com/search", params, searchFailures)
                downloadLyrics(candidates, title, artist, downloadFailures)?.let { return it }
            }
        }
        return null
    }

    private suspend fun searchLyricCandidates(
        url: String,
        params: Map<String, String>,
        failures: MutableList<String>,
        clearDefaults: Boolean = true,
    ): List<JSONObject> = try {
        val deviceSession = session()
        val clientTime = (System.currentTimeMillis() / 1000).toString()
        val root = requestJson(url, params = params, clearDefaults = clearDefaults,
            headers = mapOf("dfid" to deviceSession.dfid, "mid" to deviceSession.mid, "clienttime" to clientTime),
            includeSession = false, checkStatus = false, session = deviceSession)
        objects(root, "candidates", "data", "info")
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        failures.add(error.message ?: "歌词搜索请求失败")
        emptyList()
    }

    private suspend fun downloadLyrics(
        candidates: List<JSONObject>,
        title: String,
        artist: String,
        failures: MutableList<String>,
    ): List<LyricLine>? {
        val ordered = candidates.asSequence()
            .filter { first(it, "id").isNotBlank() && first(it, "accesskey").isNotBlank() }
            .distinctBy { "${first(it, "id")}:${first(it, "accesskey")}" }
            .sortedWith(compareByDescending<JSONObject> { first(it, "song", "name").equals(title, ignoreCase = true) }
                .thenByDescending { first(it, "singer", "singername").equals(artist, ignoreCase = true) }
                .thenByDescending { it.optInt("krctype") == 1 })
            .toList()
        if (candidates.isNotEmpty() && ordered.isEmpty()) {
            failures.add("候选缺少歌词下载凭证")
            return null
        }
        var lastFailure: String? = null
        for (candidate in ordered.take(6)) {
            val downloads = listOf(
                Triple("https://lyrics.kugou.com/download", "android", "krc"),
                Triple("https://lyrics.kugou.com/download", "android", "lrc"),
                Triple("https://lyrics.kugou.com/download", "pc", "lrc"),
                Triple("https://krcs.kugou.com/download", "pc", "lrc"),
                Triple("https://krcs.kugou.com/download", "pc", "krc"),
            )
            for ((endpoint, client, format) in downloads) {
                try {
                    val root = requestJson(endpoint, params = mapOf(
                        "ver" to "1",
                        "client" to client,
                        "id" to first(candidate, "id"),
                        "accesskey" to first(candidate, "accesskey"),
                        "fmt" to format,
                        "charset" to "utf8",
                    ), includeSession = false, checkStatus = false)
                    val content = first(root, "content")
                    val decodeAsKrc = format == "krc" && root.optInt("contenttype", -1) == 0
                    val decoded = decodeLyricContent(content, first(root, "decodeContent"), decodeAsKrc)
                    val lines = parseDownloadedLyrics(decoded)
                    if (lines.isNotEmpty()) return lines
                    lastFailure = if (content.isBlank() && decoded.isBlank()) "下载响应没有歌词内容" else "下载响应中的歌词无法解析"
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    lastFailure = error.message ?: "歌词下载请求失败"
                    // Try the other available lyric formats and candidates.
                }
            }
        }
        lastFailure?.let(failures::add)
        return null
    }

    private suspend fun decodeLyricContent(content: String, decodedContent: String, decodeAsKrc: Boolean): String {
        if (content.isBlank()) return decodedContent
        val decoded = try {
            withContext(Dispatchers.Default) {
                val bytes = Base64.decode(content, Base64.DEFAULT)
                val hasKrcHeader = bytes.size >= 4 && bytes.copyOfRange(0, 4)
                    .contentEquals(byteArrayOf(107, 114, 99, 49))
                if (hasKrcHeader || decodeAsKrc) {
                    decodeKrc(bytes)
                } else {
                    bytes.toString(Charsets.UTF_8)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            ""
        }
        return decoded.ifBlank { decodedContent }
    }

    private fun parseDownloadedLyrics(content: String): List<LyricLine> {
        if (content.isBlank()) return emptyList()
        val krcLines = parseKrc(content)
        return krcLines.ifEmpty { NeteaseRepository.parseLrc(content) }
    }

    private suspend fun cloudRequest(path: String, body: JSONObject, session: KugouSession, encodeBase64: Boolean = false): JSONObject {
        val aes = KugouProtocol.randomString(6)
        val digest = KugouProtocol.md5(aes)
        val key = digest.take(16)
        val iv = digest.takeLast(16)
        val now = System.currentTimeMillis() / 1000
        val params = linkedMapOf("appid" to "1005", "clientver" to "20489", "mid" to session.mid,
            "clienttime" to now.toString(), "key" to KugouProtocol.parameterKey(now), "dfid" to session.dfid,
            "p" to KugouProtocol.rsa(JSONObject().put("aes", aes).put("uid", session.userId.toString()).put("token", session.token), padded = true))
        val encrypted = KugouProtocol.aes(body.toString().toByteArray(Charsets.UTF_8), key, iv)
        val payload = if (encodeBase64) {
            val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            params.putAll(mapOf("uuid" to "-", "userid" to session.userId.toString(), "token" to session.token,
                "last_area" to "gztx", "last_time" to now.toString()))
            params["signature"] = KugouProtocol.signature(params, encoded)
            encoded.toByteArray(Charsets.UTF_8)
        } else encrypted
        val url = "$API$path".toHttpUrlOrNull()!!.newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val request = requestBuilder(url.toString(), params).header("x-router", "cloudlist.service.kugou.com")
            .post(payload.toRequestBody("application/json;charset=utf-8".toMediaType())).build()
        val raw = execute(request, session)
        val plain = if (raw.toString(Charsets.UTF_8).trimStart().startsWith("{")) raw else KugouProtocol.aes(raw, key, iv, decrypt = true)
        return parseResponse(plain).also(::validate)
    }

    private suspend fun requestJson(
        url: String,
        params: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
        router: String = "",
        headers: Map<String, String> = emptyMap(),
        web: Boolean = false,
        clearDefaults: Boolean = false,
        includeSession: Boolean = true,
        post: Boolean = body != null,
        checkStatus: Boolean = true,
        sign: Boolean = true,
        session: KugouSession = session(),
    ): JSONObject = withContext(Dispatchers.IO) {
        val all = linkedMapOf<String, String>()
        if (!clearDefaults) {
            all.putAll(mapOf("dfid" to session.dfid, "mid" to session.mid, "uuid" to "-",
                "appid" to if (session.concept) KugouProtocol.CONCEPT_APP_ID else KugouProtocol.APP_ID,
                "clientver" to if (session.concept) KugouProtocol.CONCEPT_CLIENT_VERSION else KugouProtocol.CLIENT_VERSION,
                "clienttime" to (System.currentTimeMillis() / 1000).toString()))
            if (includeSession && session.token.isNotBlank()) all.putAll(mapOf("token" to session.token, "userid" to session.userId.toString()))
        }
        all.putAll(params)
        val data = body?.toString().orEmpty()
        if (sign && !all.containsKey("signature")) all["signature"] = KugouProtocol.signature(all, data, web, session.concept)
        val target = url.toHttpUrlOrNull()?.newBuilder() ?: throw MusicApiException("酷狗请求地址无效")
        all.forEach { (key, value) -> target.setQueryParameter(key, value) }
        val request = requestBuilder(target.build().toString(), all).apply {
            if (router.isNotBlank()) header("x-router", router)
            headers.forEach { (key, value) -> header(key, value) }
            if (post) post(data.toRequestBody("application/json; charset=utf-8".toMediaType())) else get()
        }.build()
        parseResponse(execute(request, session)).also { response ->
            if (checkStatus) try {
                validate(response)
            } catch (error: MusicApiException) {
                if (session.concept && error.code == 401) {
                    throw MusicApiException("酷狗概念版播放授权已过期，请在账号页重新完成概念版会员授权", 401, error)
                }
                throw error
            }
        }
    }

    private fun requestBuilder(url: String, params: Map<String, String>): Request.Builder = Request.Builder().url(url)
        .header("User-Agent", "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi").header("Accept", "application/json")
        .header("dfid", params["dfid"].orEmpty()).header("mid", params["mid"].orEmpty()).header("clienttime", params["clienttime"].orEmpty())
        .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1").header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")

    private suspend fun execute(request: Request, session: KugouSession): ByteArray {
        verifySession(session)
        val bytes = suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!it.isSuccessful) throw MusicApiException("酷狗请求失败（HTTP ${it.code}）", it.code)
                            val raw = it.body?.bytes() ?: throw MusicApiException("酷狗返回空响应，请稍后重试")
                            if (continuation.isActive) continuation.resume(raw)
                        }
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            })
        }
        verifySession(session)
        return bytes
    }

    private fun parseResponse(bytes: ByteArray): JSONObject = try {
        val response = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            .replace("<!--KG_TAG_RES_START-->", "")
            .replace("<!--KG_TAG_RES_END-->", "")
            .trim()
        JSONObject(response)
    } catch (error: Exception) {
        throw MusicApiException("酷狗返回格式无法读取，请稍后重试", cause = error)
    }

    private fun validate(root: JSONObject) {
        val code = listOf("error_code", "errcode", "errno").map { number(root, it) }
            .firstOrNull { it != 0L && it != 200L } ?: 0L
        if (code == 0L && first(root, "status") != "0") return
        val hint = when (code) {
            20006L -> "酷狗接口验证失败，请稍后重试"
            20014L -> "当前网络登录次数过多，请稍后重试"
            20015L -> "验证码发送次数过多，请明天重试"
            20020L -> "验证码已失效，请重新获取"
            20021L -> "验证码错误，请检查后重试"
            20028L, 34123L, 34139L -> "酷狗要求完成设备安全验证，请先在酷狗官方应用中处理后重新登录"
            30786L -> "密码错误次数过多，请明天重试"
            34105L -> "酷狗账号已冻结，请在官方应用中处理"
            else -> "酷狗拒绝了此次请求"
        }
        val message = text(first(root, "error", "msg", "message", "errmsg")).ifBlank { hint }
        if (code in setOf(20017L, 20018L) || message.contains("登录失效") || message.contains("登录过期")) {
            throw MusicApiException("酷狗登录已过期，请重新登录", 401)
        }
        if (code in setOf(20028L, 34123L, 34139L)) throw MusicApiException(
            "酷狗要求完成设备安全验证，请先在酷狗官方应用中处理后重新登录", 429)
        throw MusicApiException("$message${if (code == 0L) "" else "（错误码 $code）"}", code.toInt())
    }

    @Synchronized
    private fun session(requireLogin: Boolean = false): KugouSession {
        val saved = store.read()?.let(::JSONObject)
        val userId = first(saved, "userid").toLongOrNull() ?: 0L
        val token = first(saved, "token")
        if (requireLogin && (userId <= 0 || token.isBlank())) throw MusicApiException("请先登录酷狗音乐", 401)
        return KugouSession(userId, token, first(saved, "mid").ifBlank { mid }, first(saved, "dfid").ifBlank { dfid }, revision.get())
    }

    @Synchronized
    private fun playbackSession(): KugouSession {
        val current = session()
        val authorized = store.read()?.let(::JSONObject)?.optJSONObject("concept_playback") ?: return current
        if (number(authorized, "userid") != current.userId || first(authorized, "token").isBlank()) return current
        return current.copy(token = first(authorized, "token"),
            mid = first(authorized, "mid").ifBlank { current.mid },
            dfid = first(authorized, "dfid").ifBlank { current.dfid }, concept = true)
    }

    private fun verifySession(session: KugouSession) {
        if (session.revision != revision.get()) throw CancellationException("酷狗账号已切换")
    }

    private fun playlistRef(id: Long): KugouPlaylistRef = playlistsById[id]
        ?: throw MusicApiException("酷狗歌单资料已过期，请刷新歌单")

    private fun editablePlaylist(id: Long, session: KugouSession): KugouPlaylistRef = playlistRef(id).also {
        if (!it.inLibrary || it.listId == null || it.type != 0 || it.playlist.creatorId != session.userId) {
            throw MusicApiException("只能修改当前酷狗账号创建的歌单")
        }
    }

    private suspend fun refreshedEditablePlaylist(id: Long, session: KugouSession): KugouPlaylistRef {
        libraryLoadedAt = 0
        val current = playlists(session.userId)
        if (current.none { it.id == id }) throw MusicApiException("酷狗歌单已不在当前账号中，请刷新")
        return editablePlaylist(id, session)
    }

    private fun writeQuery(session: KugouSession) = mapOf("last_time" to (System.currentTimeMillis() / 1000).toString(),
        "last_area" to "gztx", "userid" to session.userId.toString(), "token" to session.token)

    private fun checkedName(name: String): String = name.trim().also {
        require(it.isNotBlank()) { "歌单名称不能为空" }
    }

    private fun parsePlaylist(value: JSONObject, session: KugouSession, inLibrary: Boolean, totalVersion: Long = 0): Playlist? {
        val raw = JSONObject(value.toString())
        raw.optJSONObject("extra")?.let { extra -> extra.keys().forEach { if (!raw.has(it)) raw.put(it, extra.opt(it)) } }
        listOf("list_info", "playlist_info", "base_info").forEach { key ->
            raw.optJSONObject(key)?.let { nested -> fillMissing(raw, nested) }
        }
        val listId = number(raw, "listid", "list_id").takeIf { it > 0 }
        val global = first(raw, "global_collection_id", "list_create_gid", "gid", "specialid")
        if (listId == null && global.isBlank()) return null
        val id = if (inLibrary) stableId("kugou-playlist:${session.userId}:${listId ?: global}") else stableId("kugou-public-playlist:$global")
        val name = text(first(raw, "name", "listname", "specialname", "title"))
        if (name.isBlank()) return null
        val type = raw.optInt("type", 0)
        val owner = if (inLibrary && type == 0) session.userId else number(raw, "list_create_userid", "create_user_id", "userid", "suid")
        val definition = raw.optInt("is_def", 0)
        val favorite = inLibrary && type == 0 && (definition == 2 ||
            (definition != 1 && name in setOf("我喜欢", "我喜欢的音乐", "喜欢的音乐")))
        val playlist = Playlist(id, if (favorite) "我喜欢的音乐" else name,
            image(raw, "flexible_cover", "list_cover", "cover_url", "cover_img", "playlist_cover", "pic_url",
                "pic", "cover", "imgurl", "img", "sizable_cover", "listpic"),
            number(raw, "song_count", "song_num", "songnum", "songcount", "count", "total_count").toInt(), owner,
            subscribed = inLibrary && type == 1, isFavorites = favorite)
        playlistsById[id] = KugouPlaylistRef(playlist, raw, listId, global, inLibrary, type, totalVersion)
        return playlist
    }

    private fun parseTrack(value: JSONObject): Track? {
        val raw = JSONObject(value.toString())
        listOf("info", "base", "audio_info", "audio", "song", "song_info", "songinfo", "track", "music", "AudioInfo", "SongInfo").forEach { key ->
            raw.optJSONObject(key)?.let { nested -> nested.keys().forEach { if (!raw.has(it)) raw.put(it, nested.opt(it)) } }
        }
        val originalHash = first(raw, "hash", "FileHash", "filehash", "audio_hash", "hash_128").trim()
        val hash = originalHash.lowercase()
        if (hash.isBlank()) return null
        val id = stableId("kugou-track:$hash")
        val authors = artistObjects(raw)
        var artist = authors.map {
            text(first(it, "author_name", "AuthorName", "artist_name", "ArtistName", "singername", "singer_name", "SingerName", "name"))
        }.filter(String::isNotBlank).distinct().joinToString(" / ")
        if (artist.isBlank()) artist = artistNames(raw)
        var title = text(first(raw, "songname", "SongName", "song_name", "audio_name", "ori_audio_name", "name", "title"))
        val filename = text(first(raw, "filename", "FileName"))
        if (title.isBlank() && filename.contains(" - ")) {
            title = filename.substringAfter(" - ")
            if (artist.isBlank()) artist = filename.substringBefore(" - ")
        }
        title = title.ifBlank { filename }.replace(Regex("\\.(mp3|flac|wav|aac|m4a|ape)$", RegexOption.IGNORE_CASE), "")
        if (artist.isNotBlank() && title.startsWith("$artist - ")) title = title.removePrefix("$artist - ")
        if (title.isBlank()) return null
        val albumInfo = raw.optJSONObject("album_info") ?: raw.optJSONObject("albuminfo")
            ?: raw.optJSONObject("AlbumInfo") ?: raw.optJSONObject("album")
        val trans = raw.optJSONObject("trans_param")
        val albumId = validKugouId(
            first(raw, "album_id", "AlbumID", "albumid", "AlbumId"),
            first(albumInfo, "album_id", "albumid", "AlbumID", "AlbumId", "id"),
        ).orEmpty()
        val album = text(first(raw, "album_name", "AlbumName", "albumname", "album_title", "album")
            .ifBlank { first(albumInfo, "album_name", "AlbumName", "albumname", "name", "title") })
        val cover = image(raw, "album_sizable_cover", "sizable_cover", "Image", "image", "imgurl", "album_img",
            "cover_url", "cover", "pic", "AlbumPic")
            .ifBlank { image(trans, "union_cover", "cover") }
            .ifBlank { image(albumInfo, "sizable_cover", "album_sizable_cover", "cover", "imgurl", "img", "pic", "image") }
        val duration = when {
            raw.has("timelen") -> raw.optLong("timelen")
            raw.has("timelength") -> raw.optLong("timelength")
            raw.has("timelength_128") -> raw.optLong("timelength_128")
            raw.has("TimeLength") -> raw.optLong("TimeLength")
            raw.has("time_length") -> raw.optLong("time_length") * 1000
            raw.has("Duration") -> raw.optLong("Duration") * 1000
            else -> raw.optLong("duration").let { if (it in 1..9999) it * 1000 else it }
        }.coerceAtLeast(0)
        raw.put("hash", hash).put("hash_original", originalHash)
            .put("name", title).put("singername", artist).put("album_id", albumId).put("timelength", duration)
        raw.put("album_audio_id", first(raw, "album_audio_id", "mixsongid", "MixSongID", "audio_id", "mixid", "MixId"))
        val previous = tracks[id]
        if (previous != null) previous.keys().forEach { if (!raw.has(it) || first(raw, it).isBlank()) raw.put(it, previous.opt(it)) }
        tracks[id] = raw
        val artistIdKeys = arrayOf(
            "author_id", "authorid", "AuthorId", "AuthorID", "artist_id", "artistid", "ArtistId",
            "singer_id", "singerid", "SingerId", "SingerID", "id",
        )
        val artistIds = authors.mapNotNull { author -> validKugouId(first(author, *artistIdKeys)) }
            .distinct().ifEmpty {
                listOfNotNull(validKugouId(first(raw, *artistIdKeys)))
            }
        return Track(id, title, artist, album, cover, duration, null, hash, artistIds, albumId,
            sourceAudioId = first(raw, "album_audio_id"))
    }

    private fun parseArtist(raw: JSONObject): MusicArtist? {
        val id = validKugouId(first(raw, "author_id", "authorid", "AuthorId", "AuthorID", "artist_id", "artistid", "ArtistId",
            "singer_id", "singerid", "SingerId", "SingerID", "id")) ?: return null
        val name = artistNames(raw)
        if (name.isBlank()) return null
        return MusicArtist(id, name, image(raw, "sizable_avatar", "avatar", "imgurl", "Avatar", "headurl", "image_url"), MusicPlatform.KUGOU)
    }

    private fun parseAlbum(raw: JSONObject): MusicAlbum? {
        val detail = raw.optJSONObject("album_info") ?: raw.optJSONObject("albuminfo") ?: raw
        val resolvedId = validKugouId(
            first(raw, "album_id", "AlbumID", "AlbumId", "albumid"),
            first(detail, "album_id", "AlbumID", "AlbumId", "albumid"),
            first(raw, "id"),
            first(detail, "id"),
        ) ?: return null
        val name = text(first(detail, "album_name", "AlbumName", "albumname", "name", "title"))
        if (name.isBlank()) return null
        return MusicAlbum(resolvedId, name, artistNames(detail).ifBlank { artistNames(raw) },
            image(detail, "sizable_cover", "album_sizable_cover", "Image", "img", "cover", "imgurl", "AlbumPic", "pic", "image"),
            number(detail, "song_count", "SongCount", "songcount", "audio_count", "count", "total_count").toInt(), MusicPlatform.KUGOU)
    }

    private fun trackDocument(id: Long): JSONObject = tracks[id]?.let { JSONObject(it.toString()) }
        ?: throw MusicApiException("歌曲资料已过期，请重新打开歌曲列表")

    private fun objects(root: JSONObject?, vararg keys: String): List<JSONObject> {
        if (root == null) return emptyList()
        val result = mutableListOf<JSONObject>()
        fun visit(value: Any?, depth: Int) {
            if (depth > 6) return
            when (value) {
                is JSONArray -> for (index in 0 until value.length()) {
                    val item = value.optJSONObject(index) ?: continue
                    if (keys.any { item.opt(it) is JSONArray }) visit(item, depth + 1) else result += item
                }
                is JSONObject -> keys.forEach { key ->
                    when (val nested = value.opt(key)) {
                        is JSONArray, is JSONObject -> visit(nested, depth + 1)
                    }
                }
            }
        }
        visit(root, 0)
        return result.distinctBy { it.toString() }
    }

    private fun first(value: JSONObject?, vararg keys: String): String {
        if (value == null) return ""
        return keys.asSequence().mapNotNull { key ->
            value.opt(key)?.takeIf { it is String || it is Number }?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "null" }
        }.firstOrNull().orEmpty()
    }

    private fun number(value: JSONObject?, vararg keys: String): Long = first(value, *keys).toLongOrNull() ?: 0

    private fun validKugouId(vararg values: String): String? = values.firstOrNull { value ->
        value.toLongOrNull()?.let { it > 0 } == true
    }

    private fun image(value: JSONObject?, vararg keys: String): String {
        if (value == null) return ""
        for (key in keys) {
            val field = value.opt(key)
            val path = when (field) {
                is String -> field
                is JSONObject -> first(field, "url", "pic", "cover", "sizable_cover")
                is JSONArray -> field.optString(0)
                else -> ""
            }
            val url = normalizeUrl(path.replace("{size}", "400"))
            if (url.startsWith("http://") || url.startsWith("https://")) return url
        }
        return ""
    }

    private fun normalizeUrl(value: String): String = when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("http://") -> value.replaceFirst("http://", "https://")
        else -> value
    }
    private fun text(value: String): String = Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString().trim()
    private fun stableId(value: String): Long = (ByteBuffer.wrap(MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)), 0, 8).long and Long.MAX_VALUE).coerceAtLeast(1)
    private fun merge(target: JSONObject, source: JSONObject) { source.keys().forEach { target.put(it, source.opt(it)) } }
    private fun fillMissing(target: JSONObject, source: JSONObject) {
        source.keys().forEach { key ->
            val current = target.opt(key)
            val missing = !target.has(key) || current == null || current == JSONObject.NULL ||
                (current is String && current.isBlank()) ||
                (current is JSONObject && current.length() == 0) ||
                (current is JSONArray && current.length() == 0)
            if (missing) target.put(key, source.opt(key))
        }
    }

    private fun decodeKrc(bytes: ByteArray): String {
        val key = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
        val compressed = ByteArray(bytes.size - 4) { i -> (bytes[i + 4].toInt() xor key[i % key.size]).toByte() }
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    if (output.size() + count > 8 * 1024 * 1024) throw MusicApiException("酷狗歌词内容过大")
                    output.write(buffer, 0, count)
                } else if (!inflater.finished()) {
                    val reason = if (inflater.needsDictionary()) "酷狗歌词缺少解压字典" else "酷狗逐字歌词数据不完整"
                    throw MusicApiException(reason)
                }
            }
            return output.toByteArray().toString(Charsets.UTF_8)
        } finally {
            inflater.end()
        }
    }

    private fun parseKrc(content: String): List<LyricLine> {
        val offset = Regex("\\[offset:([+-]?\\d+)]").find(content)?.groupValues?.get(1)?.toLongOrNull() ?: 0
        val languages = Regex("\\[language:([^]]+)]").find(content)?.groupValues?.get(1)?.let {
            runCatching { JSONObject(Base64.decode(it, Base64.DEFAULT).toString(Charsets.UTF_8)) }.getOrNull()
        }
        val translations = mutableListOf<List<String>>()
        val romanizations = mutableListOf<List<String>>()
        objects(languages, "content").forEach { language ->
            val rows = language.optJSONArray("lyricContent") ?: return@forEach
            val lines = (0 until rows.length()).map { index ->
                val row = rows.optJSONArray(index)
                if (row == null) emptyList() else (0 until row.length()).map { row.optString(it) }
            }
            if (language.optInt("type") == 1) translations.addAll(lines) else romanizations.addAll(lines)
        }
        return content.lineSequence().mapNotNull { line ->
            val match = Regex("^\\[(\\d+),(\\d+)](.*)$").find(line.trim()) ?: return@mapNotNull null
            val start = match.groupValues[1].toLong() + offset
            val end = start + match.groupValues[2].toLong()
            val words = Regex("<(\\d+),(\\d+),\\d+>([^<]*)").findAll(match.groupValues[3]).map { word ->
                val at = start + word.groupValues[1].toLong()
                LyricWord(at.coerceAtLeast(0), (at + word.groupValues[2].toLong()).coerceAtLeast(0), word.groupValues[3])
            }.toList()
            val title = words.joinToString("") { it.text }.ifBlank { Regex("<[^>]+>").replace(match.groupValues[3], "") }.trim()
            if (title.isBlank()) null else LyricLine(start.coerceAtLeast(0), end.coerceAtLeast(start + 1).coerceAtLeast(1), title, words)
        }.mapIndexed { index, line ->
            line.copy(translation = translations.getOrNull(index)?.joinToString("").orEmpty(),
                romanization = romanizations.getOrNull(index)?.joinToString(" ").orEmpty())
        }.sortedBy { it.startMs }.toList()
    }

    private fun qualityFromGood(good: JSONObject): Quality? {
        qualityFromCode(first(good, "quality", "quality_type"))?.let { return it }
        return when (number(good, "level")) {
            1L, 2L -> Quality.STANDARD
            4L -> Quality.HIGH
            5L -> Quality.LOSSLESS
            6L -> Quality.HIRES
            else -> null
        }
    }

    private fun qualityFromCode(code: String): Quality? {
        val normalized = code.trim().lowercase()
        return QUALITY_CODES.entries.firstOrNull { it.value.equals(normalized, true) }?.key ?: when (normalized) {
            "128k", "ogg", "standard" -> Quality.STANDARD
            "320k" -> Quality.HIGH
            "lossless" -> Quality.LOSSLESS
            "hires" -> Quality.HIRES
            else -> null
        }
    }

    private companion object {
        const val API = "https://gateway.kugou.com"
        val QUALITY_CODES = linkedMapOf(Quality.STANDARD to "128", Quality.HIGH to "320", Quality.LOSSLESS to "flac",
            Quality.HIRES to "high", Quality.SKY to "viper_atmos", Quality.JYEFFECT to "viper_clear", Quality.MASTER to "viper_tape")
        const val PASSWORD_T1 = "562a6f12a6e803453647d16a08f5f0c2ff7eee692cba2ab74cc4c8ab47fc467561a7c6b586ce7dc46a63613b246737c03a1dc8f8d162d8ce1d2c71893d19f1d4b797685a4c6d3d81341cbde65e488c4829a9b4d42ef2df470eb102979fa5adcdd9b4eecfea8b909ff7599abeb49867640f10c3c70fc444effca9d15db44a9a6c907731e2bb0f22cd9b3536380169995693e5f0e2424e3378097d3813186e3fe96bbe7023808a0981b4e2b6135a76faac"
        const val PASSWORD_T2 = "31c4daf4cf480169ccea1cb7d4a209295865a9d2b788510301694db229b87807469ea0d41b4d4b9173c2151da7294aeebfc9738df154bbdf11a4e117bb5dff6a3af8ce5ce333e681c1f29a44038f27567d58992eb81283e080778ac77db1400fdf49b7cf7e26be2e5af4da7830cc3be4"
    }
}
