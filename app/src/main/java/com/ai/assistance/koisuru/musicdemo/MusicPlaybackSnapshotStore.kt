package com.ai.assistance.koisuru.musicdemo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class MusicPlaybackSnapshot(
    val platform: MusicPlatform,
    val queue: List<Track>,
    val queueIndex: Int,
    val positionMs: Long,
    val quality: Quality,
    val playMode: PlayMode,
)

internal class MusicPlaybackSnapshotStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("music_playback_snapshot", Context.MODE_PRIVATE)

    fun load(platform: MusicPlatform): MusicPlaybackSnapshot? = runCatching {
        val value = preferences.getString(KEY_SNAPSHOT, null) ?: return null
        val json = JSONObject(value)
        if (json.optString("platform") != platform.name) return null

        val queueJson = json.optJSONArray("queue") ?: return null
        val queue = List(queueJson.length()) { index -> readTrack(queueJson.getJSONObject(index)) }
        val queueIndex = json.optInt("queueIndex", -1)
        if (queue.isEmpty() || queueIndex !in queue.indices) return null

        MusicPlaybackSnapshot(
            platform = platform,
            queue = queue,
            queueIndex = queueIndex,
            positionMs = json.optLong("positionMs").coerceAtLeast(0L),
            quality = Quality.entries.firstOrNull { it.name == json.optString("quality") }
                ?: Quality.HIGH,
            playMode = PlayMode.entries.firstOrNull { it.name == json.optString("playMode") }
                ?: PlayMode.SEQUENTIAL,
        )
    }.getOrNull()

    fun save(snapshot: MusicPlaybackSnapshot) {
        val json = JSONObject()
            .put("platform", snapshot.platform.name)
            .put("queue", JSONArray().apply { snapshot.queue.forEach { put(writeTrack(it)) } })
            .put("queueIndex", snapshot.queueIndex)
            .put("positionMs", snapshot.positionMs.coerceAtLeast(0L))
            .put("quality", snapshot.quality.name)
            .put("playMode", snapshot.playMode.name)
        preferences.edit().putString(KEY_SNAPSHOT, json.toString()).apply()
    }

    fun clear() {
        preferences.edit().remove(KEY_SNAPSHOT).apply()
    }

    private fun writeTrack(track: Track): JSONObject = JSONObject()
        .put("id", track.id)
        .put("title", track.title)
        .put("artists", track.artists)
        .put("album", track.album)
        .put("coverUrl", track.coverUrl)
        .put("durationMs", track.durationMs)
        .put("maxQuality", track.maxQuality?.name)
        .put("sourceId", track.sourceId)
        .put("artistIds", JSONArray().apply { track.artistIds.forEach(::put) })
        .put("albumId", track.albumId)
        .put("sourceAudioId", track.sourceAudioId)

    private fun readTrack(json: JSONObject): Track {
        val artistIds = json.optJSONArray("artistIds")?.let { values ->
            List(values.length()) { index -> values.optString(index) }
        }.orEmpty()
        return Track(
            id = json.getLong("id"),
            title = json.optString("title"),
            artists = json.optString("artists"),
            album = json.optString("album"),
            coverUrl = json.optString("coverUrl"),
            durationMs = json.optLong("durationMs").coerceAtLeast(0L),
            maxQuality = Quality.entries.firstOrNull { it.name == json.optString("maxQuality") },
            sourceId = json.optString("sourceId"),
            artistIds = artistIds,
            albumId = json.optString("albumId"),
            sourceAudioId = json.optString("sourceAudioId"),
        )
    }

    private companion object {
        const val KEY_SNAPSHOT = "snapshot"
    }
}
