package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import android.text.Html
import android.net.Uri
import com.ai.assistance.koisuru.musicdemo.Account
import com.ai.assistance.koisuru.musicdemo.CatalogDetails
import com.ai.assistance.koisuru.musicdemo.ListeningRecord
import com.ai.assistance.koisuru.musicdemo.MusicAlbum
import com.ai.assistance.koisuru.musicdemo.MusicArtist
import com.ai.assistance.koisuru.musicdemo.MusicPlatform
import com.ai.assistance.koisuru.musicdemo.LyricLine
import com.ai.assistance.koisuru.musicdemo.LyricWord
import com.ai.assistance.koisuru.musicdemo.Playlist
import com.ai.assistance.koisuru.musicdemo.Quality
import com.ai.assistance.koisuru.musicdemo.SearchSuggestions
import com.ai.assistance.koisuru.musicdemo.Stream
import com.ai.assistance.koisuru.musicdemo.Track
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class PtloginQrPoll(val state: String, val callbackUrl: String = "", val message: String = "")

internal fun normalizeQqOAuthCredential(fields: Map<String, Any?>, loginType: Int): Map<String, Any?> {
    val credential = fields.toMutableMap()
    fun firstValue(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
        fields[key]?.toString()?.takeIf { it.isNotBlank() && it != "null" }
    }.orEmpty()

    val musicId = firstValue("str_musicid", "musicid", "uin")
    val musicKey = firstValue("musickey", "musicKey", "qqmusic_key", "qqmusicKey")
    if (musicId.isBlank() || musicKey.isBlank()) {
        throw MusicApiException("QQ 音乐返回的登录凭据不完整", 401)
    }

    credential["str_musicid"] = musicId
    credential["musicid"] = musicId
    credential["musickey"] = musicKey
    credential["qqmusic_key"] = musicKey
    credential["loginType"] = loginType
    return credential
}

/** Direct QQ Music web/API adapter. It intentionally keeps the protocol layer in Kotlin. */
class QqRepository(context: Context) : MusicRepository {
    private val app = context.applicationContext
    private val store = QqCredentialStore(app)
    private val deviceContext = QqDeviceContext(app)
    private val device = deviceContext.load()
    private val tracks = linkedMapOf<Long, JSONObject>()
    private val playlistsById = linkedMapOf<Long, JSONObject>()
    @Volatile private var dailyTrackCache: List<Track> = emptyList()
    @Volatile private var currentUin: String? = null
    private val cookies = mutableMapOf<String, MutableList<Cookie>>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(object : CookieJar {
            override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(cookies) {
                cookies.values.flatten().filter { it.matches(url) }.distinctBy { Triple(it.name, it.domain, it.path) }
            }
            override fun saveFromResponse(url: HttpUrl, values: List<Cookie>) {
                synchronized(cookies) {
                    values.forEach { cookie ->
                        val domain = cookie.domain.removePrefix(".")
                        val bucket = cookies.getOrPut(domain) { mutableListOf() }
                        bucket.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                        if (!cookie.persistent || cookie.expiresAt > System.currentTimeMillis()) bucket += cookie
                    }
                }
            }
        })
        .build()

    override val hasSession: Boolean get() = store.hasCredential
    override val searchPageSize: Int get() = 20

    override fun saveCredential(value: String) {
        val json = runCatching { JSONObject(value) }.getOrElse {
            throw MusicApiException("QQ 音乐登录凭据格式无效，请重新登录", 401, it)
        }
        if (json.optString("musickey").isBlank() && json.optString("qqmusic_key").isBlank()) {
            throw MusicApiException("QQ 音乐返回的登录凭据不完整，请重新登录", 401)
        }
        store.save(json.toString())
    }

    override fun clearSession() {
        store.clear()
        tracks.clear()
        playlistsById.clear()
        dailyTrackCache = emptyList()
        currentUin = null
    }

    override suspend fun account(): Account {
        val saved = credential()
        val data = rpcData(
            "music.UserInfo.userInfoServer",
            "GetLoginUserInfo",
            JSONObject(),
        )
        // GetLoginUserInfo carries profile fields under info and does not return the account id.
        val profile = data.optJSONObject("info")
            ?: data.optJSONObject("userinfo")
            ?: data.optJSONObject("userInfo")
            ?: data
        val idText = loginUin(saved)
        currentUin = idText
        val id = idText.toLongOrNull() ?: stableId("qqmusic-account:$idText")
        val nickname = firstText(profile, "nick", "nickname", "name", "username")
            .ifBlank { firstText(saved, "nick", "nickname", "name") }
            .ifBlank { "QQ 音乐用户" }
        val avatar = firstText(profile, "logo", "headurl", "avatar", "avatarUrl", "pic", "picurl")
            .ifBlank { firstText(saved, "logo", "avatarUrl", "headurl") }
            .ifBlank {
                idText.toLongOrNull()?.takeIf { it > 0 }?.let {
                    "https://q1.qlogo.cn/g?b=qq&nk=$it&s=640"
                }.orEmpty()
            }
        return Account(id, nickname, normalizeUrl(avatar))
    }

    override suspend fun recommended(): List<Playlist> {
        val authenticated = hasSession
        val data = rpcData(
            "music.playlist.PlaylistSquare",
            "GetRecommendFeed",
            JSONObject().put("From", 0).put("Size", 30),
            requireLogin = authenticated,
            webAnonymous = !authenticated,
        )
        val values = data.optJSONArray("List") ?: data.optJSONArray("list") ?: JSONArray()
        return values.objects().mapNotNull { entry ->
            val basic = entry.optJSONObject("Playlist")?.optJSONObject("basic")
                ?: entry.optJSONObject("playlist")?.optJSONObject("basic")
                ?: entry
            parsePlaylist(basic, subscribed = false)
        }
    }

    override suspend fun dailyPlaylists(): List<Playlist> {
        val songs = if (dailyTrackCache.isNotEmpty()) dailyTrackCache else loadDailyTracks()
        if (songs.isEmpty()) return emptyList()
        val cover = songs.firstOrNull()?.coverUrl.orEmpty()
        return listOf(
            Playlist(
                DAILY_ID,
                "每日推荐",
                cover,
                songs.size,
                currentUin?.toLongOrNull() ?: 0L,
                subscribed = true,
            ),
        )
    }

    override suspend fun dailyTracks(): List<Track> = loadDailyTracks()

    override suspend fun likedIds(userId: Long): Set<Long> {
        val songs = loadDissTracks(0, 201)
        return songs.mapTo(linkedSetOf()) { it.id }
    }

    override suspend fun setLiked(trackId: Long, liked: Boolean) {
        val track = trackDocument(trackId)
        val songId = track.optLong("id", track.optLong("songid", 0L))
        if (songId <= 0L) throw MusicApiException("歌曲缺少 QQ 音乐数字标识")
        val mid = firstText(track, "songmid", "mid")
        if (mid.isBlank()) throw MusicApiException("歌曲缺少 QQ 音乐标识")
        val current = readLiked(mid)
        if (current == liked) return
        val result = rpcData(
            "music.musicasset.PlaylistDetailWrite",
            if (liked) "AddSonglist" else "DelSonglist",
            JSONObject().put("dirId", 201)
                .put("v_songInfo", JSONArray().put(JSONObject().put("songId", songId).put("songType", 0))),
        )
        val retCode = result.optInt("retCode", 0)
        if (retCode != 0) throw MusicApiException("QQ 音乐喜欢状态更新失败（$retCode）", retCode)
        val verified = readLiked(mid)
        if (verified != null && verified != liked) throw MusicApiException("QQ 音乐喜欢状态未同步")
    }

    private suspend fun readLiked(mid: String): Boolean? {
        val data = rpcData(
            "music.musicasset.SongFavRead",
            "IsSongFanByMid",
            JSONObject().put("v_songMid", JSONArray().put(mid)),
        )
        val fan = data.optJSONObject("m_fan") ?: return null
        return if (fan.has(mid)) fan.optBoolean(mid) else null
    }

    override suspend fun addTrack(playlistId: Long, trackId: Long) {
        val playlist = playlistsById[playlistId] ?: throw MusicApiException("请先刷新 QQ 音乐歌单")
        val dirId = playlist.optLong("dirId", playlist.optLong("dirid", 0L))
        val owner = firstText(playlist, "uin", "creator_uin", "creatorUin").removePrefix("o")
        if (playlistId == FAVORITES_ID || dirId <= 0L || dirId >= 200L ||
            (owner.isNotBlank() && owner != currentUin)
        ) throw MusicApiException("只能添加歌曲到当前账号创建的普通歌单")
        val track = trackDocument(trackId)
        val result = rpcData(
            "music.musicasset.PlaylistDetailWrite",
            "AddSonglist",
            JSONObject().put("dirId", dirId)
                .put("v_songInfo", JSONArray().put(
                    JSONObject().put("songId", track.optLong("id", track.optLong("songid")))
                        .put("songType", 0),
                )),
        )
        val retCode = result.optInt("retCode", 0)
        if (retCode != 0) throw MusicApiException("QQ 音乐添加歌曲失败（$retCode）", retCode)
    }

    override suspend fun removeTrack(playlistId: Long, trackId: Long) {
        val playlist = editablePlaylist(playlistId)
        val dirId = playlist.optLong("dirId", playlist.optLong("dirid", 0L))
        if (dirId <= 0L || dirId >= 200L) throw MusicApiException("只能从当前账号创建的普通歌单移除歌曲")
        val track = trackDocument(trackId)
        val result = rpcData(
            "music.musicasset.PlaylistDetailWrite",
            "DelSonglist",
            JSONObject().put("dirId", dirId).put("tid", 0).put("bFmtUtf8", true)
                .put("v_songInfo", JSONArray().put(
                    JSONObject().put("songId", track.optLong("id", track.optLong("songid")))
                        .put("songType", 0),
                )),
        )
        val retCode = result.optInt("retCode", 0)
        if (retCode != 0) throw MusicApiException("QQ 音乐移除歌曲失败（$retCode）", retCode)
    }

    override suspend fun createPlaylist(name: String, isPrivate: Boolean): Playlist {
        val title = name.trim().take(80)
        if (title.isBlank()) throw MusicApiException("歌单名称不能为空")
        val result = rpcData(
            "music.musicasset.PlaylistBaseWrite",
            "AddPlaylist",
            JSONObject().put("dirName", title),
        )
        val parsed = parsePlaylist(result, subscribed = false)
        if (parsed != null && !parsed.isFavorites) return parsed
        val user = currentUin?.toLongOrNull() ?: throw MusicApiException("QQ 音乐账号标识缺失，请重新同步")
        playlistsById.clear()
        return playlists(user).firstOrNull { it.name == title && !it.isFavorites }
            ?: throw MusicApiException("QQ 音乐未返回新歌单，请稍后刷新")
    }

    override suspend fun renamePlaylist(playlistId: Long, name: String) {
        val title = name.trim().take(80)
        if (title.isBlank()) throw MusicApiException("歌单名称不能为空")
        val playlist = editablePlaylist(playlistId)
        val dirId = playlist.optLong("dirId", playlist.optLong("dirid", 0L))
        if (dirId <= 0L || dirId >= 200L) throw MusicApiException("只能修改当前账号创建的普通歌单")
        val result = rpcData(
            "music.musicasset.PlaylistBaseWrite",
            "EditPlaylist",
            JSONObject().put("dirId", dirId).put("mask", 15)
                .put("dirNewName", title).put("dirNewDesc", "")
                .put("dirNewPicUrl", "").put("dirNewtaglist", ""),
        )
        val retCode = result.optInt("retCode", 0)
        if (retCode != 0) throw MusicApiException("QQ 音乐重命名歌单失败（$retCode）", retCode)
    }

    override suspend fun deletePlaylist(playlistId: Long) {
        val playlist = editablePlaylist(playlistId)
        val dirId = playlist.optLong("dirId", playlist.optLong("dirid", 0L))
        if (dirId <= 0L || dirId >= 200L) throw MusicApiException("只能删除当前账号创建的普通歌单")
        val result = rpcData(
            "music.musicasset.PlaylistBaseWrite",
            "DelPlaylist",
            JSONObject().put("dirId", dirId),
        )
        val retCode = result.optInt("retCode", 0)
        if (retCode != 0) throw MusicApiException("QQ 音乐删除歌单失败（$retCode）", retCode)
        playlistsById.remove(playlistId)
    }

    override suspend fun setPlaylistSubscribed(playlistId: Long, subscribed: Boolean) {
        val playlist = playlistsById[playlistId] ?: throw MusicApiException("请先刷新 QQ 音乐歌单")
        if (playlist.optBoolean("__favorites")) throw MusicApiException("不能收藏或取消收藏我喜欢的音乐")
        val native = firstText(playlist, "tid", "dissid", "id").toLongOrNull()
            ?: throw MusicApiException("歌单缺少 QQ 音乐标识")
        val encryptedUin = credentialEncryptedUin()
        if (encryptedUin.isBlank()) throw MusicApiException("QQ 音乐登录凭据缺少收藏授权信息，请重新登录", 401)
        val result = rpcData(
            "music.musicasset.PlaylistFavWrite",
            if (subscribed) "FavPlaylist" else "CancelFavPlaylist",
            JSONObject().put("uin", encryptedUin).put("v_playlistId", JSONArray().put(native)),
        )
        val retCode = result.optInt("retCode", 0)
        if (retCode != 0) throw MusicApiException("QQ 音乐歌单收藏状态更新失败（$retCode）", retCode)
    }

    private fun editablePlaylist(playlistId: Long): JSONObject {
        val playlist = playlistsById[playlistId] ?: throw MusicApiException("请先刷新 QQ 音乐歌单")
        val dirId = playlist.optLong("dirId", playlist.optLong("dirid", 0L))
        val owner = firstText(playlist, "uin", "creator_uin", "creatorUin").removePrefix("o")
        if (playlist.optBoolean("__favorites") || dirId <= 0L || dirId >= 200L ||
            (owner.isNotBlank() && owner != currentUin)
        ) throw MusicApiException("只能操作当前账号创建的普通歌单")
        return playlist
    }

    override suspend fun playlists(userId: Long): List<Playlist> {
        val accountId = currentUin ?: userId.toString()
        val primary = try {
            playlistObjects(
                rpcData(
                    "music.musicasset.PlaylistBaseRead",
                    "GetPlaylistByUin",
                    JSONObject().put("uin", accountId),
                ),
            )
        } catch (failure: MusicApiException) {
            val fallback = legacyCreatedPlaylists(accountId)
            if (fallback.isEmpty()) throw failure
            fallback
        }
        val owned = if (primary.isEmpty()) legacyCreatedPlaylists(accountId) else primary
        val favoritePlaylists = favoritePlaylists()
        val legacyFavorites = legacyFavoritePlaylists(accountId)
        val merged = linkedMapOf<String, Pair<JSONObject, Boolean>>()
        fun collect(items: List<JSONObject>, subscribed: Boolean) {
            items.forEach { item ->
                val key = firstText(item, "tid", "dissid", "dirId", "dirid", "id")
                if (key.isNotBlank()) merged.putIfAbsent(key, item to subscribed)
            }
        }
        collect(owned, false)
        collect(favoritePlaylists + legacyFavorites, true)
        val result = merged.values.mapNotNull { (item, subscribed) ->
            val playlist = parsePlaylist(item, subscribed) ?: return@mapNotNull null
            val dir = item.optLong("dirId", item.optLong("dirid"))
            if (!subscribed && playlist.creatorId == 0L && (dir in 1L..199L || playlist.isFavorites))
                playlist.copy(creatorId = userId) else playlist
        }.distinctBy { it.id }.toMutableList()
        if (result.none { it.isFavorites }) {
            result.add(0, Playlist(FAVORITES_ID, "我喜欢的音乐", creatorId = userId, isFavorites = true))
        }
        return result
    }

    private suspend fun favoritePlaylists(): List<JSONObject> = runCatching {
        val encryptedUin = credentialEncryptedUin()
        if (encryptedUin.isBlank()) return@runCatching emptyList()
        val data = rpcData(
            "music.musicasset.PlaylistFavRead",
            "CgiGetPlaylistFavInfo",
            JSONObject().put("uin", encryptedUin).put("offset", 0).put("size", 100),
        )
        data.optJSONArray("v_list")?.objects().orEmpty()
    }.getOrElse { emptyList() }

    override suspend fun playlistTracks(id: Long): List<Track> {
        if (id == DAILY_ID) return if (dailyTrackCache.isNotEmpty()) dailyTrackCache else loadDailyTracks()
        if (id == FAVORITES_ID) return loadDissTracks(0, 201)
        val playlist = playlistsById[id] ?: throw MusicApiException("歌单已过期，请重新同步")
        val tid = firstText(playlist, "tid", "dissid", "id")
        val dirId = firstText(playlist, "dirId", "dirid")
        val numericTid = tid.toLongOrNull() ?: 0L
        val numericDirId = dirId.toLongOrNull() ?: 0L
        return if (numericDirId == 0L) {
            runCatching { loadDissTracks(numericTid, numericDirId) }
                .getOrElse { loadPublicPlaylistTracks(numericTid) }
        } else {
            loadDissTracks(numericTid, numericDirId)
        }
    }

    private suspend fun loadPublicPlaylistTracks(tid: Long): List<Track> {
        if (tid <= 0L) throw MusicApiException("歌单缺少 QQ 音乐标识")
        val url = Uri.parse("https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg").buildUpon()
            .appendQueryParameter("disstid", tid.toString())
            .appendQueryParameter("format", "json")
            .appendQueryParameter("outCharset", "utf-8")
            .appendQueryParameter("type", "1")
            .appendQueryParameter("json", "1")
            .appendQueryParameter("utf8", "1")
            .appendQueryParameter("onlysong", "0")
            .appendQueryParameter("new_format", "1")
            .build().toString()
        val body = JSONObject(get(url, mapOf("Referer" to "https://y.qq.com/")))
        val list = body.optJSONArray("cdlist")?.optJSONObject(0)
            ?: body.optJSONObject("data")?.optJSONArray("cdlist")?.optJSONObject(0)
        val values = list?.optJSONArray("songlist") ?: JSONArray()
        val result = values.objects().mapNotNull(::parseTrack).distinctBy { it.id }
        if (values.length() > 0 && result.isEmpty()) throw MusicApiException("QQ 音乐公开歌单格式无效")
        return result
    }

    private suspend fun loadDailyTracks(): List<Track> {
        val data = rpcData(
            "music.srfDissInfo.aiDissInfo",
            "uniform_get_Dissinfo",
            JSONObject().put("dirid", 202).put("optype", 3).put("tag", 1)
                .put("userinfo", 0).put("pic_dpi", 300),
        )
        val values = data.optJSONArray("songlist") ?: data.optJSONArray("song")
            ?: data.optJSONArray("list") ?: JSONArray()
        val result = values.objects().mapNotNull(::parseTrack).distinctBy { it.id }
        if (values.length() > 0 && result.isEmpty()) throw MusicApiException("QQ 音乐每日推荐歌曲格式无效")
        dailyTrackCache = result
        return result
    }

    private suspend fun loadDissTracks(tid: Long, dirId: Long): List<Track> {
        val encryptedUin = credentialEncryptedUin()
        if (encryptedUin.isBlank()) throw MusicApiException("QQ 音乐登录凭据缺少歌单授权信息，请重新登录", 401)
        val result = linkedMapOf<Long, Track>()
        var offset = 0
        var hasMore = true
        var page = 0
        while (hasMore && page < 10) {
            val before = result.size
            val data = rpcData(
                "music.srfDissInfo.DissInfo",
                "CgiGetDiss",
                JSONObject().put("disstid", tid).put("dirid", dirId).put("tag", true)
                    .put("song_begin", offset).put("song_num", 1000).put("userinfo", true)
                    .put("orderlist", true).put("enc_host_uin", encryptedUin),
            )
            val values = data.optJSONArray("songlist") ?: data.optJSONArray("song")
                ?: data.optJSONArray("list") ?: JSONArray()
            val parsed = values.objects().mapNotNull(::parseTrack)
            if (values.length() > 0 && parsed.isEmpty()) throw MusicApiException("QQ 音乐歌单歌曲格式无效")
            parsed.forEach { result.putIfAbsent(it.id, it) }
            val total = data.optInt("total_song_num", 0)
            hasMore = data.optBoolean("hasmore", false) || data.optInt("hasmore", 0) != 0
            if (values.length() == 0 || parsed.isEmpty() || result.size == before || values.length() < 1000 ||
                (total > 0 && result.size >= total)
            ) hasMore = false
            offset += values.length()
            page += 1
            if (page == 1 && !data.has("songlist") && !data.has("song") && !data.has("list")) {
                throw MusicApiException("QQ 音乐未返回歌单歌曲，请稍后重试")
            }
        }
        return result.values.toList()
    }

    override suspend fun resolveArtwork(track: Track): Track = runCatching {
        parseTrack(loadTrackDetails(track.id)) ?: track
    }.getOrElse { track }
    override suspend fun listeningRecords(userId: Long, ranking: Boolean): List<ListeningRecord> {
        if (!hasSession) throw MusicApiException("请先登录 QQ 音乐", 401)
        val data = if (ranking) {
            rpcData(
                "music.individuation.ListenReportSvr",
                "GetRank",
                JSONObject().put("type", 2).put("uin", "").put("version", "v2").put("token", ""),
            )
        } else {
            rpcData(
                "music.musicasset.PlayRecentlyRead",
                "GetPlayRecentlyInfo",
                JSONObject().put("type", 2).put("updateTime", 0),
            )
        }
        val rows = if (ranking) {
            data.optJSONArray("rank") ?: data.optJSONArray("list") ?: JSONArray()
        } else {
            data.optJSONArray("songList")
                ?: data.optJSONObject("data")?.optJSONArray("songList")
                ?: data.optJSONArray("list") ?: JSONArray()
        }
        val result = linkedMapOf<Long, ListeningRecord>()
        rows.objects().forEach { row ->
            val rawTrack = row.optJSONObject("track") ?: row.optJSONObject("song") ?: row
            val track = parseTrack(rawTrack) ?: return@forEach
            val plays = row.optInt("listenCnt", row.optInt("listenCount", 0)).takeIf { it > 0 }
            result.putIfAbsent(track.id, ListeningRecord(track, plays))
        }
        return result.values.toList()
    }

    override suspend fun suggestions(query: String): SearchSuggestions {
        if (query.isBlank()) return SearchSuggestions(emptyList(), emptyList())
        val data = rpcData(
            "music.smartboxCgi.SmartBoxCgi",
            "GetSmartBoxResult",
            JSONObject().put("search_id", searchId()).put("query", query.take(60))
                .put("num_per_page", 0).put("page_idx", 0),
            requireLogin = false,
            liteAnonymous = true,
        )
        val terms = mutableListOf<String>()
        val items = data.optJSONArray("items")
        if (items != null) {
            items.objects().forEach { value ->
                if (value.optInt("type", -1) == 0) {
                    firstText(value, "hint", "word", "name", "title")
                        .takeIf(String::isNotBlank)?.let(terms::add)
                }
            }
        }
        val words = data.optJSONArray("word") ?: data.optJSONArray("words") ?: data.optJSONArray("suggest")
        words.objects().forEach { value -> firstText(value, "word", "name", "title").takeIf(String::isNotBlank)?.let(terms::add) }
        val songs = (data.optJSONArray("song") ?: data.optJSONArray("songs") ?: JSONArray()).objects().mapNotNull(::parseTrack)
        val previews = if (songs.isNotEmpty()) songs.take(6) else runCatching {
            search(query.take(60), 0).take(6)
        }.getOrDefault(emptyList())
        return SearchSuggestions(terms.distinct(), previews)
    }

    override suspend fun search(query: String, offset: Int): List<Track> {
        if (query.isBlank()) return emptyList()
        val authenticated = hasSession
        val data = try {
            searchData(query, offset, authenticated)
        } catch (failure: MusicApiException) {
            if (!authenticated || failure.code !in SEARCH_RETRY_CODES) throw failure
            searchData(query, offset, false)
        }
        val result = searchTrackObjects(data).mapNotNull { item ->
            parseTrack(item.optJSONObject("song") ?: item.optJSONObject("track") ?: item)
        }.distinctBy { it.id }
        if (result.isNotEmpty() || !authenticated) return result
        // Some QQ accounts receive an empty authenticated Lite response even though the same
        // keyword is available to the public Lite search. Retry only the empty-result case.
        return runCatching {
            searchTrackObjects(searchData(query, offset, false)).mapNotNull { item ->
                parseTrack(item.optJSONObject("song") ?: item.optJSONObject("track") ?: item)
            }.distinctBy { it.id }
        }.getOrDefault(result)
    }

    override suspend fun searchArtists(query: String, offset: Int): List<MusicArtist> {
        if (query.isBlank()) return emptyList()
        val data = typedSearchData(query, offset, 1)
        return searchTypedObjects(data, "singer", "item_singer").mapNotNull { item ->
            val mid = firstText(item, "singer_mid", "singerMid", "singermid", "mid")
            val name = firstText(item, "name", "singer_name", "singerName", "singername", "title")
            if (mid.isBlank() || name.isBlank()) null else MusicArtist(
                id = mid, sourceId = mid, name = name,
                imageUrl = normalizeUrl(firstText(item, "pic", "picurl", "singer_pic")),
                platform = MusicPlatform.QQ,
            )
        }.distinctBy { it.id }
    }

    override suspend fun searchAlbums(query: String, offset: Int): List<MusicAlbum> {
        if (query.isBlank()) return emptyList()
        val data = typedSearchData(query, offset, 2)
        return searchTypedObjects(data, "item_album", "album").mapNotNull { item ->
            val mid = firstText(item, "album_mid", "albumMid", "mid", "albummid")
            val name = firstText(item, "album_name", "albumName", "albumname", "name", "title")
            if (mid.isBlank() || name.isBlank()) null else MusicAlbum(
                id = mid, sourceId = mid, name = name,
                artist = firstText(item.optJSONArray("singer")?.optJSONObject(0), "name", "title", "singername")
                    .ifBlank { firstText(item, "singerName", "singer_name", "singername") },
                coverUrl = normalizeUrl(firstText(item, "pic", "picurl", "coverUrl", "albumPicUrl").ifBlank { coverUrl(mid) }),
                trackCount = item.optInt("song_count", item.optInt("songnum", 0)).coerceAtLeast(0),
                platform = MusicPlatform.QQ,
            )
        }.distinctBy { it.id }
    }

    private suspend fun catalogRequest(module: String, method: String, params: JSONObject): JSONObject =
        rpcData(module, method, params, requireLogin = false, webAnonymous = true)

    // The profile and song list are independent. Keep whichever is available when one request fails.
    private suspend fun <T> catalogPart(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    private fun catalogSongList(data: JSONObject): List<JSONObject> {
        val root = data.optJSONObject("data") ?: data
        val rows = root.optJSONArray("songList") ?: root.optJSONArray("songlist") ?: root.optJSONArray("songs")
            ?: root.optJSONArray("list") ?: throw MusicApiException("QQ 音乐未返回曲目列表")
        return rows.objects().map { it.optJSONObject("songInfo") ?: it.optJSONObject("song_info") ?: it }
    }

    override suspend fun artistDetails(artist: MusicArtist): CatalogDetails = coroutineScope {
        val mid = artist.sourceId
        val profile = async {
            catalogPart {
                catalogRequest("music.musichallSinger.SingerInfoInter", "GetSingerDetail",
                    JSONObject().put("singer_mids", JSONArray().put(mid)).put("pic", 1)
                        .put("group_singer", 1).put("wiki_singer", 1).put("ex_singer", 1))
                    .optJSONArray("singer_list")?.optJSONObject(0)
            }.getOrNull()
        }
        val songs = catalogPart {
            val data = catalogRequest("musichall.song_list_server", "GetSingerSongList",
                JSONObject().put("singerMid", mid).put("order", 1).put("number", 30).put("begin", 0))
            catalogSongList(data).mapNotNull(::parseTrack).distinctBy { it.id }
        }
        val albums = catalogPart {
            val data = catalogRequest(
                "music.musichallAlbum.AlbumListServer", "GetAlbumList",
                JSONObject().put("singerMid", mid).put("number", 30).put("begin", 0),
            )
            val root = data.optJSONObject("data")
                ?: data.optJSONObject("singer")?.optJSONObject("data")
                ?: data
            val list = root.optJSONArray("albumList")
                ?: root.optJSONArray("list")
                ?: root.optJSONArray("albums")
                ?: JSONArray()
            list.objects().mapNotNull { row ->
                val albumMid = firstText(row, "albumMid", "album_mid", "mid").trim()
                val name = firstText(row, "albumName", "album_name", "name", "title").trim()
                if (albumMid.isBlank() || name.isBlank()) return@mapNotNull null
                val count = firstText(row, "songNum", "song_num", "size", "count").toIntOrNull()?.coerceAtLeast(0) ?: 0
                MusicAlbum(
                    id = albumMid,
                    name = name,
                    artist = firstText(row, "singerName", "singer_name", "singer", "author_name").trim().ifBlank { artist.name },
                    coverUrl = normalizeUrl(firstText(row, "pic", "cover", "albumPic", "album_pic")).ifBlank { coverUrl(albumMid) },
                    trackCount = count,
                    platform = MusicPlatform.QQ,
                    sourceId = albumMid,
                )
            }.distinctBy { it.id }
        }
        val info = profile.await()
        val basic = info?.optJSONObject("basic_info")
        val extra = info?.optJSONObject("ex_info")
        val image = firstText(info?.optJSONObject("pic"), "pic", "big_black", "big_white")
        val wikiRaw = when (val raw = info?.opt("wiki")) {
            is String -> raw.trim()
            is JSONObject -> firstText(raw, "content", "text", "desc", "description", "summary", "intro").trim()
            else -> ""
        }
        fun cleanWikiText(value: String): String = Html.fromHtml(
            value.replace("<![CDATA[", "").replace("]]>", ""),
            Html.FROM_HTML_MODE_LEGACY,
        ).toString().replace('\u00a0', ' ').trim()
        val wikiDesc = Regex("(?s)<desc>\\s*(.*?)\\s*</desc>").find(wikiRaw)
            ?.groupValues?.get(1)?.let(::cleanWikiText).orEmpty()
        val wikiItems = Regex("(?s)<item>\\s*<key>(.*?)</key>\\s*<value>(.*?)</value>\\s*</item>")
            .findAll(wikiRaw).mapNotNull { match ->
                val key = cleanWikiText(match.groupValues[1])
                val value = cleanWikiText(match.groupValues[2])
                if (key.isBlank() || value.isBlank()) null else key to value
            }.toList()
        val wikiPlain = if (wikiRaw.startsWith("<")) "" else cleanWikiText(wikiRaw)
        val brief = cleanWikiText(firstText(extra, "desc", "description"))
        val description = wikiDesc.ifBlank { wikiPlain }.ifBlank { brief }
        val infoRows = buildList {
            val seen = mutableSetOf<String>()
            wikiItems.forEach { (key, value) -> if (seen.add(key)) add(key to value) }
            firstText(extra, "foreign_name", "foreignName").trim().takeIf(String::isNotBlank)?.let {
                if (seen.none { name -> name == "外文名" || name == "中文名" }) add("外文名" to cleanWikiText(it))
            }
            firstText(extra, "birthday").trim().takeIf(String::isNotBlank)?.let {
                if (seen.none { name -> name.contains("生日") || name.contains("出生") }) add("生日" to cleanWikiText(it))
            }
        }
        CatalogDetails(
            title = firstText(basic, "name").ifBlank { artist.name },
            imageUrl = normalizeUrl(image).ifBlank { artist.imageUrl }
                .ifBlank { "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg" },
            description = description,
            tracks = songs.getOrDefault(emptyList()),
            subtitle = "${artist.platform.displayName} · 歌手",
            trackError = songs.exceptionOrNull()?.let { it.message ?: "QQ 音乐歌手歌曲加载失败" },
            albums = albums.getOrDefault(emptyList()),
            infoRows = infoRows,
        )
    }

    override suspend fun albumDetails(album: MusicAlbum): CatalogDetails = coroutineScope {
        val mid = album.sourceId.ifBlank {
            album.fromTrackId?.let { parseTrack(loadTrackDetails(it))?.albumId }.orEmpty()
        }
        if (mid.isBlank()) throw MusicApiException("QQ 音乐没有提供这首歌的专辑信息")
        val profile = async {
            catalogPart {
                catalogRequest("music.musichallAlbum.AlbumInfoServer", "GetAlbumDetail",
                    JSONObject().put("albumMId", mid))
            }.getOrNull()
        }
        val tracks = linkedMapOf<Long, Track>()
        val songs = catalogPart {
            var offset = 0
            while (true) {
                val data = catalogRequest("music.musichallAlbum.AlbumSongList", "GetAlbumSongList",
                    JSONObject().put("albumMid", mid).put("begin", offset).put("num", 100))
                val rows = catalogSongList(data)
                val before = tracks.size
                rows.mapNotNull(::parseTrack).forEach { tracks[it.id] = it }
                val total = data.optInt("totalNum", data.optJSONObject("data")?.optInt("totalNum") ?: 0)
                offset += rows.size
                if (total > 0 && offset >= total || total <= 0 && rows.size < 100) break
                if (tracks.size == before) throw MusicApiException("QQ 音乐未返回其余专辑曲目")
            }
        }
        val info = profile.await()
        val basic = info?.optJSONObject("basicInfo")
        val title = firstText(basic, "albumName", "name").ifBlank { album.name }
        val image = album.coverUrl.ifBlank { coverUrl(mid) }
        val artists = info?.optJSONObject("singer")?.optJSONArray("singerList").objects()
            .map { firstText(it, "singerName", "name") }.filter(String::isNotBlank).joinToString(" / ")
        val publishDate = firstText(basic, "publishDate")
        val albumArtist = artists.ifBlank { album.artist }
        val infoRows = buildList {
            if (albumArtist.isNotBlank()) add("歌手" to albumArtist)
            if (tracks.isNotEmpty()) add("歌曲" to "${tracks.size} 首")
            if (publishDate.isNotBlank()) add("发行时间" to publishDate)
        }
        CatalogDetails(
            title = title, imageUrl = image,
            subtitle = listOf(albumArtist, publishDate).filter(String::isNotBlank).joinToString(" · "),
            description = firstText(basic, "desc", "description"),
            tracks = tracks.values.map { track ->
                track.copy(album = track.album.ifBlank { title }, albumId = track.albumId.ifBlank { mid },
                    coverUrl = track.coverUrl.ifBlank { image })
            },
            trackError = songs.exceptionOrNull()?.let { it.message ?: "QQ 音乐专辑曲目加载失败" },
            infoRows = infoRows,
        )
    }

    private suspend fun typedSearchData(query: String, offset: Int, type: Int): JSONObject {
        val authenticated = hasSession
        return try {
            searchData(query, offset, authenticated, type)
        } catch (failure: MusicApiException) {
            if (!authenticated || failure.code !in SEARCH_RETRY_CODES) throw failure
            searchData(query, offset, false, type)
        }
    }

    private suspend fun searchData(query: String, offset: Int, authenticated: Boolean, type: Int = 0): JSONObject =
        rpcData(
            "music.search.SearchCgiService",
            "DoSearchForQQMusicLite",
            JSONObject().put("search_id", searchId()).put("remoteplace", "search.android.keyboard")
                .put("query", query.take(60))
                .put("search_type", if (!authenticated && type == 0) 7 else type)
                .put("num_per_page", searchPageSize).put("page_num", offset / searchPageSize + 1)
                .put("highlight", 0).put("nqc_flag", 0).put("page_id", 1).put("grp", 1),
            requireLogin = authenticated,
            liteAnonymous = !authenticated,
        )

    private fun searchTrackObjects(data: JSONObject): List<JSONObject> {
        val containers = listOfNotNull(
            data.optJSONObject("body"), data.optJSONObject("data"), data.optJSONObject("result"), data,
        )
        containers.forEach { container ->
            val values = container.optJSONArray("item_song")
                ?: container.optJSONObject("song")?.optJSONArray("list")
                ?: container.optJSONArray("song") ?: container.optJSONArray("list")
            if (values != null) return values.objects()
        }
        return emptyList()
    }

    private fun searchTypedObjects(data: JSONObject, vararg keys: String): List<JSONObject> {
        val containers = listOfNotNull(data.optJSONObject("body"), data.optJSONObject("data"), data.optJSONObject("result"), data)
        for (container in containers) {
            for (key in keys) {
                val list = container.optJSONArray(key) ?: container.optJSONObject(key)?.optJSONArray("list")
                if (list != null && list.length() > 0) return list.objects()
            }
        }
        return emptyList()
    }

    override suspend fun stream(id: Long, quality: Quality): Stream {
        val track = runCatching { loadTrackDetails(id) }.getOrElse { trackDocument(id) }
        val mid = firstText(track, "songmid", "mid")
        if (mid.isBlank()) throw MusicApiException("歌曲缺少 QQ 音乐标识")
        val file = track.optJSONObject("file") ?: track
        val mediaMid = firstText(file, "media_mid", "mediaMid", "media_mid_new").ifBlank { mid }
        val available = qualitiesFromFile(file)
        val candidates = Quality.fallbackFrom(quality)
            .filter { available.isEmpty() || available.contains(it) }
            .ifEmpty { listOf(quality) }
        var lastFailure: MusicApiException? = null
        for (candidate in candidates) {
            try {
                return requestStream(mid, mediaMid, candidate)
            } catch (failure: MusicApiException) {
                lastFailure = failure
                if (failure.code !in PLAYBACK_RETRY_CODES) throw failure
            }
        }
        throw lastFailure ?: MusicApiException("QQ 音乐没有返回可播放地址")
    }

    override suspend fun supportedQualities(id: Long): List<Quality> {
        val song = runCatching { loadTrackDetails(id) }.getOrElse { trackDocument(id) }
        val file = song.optJSONObject("file") ?: song
        return qualitiesFromFile(file).ifEmpty { listOf(Quality.STANDARD, Quality.HIGH, Quality.LOSSLESS) }
    }

    override suspend fun lyrics(id: Long): List<LyricLine> {
        val songmid = firstText(trackDocument(id), "songmid", "mid")
        if (songmid.isBlank()) return emptyList()
        val legacy = runCatching {
            val url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?format=json&outCharset=utf-8&songmid=${Uri.encode(songmid)}&pcachetime=${System.currentTimeMillis()}"
            val text = get(url, mapOf("Referer" to "https://y.qq.com/")).trim()
                .removePrefix("MusicJsonCallback(").removeSuffix(")")
            val encoded = JSONObject(text).optString("lyric")
            decodeBase64Text(encoded)
        }.getOrDefault("")
        var lines = parseLrc(legacy)
        val modern = runCatching {
            rpcData(
                "music.musichallSong.PlayLyricInfo",
                "GetPlayLyricInfo",
                JSONObject().put("songMID", songmid).put("songName", "").put("singerName", "")
                    .put("albumName", "").put("interval", 0).put("crypt", 0).put("ct", 19)
                    .put("cv", 2111).put("lrc_t", 0).put("qrc", 1).put("qrc_t", 1)
                    .put("roma", 1).put("roma_t", 1).put("trans", 1).put("trans_t", 0).put("type", 0),
                requireLogin = false,
                liteAnonymous = true,
            )
        }.getOrNull()
        // QQ's word-timed stream is encrypted QRC. The previous implementation
        // only looked for YRC, so QQ songs with word timing were always rendered as LRC.
        val qrcLines = listOf("qrc", "lyric", "yrc").asSequence()
            .mapNotNull { key -> firstText(modern, key).takeIf(String::isNotBlank) }
            .mapNotNull(::decodeQrcPayload)
            .map(::parseQrc)
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        val wordLines = parseYrc(decodeBase64Text(firstText(modern, "yrc")))
        if (qrcLines.isNotEmpty()) lines = qrcLines
        else if (wordLines.isNotEmpty()) lines = wordLines
        else if (lines.isEmpty()) lines = parseLrc(decodeBase64Text(firstText(modern, "lyric", "qrc")))
        val translations = parseLrc(decodeBase64Text(firstText(modern, "trans")))
        val romanizationText = decodeBase64Text(firstText(modern, "roma"))
        val romanizations = parseQrc(romanizationText).ifEmpty { parseLrc(romanizationText) }
        if (lines.isEmpty()) return lines
        return lines.map { line ->
            val translated = translations.minByOrNull { kotlin.math.abs(it.startMs - line.startMs) }
                ?.takeIf { kotlin.math.abs(it.startMs - line.startMs) <= 120 }
                ?.text.orEmpty()
            val romanized = romanizations.minByOrNull { kotlin.math.abs(it.startMs - line.startMs) }
                ?.takeIf { kotlin.math.abs(it.startMs - line.startMs) <= 120 }
                ?.text.orEmpty()
            if (translated.isBlank() && romanized.isBlank()) line
            else line.copy(translation = translated, romanization = romanized)
        }
    }

    private suspend fun loadTrackDetails(id: Long): JSONObject {
        val current = trackDocument(id)
        val mid = firstText(current, "songmid", "mid")
        if (mid.isBlank()) return current
        val data = rpcData(
            "music.pf_song_detail_svr",
            "get_song_detail_yqq",
            JSONObject().put("song_type", 0).put("song_mid", mid),
            requireLogin = hasSession,
            webAnonymous = !hasSession,
        )
        val detail = data.optJSONObject("track_info") ?: data.optJSONObject("trackInfo") ?: data
        val merged = JSONObject(current.toString())
        detail.keys().forEach { key -> merged.put(key, detail.opt(key)) }
        tracks[id] = merged
        return merged
    }

    private suspend fun requestStream(mid: String, mediaMid: String, quality: Quality): Stream {
        val authenticated = hasSession
        val filename = filenameFor(quality, mid, mediaMid)
        val param = JSONObject()
            .put("filename", JSONArray().put(filename))
            .put("guid", UUID.randomUUID().toString().replace("-", ""))
            .put("songmid", JSONArray().put(mid))
            .put("songtype", JSONArray().put(0))
            .put("uin", if (authenticated) loginUin(credential()) else "0")
            .put("ctx", 0)
        if (!authenticated) param.put("loginflag", 1).put("platform", "20")
        val data = rpcData(
            if (authenticated) "music.vkey.GetVkey" else "vkey.GetVkeyServer",
            if (authenticated) "UrlGetVkey" else "CgiGetVkey",
            param,
            requireLogin = authenticated,
            webAnonymous = !authenticated,
        )
        val info = data.optJSONArray("midurlinfo")?.objects()?.firstOrNull {
            firstText(it, "songmid", "mid") == mid
        } ?: data.optJSONArray("midurlinfo")?.optJSONObject(0)
        val purl = firstText(info, "purl", "url")
        val resultCode = info?.optInt("result", 0) ?: 0
        if (resultCode != 0 || purl.isBlank()) {
            throw MusicApiException("QQ 音乐没有返回可播放地址（${if (resultCode == 0) 40000 else resultCode}）",
                if (resultCode == 0) 40000 else resultCode)
        }
        val sip = data.optJSONArray("sip")?.let { array ->
            (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf(String::isNotBlank) }
                .firstOrNull { it.startsWith("http", ignoreCase = true) && !it.contains("ws.") }
        }.orEmpty()
        val base = sip.ifBlank { "https://sjy6.stream.qqmusic.qq.com/" }
            .replaceFirst("http://", "https://")
        val rawUrl = (if (purl.startsWith("http", ignoreCase = true)) purl
            else if (purl.startsWith("//")) "https:$purl"
            else base.trimEnd('/') + "/" + purl.trimStart('/')).replaceFirst("http://", "https://")
        val vkey = firstText(info, "vkey", "key")
        val url = if (vkey.isBlank() || rawUrl.contains("vkey=")) rawUrl else {
            Uri.parse(rawUrl).buildUpon().appendQueryParameter("vkey", vkey).build().toString()
        }
        val actual = qualityFromFilename(firstText(info, "filename").ifBlank { purl }) ?: quality
        return Stream(url, actual.label, actual)
    }

    fun newOAuthState(): String = UUID.randomUUID().toString().replace("-", "")

    fun wechatAuthorizationUrl(state: String): String {
        val redirect = Uri.parse("https://y.qq.com/portal/wx_redirect.html").buildUpon()
            .appendQueryParameter("login_type", "2")
            .appendQueryParameter("surl", "https://y.qq.com/").build().toString()
        return Uri.parse("https://open.weixin.qq.com/connect/qrconnect").buildUpon()
            .appendQueryParameter("appid", "wx48db31d50e334801")
            .appendQueryParameter("redirect_uri", redirect)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", "snsapi_login")
            .appendQueryParameter("state", state).build().toString() + "#wechat_redirect"
    }

    fun authorizationUrl(state: String, mobile: Boolean, loginType: Int = 1): String {
        val redirect = Uri.parse("https://y.qq.com/portal/wx_redirect.html").buildUpon()
            .appendQueryParameter("login_type", loginType.toString())
            .appendQueryParameter("surl", "https://y.qq.com/").build().toString()
        return Uri.parse("https://graph.qq.com/oauth2.0/authorize").buildUpon()
            .appendQueryParameter("client_id", "100497308")
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", "get_user_info,get_app_friends")
            .appendQueryParameter("state", state)
            .appendQueryParameter("redirect_uri", redirect)
            .apply { if (mobile) appendQueryParameter("display", "mobile") }
            .build().toString()
    }

    suspend fun exchangeOAuthCode(code: String): String = exchangeCode(code, wechat = false)
    suspend fun exchangeWechatOAuthCode(code: String): String = exchangeCode(code, wechat = true)

    fun ptloginQrUrl(): String = "https://xui.ptlogin2.qq.com/ssl/ptqrshow?appid=716027609&e=2&l=M&s=3&d=72&v=4&t=${Math.random()}&daid=383&pt_3rd_aid=100497308&u1=${Uri.encode("https://graph.qq.com/oauth2.0/login_jump")}"

    suspend fun pollPtloginQr(qrsig: String): PtloginQrPoll {
        val url = "https://xui.ptlogin2.qq.com/ssl/ptqrlogin?u1=${Uri.encode("https://graph.qq.com/oauth2.0/login_jump")}&from_ui=1&aid=716027609&daid=383&pt_3rd_aid=100497308&ptqrtoken=${ptqrToken(qrsig)}"
        val body = get(url, mapOf(
            "Cookie" to "qrsig=$qrsig",
            "Referer" to "https://xui.ptlogin2.qq.com/",
        ))
        val match = Regex("ptuiCB\\('([0-9]+)'\\s*,\\s*'[^']*'\\s*,\\s*'([^']*)'").find(body)
        val code = match?.groupValues?.getOrNull(1).orEmpty()
        val callback = match?.groupValues?.getOrNull(2).orEmpty().replace("\\'", "'")
        return when (code) {
            "0" -> PtloginQrPoll("done", callback, "扫码成功")
            "65" -> PtloginQrPoll("refresh", message = "二维码已失效")
            "66" -> PtloginQrPoll("waiting", message = "请使用手机 QQ 扫描二维码")
            "67" -> PtloginQrPoll("confirm", message = "已扫码，请在手机 QQ 确认登录")
            else -> PtloginQrPoll("error", message = "QQ 扫码状态异常")
        }
    }

    suspend fun exchangePtloginCredential(checkSigUrl: String, qrsig: String = ""): String {
        val check = rawGet(
            checkSigUrl,
            buildMap {
                if (qrsig.isNotBlank()) put("Cookie", "qrsig=$qrsig")
                put("Referer", "https://xui.ptlogin2.qq.com/")
            },
        )
        if (check.code !in 300..399) throw MusicApiException("QQ 扫码校验失败（HTTP ${check.code}）", check.code)
        val loginJump = check.location ?: throw MusicApiException("QQ 扫码没有返回登录跳转地址")
        val jumped = rawGet(loginJump)
        if (jumped.code !in 200..299) throw MusicApiException("QQ 登录跳转失败（HTTP ${jumped.code}）", jumped.code)
        val pSkey = cookieValue("graph.qq.com", "p_skey").orEmpty()
        val state = newOAuthState()
        val redirect = Uri.parse("https://y.qq.com/portal/wx_redirect.html").buildUpon()
            .appendQueryParameter("login_type", "1").appendQueryParameter("surl", "https://y.qq.com/").build().toString()
        val authorized = rawPostForm(
            "https://graph.qq.com/oauth2.0/authorize",
            mapOf(
                "response_type" to "code",
                "client_id" to "100497308",
                "redirect_uri" to redirect,
                "scope" to "get_user_info,get_app_friends",
                "state" to state,
                "switch" to "",
                "from_ptlogin" to "1",
                "src" to "1",
                "update_auth" to "1",
                " openapi".trim() to "1010_1030",
                "g_tk" to gtk(pSkey).toString(),
                "auth_time" to System.currentTimeMillis().toString(),
                "ui" to UUID.randomUUID().toString(),
            ),
        )
        if (authorized.code !in 300..399) throw MusicApiException("QQ 授权跳转失败（HTTP ${authorized.code}）", authorized.code)
        val callback = authorized.location ?: throw MusicApiException("QQ 授权没有返回回调地址")
        val uri = Uri.parse(callback)
        if (uri.getQueryParameter("state") != state) throw MusicApiException("QQ 扫码状态校验失败")
        val code = uri.getQueryParameter("code").orEmpty()
        if (code.isBlank()) throw MusicApiException("QQ 扫码没有返回授权码")
        return exchangeOAuthCode(code)
    }

    private suspend fun exchangeCode(code: String, wechat: Boolean): String {
        if (code.isBlank()) throw MusicApiException("授权码为空，请重新登录")
        val param = JSONObject().put("code", code)
        if (wechat) param.put("strAppid", "wx48db31d50e334801")
        val request = JSONObject().put(
            "comm",
            JSONObject().put("ct", 24).put("cv", 0).put("platform", "yqq")
                .put("tmeLoginType", if (wechat) 1 else 2),
        )
            .put("req", JSONObject().put("module", if (wechat) "music.login.LoginServer" else "QQConnectLogin.LoginServer")
                .put("method", if (wechat) "Login" else "QQLogin").put("param", param))
        val root = postJson(
            "https://u.y.qq.com/cgi-bin/musicu.fcg",
            request,
            mapOf(
                "Origin" to "https://y.qq.com",
                "Referer" to "https://y.qq.com/",
                "Cookie" to "",
            ),
        )
        val req = root.optJSONObject("req") ?: root.optJSONObject("req_0") ?: root
        if (root.has("code") && root.optInt("code") != 0) {
            throw MusicApiException("QQ 音乐授权失败（错误码 ${root.optInt("code")}）", 401)
        }
        if (req !== root && req.has("code") && req.optInt("code") != 0) {
            throw MusicApiException("QQ 音乐授权失败（错误码 ${req.optInt("code")}）", 401)
        }
        val data = req.optJSONObject("data") ?: throw MusicApiException("QQ 音乐没有返回登录凭据", 401)
        val fields = data.keys().asSequence().associateWith { data.opt(it) }
        val credential = JSONObject()
        normalizeQqOAuthCredential(fields, if (wechat) 1 else 2).forEach { (key, value) ->
            credential.put(key, value)
        }
        return credential.toString()
    }

    private suspend fun rpcData(
        module: String,
        method: String,
        param: JSONObject,
        requireLogin: Boolean = true,
        liteAnonymous: Boolean = false,
        webAnonymous: Boolean = false,
    ): JSONObject {
        val credential = if (requireLogin) credential() else null
        val comm = when {
            liteAnonymous -> liteAnonymousComm()
            webAnonymous -> JSONObject().put("ct", 24).put("cv", 0)
            else -> deviceContext.androidComm(device, credential)
        }
        if (webAnonymous) {
            comm.put("format", "json").put("uin", credential?.let(::loginUin) ?: "0")
        } else {
            comm.put("uin", credential?.let(::loginUin) ?: "0")
        }
        val request = JSONObject().put("comm", comm)
            .put("req_0", JSONObject().put("module", module).put("method", method).put("param", param))
        val headers = when {
            liteAnonymous -> mapOf("Referer" to "https://y.qq.com/", "Cookie" to "tmeLoginType=-1", "User-Agent" to "okhttp/3.14.9")
            webAnonymous -> mapOf("Referer" to "https://y.qq.com/", "User-Agent" to "Mozilla/5.0")
            else -> mapOf("Referer" to "https://y.qq.com/", "User-Agent" to deviceContext.userAgent(device))
        }
        val root = postJson("https://u.y.qq.com/cgi-bin/musicu.fcg", request, headers)
        val response = root.optJSONObject("req_0") ?: root.optJSONObject("req") ?: root
        val code = response.optInt("code", root.optInt("code", 0))
        if (code != 0) throw MusicApiException("QQ 音乐请求失败（$code）", code)
        val data = response.optJSONObject("data") ?: JSONObject()
        if (data.has("code") && data.optInt("code", 0) != 0) {
            val businessCode = data.optInt("code")
            throw MusicApiException("QQ 音乐请求失败（$businessCode）", businessCode)
        }
        return data
    }

    private fun liteAnonymousComm(): JSONObject = JSONObject()
        .put("ct", 11).put("cv", "1003006").put("v", "1003006")
        .put("tmeAppID", "qqmusiclight").put("nettype", "NETWORK_WIFI")
        .put("udid", "0").put("uid", "0")

    private fun searchId(): String = buildString {
        append((1..9).random())
        repeat(17) { append((0..9).random()) }
    }

    private data class RawHttpResult(val code: Int, val location: String?, val body: String)

    private suspend fun rawGet(url: String, headers: Map<String, String> = emptyMap()): RawHttpResult = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        client.newCall(builder.get().build()).execute().use { response ->
            RawHttpResult(response.code, response.header("Location"), response.body?.string().orEmpty())
        }
    }

    private suspend fun rawPostForm(url: String, values: Map<String, String>): RawHttpResult = withContext(Dispatchers.IO) {
        val form = FormBody.Builder().apply { values.forEach { (name, value) -> add(name, value) } }.build()
        val builder = Request.Builder().url(url).post(form)
        client.newCall(builder.build()).execute().use { response ->
            RawHttpResult(response.code, response.header("Location"), response.body?.string().orEmpty())
        }
    }

    private fun cookieValue(host: String, name: String): String? = synchronized(cookies) {
        cookies.values.flatten().firstOrNull { it.name == name && it.domain.removePrefix(".") == host }?.value
    }

    private suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", deviceContext.userAgent(device))
        }
        if (headers.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            storedCookieHeader().takeIf(String::isNotBlank)?.let { builder.header("Cookie", it) }
        }
        client.newCall(builder.get().build()).execute().use { response ->
            if (!response.isSuccessful) throw MusicApiException("QQ 音乐请求失败（HTTP ${response.code}）", response.code)
            response.body?.string().orEmpty()
        }
    }

    private suspend fun postJson(
        url: String,
        body: JSONObject,
        headers: Map<String, String> = emptyMap(),
        contentType: String = "application/json; charset=utf-8",
    ): JSONObject = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        if (headers.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            storedCookieHeader().takeIf(String::isNotBlank)?.let { builder.header("Cookie", it) }
        }
        val request = builder.post(body.toString().toRequestBody(contentType.toMediaType())).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw MusicApiException("QQ 音乐请求失败（HTTP ${response.code}）", response.code)
            JSONObject(response.body?.string().orEmpty())
        }
    }

    private fun credential(): JSONObject = store.read()?.let(::JSONObject) ?: throw MusicApiException("请先登录 QQ 音乐", 401)

    private fun loginUin(value: JSONObject): String =
        firstText(value, "str_musicid", "musicid", "uin").ifBlank { "0" }

    private fun credentialEncryptedUin(): String {
        val saved = credential()
        return firstText(saved, "encryptUin", "encrypt_uin", "encryptuin")
    }

    private fun storedCookieHeader(): String {
        val value = runCatching { store.read() }.getOrNull() ?: return ""
        val saved = runCatching { JSONObject(value) }.getOrNull() ?: return ""
        val id = loginUin(saved)
        val key = firstText(saved, "musickey", "qqmusic_key")
        if (id == "0" || key.isBlank()) return ""
        return "uin=$id; qqmusic_uin=$id; qm_keyst=$key; qqmusic_key=$key"
    }

    private fun gtk(value: String): Long {
        var hash = 5381L
        value.forEach { hash += (hash shl 5) + it.code }
        return hash and 0x7fffffff
    }

    private fun parseTrack(value: JSONObject): Track? {
        val mid = firstText(value, "songmid", "mid", "songMid", "songid").takeIf { it.isNotBlank() } ?: return null
        val id = stableId("qqmusic-track:$mid")
        tracks[id] = JSONObject(value.toString())
        val title = firstText(value, "songname", "title", "name").ifBlank { "未命名歌曲" }
        val credits = (value.optJSONArray("singer") ?: value.optJSONArray("artists")).objects().mapNotNull { item ->
            val name = firstText(item, "name", "title", "singername", "singerName", "singer_name").trim()
            if (name.isBlank()) null else name to firstText(item, "mid", "singer_mid", "singerMid", "singermid")
        }
        val artists = credits.joinToString(" / ") { it.first }
            .ifBlank { firstText(value, "singername", "singerName", "singer_name", "artist") }
        val album = value.optJSONObject("album") ?: value.optJSONObject("album_info")
        val albumName = firstText(album, "name", "title", "albumname", "albumName")
            .ifBlank { firstText(value, "albumname", "albumName", "album_name") }
        val albumMid = firstText(album, "mid", "album_mid", "albummid", "albumMid")
            .ifBlank { firstText(value, "albummid", "albumMid", "album_mid") }
        val pictureMid = firstText(album, "pmid", "pic_mid", "album_pic_mid")
            .ifBlank { firstText(value, "album_pic_mid", "pic_mid") }.ifBlank { albumMid }
        val file = value.optJSONObject("file") ?: value
        val duration = value.optLong("interval", value.optLong("duration", 0L)) * 1000
        val max = qualitiesFromFile(file).maxByOrNull { it.rank } ?: Quality.STANDARD
        val artwork = firstText(value, "coverUrl", "cover_url", "picurl")
            .ifBlank { firstText(album, "coverUrl", "cover_url", "picurl", "albumPicUrl") }
        val artistIds = credits.map { it.second }.ifEmpty {
            listOf(firstText(value, "singermid", "singer_mid", "singerMid"))
        }
        return Track(id, title, artists, albumName, normalizeUrl(artwork).ifBlank { coverUrl(pictureMid) },
            duration, max, mid, artistIds, albumId = albumMid)
    }

    private fun parsePlaylist(value: JSONObject, subscribed: Boolean): Playlist? {
        val name = firstText(value, "dissname", "dirName", "name", "title", "playlistName")
            .ifBlank { "未命名歌单" }
        val directoryId = firstText(value, "dirId", "dirid").toLongOrNull()
        val isFavorites = directoryId == 201L || name == "我喜欢" || name == "我喜欢的音乐"
        val native = firstText(value, "tid", "dissid", "dirId", "dirid", "id")
            .ifBlank { if (isFavorites) "201" else "" }.takeIf { it.isNotBlank() } ?: return null
        val id = if (isFavorites) FAVORITES_ID else stableId("qqmusic-playlist:$native")
        playlistsById[id] = JSONObject(value.toString()).put("__favorites", isFavorites)
        val creatorObject = value.optJSONObject("creator") ?: value.optJSONObject("Creator")
        val creator = firstText(value, "uin", "creator_uin", "creatorUin")
            .ifBlank { firstText(creatorObject, "uin", "creatorUin") }
            .removePrefix("o").toLongOrNull() ?: if (isFavorites) currentUin?.toLongOrNull() ?: 0L else 0L
        val coverObject = value.optJSONObject("cover")
        val cover = firstText(value, "bigpicUrl", "picUrl", "picurl", "coverUrl", "logo", "pic_mid", "albumPicUrl")
            .ifBlank { firstText(coverObject, "default_url", "big_url", "medium_url", "small_url", "url") }
        val count = value.optInt("songnum", value.optInt("songNum", value.optInt("song_count", value.optInt("trackCount", value.optInt("song_cnt")))))
        return Playlist(id, if (isFavorites) "我喜欢的音乐" else name, normalizeUrl(cover), count, creator, subscribed, isFavorites)
    }

    private fun playlistObjects(data: JSONObject): List<JSONObject> {
        val containers = listOfNotNull(data, data.optJSONObject("data"), data.optJSONObject("body"))
        for (container in containers) {
            val values = container.optJSONArray("v_playlist") ?: container.optJSONArray("playlist")
                ?: container.optJSONArray("list")
            if (values != null) return values.objects()
        }
        return emptyList()
    }

    private suspend fun legacyFavoritePlaylists(userId: String): List<JSONObject> = runCatching {
        val url = Uri.parse("https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg").buildUpon()
            .appendQueryParameter("ct", "20")
            .appendQueryParameter("cid", "205360956")
            .appendQueryParameter("userid", userId)
            .appendQueryParameter("reqtype", "3")
            .appendQueryParameter("sin", "0")
            .appendQueryParameter("ein", "99")
            .appendQueryParameter("format", "json")
            .build().toString()
        val body = JSONObject(get(url, mapOf("Referer" to "https://y.qq.com/")))
        if (body.optInt("code", 0) != 0) return@runCatching emptyList()
        val data = body.optJSONObject("data") ?: body
        data.optJSONArray("cdlist")?.objects().orEmpty()
    }.getOrElse { emptyList() }

    private suspend fun legacyCreatedPlaylists(userId: String): List<JSONObject> = runCatching {
        val url = Uri.parse("https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss").buildUpon()
            .appendQueryParameter("hostuin", userId)
            .appendQueryParameter("sin", "0")
            .appendQueryParameter("size", "100")
            .appendQueryParameter("format", "json")
            .build().toString()
        val body = JSONObject(get(url, mapOf("Referer" to "https://y.qq.com/")))
        if (body.optInt("code", 0) != 0) return@runCatching emptyList()
        val data = body.optJSONObject("data") ?: body
        data.optJSONArray("disslist")?.objects().orEmpty()
    }.getOrElse { emptyList() }

    private fun trackDocument(id: Long): JSONObject = tracks[id]?.let { JSONObject(it.toString()) }
        ?: throw MusicApiException("歌曲标识已过期，请重新搜索")

    private fun firstText(value: JSONObject?, vararg keys: String): String {
        if (value == null) return ""
        for (key in keys) {
            val text = value.opt(key)?.toString().orEmpty()
            if (text.isNotBlank() && text != "null") return text
        }
        return ""
    }

    private fun coverUrl(mid: String): String = when {
        mid.startsWith("http") -> normalizeUrl(mid)
        mid.isBlank() -> ""
        else -> "https://y.gtimg.cn/music/photo_new/T002R300x300M000$mid.jpg"
    }

    private fun normalizeUrl(value: String): String = when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("http://") -> value.replaceFirst("http://", "https://")
        else -> value
    }

    private fun filenameFor(quality: Quality, mid: String, mediaMid: String = mid): String = when (quality) {
        Quality.HIGHER -> "C400$mid$mediaMid.m4a"
        Quality.HIGH -> "M800$mid$mediaMid.mp3"
        Quality.LOSSLESS, Quality.HIRES, Quality.DOLBY, Quality.SKY, Quality.JYEFFECT -> "F000$mid$mediaMid.flac"
        Quality.MASTER -> "A000$mid$mediaMid.ape"
        else -> "M500$mid$mediaMid.mp3"
    }

    private fun qualitiesFromFile(file: JSONObject): List<Quality> {
        val available = linkedSetOf<Quality>()
        fun addIfPresent(quality: Quality, vararg keys: String) {
            if (keys.any { file.optLong(it, 0L) > 0L }) available += quality
        }
        addIfPresent(Quality.HIGHER, "size_96aac", "size_192aac", "size_96", "size_192", "size_c400")
        addIfPresent(Quality.STANDARD, "size_128mp3", "size_128")
        addIfPresent(Quality.HIGH, "size_320mp3", "size_320")
        addIfPresent(Quality.LOSSLESS, "size_flac")
        addIfPresent(Quality.MASTER, "size_ape")
        return Quality.entries.filter(available::contains)
    }

    private fun qualityFromFilename(value: String): Quality? {
        val filename = value.substringBefore('?').substringAfterLast('/').uppercase()
        return when {
            filename.startsWith("C400") -> Quality.HIGHER
            filename.startsWith("M500") -> Quality.STANDARD
            filename.startsWith("M800") -> Quality.HIGH
            filename.startsWith("F000") -> Quality.LOSSLESS
            filename.startsWith("A000") -> Quality.MASTER
            else -> null
        }
    }

    private fun ptqrToken(qrsig: String): Int {
        var hash = 0
        qrsig.forEach { hash += (hash shl 5) + it.code }
        return hash and 0x7fffffff
    }

    private fun parseYrc(text: String): List<LyricLine> = buildList {
        val lineTag = Regex("^\\[(\\d+),(\\d+)]")
        val wordTag = Regex("\\((\\d+),(\\d+),[^)]*\\)")
        text.lineSequence().forEach { raw ->
            val line = raw.trim().removePrefix("\uFEFF")
            val header = lineTag.find(line) ?: return@forEach
            val start = header.groupValues[1].toLongOrNull() ?: return@forEach
            val duration = header.groupValues[2].toLongOrNull() ?: return@forEach
            val body = line.substring(header.range.last + 1)
            val tags = wordTag.findAll(body).toList()
            if (tags.isEmpty()) return@forEach
            val words = buildList {
                tags.forEachIndexed { index, tag ->
                    val wordStart = tag.groupValues[1].toLongOrNull() ?: return@forEachIndexed
                    val wordDuration = tag.groupValues[2].toLongOrNull() ?: return@forEachIndexed
                    val wordText = body.substring(tag.range.last + 1, tags.getOrNull(index + 1)?.range?.first ?: body.length)
                    if (wordText.isNotEmpty() && wordDuration > 0L) {
                        add(LyricWord(wordStart, wordStart + wordDuration, wordText))
                    }
                }
            }
            val lineText = wordTag.replace(body, "").trim()
            if (lineText.isNotEmpty() && words.isNotEmpty() && duration > 0L) {
                add(LyricLine(start, start + duration, lineText, words.sortedBy { it.startMs }))
            }
        }
    }.sortedBy { it.startMs }

    private fun parseQrc(text: String): List<LyricLine> = buildList {
        val source = extractQrcPayload(text)
        val linePattern = Regex("^\\[(\\d+),(\\d+)](.*)$")
        val wordPattern = Regex("([^()]*)\\((\\d+),(\\d+)(?:,[^)]*)?\\)")
        source.lineSequence().forEach { raw ->
            val line = raw.trim().removePrefix("\uFEFF")
            val header = linePattern.find(line) ?: return@forEach
            val start = header.groupValues[1].toLongOrNull() ?: return@forEach
            val duration = header.groupValues[2].toLongOrNull() ?: return@forEach
            if (duration <= 0L) return@forEach
            val words = wordPattern.findAll(header.groupValues[3]).mapNotNull { match ->
                val word = match.groupValues[1]
                val wordStart = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                val wordDuration = match.groupValues[3].toLongOrNull() ?: return@mapNotNull null
                if (word.isEmpty() || wordDuration <= 0L) null
                else LyricWord(wordStart, wordStart + wordDuration, word)
            }.toList()
            val content = words.joinToString(separator = "") { it.text }.trim()
            if (content.isNotEmpty() && words.isNotEmpty()) {
                add(LyricLine(start, start + duration, content, words.sortedBy { it.startMs }))
            }
        }
    }.sortedBy { it.startMs }

    /** QQ returns QRC as base64-wrapped hex or as an already decoded XML envelope. */
    private fun decodeQrcPayload(value: String): String? {
        val raw = value.trim()
        if (raw.isBlank()) return null
        val candidates = linkedSetOf<String>()
        candidates += raw
        runCatching {
            val bytes = android.util.Base64.decode(raw, android.util.Base64.DEFAULT)
            candidates += bytes.toString(Charsets.UTF_8).trim()
            candidates += bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
        candidates.forEach { candidate ->
            val plain = when {
                candidate.startsWith("[") || candidate.contains("<QrcInfos", ignoreCase = true) -> candidate
                else -> QrcDecoder.decryptHex(candidate)
            } ?: return@forEach
            val extracted = extractQrcPayload(plain)
            if (extracted.startsWith("[")) return extracted
        }
        return null
    }

    private fun extractQrcPayload(value: String): String {
        val cdata = Regex("<!\\[CDATA\\[(.*?)\\]\\]>", setOf(RegexOption.DOT_MATCHES_ALL))
            .find(value)?.groupValues?.getOrNull(1)
        val attribute = Regex("LyricContent=\"([^\"]*)\"").find(value)?.groupValues?.getOrNull(1)
        val result = cdata ?: attribute ?: value
        return result.replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
            .replace("&#10;", "\n").replace("&#13;", "\r")
            .replace("&#xA;", "\n", ignoreCase = true).replace("&#xD;", "\r", ignoreCase = true).trim()
    }

    private fun parseLrc(text: String): List<LyricLine> {
        val regex = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:\\.(\\d{1,3}))?]([^\\r\\n]*)")
        val rows = regex.findAll(text).map { match ->
            val minutes = match.groupValues[1].toLong()
            val seconds = match.groupValues[2].toLong()
            val millis = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0
            minutes * 60_000 + seconds * 1_000 + millis to match.groupValues[4].trim()
        }.toList().sortedBy { it.first }
        return rows.mapIndexed { index, (start, line) -> LyricLine(start, rows.getOrNull(index + 1)?.first ?: start + 5_000, line) }
    }

    private fun decodeBase64Text(value: String): String {
        if (value.isBlank()) return ""
        return runCatching {
            String(android.util.Base64.decode(value, android.util.Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault(value)
    }

    private fun stableId(value: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return (ByteBuffer.wrap(digest, 0, Long.SIZE_BYTES).long and Long.MAX_VALUE).coerceAtLeast(1)
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    companion object {
        const val FAVORITES_ID = Long.MIN_VALUE + 17
        const val DAILY_ID = Long.MIN_VALUE + 18
        private val PLAYBACK_RETRY_CODES = setOf(40000, 402, 404, 405, 104003)
        private val SEARCH_RETRY_CODES = setOf(2001)
    }
}
