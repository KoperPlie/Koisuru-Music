package com.ai.assistance.koisuru.musicdemo.data

import android.util.Base64
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Qishui car / open-platform OAuth protocol, ported from
 * guowenye/qishui-api (CarAuth + lunaTicket + carSearch).
 *
 * The login flow is:
 *  1. GET open.douyin.com/oauth/get_qrcode (Douyin scan)
 *  2. GET open.douyin.com/oauth/check_qrcode until confirmed
 *  3. GET open.qishui.com .../access/code/get?auth_code=...
 *  4. POST open-client.douyin.com/passport/open/get_access_ticket with an
 *     ECDSA P-256 CSR (bd-ticket-guard headers)
 *  5. POST open.douyin.com/api/luna/v1/platform/me/info with ticket signature
 */
class QishuiCarProtocol {
    private val random = SecureRandom()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val formMediaType = "application/x-www-form-urlencoded".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    data class Qr(
        val state: String,
        val upstreamToken: String,
        val expiresAt: Long,
        val imageData: String,
        val deepLink: String,
    )

    data class PollResult(
        val status: String,
        val session: JSONObject? = null,
        val profile: JSONObject? = null,
    )

    fun createQr(): Qr {
        val state = opaqueToken()
        val data = oauth("get_qrcode", state, null)
        val upstreamToken = data.optString("token").trim()
        val qrcode = data.optString("qrcode").trim()
        if (upstreamToken.isEmpty() || qrcode.isEmpty()) {
            throw MusicApiException("汽水车机二维码生成失败")
        }
        val png = qrcode.removePrefix("data:image/png;base64,").replace(Regex("\\s+"), "")
        if (!png.startsWith("iVBORw0KGgo")) throw MusicApiException("汽水车机二维码格式无效")
        val now = System.currentTimeMillis() / 1000
        val rawExpire = data.optLong("expire_time", 0)
        val expiresAt = if (rawExpire > now) minOf(now + 300, rawExpire) else now + 300
        val indexUrl = data.optString("qrcode_index_url").trim().let { raw ->
            if (raw.isNotEmpty() && isAllowedDeepLink(raw)) raw else ""
        }
        return Qr(
            state = state,
            upstreamToken = upstreamToken,
            expiresAt = expiresAt,
            imageData = "data:image/png;base64,$png",
            deepLink = indexUrl,
        )
    }

    fun pollQr(qr: Qr): PollResult {
        val now = System.currentTimeMillis() / 1000
        if (qr.expiresAt <= now) return PollResult("expired")
        val data = oauth("check_qrcode", qr.state, qr.upstreamToken)
        val status = data.optString("status").trim().lowercase()
        if (status == "new" || status == "scanned") return PollResult(status)
        if (status == "expired" || status == "refused") return PollResult(status)
        if (status != "confirmed" && status != "success") {
            val rawStatus = data.optString("status").trim()
            if (rawStatus.isNotEmpty()) return PollResult("waiting")
            throw MusicApiException("汽水车机登录状态异常")
        }
        val code = data.optString("code").ifBlank { data.optString("auth_code") }.trim()
        if (code.isEmpty()) throw MusicApiException("汽水车机登录没有返回授权码")
        val exchanged = exchange(code, null)
        val profile = fetchProfile(exchanged)
        val userId = first(profile, "id")
        if (userId.isEmpty() || userId == "0") throw MusicApiException("汽水车机账号资料无效", 401)
        val nowSec = System.currentTimeMillis() / 1000
        val session = JSONObject()
            .put("mode", "car")
            .put("version", 1)
            .put("sessionid", "car_" + opaqueToken())
            .put("deviceId", exchanged.optString("deviceId"))
            .put("userId", userId)
            .put("openId", exchanged.optString("openId"))
            .put("accessCode", exchanged.optString("accessCode"))
            .put("ticket", exchanged.optString("ticket"))
            .put("tsSign", exchanged.optString("tsSign"))
            .put("certificate", exchanged.optString("certificate"))
            .put("privateKey", exchanged.optString("privateKey"))
            .put("expiresAt", minOf(exchanged.optLong("ticketExpiresAt", nowSec + 3600), nowSec + 3600))
            .put("profile", profile)
        return PollResult("confirmed", session, profile)
    }

    fun fetchProfile(session: JSONObject): JSONObject {
        val body = JSONObject().put(
            "common_params",
            JSONObject().apply {
                val userId = session.optString("userId").trim()
                if (userId.isNotEmpty()) put("user_id", userId)
            },
        )
        val root = platformPost(session, "$OPEN/api/luna/v1/platform/me/info/", body)
        val myInfo = root.optJSONObject("data")?.optJSONObject("my_info")
            ?: root.optJSONObject("my_info")
            ?: throw MusicApiException("汽水车机账号接口没有返回用户资料")
        val id = first(myInfo, "id")
        if (id.isEmpty() || id == "0") throw MusicApiException("汽水车机账号资料无效", 401)
        return myInfo
    }

    fun fetchLibrary(session: JSONObject, mixed: Boolean, cursor: String, count: Int): JSONObject {
        val body = JSONObject()
            .put("count", count)
            .put("cursor", cursor)
            .put("common_params", JSONObject().put("user_id", session.optString("userId")))
        if (mixed) body.put("item_types", org.json.JSONArray().put("playlist").put("album").put("artist"))
        val path = if (mixed) "/api/luna/v1/platform/me/collection/mixed/"
        else "/api/luna/v1/platform/me/playlist/"
        return platformPost(session, "$OPEN$path", body)
    }

    fun carSearch(kind: String, keyword: String, offset: Int): JSONObject {
        val query = carPlatformQuery()
        val searchId = UUID.randomUUID().toString()
        val payload = JSONObject()
            .put("common_params", JSONObject().put("user_id", ""))
            .put("q", keyword)
            .put("search_type", if (kind == "mixed") "all" else kind)
            .put("cursor", offset.coerceAtLeast(0).toString())
            .put("search_method", "input")
            .put("search_id", searchId)
            .put("from_search_id", "")
            .put("search_scene", "main")
            .put("scene_name", "search")
        val root = requestJson(
            url = buildUrl("https://open.douyin.com/api/luna/v1/platform/search/", query.first),
            method = "POST",
            headers = carPlatformHeaders() + mapOf("Content-Type" to "application/json; charset=utf-8"),
            body = payload.toString(),
            contentType = jsonMediaType,
        )
        checkCodes(root, "car_search")
        return root
    }

    fun carSuggest(keyword: String, searchId: String): JSONObject {
        val query = carPlatformQuery()
        val payload = JSONObject()
            .put("common_params", JSONObject().put("user_id", ""))
            .put("q", keyword)
            .put("sug_scene", "main")
            .put("sug_search_id", searchId)
        val root = requestJson(
            url = buildUrl("https://open.douyin.com/api/luna/v1/platform/search/sug/", query.first),
            method = "POST",
            headers = carPlatformHeaders() + mapOf("Content-Type" to "application/json; charset=utf-8"),
            body = payload.toString(),
            contentType = jsonMediaType,
        )
        checkCodes(root, "car_suggest")
        return root
    }

    /**
     * qishui-api's public H5 track endpoint. It returns track metadata, lyrics
     * and `track_player.video_model` with direct audio stream URLs (full track
     * or a 30/60-second preview depending on account rights).
     */
    fun h5SeoTrack(trackId: String, cookie: String? = null): JSONObject {
        val url = buildUrl(
            "https://beta-luna.douyin.com/luna/h5/seo_track",
            linkedMapOf("track_id" to trackId, "device_platform" to "web"),
        )
        val headers = linkedMapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36",
            "Accept" to "application/json, text/plain, */*",
        )
        cookie?.takeIf(String::isNotBlank)?.let { headers["Cookie"] = it }
        val root = requestJson(
            url = url,
            method = "GET",
            headers = headers,
            body = null,
            contentType = null,
        )
        val status = root.optJSONObject("status_info")?.optString("status_msg").orEmpty()
        val statusCode = root.optInt("status_code", 0)
        if (statusCode != 0 || (status.isNotEmpty() && status != "success" && root.optJSONObject("seo_track") == null)) {
            throw MusicApiException(
                "汽水歌曲详情读取失败${if (status.isBlank()) "" else "：$status"}" +
                    if (statusCode != 0) "（错误码 $statusCode）" else "",
                statusCode.takeIf { it != 0 },
            )
        }
        return root
    }

    /**
     * qishui-api's public/mobile playlist detail endpoint. It is anonymous and
     * returns playlist metadata + `media_resources` with the same cursor shape
     * the UI already understands.
     */
    fun publicPlaylistDetail(playlistId: String, cursor: String, count: Int): JSONObject {
        val payload = JSONObject()
            .put("playlist_id", playlistId)
            .put("playlist_type", 0)
            .put("cursor", cursor)
            .put("count", count)
        val headers = linkedMapOf(
            "User-Agent" to "com.luna.music/100221030 (Linux; U; Android 15; zh_CN_#Hans; AOSP on Intel Platform; Build/SQ1A.220205.002;tt-ok/3.12.13.19)",
            "Content-Type" to "application/json; charset=utf-8",
            "X-SS-App-Version" to "22.1.0",
            "X-SS-App-Version-Code" to "100221030",
            "x-luna-api-version" to "2023-01-04",
            "x-luna-is-background-req" to "0",
            "x-luna-personal-recommend-status" to "1",
            "x-luna-base-mode" to "0",
            "x-luna-teen-mode" to "0",
            "x-webcast-sdk-version" to "4370",
            "x-luna-is-login" to "0",
            "X-Luna-Is-Android-Pad" to "0",
            "x-vc-bdturing-sdk-version" to "4.0.5.cn",
            "sdk-version" to "2",
            "passport-sdk-settings" to "device_transfer_s_0,device_transfer_ab_0",
            "passport-sdk-version" to "60651",
        )
        val root = requestJson(
            url = "https://beta-luna.douyin.com/luna/playlist/detail",
            method = "POST",
            headers = headers,
            body = payload.toString(),
            contentType = jsonMediaType,
        )
        val status = root.optJSONObject("status_info")?.optString("status_msg").orEmpty()
        val statusCode = root.optInt("status_code", 0)
        if (statusCode != 0 || (status.isNotEmpty() && status != "success" && root.optJSONObject("playlist") == null && root.optJSONArray("media_resources") == null)) {
            throw MusicApiException(
                "汽水歌单曲目读取失败${if (status.isBlank()) "" else "：$status"}" +
                    if (statusCode != 0) "（错误码 $statusCode）" else "",
                statusCode.takeIf { it != 0 },
            )
        }
        return root
    }

    private fun oauth(stage: String, state: String, token: String?): JSONObject {
        val params = linkedMapOf(
            "aid" to "1128",
            "client_key" to CLIENT_KEY,
            "scope" to SCOPE,
        )
        if (token != null) {
            params["token"] = token
            params["timestamp"] = System.currentTimeMillis().toString()
        }
        params["state"] = state
        params["next"] = ""
        params["jump_type"] = "native"
        params["optional_scope_check"] = ""
        params["optional_scope_uncheck"] = ""
        params["customize_params"] = JSONObject()
            .put("source", "pc_auth")
            .put("not_skip_confirm", "true")
            .toString()
        params["source_from"] = "native"
        params["device_platform"] = "android"
        params["app_identity"] = APP_IDENTITY
        params["signature"] = SIGNATURE
        val url = buildUrl("$OPEN/oauth/$stage/", params)
        val root = requestJson(
            url = url,
            method = "GET",
            headers = mapOf("User-Agent" to TICKET_UA, "Accept" to "application/json, text/plain, */*"),
            body = null,
            contentType = null,
        )
        checkCodes(root, stage)
        val data = root.optJSONObject("data") ?: root
        val returnedState = data.optString("state")
        if (returnedState.isNotEmpty() && returnedState != state) throw MusicApiException("汽水车机登录状态校验失败")
        return data
    }

    private fun exchange(authCode: String, previous: JSONObject?): JSONObject {
        val deviceId = previous?.optString("deviceId")?.takeIf(String::isNotBlank) ?: randomDeviceId()
        val common = platformParams(deviceId)
        val codeQuery = linkedMapOf("auth_code" to authCode)
        codeQuery.putAll(common)
        val codeUrl = buildUrl(ACCESS_CODE_URL, codeQuery)
        val codeRoot = requestJson(
            url = codeUrl,
            method = "GET",
            headers = mapOf(
                "User-Agent" to TICKET_UA,
                "Accept" to "application/json, text/plain, */*",
                "Content-Type" to "application/json",
            ),
            body = null,
            contentType = null,
        )
        checkCodes(codeRoot, "access_code")
        val body = codeRoot.optJSONObject("data") ?: codeRoot
        val accessCode = first(body, "access_code")
        val openId = first(body, "open_id", "open_uid")
        if (accessCode.isEmpty() || openId.isEmpty()) throw MusicApiException("汽水车机登录换取授权码失败")
        val expiresTime = body.opt("expires_time")

        val keyPair = generateEcKeyPair()
        val csrDer = createCsrDer(keyPair)
        val pem = "-----BEGIN CERTIFICATE REQUEST-----\n" +
            Base64.encodeToString(csrDer, Base64.NO_WRAP).chunked(64).joinToString("\n") +
            "\n-----END CERTIFICATE REQUEST-----\n"
        val csrHeader = Base64.encodeToString(pem.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val ticketUrl = buildUrl(
            "https://open-client.douyin.com/passport/open/get_access_ticket/",
            linkedMapOf(
                "aid" to "1128",
                "client_key" to CLIENT_KEY,
                "device_platform" to "android",
            ),
        )
        val form = "access_code=${formEncode(accessCode)}&open_id=${formEncode(openId)}"
        val ticketResponse = requestRaw(
            url = ticketUrl,
            method = "POST",
            headers = linkedMapOf(
                "User-Agent" to TICKET_UA,
                "Accept" to "application/json, text/plain, */*",
                "bd-ticket-guard-version" to "1",
                "bd-ticket-guard-client-csr" to csrHeader,
                "Content-Type" to "application/x-www-form-urlencoded",
            ),
            body = form,
            contentType = formMediaType,
        )
        val ticketJson = runCatching { JSONObject(ticketResponse.body) }.getOrNull()
            ?: throw MusicApiException("汽水车机票据响应无法读取")
        val message = ticketJson.optString("message")
        if (message.isNotEmpty() && message != "success") throw MusicApiException("汽水车机票据换取失败")
        checkCodes(ticketJson, "access_ticket")
        val encoded = ticketResponse.headers["bd-ticket-guard-server-data"].orEmpty()
        if (encoded.isEmpty()) throw MusicApiException("汽水车机票据响应缺少服务端数据")
        val rawTicketData = if (encoded.startsWith("{")) encoded
        else String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        val ticketData = runCatching { JSONObject(rawTicketData) }.getOrElse {
            throw MusicApiException("汽水车机票据数据格式无效")
        }
        val ticket = ticketData.optString("ticket").trim()
        val tsSign = ticketData.optString("ts_sign").trim()
        val rawCert = ticketData.optString("client_cert").trim()
        if (ticket.isEmpty() || tsSign.isEmpty() || rawCert.isEmpty()) {
            throw MusicApiException("汽水车机票据数据不完整")
        }
        val certificate = if (rawCert.startsWith("-----BEGIN")) {
            Base64.encodeToString(rawCert.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        } else rawCert
        val certBytes = Base64.decode(certificate, Base64.DEFAULT)
        val certPemBytes = if (certBytes.toString(Charsets.UTF_8).startsWith("-----BEGIN")) certBytes else null
        val cert: X509Certificate = try {
            CertificateFactory.getInstance("X.509").generateCertificate(
                ByteArrayInputStream(certPemBytes ?: certBytes),
            ) as X509Certificate
        } catch (error: Exception) {
            throw MusicApiException("汽水车机客户端证书无效", cause = error)
        }
        if (!cert.publicKey.encoded.contentEquals(keyPair.public.encoded)) {
            throw MusicApiException("汽水车机客户端证书与密钥不匹配")
        }
        val nowSec = System.currentTimeMillis() / 1000
        val serverExpiry = parseTicketExpiry(expiresTime, nowSec)
        val certExpiry = cert.notAfter.time / 1000
        val ticketExpiresAt = minOf(serverExpiry, certExpiry)
        if (ticketExpiresAt <= nowSec) throw MusicApiException("汽水车机票据已过期")
        return JSONObject()
            .put("deviceId", deviceId)
            .put("openId", openId)
            .put("accessCode", accessCode)
            .put("ticket", ticket)
            .put("tsSign", tsSign)
            .put("certificate", certificate)
            .put("privateKey", Base64.encodeToString(keyPair.private.encoded, Base64.NO_WRAP))
            .put("ticketExpiresAt", ticketExpiresAt)
    }

    private fun platformPost(session: JSONObject, endpoint: String, body: JSONObject): JSONObject {
        val deviceId = session.optString("deviceId")
        val common = platformParams(deviceId)
        val parsed = endpoint.toHttpUrlOrNull() ?: throw MusicApiException("汽水车机接口地址无效")
        val url = parsed.newBuilder().apply {
            common.forEach { (key, value) -> setQueryParameter(key, value) }
        }.build()
        val headers = linkedMapOf(
            "User-Agent" to TICKET_UA,
            "Accept" to "application/json, text/plain, */*",
            "Content-Type" to "application/json; charset=utf-8",
        )
        headers.putAll(accountHeaders(session, parsed.encodedPath))
        val root = requestJson(
            url = url.toString(),
            method = "POST",
            headers = headers,
            body = body.toString(),
            contentType = jsonMediaType,
        )
        checkCodes(root, "platform")
        return root
    }

    private fun accountHeaders(session: JSONObject, path: String): Map<String, String> {
        val ticket = session.optString("ticket")
        val tsSign = session.optString("tsSign")
        val certificate = session.optString("certificate")
        val privateKeyB64 = session.optString("privateKey")
        if (ticket.isEmpty() || tsSign.isEmpty() || certificate.isEmpty() || privateKeyB64.isEmpty()) {
            throw MusicApiException("汽水车机登录凭据不完整", 401)
        }
        val privateKey: PrivateKey = try {
            KeyFactory.getInstance("EC").generatePrivate(
                PKCS8EncodedKeySpec(Base64.decode(privateKeyB64, Base64.DEFAULT)),
            )
        } catch (error: Exception) {
            throw MusicApiException("汽水车机登录私钥无效", 401, error)
        }
        val timestamp = System.currentTimeMillis() / 1000
        val message = "ticket=$ticket&path=$path&timestamp=$timestamp"
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(message.toByteArray(Charsets.UTF_8))
            sign()
        }
        val reqSign = Base64.encodeToString(signature, Base64.NO_WRAP)
        val clientData = JSONObject()
            .put("ts_sign", tsSign)
            .put("req_content", "ticket,path,timestamp")
            .put("req_sign", reqSign)
            .put("timestamp", timestamp)
            .toString()
        return linkedMapOf(
            "access-token" to ticket,
            "bd-ticket-guard-version" to "1",
            "bd-ticket-guard-client-cert" to certificate,
            "bd-ticket-guard-client-data" to Base64.encodeToString(clientData.toByteArray(Charsets.UTF_8), Base64.NO_WRAP),
        )
    }

    private fun platformParams(deviceId: String): LinkedHashMap<String, String> {
        val id = deviceId.ifBlank { randomDeviceId() }
        return linkedMapOf(
            "aid" to "765213",
            "app_id" to "765213",
            "app_name" to "byte_autoservice_lite",
            "version_code" to "100010",
            "version_name" to "1.0.10",
            "channel" to "bydSong",
            "sdk_aid" to "753999",
            "caller_name" to "luna_open_sdk",
            "sdk_version_code" to "100000100",
            "sdk_version_name" to "0.0.1",
            "sdk_channel" to "Test",
            "device_id" to id,
            "did" to id,
            "iid" to id,
            "vehicle_id" to "qishui-$id",
            "vehicle_type" to "BYD",
            "device_brand" to "BYD",
            "device_type" to "BYD",
            "device_platform" to "android",
            "resolution" to "1920x1080",
            "os_version" to "13",
            "ac" to "wifi",
            "_timestamp" to (System.currentTimeMillis() / 1000).toString(),
            "_nonce" to random.nextInt(65536).toString(),
        )
    }

    private fun carPlatformQuery(): Pair<LinkedHashMap<String, String>, Map<String, String>> {
        val query = linkedMapOf(
            "aid" to "765213",
            "app_id" to "765213",
            "app_name" to "luna_music_car",
            "version_code" to "101035",
            "version_name" to "1.1.35",
            "channel" to "byd",
            "sdk_aid" to "753999",
            "caller_name" to "luna_open_sdk",
            "luna_sdk_version_code" to "101033",
            "sdk_version_name" to "1.1.33",
            "sdk_channel" to "byd",
            "device_platform" to "android",
            "_timestamp" to (System.currentTimeMillis() / 1000).toString(),
            "_nonce" to random.nextInt(65535).toString(),
        )
        return query to emptyMap()
    }

    private fun carPlatformHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "com.luna.music.car/1.1.33",
        "Accept" to "application/json, text/plain, */*",
        "x-luna-teen-mode" to "0",
        "x-luna-is-background-req" to "0",
        "x-luna-background-type" to "0",
    )

    private data class RawResponse(val status: Int, val body: String, val headers: Map<String, String>)

    private fun requestJson(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        contentType: okhttp3.MediaType?,
    ): JSONObject {
        val response = requestRaw(url, method, headers, body, contentType)
        val parsed = runCatching { JSONObject(response.body) }.getOrNull()
            ?: throw MusicApiException("汽水车机接口返回格式无法读取（HTTP ${response.status}）", response.status.takeIf { it >= 400 })
        if (response.status !in 200..299) {
            throw MusicApiException("汽水车机接口请求失败（HTTP ${response.status}）", response.status)
        }
        return parsed
    }

    private fun requestRaw(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        contentType: okhttp3.MediaType?,
    ): RawResponse {
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        if (method == "POST") {
            builder.post((body ?: "").toRequestBody(contentType ?: jsonMediaType))
        } else {
            builder.get()
        }
        try {
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val headerMap = linkedMapOf<String, String>()
                response.headers.names().forEach { name ->
                    headerMap[name.lowercase()] = response.header(name).orEmpty()
                }
                return RawResponse(response.code, text, headerMap)
            }
        } catch (error: IOException) {
            throw MusicApiException("无法连接汽水车机登录服务，请检查网络", cause = error)
        }
    }

    private fun checkCodes(root: JSONObject, stage: String) {
        val codes = listOfNotNull(
            root.opt("err_no"),
            root.opt("error_code"),
            root.optJSONObject("data")?.opt("error_code"),
        )
        for (value in codes) {
            val text = value?.toString()?.trim().orEmpty()
            if (text.isEmpty()) continue
            val number = text.toLongOrNull()
            if (number != 0L) {
                throw MusicApiException("汽水车机登录失败（$stage，错误码 $text）", number?.toInt())
            }
        }
    }

    private fun buildUrl(base: String, query: Map<String, String>): String {
        val parsed: HttpUrl = base.toHttpUrlOrNull() ?: throw MusicApiException("汽水车机登录地址无效")
        return parsed.newBuilder().apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build().toString()
    }

    private fun isAllowedDeepLink(value: String): Boolean = runCatching {
        val uri = java.net.URI(value)
        uri.scheme == "aweme" && uri.host == "authorizedy"
    }.getOrDefault(false)

    private fun parseTicketExpiry(value: Any?, now: Long): Long {
        if (value == null || value == JSONObject.NULL) return now + 21600
        val n = value.toString().toLongOrNull() ?: return now + 21600
        if (n <= 0L) return now + 21600
        return when {
            n > 10_000_000_000L -> n / 1000
            n > 1_000_000_000L -> n
            else -> now + n
        }
    }

    private fun randomDeviceId(): String = "7" + (0 until 18).joinToString("") { random.nextInt(10).toString() }

    private fun opaqueToken(): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun formEncode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    private fun first(obj: JSONObject?, vararg keys: String): String {
        if (obj == null) return ""
        for (key in keys) {
            val raw = obj.opt(key) ?: continue
            val text = when (raw) {
                is String, is Number, is Boolean -> raw.toString()
                else -> ""
            }.trim()
            if (text.isNotEmpty() && !text.equals("null", true)) return text
        }
        return ""
    }

    private fun generateEcKeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), random)
        return generator.generateKeyPair()
    }

    /**
     * Minimal PKCS#10 CSR with subject CN=bd-ticket-guard and ecdsa-with-SHA256.
     * Java's own SHA256withECDSA output is already an ASN.1 DER signature.
     */
    private fun createCsrDer(keyPair: KeyPair): ByteArray {
        val version = der(0x02, byteArrayOf(0x00))
        val cnOid = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)
        val cnValue = der(0x0C, "bd-ticket-guard".toByteArray(Charsets.UTF_8))
        val atv = der(0x30, cnOid + cnValue)
        val rdn = der(0x31, atv)
        val subject = der(0x30, rdn)
        val spki = keyPair.public.encoded
        val attributes = byteArrayOf(0xA0.toByte(), 0x00)
        val cri = der(0x30, version + subject + spki + attributes)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keyPair.private)
            update(cri)
            sign()
        }
        val ecdsaSha256Oid = byteArrayOf(
            0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02,
        )
        val sigAlg = der(0x30, ecdsaSha256Oid)
        val sigBitString = der(0x03, byteArrayOf(0x00) + signature)
        return der(0x30, cri + sigAlg + sigBitString)
    }

    private fun derLength(length: Int): ByteArray = when {
        length < 0x80 -> byteArrayOf(length.toByte())
        length < 0x100 -> byteArrayOf(0x81.toByte(), length.toByte())
        length < 0x10000 -> byteArrayOf(0x82.toByte(), (length shr 8).toByte(), length.toByte())
        else -> byteArrayOf(0x83.toByte(), (length shr 16).toByte(), (length shr 8).toByte(), length.toByte())
    }

    private fun der(tag: Int, content: ByteArray): ByteArray =
        byteArrayOf(tag.toByte()) + derLength(content.size) + content

    companion object {
        private const val OPEN = "https://open.douyin.com"
        private const val CLIENT_KEY = "aw4bbxfujo741d09"
        private const val PACKAGE_NAME = "com.luna.music.car"
        private const val SIGNATURE = "cf9024ea72d9c71813238b13ea107a3d"
        private const val SCOPE = "user_info,luna.openapi.platform.interaction,luna.openapi.platform.me_tab,luna.commerce.openapi_platform.vip_info"
        private const val TICKET_UA = "LunaOpenSDK/1.0.10"
        private const val ACCESS_CODE_URL = "https://open.qishui.com/api/luna/v1/platform/access/code/get/"
        private val APP_IDENTITY: String = MessageDigest.getInstance("MD5")
            .digest(PACKAGE_NAME.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
