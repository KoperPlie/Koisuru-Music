package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import android.util.Log
import com.ai.assistance.koisuru.musicdemo.Account
import com.ai.assistance.koisuru.musicdemo.ListeningRecord
import com.ai.assistance.koisuru.musicdemo.MusicPlatform
import com.ai.assistance.koisuru.musicdemo.Playlist
import com.ai.assistance.koisuru.musicdemo.Quality
import com.ai.assistance.koisuru.musicdemo.Track
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local first-load cache for account-scoped lists: playlists, playlist songs,
 * liked ids, daily recommendations, recent plays and listening ranking.
 * Writes are atomic (.tmp + rename) and reads never throw to the UI.
 */
internal class MusicCacheStore(context: Context) {
    data class AccountSnapshot(
        val account: Account,
        val playlists: List<Playlist>,
        val likedIds: Set<Long>?,
        val dailyTracks: List<Track>,
        val dailyPlaylists: List<Playlist>,
        val recommended: List<Playlist>,
    )

    data class StateSnapshot(
        val playlists: List<Playlist>,
        val likedIds: Set<Long>?,
        val dailyTracks: List<Track>,
        val dailyPlaylists: List<Playlist>,
        val recommended: List<Playlist>,
    )

    private val directory = File(context.applicationContext.filesDir, "music_cache")
    private val lock = Any()

    fun saveAccount(platform: MusicPlatform, account: Account) {
        synchronized(lock) {
            runCatching {
                ensureDirectory()
                writeJson(accountFile(platform), JSONObject()
                    .put("id", account.id)
                    .put("nickname", account.nickname)
                    .put("avatarUrl", account.avatarUrl))
            }.onFailure { Log.d("MusicCache", "save account failed: ${it.message}") }
        }
    }

    fun loadSnapshot(platform: MusicPlatform): AccountSnapshot? = synchronized(lock) {
        runCatching {
            val account = readJson(accountFile(platform))?.let(::parseAccount) ?: return null
            val state = loadStateLocked(platform, account.id) ?: StateSnapshot(
                emptyList(), null, emptyList(), emptyList(), emptyList(),
            )
            AccountSnapshot(
                account = account,
                playlists = state.playlists,
                likedIds = state.likedIds,
                dailyTracks = state.dailyTracks,
                dailyPlaylists = state.dailyPlaylists,
                recommended = state.recommended,
            )
        }.onFailure { Log.d("MusicCache", "load snapshot failed: ${it.message}") }.getOrNull()
    }

    fun saveState(platform: MusicPlatform, accountId: Long, snapshot: StateSnapshot) {
        if (accountId <= 0L) return
        synchronized(lock) {
            runCatching {
                ensureDirectory()
                writeJson(stateFile(platform, accountId), JSONObject()
                    .put("playlists", playlistsToJson(snapshot.playlists))
                    .put("likedIds", snapshot.likedIds?.let { ids -> JSONArray(ids.toList()) } ?: JSONObject.NULL)
                    .put("dailyTracks", tracksToJson(snapshot.dailyTracks))
                    .put("dailyPlaylists", playlistsToJson(snapshot.dailyPlaylists))
                    .put("recommended", playlistsToJson(snapshot.recommended)))
            }.onFailure { Log.d("MusicCache", "save state failed: ${it.message}") }
        }
    }

    fun loadState(platform: MusicPlatform, accountId: Long): StateSnapshot? = synchronized(lock) {
        runCatching { loadStateLocked(platform, accountId) }
            .onFailure { Log.d("MusicCache", "load state failed: ${it.message}") }
            .getOrNull()
    }

    private fun loadStateLocked(platform: MusicPlatform, accountId: Long): StateSnapshot? {
        val root = readJson(stateFile(platform, accountId)) ?: return null
        val likedIds = if (root.has("likedIds") && !root.isNull("likedIds")) {
            val array = root.optJSONArray("likedIds") ?: JSONArray()
            (0 until array.length()).mapTo(linkedSetOf()) { array.optLong(it) }.filterTo(linkedSetOf()) { it > 0L }
        } else null
        return StateSnapshot(
            playlists = parsePlaylists(root.optJSONArray("playlists")),
            likedIds = likedIds,
            dailyTracks = parseTracks(root.optJSONArray("dailyTracks")),
            dailyPlaylists = parsePlaylists(root.optJSONArray("dailyPlaylists")),
            recommended = parsePlaylists(root.optJSONArray("recommended")),
        )
    }

    fun savePlaylistTracks(platform: MusicPlatform, accountId: Long, playlistId: Long, tracks: List<Track>) {
        if (accountId <= 0L || playlistId <= 0L) return
        synchronized(lock) {
            runCatching {
                ensureDirectory()
                writeJson(playlistFile(platform, accountId, playlistId), JSONObject()
                    .put("tracks", tracksToJson(tracks.take(5000))))
            }.onFailure { Log.d("MusicCache", "save playlist tracks failed: ${it.message}") }
        }
    }

    fun loadPlaylistTracks(platform: MusicPlatform, accountId: Long, playlistId: Long): List<Track>? {
        if (accountId <= 0L || playlistId <= 0L) return null
        synchronized(lock) {
            return runCatching {
                readJson(playlistFile(platform, accountId, playlistId))
                    ?.optJSONArray("tracks")
                    ?.let(::parseTracks)
            }.onFailure { Log.d("MusicCache", "load playlist tracks failed: ${it.message}") }.getOrNull()
        }
    }

    fun deletePlaylistTracks(platform: MusicPlatform, accountId: Long, playlistId: Long) {
        if (accountId <= 0L || playlistId <= 0L) return
        synchronized(lock) {
            runCatching { playlistFile(platform, accountId, playlistId).delete() }
        }
    }

    fun saveListening(
        platform: MusicPlatform,
        accountId: Long,
        ranking: Boolean,
        records: List<ListeningRecord>,
    ) {
        if (accountId <= 0L) return
        synchronized(lock) {
            runCatching {
                ensureDirectory()
                val array = JSONArray()
                records.take(500).forEach { record ->
                    array.put(JSONObject()
                        .put("track", trackToJson(record.track))
                        .put("plays", record.plays ?: JSONObject.NULL))
                }
                writeJson(listeningFile(platform, accountId, ranking), JSONObject().put("records", array))
            }.onFailure { Log.d("MusicCache", "save listening failed: ${it.message}") }
        }
    }

    fun loadListening(
        platform: MusicPlatform,
        accountId: Long,
        ranking: Boolean,
    ): List<ListeningRecord>? {
        if (accountId <= 0L) return null
        synchronized(lock) {
            return runCatching {
                val array = readJson(listeningFile(platform, accountId, ranking))?.optJSONArray("records")
                    ?: return null
                buildList {
                    for (index in 0 until array.length()) {
                        val row = array.optJSONObject(index) ?: continue
                        val track = row.optJSONObject("track")?.let(::parseTrack) ?: continue
                        val plays = if (row.has("plays") && !row.isNull("plays")) row.optInt("plays") else null
                        add(ListeningRecord(track, plays))
                    }
                }
            }.onFailure { Log.d("MusicCache", "load listening failed: ${it.message}") }.getOrNull()
        }
    }

    fun clearPlatform(platform: MusicPlatform) {
        synchronized(lock) {
            runCatching {
                val name = platform.name.lowercase()
                directory.listFiles()?.forEach { file ->
                    if (file.name == "account_$name.json" ||
                        file.name.startsWith("state_${name}_") ||
                        file.name.startsWith("playlist_${name}_") ||
                        file.name.startsWith("listening_${name}_")) {
                        file.delete()
                    }
                }
            }.onFailure { Log.d("MusicCache", "clear platform failed: ${it.message}") }
        }
    }

    fun clearAccount(platform: MusicPlatform, accountId: Long) {
        if (accountId <= 0L) return
        synchronized(lock) {
            runCatching {
                val prefix = "${platform.name.lowercase()}_${accountId}_"
                directory.listFiles()?.forEach { file ->
                    if (file.name.startsWith(prefix)) file.delete()
                }
                accountFile(platform).delete()
            }
        }
    }

    private fun ensureDirectory() {
        if (!directory.exists()) directory.mkdirs()
    }

    private fun writeJson(file: File, value: JSONObject) {
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(value.toString(), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(value.toString(), Charsets.UTF_8)
            temp.delete()
        }
    }

    private fun readJson(file: File): JSONObject? {
        if (!file.isFile) return null
        return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun accountFile(platform: MusicPlatform): File =
        File(directory, "account_${platform.name.lowercase()}.json")

    private fun stateFile(platform: MusicPlatform, accountId: Long): File =
        File(directory, "state_${platform.name.lowercase()}_${accountId}.json")

    private fun playlistFile(platform: MusicPlatform, accountId: Long, playlistId: Long): File =
        File(directory, "playlist_${platform.name.lowercase()}_${accountId}_${playlistId}.json")

    private fun listeningFile(platform: MusicPlatform, accountId: Long, ranking: Boolean): File =
        File(directory, "listening_${platform.name.lowercase()}_${accountId}_${if (ranking) "rank" else "recent"}.json")

    private fun parseAccount(value: JSONObject): Account? {
        val id = value.optLong("id")
        if (id <= 0L) return null
        return Account(id, value.optString("nickname"), value.optString("avatarUrl"))
    }

    private fun trackToJson(track: Track): JSONObject = JSONObject()
        .put("id", track.id)
        .put("title", track.title)
        .put("artists", track.artists)
        .put("album", track.album)
        .put("coverUrl", track.coverUrl)
        .put("durationMs", track.durationMs)
        .put("maxQuality", track.maxQuality?.name ?: JSONObject.NULL)
        .put("sourceId", track.sourceId)
        .put("artistIds", JSONArray(track.artistIds))
        .put("albumId", track.albumId)
        .put("sourceAudioId", track.sourceAudioId)

    private fun parseTrack(value: JSONObject): Track? {
        val id = value.optLong("id")
        if (id <= 0L) return null
        val quality = value.optString("maxQuality").takeIf { it.isNotBlank() && it != "null" }
            ?.let { runCatching { Quality.valueOf(it) }.getOrNull() }
        val artistIds = value.optJSONArray("artistIds")?.let { array ->
            buildList { for (index in 0 until array.length()) add(array.optString(index)) }
        }.orEmpty()
        return Track(
            id = id,
            title = value.optString("title"),
            artists = value.optString("artists"),
            album = value.optString("album"),
            coverUrl = value.optString("coverUrl"),
            durationMs = value.optLong("durationMs"),
            maxQuality = quality,
            sourceId = value.optString("sourceId"),
            artistIds = artistIds,
            albumId = value.optString("albumId"),
            sourceAudioId = value.optString("sourceAudioId"),
        )
    }

    private fun tracksToJson(tracks: List<Track>): JSONArray = JSONArray().apply {
        tracks.forEach { put(trackToJson(it)) }
    }

    private fun parseTracks(array: JSONArray?): List<Track> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let(::parseTrack)?.let(::add)
            }
        }
    }

    private fun playlistToJson(playlist: Playlist): JSONObject = JSONObject()
        .put("id", playlist.id)
        .put("name", playlist.name)
        .put("coverUrl", playlist.coverUrl)
        .put("trackCount", playlist.trackCount)
        .put("creatorId", playlist.creatorId)
        .put("subscribed", playlist.subscribed)
        .put("isFavorites", playlist.isFavorites)

    private fun playlistsToJson(playlists: List<Playlist>): JSONArray = JSONArray().apply {
        playlists.forEach { put(playlistToJson(it)) }
    }

    private fun parsePlaylists(array: JSONArray?): List<Playlist> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val row = array.optJSONObject(index) ?: continue
                val id = row.optLong("id")
                if (id > 0L) add(Playlist(
                    id = id,
                    name = row.optString("name"),
                    coverUrl = row.optString("coverUrl"),
                    trackCount = row.optInt("trackCount").coerceAtLeast(0),
                    creatorId = row.optLong("creatorId"),
                    subscribed = row.optBoolean("subscribed"),
                    isFavorites = row.optBoolean("isFavorites"),
                ))
            }
        }
    }
}
