package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import com.ai.assistance.koisuru.musicdemo.Quality
import com.ai.assistance.koisuru.musicdemo.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class PersonaLocalPlaylist(
    val ownerKey: String,
    val name: String,
    val tracks: List<Track>,
    val updatedAt: Long,
)

/** Local role-owned playlists, independent of the active music account. */
internal class PersonaPlaylistStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("persona_playlists", Context.MODE_PRIVATE)
    private val lock = Any()
    private val mutable = MutableStateFlow(load())
    val state: StateFlow<List<PersonaLocalPlaylist>> = mutable.asStateFlow()

    fun add(ownerKey: String, name: String, track: Track): Boolean {
        val owner = ownerKey.trim()
        val title = name.trim().ifBlank { "角色喜欢的歌" }.take(80)
        if (owner.isBlank() || track.id <= 0L) return false
        synchronized(lock) {
            val current = mutable.value.toMutableList()
            val index = current.indexOfFirst { it.ownerKey == owner && it.name == title }
            val existing = if (index >= 0) current[index] else PersonaLocalPlaylist(owner, title, emptyList(), 0L)
            val duplicate = existing.tracks.any { sameTrack(it, track) }
            if (duplicate) return false
            val updated = existing.copy(tracks = (listOf(track) + existing.tracks).take(500), updatedAt = System.currentTimeMillis())
            if (index >= 0) current[index] = updated else current += updated
            save(current)
            mutable.value = current
            return true
        }
    }

    private fun sameTrack(left: Track, right: Track): Boolean =
        left.id == right.id && left.sourceId == right.sourceId && left.sourceAudioId == right.sourceAudioId

    private fun load(): List<PersonaLocalPlaylist> = synchronized(lock) {
        runCatching {
            val array = JSONArray(preferences.getString("playlists", "[]"))
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val tracks = item.optJSONArray("tracks") ?: JSONArray()
                    add(PersonaLocalPlaylist(
                        ownerKey = item.optString("ownerKey"),
                        name = item.optString("name").ifBlank { "角色喜欢的歌" },
                        tracks = buildList {
                            for (trackIndex in 0 until tracks.length()) {
                                tracks.optJSONObject(trackIndex)?.let { parseTrack(it) }?.let(::add)
                            }
                        },
                        updatedAt = item.optLong("updatedAt"),
                    ))
                }
            }.filter { it.ownerKey.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun save(playlists: List<PersonaLocalPlaylist>) {
        val array = JSONArray()
        playlists.forEach { playlist ->
            array.put(JSONObject().put("ownerKey", playlist.ownerKey).put("name", playlist.name)
                .put("updatedAt", playlist.updatedAt).put("tracks", JSONArray(playlist.tracks.map(::trackToJson))))
        }
        check(preferences.edit().putString("playlists", array.toString()).commit()) { "本地角色歌单保存失败" }
    }

    private fun trackToJson(track: Track): JSONObject = JSONObject()
        .put("id", track.id).put("title", track.title).put("artists", track.artists).put("album", track.album)
        .put("coverUrl", track.coverUrl).put("durationMs", track.durationMs).put("maxQuality", track.maxQuality?.name)
        .put("sourceId", track.sourceId).put("artistIds", JSONArray(track.artistIds))
        .put("albumId", track.albumId).put("sourceAudioId", track.sourceAudioId)

    private fun parseTrack(json: JSONObject): Track? {
        val id = json.optLong("id")
        if (id <= 0L) return null
        val artistIds = json.optJSONArray("artistIds")?.let { array ->
            buildList { for (index in 0 until array.length()) add(array.optString(index)) }
        }.orEmpty()
        return Track(id, json.optString("title"), json.optString("artists"), json.optString("album"),
            json.optString("coverUrl"), json.optLong("durationMs"),
            json.optString("maxQuality").takeIf(String::isNotBlank)?.let { runCatching { Quality.valueOf(it) }.getOrNull() },
            json.optString("sourceId"), artistIds, json.optString("albumId"), json.optString("sourceAudioId"))
    }
}
