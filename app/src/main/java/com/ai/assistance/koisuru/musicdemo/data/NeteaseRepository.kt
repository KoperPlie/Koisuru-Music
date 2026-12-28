package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import android.util.Log
import com.ai.assistance.koisuru.musicdemo.Account
import com.ai.assistance.koisuru.musicdemo.ListeningRecord
import com.ai.assistance.koisuru.musicdemo.CatalogDetails
import com.ai.assistance.koisuru.musicdemo.MusicAlbum
import com.ai.assistance.koisuru.musicdemo.MusicArtist
import com.ai.assistance.koisuru.musicdemo.MusicPlatform
import com.ai.assistance.koisuru.musicdemo.SearchSuggestions
import com.ai.assistance.koisuru.musicdemo.Track
import com.ai.assistance.koisuru.musicdemo.Playlist
import com.ai.assistance.koisuru.musicdemo.LyricLine
import com.ai.assistance.koisuru.musicdemo.LyricWord
import com.ai.assistance.koisuru.musicdemo.Quality
import com.ai.assistance.koisuru.musicdemo.Stream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.LinkedHashSet
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

class MusicApiException(
    message: String,
    val code: Int? = null,
    cause: Throwable? = null,
) : IOException(message, cause)

/** Uses the account's official web session and ordinary HTTPS API requests. */
class NeteaseRepository(context: Context) : MusicRepository {
    private val store = CredentialStore(context)
    private val sessionLock = Any()
    private val likeMutationMutex = Mutex()
    @Volatile private var lastLikeMutationAtMs = 0L
    @Volatile private var likeCooldownUntilMs = 0L
    private var generation = 0L
    private var loadedSession = false
    private var sessionCookies: Map<String, String> = emptyMap()
    private var cachedAccountId: Long? = null
    private var cachedPlaylistsGeneration: Long? = null
    private var cachedPlaylistsUserId: Long? = null
    private var cachedPlaylists: List<Playlist> = emptyList()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override val hasSession: Boolean
        get() = synchronized(sessionLock) {
            if (loadedSession) !sessionCookies[AUTH_COOKIE].isNullOrBlank() else store.hasCredential
        }

    fun saveCookies(cookie: String) {
        val parsed = parseCookieHeader(cookie)
        require(!parsed[AUTH_COOKIE].isNullOrBlank()) { "网易云登录尚未完成，请在官方页面完成登录" }
        val fingerprinted = ensureFingerprint(parsed)
        synchronized(sessionLock) {
            likeCooldownUntilMs = 0L
            lastLikeMutationAtMs = 0L
            generation += 1
            clearAccountCache()
            loadedSession = true
            sessionCookies = emptyMap()
            persistCookies(fingerprinted)
            sessionCookies = fingerprinted
        }
    }

    override fun saveCredential(value: String) = saveCookies(value)

    override fun clearSession() {
        synchronized(sessionLock) {
            likeCooldownUntilMs = 0L
            lastLikeMutationAtMs = 0L
            generation += 1
            clearAccountCache()
            loadedSession = true
            sessionCookies = emptyMap()
            try {
                store.clear()
            } catch (error: IOException) {
                throw MusicApiException(error.message ?: "登录凭据清理失败，请重试退出登录", cause = error)
            }
        }
    }

    override suspend fun account(): Account {
        val accountGeneration = currentGeneration()
        val root = request("/api/nuser/account/get", requireLogin = true, expectedGeneration = accountGeneration)
        val profile = root.optJSONObject("profile")
            ?: throw MusicApiException("网易云登录已过期，请重新登录", 301)
        val id = profile.optLong("userId")
        if (id <= 0) throw MusicApiException("网易云登录已过期，请重新登录", 301)
        synchronized(sessionLock) {
            if (generation == accountGeneration) cachedAccountId = id
        }
        return Account(id, profile.text("nickname"), imageUrl(profile.text("avatarUrl")))
    }

    override suspend fun recommended(): List<Playlist> {
        val root = request(
            "/api/personalized/playlist",
            mapOf("limit" to "30", "total" to "true", "n" to "1000"),
        )
        return parsePlaylists(root.optJSONArray("result")
            ?: throw MusicApiException("网易云未返回推荐歌单，请稍后重试"))
    }

    override suspend fun dailyPlaylists(): List<Playlist> {
        val root = request("/api/v1/discovery/recommend/resource", requireLogin = true)
        return parsePlaylists(root.optJSONArray("recommend")
            ?: throw MusicApiException("网易云未返回每日推荐歌单，请稍后重试"))
    }

    override suspend fun dailyTracks(): List<Track> {
        val root = request("/api/v3/discovery/recommend/songs", mapOf("afresh" to "false"), requireLogin = true)
        val songs = root.optJSONObject("data")?.optJSONArray("dailySongs") ?: root.optJSONArray("recommend")
            ?: throw MusicApiException("网易云未返回每日推荐歌曲，请稍后重试")
        return buildList { songs.forEachObject { item -> parseTrack(item)?.let(::add) } }
    }

    /** Returns the IDs in the logged-in account's "Liked Songs" list. */
    override suspend fun likedIds(userId: Long): Set<Long> {
        require(userId > 0)
        val accountGeneration = currentGeneration()
        requireCurrentUser(userId, accountGeneration)
        val root = request(
            "/api/song/like/get",
            mapOf("uid" to "$userId"),
            requireLogin = true,
            expectedGeneration = accountGeneration,
        )
        val ids = root.optJSONArray("ids") ?: root.optJSONObject("data")?.optJSONArray("ids")
            ?: throw MusicApiException("网易云未返回喜欢歌曲列表，请稍后重新同步")
        val result = LinkedHashSet<Long>(ids.length())
        for (index in 0 until ids.length()) {
            val value = ids.opt(index)
            val id = when (value) {
                is Number -> value.toLong()
                is String -> value.toLongOrNull()
                is JSONObject -> value.optLong("id").takeIf { it > 0 }
                else -> null
            }
            if (id == null || id <= 0) {
                throw MusicApiException("网易云返回的喜欢歌曲列表格式无效，请稍后重新同步")
            }
            result += id
        }
        checkSession(accountGeneration)
        return result
    }

    /** Likes or unlikes one track for the current logged-in account. */
    override suspend fun setLiked(trackId: Long, liked: Boolean) {
        likeMutationMutex.withLock {
            require(trackId > 0)
            val accountGeneration = currentGeneration()
            val now = System.currentTimeMillis()
            if (now < likeCooldownUntilMs) {
                val seconds = ((likeCooldownUntilMs - now + 999) / 1000).coerceAtLeast(1)
                throw MusicApiException("网易云刚刚限制了点赞操作，请等待约 ${seconds} 秒后重试", -460)
            }
            val spacing = lastLikeMutationAtMs + 900 - now
            if (spacing > 0) delay(spacing)
            lastLikeMutationAtMs = System.currentTimeMillis()
            try {
                val root = request(
                    "/api/radio/like",
                    mapOf(
                        "alg" to "itembased",
                        "trackId" to "$trackId",
                        "like" to liked.toString(),
                        "time" to "3",
                    ),
                    requireLogin = true,
                    expectedGeneration = accountGeneration,
                    weapi = true,
                )
                ensureMutationSucceeded(root, if (liked) "喜欢歌曲" else "取消喜欢歌曲")
                checkSession(accountGeneration)
                likeCooldownUntilMs = 0L
            } catch (error: MusicApiException) {
                if (error.code == -460 || error.code == 429) {
                    likeCooldownUntilMs = System.currentTimeMillis() + 20_000L
                }
                throw error
            }
        }
    }

    /** Adds one track to a playlist owned by the logged-in account. */
    override suspend fun addTrack(playlistId: Long, trackId: Long) {
        require(playlistId > 0)
        require(trackId > 0)
        val accountGeneration = currentGeneration()
        val ownedPlaylist = synchronized(sessionLock) {
            if (generation != accountGeneration) throw CancellationException("网易云账号已切换，已取消旧请求")
            val knownUserId = cachedAccountId
                ?: throw MusicApiException("请先同步网易云账号和歌单，再添加歌曲")
            if (cachedPlaylistsGeneration != accountGeneration || cachedPlaylistsUserId != knownUserId) {
                throw MusicApiException("请先同步网易云歌单，再添加歌曲")
            }
            cachedPlaylists.firstOrNull { it.id == playlistId && it.creatorId == knownUserId }
        }
        val playlist = ownedPlaylist ?: throw MusicApiException("只能添加歌曲到当前网易云账号创建的歌单")
        if (playlist.isFavorites) {
            throw MusicApiException("请使用喜欢按钮管理“我喜欢的音乐”列表")
        }
        if (playlist.subscribed) throw MusicApiException("不能添加歌曲到已收藏的网易云歌单")
        val root = request(
            "/api/playlist/manipulate/tracks",
            mapOf(
                "op" to "add",
                "pid" to "$playlistId",
                "trackIds" to JSONArray().put("$trackId").toString(),
                "imme" to "true",
            ),
            requireLogin = true,
            expectedGeneration = accountGeneration,
        )
        ensureMutationSucceeded(root, "添加到歌单")
        checkSession(accountGeneration)
    }

    override suspend fun removeTrack(playlistId: Long, trackId: Long) {
        require(playlistId > 0)
        require(trackId > 0)
        val accountGeneration = currentGeneration()
        val ownedPlaylist = ownedPlaylistForMutation(playlistId, accountGeneration)
        if (ownedPlaylist.isFavorites) throw MusicApiException("请使用喜欢按钮管理“我喜欢的音乐”列表")
        if (ownedPlaylist.subscribed) throw MusicApiException("不能从已收藏的网易云歌单移除歌曲")
        val root = request(
            "/api/playlist/manipulate/tracks",
            mapOf(
                "op" to "del",
                "pid" to "$playlistId",
                "trackIds" to JSONArray().put("$trackId").toString(),
                "imme" to "true",
            ),
            requireLogin = true,
            expectedGeneration = accountGeneration,
        )
        ensureMutationSucceeded(root, "从歌单移除歌曲")
        checkSession(accountGeneration)
    }

    override suspend fun createPlaylist(name: String, isPrivate: Boolean): Playlist {
        val title = name.trim().take(80)
        if (title.isBlank()) throw MusicApiException("歌单名称不能为空")
        val accountGeneration = currentGeneration()
        val root = request(
            "/api/playlist/create",
            mapOf("name" to title, "privacy" to if (isPrivate) "10" else "0", "type" to "NORMAL"),
            requireLogin = true,
            expectedGeneration = accountGeneration,
        )
        ensureMutationSucceeded(root, "创建歌单")
        val item = root.optJSONObject("playlist") ?: root.optJSONObject("data")
        val created = item?.let { parsePlaylists(JSONArray().put(it)).firstOrNull() }
        clearPlaylistCache()
        checkSession(accountGeneration)
        return created ?: Playlist(
            id = root.optLong("id"),
            name = title,
            creatorId = cachedAccountId ?: 0L,
        ).also { if (it.id <= 0) throw MusicApiException("网易云未返回新歌单标识") }
    }

    override suspend fun renamePlaylist(playlistId: Long, name: String) {
        require(playlistId > 0)
        val title = name.trim().take(80)
        if (title.isBlank()) throw MusicApiException("歌单名称不能为空")
        val accountGeneration = currentGeneration()
        val playlist = ownedPlaylistForMutation(playlistId, accountGeneration)
        if (playlist.isFavorites || playlist.subscribed) throw MusicApiException("只能修改当前账号创建的歌单")
        val root = request(
            "/api/playlist/update/name",
            mapOf("id" to "$playlistId", "name" to title),
            requireLogin = true,
            expectedGeneration = accountGeneration,
        )
        ensureMutationSucceeded(root, "重命名歌单")
        clearPlaylistCache()
        checkSession(accountGeneration)
    }

    override suspend fun deletePlaylist(playlistId: Long) {
        require(playlistId > 0)
        val accountGeneration = currentGeneration()
        val playlist = ownedPlaylistForMutation(playlistId, accountGeneration)
        if (playlist.isFavorites || playlist.subscribed) throw MusicApiException("只能删除当前账号创建的歌单")
        val root = request(
            "/api/playlist/delete",
            mapOf("id" to "$playlistId"),
            requireLogin = true,
            expectedGeneration = accountGeneration,
        )
        ensureMutationSucceeded(root, "删除歌单")
        clearPlaylistCache()
        checkSession(accountGeneration)
    }

    override suspend fun setPlaylistSubscribed(playlistId: Long, subscribed: Boolean) {
        require(playlistId > 0)
        val accountGeneration = currentGeneration()
        val root = request(
            "/api/playlist/subscribe",
            mapOf("id" to "$playlistId", "t" to if (subscribed) "1" else "0"),
            requireLogin = true,
            expectedGeneration = accountGeneration,
        )
        ensureMutationSucceeded(root, if (subscribed) "收藏歌单" else "取消收藏歌单")
        clearPlaylistCache()
        checkSession(accountGeneration)
    }

    private suspend fun ownedPlaylistForMutation(playlistId: Long, accountGeneration: Long): Playlist {
        val knownUserId = synchronized(sessionLock) {
            if (generation != accountGeneration) throw CancellationException("网易云账号已切换，已取消旧请求")
            cachedAccountId ?: throw MusicApiException("请先同步网易云账号和歌单")
        }
        val cached = synchronized(sessionLock) {
            if (cachedPlaylistsGeneration == accountGeneration && cachedPlaylistsUserId == knownUserId) {
                cachedPlaylists.firstOrNull { it.id == playlistId }
            } else null
        }
        val playlist = cached ?: playlists(knownUserId, accountGeneration).firstOrNull { it.id == playlistId }
        if (playlist == null || playlist.creatorId != knownUserId) {
            throw MusicApiException("只能修改当前网易云账号创建的歌单")
        }
        return playlist
    }

    override suspend fun playlists(userId: Long): List<Playlist> {
        require(userId > 0)
        return playlists(userId, currentGeneration())
    }

    private suspend fun playlists(userId: Long, accountGeneration: Long): List<Playlist> {
        requireCurrentUser(userId, accountGeneration)
        val all = linkedMapOf<Long, Playlist>()
        var offset = 0
        while (true) {
            val root = request(
                "/api/user/playlist",
                mapOf("uid" to "$userId", "limit" to "$PLAYLIST_PAGE_SIZE", "offset" to "$offset", "includeVideo" to "false"),
                requireLogin = true,
                expectedGeneration = accountGeneration,
            )
            val page = root.optJSONArray("playlist")
                ?: throw MusicApiException("网易云未返回歌单列表，请稍后重新同步")
            val before = all.size
            for (index in 0 until page.length()) {
                val item = page.optJSONObject(index) ?: continue
                val id = item.optLong("id")
                if (id > 0) {
                    all[id] = Playlist(
                        id = id,
                        name = item.text("name"),
                        coverUrl = imageUrl(item.text("coverImgUrl")),
                        trackCount = item.optInt("trackCount").coerceAtLeast(0),
                        creatorId = item.optJSONObject("creator")?.optLong("userId") ?: 0,
                        subscribed = item.optBoolean("subscribed"),
                        isFavorites = item.optInt("specialType") == 5,
                    )
                }
            }
            if (page.length() == 0 || (root.has("more") && !root.optBoolean("more")) || page.length() < PLAYLIST_PAGE_SIZE) break
            if (all.size == before) throw MusicApiException("网易云歌单分页没有更新，已保留原有歌单，请稍后重新同步")
            offset += page.length()
        }
        val result = all.values.toList()
        checkSession(accountGeneration)
        synchronized(sessionLock) {
            if (generation == accountGeneration && cachedAccountId == userId) {
                cachedPlaylistsGeneration = accountGeneration
                cachedPlaylistsUserId = userId
                cachedPlaylists = result
            }
        }
        return result
    }

    private suspend fun requireCurrentUser(userId: Long, accountGeneration: Long) {
        val currentUserId = currentUserId(accountGeneration)
        if (userId != currentUserId) {
            throw MusicApiException("网易云账号已切换，请同步当前账号后重试", 301)
        }
    }

    private suspend fun currentUserId(accountGeneration: Long): Long {
        synchronized(sessionLock) {
            if (generation != accountGeneration) throw CancellationException("网易云账号已切换，已取消旧请求")
            cachedAccountId?.let { return it }
        }
        val profile = request(
            "/api/nuser/account/get",
            requireLogin = true,
            expectedGeneration = accountGeneration,
        ).optJSONObject("profile") ?: throw MusicApiException("网易云登录已过期，请重新登录", 301)
        val id = profile.optLong("userId")
        if (id <= 0) throw MusicApiException("网易云登录已过期，请重新登录", 301)
        synchronized(sessionLock) {
            if (generation != accountGeneration) throw CancellationException("网易云账号已切换，已取消旧请求")
            cachedAccountId = id
        }
        return id
    }

    private fun clearAccountCache() {
        cachedAccountId = null
        clearPlaylistCache()
    }

    private fun clearPlaylistCache() {
        cachedPlaylistsGeneration = null
        cachedPlaylistsUserId = null
        cachedPlaylists = emptyList()
    }

    override suspend fun playlistTracks(id: Long): List<Track> {
        require(id > 0)
        val accountGeneration = currentGeneration()
        val root = request("/api/v6/playlist/detail", mapOf("id" to "$id", "n" to "100000", "s" to "0"), expectedGeneration = accountGeneration)
        val playlist = root.optJSONObject("playlist")
            ?: throw MusicApiException("网易云未返回歌单详情，歌单可能已删除或无权访问")
        val details = linkedMapOf<Long, Track>()
        playlist.optJSONArray("tracks")?.forEachObject { item ->
            parseTrack(item)?.let { details[it.id] = it }
        }
        val ids = mutableListOf<Long>()
        playlist.optJSONArray("trackIds")?.let { values ->
            for (index in 0 until values.length()) {
                val trackId = values.optJSONObject(index)?.optLong("id") ?: values.optLong(index)
                if (trackId > 0) ids += trackId
            }
        }
        if (ids.isEmpty()) {
            if (playlist.optInt("trackCount") > details.size) {
                throw MusicApiException("网易云未返回完整歌曲列表，请稍后重试")
            }
            return details.values.toList()
        }
        details.putAll(songDetails(ids.filterNot(details::containsKey), accountGeneration))
        // Preserve server ordering and show deleted/unavailable IDs without silently dropping them.
        return ids.map { details[it] ?: Track(it, "暂不可用的歌曲", "") }
    }

    private suspend fun songDetails(ids: List<Long>, accountGeneration: Long): Map<Long, Track> {
        val details = mutableMapOf<Long, Track>()
        ids.distinct().chunked(200).forEach { batch ->
            val payload = JSONArray().apply { batch.forEach { put(JSONObject().put("id", it)) } }
            val songs = request("/api/v3/song/detail", mapOf("c" to payload.toString()),
                expectedGeneration = accountGeneration).optJSONArray("songs")
                ?: throw MusicApiException("网易云歌曲详情读取失败，请稍后重试")
            songs.forEachObject { item -> parseTrack(item)?.let { details[it.id] = it } }
        }
        return details
    }

    // The web suggestion endpoint often returns just an album ID. Resolve the whole batch at once.
    private suspend fun withCovers(tracks: List<Track>, accountGeneration: Long): List<Track> {
        val missing = tracks.filter { it.coverUrl.isBlank() }.map { it.id }
        if (missing.isEmpty()) return tracks
        val details = try {
            withTimeoutOrNull(2200) { songDetails(missing, accountGeneration) }
        } catch (_: MusicApiException) {
            // Artwork is optional. A slow cover lookup must not prevent playing a search result.
            null
        } ?: return tracks
        return tracks.map { song ->
            val full = details[song.id]
            if (song.coverUrl.isBlank() && full != null) song.copy(
                coverUrl = full.coverUrl,
                artists = song.artists.ifBlank { full.artists },
                album = song.album.ifBlank { full.album },
                albumId = song.albumId.ifBlank { full.albumId },
                artistIds = if (song.artists.isBlank() || song.artists == full.artists) full.artistIds.ifEmpty { song.artistIds }
                    else song.artistIds,
                durationMs = song.durationMs.takeIf { it > 0 } ?: full.durationMs,
            ) else song
        }
    }

    override suspend fun resolveArtwork(track: Track): Track =
        withCovers(listOf(track), currentGeneration()).first()

    override suspend fun listeningRecords(userId: Long, ranking: Boolean): List<ListeningRecord> = withContext(Dispatchers.IO) {
        val accountGeneration = currentGeneration()
        requireCurrentUser(userId, accountGeneration)
        val records = if (ranking) {
            val root = request("/api/v1/play/record", mapOf("uid" to userId.toString(), "type" to "0"),
                requireLogin = true, expectedGeneration = accountGeneration)
            root.optJSONArray("allData") ?: root.optJSONObject("data")?.optJSONArray("allData")
                ?: throw MusicApiException("网易云未返回听歌排行，请稍后重试")
        } else {
            val root = request("/api/play-record/song/list", mapOf("limit" to "100"),
                requireLogin = true, expectedGeneration = accountGeneration)
            root.optJSONObject("data")?.optJSONArray("list") ?: root.optJSONArray("list")
                ?: throw MusicApiException("网易云未返回最近播放，请稍后重试")
        }
        // Preserve platform order. Some records only contain a resource ID.
        val counts = linkedMapOf<Long, Int?>()
        val tracks = mutableMapOf<Long, Track>()
        records.forEachObject { record ->
            val item = record.optJSONObject("song") ?: record.optJSONObject("data")
                ?: record.takeIf { it.has("name") }
            val track = item?.let { parseTrack(it) }
            val id = track?.id ?: record.optLong("resourceId")
            if (id > 0 && id !in counts) {
                counts[id] = record.optInt("playCount", -1).takeIf { ranking && it >= 0 }
                if (track != null && !item.isNull("name")) tracks[id] = track
            }
        }
        val unresolved = counts.keys.filterNot(tracks::containsKey)
        if (unresolved.isNotEmpty()) {
            try {
                tracks.putAll(songDetails(unresolved, accountGeneration))
            } catch (error: MusicApiException) {
                if (tracks.isEmpty() || error.code == 301 || error.code == 401) throw error
                // Leave unavailable songs out without discarding the records already received.
            }
        }
        val ordered = counts.keys.mapNotNull(tracks::get)
        if (records.length() > 0 && ordered.isEmpty()) throw MusicApiException("未能读取网易云返回的歌曲，请稍后重试")
        val songs = withCovers(ordered, accountGeneration)
        checkSession(accountGeneration)
        songs.map { ListeningRecord(it, counts[it.id]) }
    }

    override suspend fun suggestions(query: String): SearchSuggestions = withContext(Dispatchers.IO) {
        val term = query.trim().take(120)
        if (term.isEmpty()) return@withContext SearchSuggestions(emptyList(), emptyList())
        val accountGeneration = currentGeneration()
        val result = try {
            request("/api/search/suggest/web", mapOf("s" to term),
                expectedGeneration = accountGeneration).optJSONObject("result")
        } catch (error: MusicApiException) {
            if (error.code != 404 && error.code != 405) throw error
            null
        }
        val terms = linkedSetOf<String>()
        fun addTerm(value: String) {
            val word = value.trim()
            if (word.isNotBlank() && !word.equals(term, ignoreCase = true)) terms.add(word)
        }
        result?.optJSONArray("allMatch")?.forEachObject { addTerm(it.text("keyword")) }
        result?.optJSONArray("artists")?.forEachObject { addTerm(it.text("name")) }
        val matches = buildList {
            result?.optJSONArray("songs")?.forEachObject { item -> parseTrack(item)?.let(::add) }
        }.distinctBy { it.id }.take(6)
        val songs = if (matches.isNotEmpty()) {
            withCovers(matches, accountGeneration)
        } else {
            try {
                searchSongs(term, 0, 6, accountGeneration).distinctBy { it.id }.take(6)
            } catch (error: MusicApiException) {
                if (terms.isEmpty()) throw error
                emptyList()
            }
        }
        songs.forEach { song ->
            addTerm(song.title)
            if (song.artists.contains(term, ignoreCase = true)) addTerm(song.artists)
        }
        result?.optJSONArray("albums")?.forEachObject { addTerm(it.text("name")) }
        checkSession(accountGeneration)
        SearchSuggestions(terms.take(8), songs)
    }

    override suspend fun search(query: String, offset: Int): List<Track> =
        searchSongs(query, offset, 30, currentGeneration())

    override suspend fun searchArtists(query: String, offset: Int): List<MusicArtist> {
        if (query.isBlank()) return emptyList()
        val root = searchByType(query, 100, offset)
        val artists = root.optJSONObject("result")?.optJSONArray("artists") ?: JSONArray()
        return buildList {
            artists.forEachObject { item ->
                val id = item.optLong("id")
                val name = item.text("name")
                if (id > 0 && name.isNotBlank()) add(MusicArtist(
                    id = id.toString(), name = name,
                    imageUrl = imageUrl(item.text("img1v1Url").ifBlank { item.text("picUrl") }),
                    platform = MusicPlatform.NETEASE,
                ))
            }
        }.distinctBy { it.id }
    }

    override suspend fun searchAlbums(query: String, offset: Int): List<MusicAlbum> {
        if (query.isBlank()) return emptyList()
        val root = searchByType(query, 10, offset)
        val albums = root.optJSONObject("result")?.optJSONArray("albums") ?: JSONArray()
        return buildList {
            albums.forEachObject { item ->
                val id = item.optLong("id")
                val name = item.text("name")
                val artist = item.optJSONObject("artist")
                if (id > 0 && name.isNotBlank()) add(MusicAlbum(
                    id = id.toString(), name = name, artist = artist?.text("name").orEmpty(),
                    coverUrl = imageUrl(item.text("picUrl")), trackCount = item.optInt("size").coerceAtLeast(0),
                    platform = MusicPlatform.NETEASE,
                ))
            }
        }.distinctBy { it.id }
    }

    private fun catalogSongs(items: JSONArray?): List<Track> = buildList {
        items?.forEachObject { parseTrack(it)?.let(::add) }
    }.distinctBy { it.id }

    override suspend fun artistDetails(artist: MusicArtist): CatalogDetails {
        val id = artist.sourceId.toLongOrNull()?.takeIf { it > 0 } ?: throw MusicApiException("网易云歌手编号无效")
        val generation = currentGeneration()
        // The artist profile returns hotSongs alongside artist, not only inside it.
        val root = try {
            request("/api/v1/artist/$id", expectedGeneration = generation)
        } catch (e: MusicApiException) {
            if (e.code != 404 && e.code != 405) throw e
            JSONObject()
        }
        val profile = root.optJSONObject("artist")
        val cover = profile?.let { imageUrl(it.text("img1v1Url").ifBlank { it.text("picUrl") }) }.orEmpty()
        var songs = catalogSongs(root.optJSONArray("hotSongs") ?: root.optJSONArray("songs")
            ?: profile?.optJSONArray("hotSongs"))
        var trackError: String? = null
        if (songs.isEmpty()) {
            try {
                val data = request("/api/v1/artist/songs",
                    mapOf("id" to "$id", "order" to "hot", "limit" to "50", "offset" to "0"),
                    expectedGeneration = generation)
                songs = catalogSongs(data.optJSONArray("songs") ?: data.optJSONObject("result")?.optJSONArray("songs"))
            } catch (e: MusicApiException) {
                trackError = e.message
            }
        }
        // Full artist biography (briefDesc on /api/v1/artist is often truncated).
        var description = profile?.text("briefDesc").orEmpty()
        try {
            val introRoot = request("/api/artist/introduction", mapOf("id" to "$id"), expectedGeneration = generation)
            val parts = buildList {
                introRoot.optJSONArray("introduction")?.forEachObject { item ->
                    item.text("txt").trim().takeIf(String::isNotBlank)?.let(::add)
                }
            }
            val full = parts.joinToString("\n\n").ifBlank { introRoot.text("briefDesc") }
            if (full.isNotBlank()) description = full
            else if (description.isBlank()) description = introRoot.text("briefDesc")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { /* Keep the basic artist profile if the intro endpoint is unavailable. */ }

        val albums = mutableListOf<MusicAlbum>()
        try {
            val albumRoot = request(
                "/api/artist/albums/$id",
                mapOf("limit" to "30", "offset" to "0"),
                expectedGeneration = generation,
            )
            albumRoot.optJSONArray("hotAlbums")?.forEachObject { raw ->
                val albumId = raw.optLong("id").takeIf { it > 0 } ?: return@forEachObject
                val names = buildList {
                    raw.optJSONArray("artists")?.forEachObject { item ->
                        item.text("name").trim().takeIf(String::isNotBlank)?.let(::add)
                    }
                }.joinToString(" / ").ifBlank { artist.name }
                albums += MusicAlbum(
                    id = albumId.toString(),
                    name = raw.text("name").ifBlank { "未命名专辑" },
                    artist = names,
                    coverUrl = imageUrl(raw.text("picUrl").ifBlank { raw.text("blurPicUrl") }),
                    trackCount = raw.optInt("size", 0).coerceAtLeast(0),
                    platform = MusicPlatform.NETEASE,
                    sourceId = albumId.toString(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { /* Albums are optional; songs still load. */ }

        val aliases = buildList {
            profile?.optJSONArray("alias")?.let { array ->
                for (index in 0 until array.length()) {
                    array.optString(index).trim().takeIf(String::isNotBlank)?.let(::add)
                }
            }
        }
        val infoRows = buildList {
            profile?.optInt("musicSize", 0)?.takeIf { it > 0 }?.let { add("歌曲" to "$it 首") }
            profile?.optInt("albumSize", 0)?.takeIf { it > 0 }?.let { add("专辑" to "$it 张") }
            profile?.optInt("mvSize", 0)?.takeIf { it > 0 }?.let { add("MV" to "$it 部") }
            if (aliases.isNotEmpty()) add("别名" to aliases.joinToString(" / "))
        }
        return CatalogDetails(
            title = profile?.text("name").orEmpty().ifBlank { artist.name },
            imageUrl = cover.ifBlank { artist.imageUrl },
            tracks = withCovers(songs, generation),
            subtitle = "${artist.platform.displayName} · 歌手",
            description = description,
            trackError = trackError,
            albums = albums.distinctBy { it.id },
            infoRows = infoRows,
        )
    }

    override suspend fun albumDetails(album: MusicAlbum): CatalogDetails {
        val generation = currentGeneration()
        val id = album.sourceId.toLongOrNull()?.takeIf { it > 0 } ?: album.fromTrackId?.let { trackId ->
            songDetails(listOf(trackId), generation)[trackId]?.albumId?.toLongOrNull()?.takeIf { it > 0 }
        } ?: throw MusicApiException("网易云没有提供这首歌的专辑信息")
        val root = try {
            request("/api/v1/album/$id", expectedGeneration = generation)
        } catch (e: MusicApiException) {
            if (e.code != 404 && e.code != 405) throw e
            request("/api/album/$id", expectedGeneration = generation)
        }
        val info = root.optJSONObject("album")
        val title = info?.text("name").orEmpty().ifBlank { album.name }
        val cover = imageUrl(info?.text("picUrl").orEmpty()).ifBlank { album.coverUrl }
        val songs = catalogSongs(root.optJSONArray("songs") ?: info?.optJSONArray("songs")).map { track ->
            track.copy(album = track.album.ifBlank { title }, albumId = track.albumId.ifBlank { id.toString() },
                coverUrl = track.coverUrl.ifBlank { cover })
        }
        val release = info?.optLong("publishTime")?.takeIf { it > 0 }?.let {
            java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate().toString()
        }
        val artist = info?.optJSONObject("artist")?.text("name").orEmpty().ifBlank { album.artist }
        val infoRows = buildList {
            if (artist.isNotBlank()) add("歌手" to artist)
            if (songs.isNotEmpty()) add("歌曲" to "${songs.size} 首")
            if (!release.isNullOrBlank()) add("发行时间" to release!!)
        }
        return CatalogDetails(title, cover, songs,
            subtitle = listOfNotNull(artist, release).filter(String::isNotBlank).joinToString(" · "),
            description = info?.text("description").orEmpty(),
            trackError = if (info == null && songs.isEmpty()) "网易云未返回专辑详情" else null,
            infoRows = infoRows)
    }

    private suspend fun searchByType(query: String, type: Int, offset: Int): JSONObject {
        val parameters = mapOf("s" to query.trim().take(120), "type" to "$type", "limit" to "30", "offset" to "${offset.coerceAtLeast(0)}")
        val accountGeneration = currentGeneration()
        return try {
            request("/api/cloudsearch/pc", parameters, expectedGeneration = accountGeneration)
        } catch (error: MusicApiException) {
            if (error.code != 404 && error.code != 405) throw error
            request("/api/search/pc", parameters, expectedGeneration = accountGeneration)
        }
    }

    private suspend fun searchSongs(query: String, offset: Int, limit: Int, accountGeneration: Long): List<Track> {
        if (query.isBlank()) return emptyList()
        val parameters = mapOf("s" to query.trim(), "type" to "1", "limit" to limit.toString(), "offset" to "${offset.coerceAtLeast(0)}")
        val root = try {
            request("/api/cloudsearch/pc", parameters, expectedGeneration = accountGeneration)
        } catch (error: MusicApiException) {
            if (error.code != 404 && error.code != 405) throw error
            request("/api/search/pc", parameters, expectedGeneration = accountGeneration)
        }
        val result = root.optJSONObject("result") ?: return emptyList()
        val songs = buildList {
            result.optJSONArray("songs")?.forEachObject { item -> parseTrack(item)?.let(::add) }
        }
        return withCovers(songs, accountGeneration)
    }

    override suspend fun stream(id: Long, quality: Quality): Stream {
        require(id > 0)
        var unavailableCode: Int? = null
        for (candidate in Quality.fallbackFrom(quality)) {
            val root = try {
                songUrlV1(id, candidate)
            } catch (error: MusicApiException) {
                if (error.code in setOf(402, 404, 405)) {
                    unavailableCode = error.code
                    continue
                }
                throw error
            }
            var item: JSONObject? = null
            root.optJSONArray("data")?.forEachObject { if (it.optLong("id") == id) item = it }
            val song = item ?: continue
            val code = song.optInt("code", root.optInt("code", 200))
            val rawUrl = song.text("url")
            if (code != 200 && code != 0 || rawUrl.isBlank()) {
                Log.d("NetEaseApi", "song url id=$id quality=${candidate.name} code=$code urlBlank=${rawUrl.isBlank()}")
                // Only 301/401 mean the session cookie itself is invalid. -110 is
                // a per-song availability/rights response (often copyright or
                // account entitlement); treating it as "please log in again"
                // made logged-in accounts show a bogus re-login error.
                if (code == 301 || code == 401) {
                    throw MusicApiException("网易云登录已过期，请重新登录（代码 $code）", code)
                }
                if (code == 429 || code == -460) throw apiError(code)
                if (code == 402 || code == 404 || code == 405 || code == -110 || rawUrl.isBlank()) {
                    unavailableCode = code.takeIf { it != 0 && it != 200 }
                    continue
                }
                throw apiError(code)
            }
            val mediaUrl = rawUrl.toHttpUrlOrNull()
                ?: throw MusicApiException("网易云返回了无效的播放地址")
            if (mediaUrl.username.isNotEmpty() || mediaUrl.password.isNotEmpty()) {
                throw MusicApiException("网易云返回了不受支持的播放地址")
            }
            val host = mediaUrl.host.removeSuffix(".")
            val officialHost = listOf("music.126.net", "music.163.com").any { host == it || host.endsWith(".$it") }
            if (!officialHost || mediaUrl.port !in setOf(80, 443)) {
                throw MusicApiException("网易云返回了非官方音源地址，已停止播放")
            }
            val bitrate = song.optInt("br")
            val actualQuality = Quality.fromPlatformLevel(song.text("level"))
                ?: if (bitrate > 0) Quality.fromBitrate(bitrate) else candidate
            val displayQuality = actualQuality.label + if (bitrate > 0) " · ${bitrate / 1000} kbps" else ""
            val trial = song.optJSONObject("freeTrialInfo")
            val trialStartMs = trial?.optDouble("start", 0.0)?.takeIf { it.isFinite() && it >= 0 }
                ?.let { (it * 1000).toLong() } ?: 0L
            val trialDurationMs = trial?.let {
                val end = it.optDouble("end", 0.0)
                if (end.isFinite() && end >= 0) ((end * 1000).toLong() - trialStartMs).takeIf { length -> length > 0 } else null
            }
            return Stream(
                // Some legacy API responses use HTTP for the same official CDN resource.
                url = mediaUrl.newBuilder().scheme("https").port(443).build().toString(),
                quality = displayQuality,
                qualityLevel = actualQuality,
                trialDurationMs = trialDurationMs,
                trialStartMs = trialStartMs,
            )
        }
        val suffix = unavailableCode?.let { "（代码 $it）" }.orEmpty()
        if (unavailableCode == -110) {
            throw MusicApiException("网易云未返回这首歌的可播放音源（代码 -110，可能版权受限、已下架或当前账号无播放权益）", unavailableCode)
        }
        throw MusicApiException("这首歌当前账号可用的最高音质低于所选等级，请更换音质$suffix", unavailableCode)
    }

    override suspend fun supportedQualities(id: Long): List<Quality> {
        require(id > 0)
        for (candidate in Quality.fallbackFrom(Quality.MASTER)) {
            val root = try {
                songUrlV1(id, candidate)
            } catch (error: MusicApiException) {
                if (error.code in setOf(402, 404, 405)) continue
                throw error
            }
            var song: JSONObject? = null
            root.optJSONArray("data")?.forEachObject { if (it.optLong("id") == id) song = it }
            val item = song ?: continue
            val code = item.optInt("code", root.optInt("code", 200))
            val level = Quality.fromPlatformLevel(item.text("level")) ?: candidate
            if ((code == 0 || code == 200) && item.text("url").isNotBlank()) {
                return Quality.supportedThrough(level)
            }
            if (code == 301 || code == 401) {
                throw MusicApiException("网易云登录已过期，请重新登录（代码 $code）", code)
            }
            if (code == 429 || code == -460) throw apiError(code)
            if (code == -110) continue
        }
        return emptyList()
    }

    private suspend fun songUrlV1(id: Long, quality: Quality): JSONObject {
        val parameters = mutableMapOf(
            "ids" to "[$id]",
            "level" to quality.platformLevel,
            "encodeType" to "flac",
        )
        if (quality == Quality.SKY) parameters["immerseType"] = "c51"
        return request("/api/song/enhance/player/url/v1", parameters)
    }

    override suspend fun lyrics(id: Long): List<LyricLine> {
        require(id > 0)
        val accountGeneration = currentGeneration()
        val modern = try {
            request(
                "/api/song/lyric/v1",
                mapOf("id" to "$id", "cp" to "false", "tv" to "0", "lv" to "0", "rv" to "0", "kv" to "0", "yv" to "0", "ytv" to "0", "yrv" to "0"),
                expectedGeneration = accountGeneration,
            )
        } catch (error: MusicApiException) {
            if (error.code != 404 && error.code != 405) throw error
            null
        }
        if (modern != null) {
            if (modern.optBoolean("nolyric") || modern.optBoolean("pureMusic")) return emptyList()
            val words = parseYrc(modern.optJSONObject("yrc")?.text("lyric").orEmpty())
            if (words.isNotEmpty()) {
                val translated = modern.optJSONObject("ytlrc")?.text("lyric").orEmpty()
                    .ifBlank { modern.optJSONObject("tlyric")?.text("lyric").orEmpty() }
                val romanized = modern.optJSONObject("romalrc")?.text("lyric").orEmpty()
                    .ifBlank { modern.optJSONObject("romaji")?.text("lyric").orEmpty() }
                return withCompanions(words, parseLrc(translated), parseLrc(romanized))
            }
            val lines = parseLrc(modern.optJSONObject("lrc")?.text("lyric").orEmpty())
            if (lines.isNotEmpty()) return withCompanions(
                lines,
                parseLrc(modern.optJSONObject("tlyric")?.text("lyric").orEmpty()),
                parseLrc(modern.optJSONObject("romalrc")?.text("lyric").orEmpty()),
            )
        }
        val legacy = request(
            "/api/song/lyric",
            mapOf("id" to "$id", "tv" to "-1", "lv" to "-1", "rv" to "-1", "kv" to "-1", "_nmclfl" to "1"),
            expectedGeneration = accountGeneration,
        )
        return withCompanions(
            parseLrc(legacy.optJSONObject("lrc")?.text("lyric").orEmpty()),
            parseLrc(legacy.optJSONObject("tlyric")?.text("lyric").orEmpty()),
            parseLrc(legacy.optJSONObject("romalrc")?.text("lyric").orEmpty()),
        )
    }

    private suspend fun request(
        path: String,
        parameters: Map<String, String> = emptyMap(),
        requireLogin: Boolean = false,
        expectedGeneration: Long? = null,
        weapi: Boolean = false,
    ): JSONObject = withContext(Dispatchers.IO) {
        ensureActive()
        val session = snapshot()
        if (expectedGeneration != null && session.generation != expectedGeneration) {
            throw CancellationException("网易云账号已切换，已取消旧请求")
        }
        if (requireLogin && session.cookies[AUTH_COOKIE].isNullOrBlank()) {
            throw MusicApiException("请先登录网易云音乐", 301)
        }
        val requestPath = if (weapi) path.replaceFirst("/api/", "/weapi/") else path
        val url = (ORIGIN + requestPath).toHttpUrlOrNull()
            ?: throw MusicApiException("网易云请求地址无效")
        val body = FormBody.Builder().apply {
            if (weapi) {
                val payload = JSONObject()
                parameters.forEach { (key, value) -> payload.put(key, value) }
                payload.put("csrf_token", session.cookies["__csrf"].orEmpty())
                NeteaseWeapi.encode(payload.toString()).forEach { (key, value) -> add(key, value) }
            } else {
                parameters.forEach { (key, value) -> add(key, value) }
                session.cookies["__csrf"]?.let { add("csrf_token", it) }
            }
        }.build()
        val request = Request.Builder()
            .url(url)
            .post(body)
            .header("Referer", if (weapi) ORIGIN else "$ORIGIN/")
            .header("Origin", ORIGIN)
            .header("User-Agent", if (weapi) WEAPI_USER_AGENT else USER_AGENT)
            .header("Accept", "application/json")
            .apply {
                if (session.cookies.isNotEmpty()) {
                    header("Cookie", if (weapi) weapiCookieHeader(session.cookies) else cookieHeader(session.cookies))
                }
            }
            .build()
        try {
            client.newCall(request).awaitJson(session)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: MusicApiException) {
            throw error
        } catch (error: SocketTimeoutException) {
            throw MusicApiException("连接网易云超时，请检查网络后重试", cause = error)
        } catch (error: UnknownHostException) {
            throw MusicApiException("无法连接网易云，请检查网络或 DNS 设置", cause = error)
        } catch (error: IOException) {
            ensureActive()
            throw MusicApiException("网易云网络连接中断，请稍后重试", cause = error)
        }
    }

    private suspend fun Call.awaitJson(session: SessionSnapshot): JSONObject = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!continuation.isActive) return
                    try {
                        checkSession(session.generation)
                        updateCookies(response, session.generation)
                        if (!response.isSuccessful) throw apiError(response.code)
                        val responseBody = response.body ?: throw MusicApiException("网易云返回了空响应")
                        val source = responseBody.source()
                        source.request(MAX_RESPONSE_BYTES + 1)
                        if (source.buffer.size > MAX_RESPONSE_BYTES) throw MusicApiException("网易云返回的数据过大，请稍后重试")
                        val json = try {
                            JSONObject(source.readUtf8())
                        } catch (error: org.json.JSONException) {
                            throw MusicApiException("网易云返回的数据无法读取，请稍后重试", cause = error)
                        }
                        val code = json.optInt("code", 200)
                        if (code != 200 && code != 0) throw apiError(code)
                        checkSession(session.generation)
                        if (continuation.isActive) continuation.resume(json)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }

    private fun snapshot(): SessionSnapshot = synchronized(sessionLock) {
        if (!loadedSession) {
            val raw = try {
                store.read()
            } catch (error: Exception) {
                throw MusicApiException("网易云登录凭据无法读取，请退出后重新登录", 301, error)
            }
            val parsed = parseCookieHeader(raw.orEmpty())
            val fingerprinted = ensureFingerprint(parsed)
            sessionCookies = fingerprinted
            if (fingerprinted != parsed) persistCookies(fingerprinted)
            loadedSession = true
        }
        SessionSnapshot(generation, sessionCookies.toMap())
    }

    private fun checkSession(expectedGeneration: Long) {
        synchronized(sessionLock) {
            if (generation != expectedGeneration) throw CancellationException("网易云账号已切换，已取消旧请求")
        }
    }

    private fun currentGeneration(): Long = synchronized(sessionLock) { generation }

    private fun updateCookies(response: Response, expectedGeneration: Long) {
        val received = response.headers.values("Set-Cookie")
            .mapNotNull { Cookie.parse(response.request.url, it) }
            .filter { it.matches(response.request.url) }
        if (received.isEmpty()) return
        synchronized(sessionLock) {
            if (generation != expectedGeneration) return
            val merged = sessionCookies.toMutableMap()
            received.forEach { cookie ->
                if (cookie.expiresAt <= System.currentTimeMillis() || cookie.value.isEmpty()) merged.remove(cookie.name)
                else merged[cookie.name] = cookie.value
            }
            if (merged != sessionCookies) {
                if (merged[AUTH_COOKIE].isNullOrBlank()) {
                    sessionCookies = merged
                }
                persistCookies(merged)
                sessionCookies = merged
            }
        }
    }

    private fun persistCookies(cookies: Map<String, String>) {
        try {
            if (cookies[AUTH_COOKIE].isNullOrBlank()) store.clear()
            else store.save(cookieHeader(cookies))
        } catch (error: Exception) {
            throw MusicApiException("网易云登录凭据保存失败，请检查设备存储空间后重试", cause = error)
        }
    }

    private data class SessionSnapshot(val generation: Long, val cookies: Map<String, String>)

    companion object {
        const val ORIGIN = "https://music.163.com"
        private const val AUTH_COOKIE = "MUSIC_U"
        private const val PLAYLIST_PAGE_SIZE = 100
        private const val MAX_RESPONSE_BYTES = 32L * 1024 * 1024
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val WEAPI_USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0"
        private const val PC_OS_VERSION = "Microsoft-Windows-10-Professional-build-19045-64bit"
        private const val PC_APP_VERSION = "3.1.17.204416"
        private val fingerprintRandom = SecureRandom()
        private val timeTag = Regex("\\[(\\d+):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
        private val offsetTag = Regex("\\[offset:\\s*([+-]?\\d+)\\s*]", RegexOption.IGNORE_CASE)
        private val yrcLineTag = Regex("^\\[(\\d+),(\\d+)]")
        private val yrcWordTag = Regex("\\((\\d+),(\\d+),[^)]*\\)")

        /** Retains only provider-supplied word times. LRC lines have an empty word list. */
        internal fun parseYrc(content: String): List<LyricLine> = buildList {
            content.lineSequence().forEach { raw ->
                val line = raw.trim().removePrefix("\uFEFF")
                val header = yrcLineTag.find(line) ?: return@forEach
                val start = header.groupValues[1].toLongOrNull() ?: return@forEach
                val duration = header.groupValues[2].toLongOrNull() ?: return@forEach
                val body = line.substring(header.range.last + 1)
                val tags = yrcWordTag.findAll(body).toList()
                if (tags.isEmpty()) return@forEach
                val words = buildList {
                    tags.forEachIndexed { index, tag ->
                        val wordStart = tag.groupValues[1].toLongOrNull() ?: return@forEachIndexed
                        val wordDuration = tag.groupValues[2].toLongOrNull() ?: return@forEachIndexed
                        val text = body.substring(tag.range.last + 1, tags.getOrNull(index + 1)?.range?.first ?: body.length)
                        // YRC word start is an absolute media timestamp in milliseconds.
                        if (text.isNotEmpty() && wordDuration > 0 && wordStart <= Long.MAX_VALUE - wordDuration) {
                            add(LyricWord(wordStart, wordStart + wordDuration, text))
                        }
                    }
                }
                val text = yrcWordTag.replace(body, "").trim()
                if (text.isNotEmpty() && words.isNotEmpty() && duration > 0 && start <= Long.MAX_VALUE - duration) {
                    add(LyricLine(start, start + duration, text, words.sortedBy { it.startMs }))
                }
            }
        }.sortedBy { it.startMs }

        internal fun parseLrc(content: String): List<LyricLine> {
            val offset = offsetTag.findAll(content).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val entries = mutableListOf<Pair<Long, String>>()
            content.lineSequence().forEach { raw ->
                val line = raw.trim().removePrefix("\uFEFF")
                val stamps = mutableListOf<MatchResult>()
                var cursor = 0
                while (true) {
                    val tag = timeTag.find(line, cursor)?.takeIf { it.range.first == cursor } ?: break
                    stamps += tag
                    cursor = tag.range.last + 1
                }
                if (stamps.isEmpty()) return@forEach
                val text = line.substring(cursor).trim()
                stamps.forEach stamp@ { tag ->
                    val minutes = tag.groupValues[1].toLongOrNull() ?: return@stamp
                    val seconds = tag.groupValues[2].toLongOrNull() ?: return@stamp
                    if (seconds >= 60 || minutes > 100000) return@stamp
                    val milliseconds = tag.groupValues[3].padEnd(3, '0').toLongOrNull() ?: 0L
                    val base = minutes * 60000 + seconds * 1000 + milliseconds
                    val start = if (offset < 0 && base > Long.MAX_VALUE + offset) Long.MAX_VALUE else (base - offset).coerceAtLeast(0)
                    entries += start to text
                }
            }
            val sorted = entries.groupBy({ it.first }, { it.second }).toSortedMap().toList()
            return sorted.mapIndexed { index, (start, texts) ->
                LyricLine(start, sorted.getOrNull(index + 1)?.first ?: Long.MAX_VALUE, texts.distinct().joinToString("\n"))
            }
        }

        private fun withCompanions(
            lines: List<LyricLine>,
            translated: List<LyricLine>,
            romanized: List<LyricLine>,
        ): List<LyricLine> {
            if (translated.isEmpty() && romanized.isEmpty()) return lines
            return lines.map { line ->
                fun closest(rows: List<LyricLine>): String {
                    if (rows.isEmpty()) return ""
                    val insertion = rows.binarySearchBy(line.startMs) { it.startMs }
                    val index = if (insertion >= 0) insertion else -insertion - 1
                    return listOfNotNull(rows.getOrNull(index), rows.getOrNull(index - 1))
                        .minByOrNull { distance(it.startMs, line.startMs) }
                        ?.takeIf { distance(it.startMs, line.startMs) <= 100 }
                        ?.text.orEmpty()
                }
                line.copy(translation = closest(translated), romanization = closest(romanized))
            }
        }

        private fun distance(left: Long, right: Long): Long = if (left >= right) left - right else right - left

        private fun parsePlaylists(array: JSONArray): List<Playlist> = buildList {
            array.forEachObject { item ->
                val id = item.optLong("id")
                if (id > 0) add(Playlist(
                    id = id,
                    name = item.text("name").ifBlank { "未命名歌单" },
                    coverUrl = imageUrl(item.text("picUrl").ifBlank { item.text("coverImgUrl") }),
                    trackCount = item.optInt("trackCount").coerceAtLeast(0),
                    creatorId = item.optJSONObject("creator")?.optLong("userId") ?: 0L,
                    subscribed = item.optBoolean("subscribed"),
                    isFavorites = item.optInt("specialType") == 5,
                ))
            }
        }

        private fun parseCookieHeader(value: String): Map<String, String> = buildMap {
            value.split(';').forEach { entry ->
                val separator = entry.indexOf('=')
                if (separator > 0) {
                    val name = entry.substring(0, separator).trim()
                    val content = entry.substring(separator + 1).trim()
                    if (name.matches(Regex("[A-Za-z0-9_!#$%&'*+.^`|~-]+")) && content.none { it == '\r' || it == '\n' || it.code < 32 }) {
                        put(name, content)
                    }
                }
            }
        }

        private fun cookieHeader(cookies: Map<String, String>): String = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

        private fun weapiCookieHeader(cookies: Map<String, String>): String = cookies.toMutableMap().apply {
            put("__remember_me", "true")
            put("ntes_kaola_ad", "1")
            put("os", "pc")
            put("osver", PC_OS_VERSION)
            put("appver", PC_APP_VERSION)
            put("channel", "netease")
        }.let(::cookieHeader)

        private fun ensureFingerprint(cookies: Map<String, String>): Map<String, String> = cookies.toMutableMap().apply {
            val nuid = get("_ntes_nuid").takeUnless(String?::isNullOrBlank) ?: randomHex(32).also {
                put("_ntes_nuid", it)
            }
            if (get("_ntes_nnid").isNullOrBlank()) put("_ntes_nnid", "$nuid,${System.currentTimeMillis()}")
            if (get("WNMCID").isNullOrBlank()) {
                val suffix = buildString(6) { repeat(6) { append('a' + fingerprintRandom.nextInt(26)) } }
                put("WNMCID", "$suffix.${System.currentTimeMillis()}.01.0")
            }
            if (get("WEVNSM").isNullOrBlank()) put("WEVNSM", "1.0.0")
            if (get("deviceId").isNullOrBlank()) put("deviceId", randomHex(26).uppercase())
            if (get("NMTID").isNullOrBlank()) put("NMTID", "00O${randomHex(19)}")
            if (get("os").isNullOrBlank()) put("os", "pc")
            val isPc = get("os").equals("pc", ignoreCase = true)
            if (get("osver").isNullOrBlank()) {
                put("osver", if (isPc) PC_OS_VERSION else "Android 13")
            }
            if (get("appver").isNullOrBlank()) {
                put("appver", if (isPc) PC_APP_VERSION else "8.10.10.241229")
            }
            if (get("channel").isNullOrBlank()) put("channel", "netease")
        }

        private fun randomHex(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            fingerprintRandom.nextBytes(bytes)
            val digits = "0123456789abcdef"
            return buildString(byteCount * 2) {
                bytes.forEach { byte ->
                    val value = byte.toInt() and 0xff
                    append(digits[value ushr 4])
                    append(digits[value and 0x0f])
                }
            }
        }

        private fun imageUrl(value: String): String {
            val parsed = (if (value.startsWith("//")) "https:$value" else value).toHttpUrlOrNull() ?: return ""
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return ""
            val host = parsed.host.removeSuffix(".")
            val official = listOf("126.net", "163.com").any { host == it || host.endsWith(".$it") }
            if (!parsed.isHttps && (!official || parsed.port !in setOf(80, 443))) return ""
            return parsed.newBuilder().scheme("https").apply {
                if (!parsed.isHttps && parsed.port == 80) port(443)
            }.build().toString()
        }

        /** Mutation endpoints sometimes wrap their business response in body or data. */
        private fun ensureMutationSucceeded(root: JSONObject, operation: String) {
            val payloads = listOfNotNull(root, root.optJSONObject("body"), root.optJSONObject("data"))
            var confirmed = false
            for (payload in payloads) {
                for (field in listOf("code", "status")) {
                    if (payload.isNull(field)) continue
                    val code = readBusinessCode(payload, field, operation)
                    if (code != 200 && code != 0) throw apiError(code)
                    confirmed = true
                }
                if (!payload.optBoolean("success", true) || payload.opt("result") == false) {
                    throw MusicApiException("网易云${operation}失败，请稍后重试")
                }
            }
            if (!confirmed) throw MusicApiException("网易云未确认${operation}成功，请刷新后确认结果")
        }

        private fun readBusinessCode(source: JSONObject, key: String, operation: String): Int = when (val value = source.opt(key)) {
            is Number -> value.toInt()
            is String -> value.toIntOrNull()
                ?: throw MusicApiException("网易云${operation}响应格式异常，请刷新后确认结果")
            else -> throw MusicApiException("网易云${operation}响应格式异常，请刷新后确认结果")
        }

        private fun parseTrack(item: JSONObject): Track? {
            val id = item.optLong("id")
            if (id <= 0) return null
            val album = item.optJSONObject("al") ?: item.optJSONObject("album")
            val artists = item.optJSONArray("ar") ?: item.optJSONArray("artists")
            val credits = buildList {
                artists?.forEachObject { artist ->
                    val name = artist.text("name").trim()
                    if (name.isNotEmpty()) add(name to artist.optLong("id").takeIf { it > 0 }?.toString().orEmpty())
                }
            }
            val privilege = item.optJSONObject("privilege")
            val maxQuality = privilege?.text("playMaxBrLevel")?.takeIf(String::isNotBlank)
                ?.let(Quality::fromPlatformLevel)
                ?: privilege?.text("maxBrLevel")?.takeIf(String::isNotBlank)?.let(Quality::fromPlatformLevel)
                ?: privilege?.optInt("playMaxBr", 0)?.takeIf { it > 0 }?.let(Quality::fromBitrate)
            return Track(
                id = id,
                title = item.text("name").ifBlank { "未命名歌曲" },
                artists = credits.joinToString(" / ") { it.first },
                album = album?.text("name").orEmpty(),
                coverUrl = imageUrl(album?.text("picUrl").orEmpty().ifBlank { item.text("picUrl") }
                    .ifBlank { item.text("coverUrl") }.ifBlank { item.text("coverImgUrl") }),
                durationMs = item.optLong("dt", item.optLong("duration")).coerceAtLeast(0),
                maxQuality = maxQuality,
                artistIds = credits.map { it.second },
                albumId = album?.optLong("id")?.takeIf { it > 0 }?.toString().orEmpty(),
            )
        }

        private fun apiError(code: Int): MusicApiException = MusicApiException(
            when (code) {
                301, 401 -> "网易云登录已过期，请重新登录（代码 $code）"
                -110 -> "网易云未返回可播放音源（代码 -110，可能版权受限或当前账号无播放权益）"
                402 -> "当前网易云账号没有此内容的播放权益（代码 $code）"
                403 -> "网易云拒绝了这次操作，请检查账号权限或稍后重试（代码 $code）"
                404 -> "网易云内容不存在或当前接口暂不可用（代码 $code）"
                405 -> "网易云暂不支持这次请求，请稍后重试（代码 $code）"
                429, -460 -> "网易云请求过于频繁，请稍等片刻后重试（代码 $code）"
                512 -> "网易云未完成歌单修改，歌曲可能已存在或当前操作受限（代码 $code）"
                in 500..599 -> "网易云服务暂时不可用，请稍后重试（代码 $code）"
                else -> "网易云请求未完成，请稍后重试（代码 $code）"
            },
            code,
        )

        private fun JSONObject.text(key: String): String = optString(key).takeUnless { it == "null" }.orEmpty()

        private inline fun JSONArray.forEachObject(action: (JSONObject) -> Unit) {
            for (index in 0 until length()) optJSONObject(index)?.let(action)
        }
    }
}
