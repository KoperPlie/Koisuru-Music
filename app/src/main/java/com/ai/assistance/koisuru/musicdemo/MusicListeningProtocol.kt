package com.ai.assistance.koisuru.musicdemo

import org.json.JSONArray
import org.json.JSONObject

internal data class MusicListeningLine(val startMs: Long, val endMs: Long, val text: String, val translation: String = "") {
    fun toJson(): JSONObject = JSONObject().put("startMs", startMs).put("endMs", endMs).put("text", text).put("translation", translation)
    companion object {
        fun fromJson(json: JSONObject) = MusicListeningLine(json.getLong("startMs").coerceAtLeast(0L),
            json.getLong("endMs").coerceAtLeast(0L), json.optString("text").take(2000), json.optString("translation").take(2000))
    }
}

internal data class MusicListeningSong(
    val key: String, val platform: String, val trackId: Long, val title: String, val artists: String,
    val album: String = "", val sourceId: String = "", val sourceAudioId: String = "", val coverUrl: String = "",
    val lyricist: String = "", val composer: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("key", key).put("platform", platform).put("trackId", trackId)
        .put("title", title).put("artists", artists).put("album", album).put("sourceId", sourceId)
        .put("sourceAudioId", sourceAudioId).put("coverUrl", coverUrl).put("lyricist", lyricist).put("composer", composer)
    companion object {
        fun fromJson(json: JSONObject) = MusicListeningSong(json.getString("key").take(1200), json.getString("platform"),
            json.getLong("trackId"), json.optString("title").take(2048), json.optString("artists").take(2048),
            json.optString("album").take(2048), json.optString("sourceId").take(512), json.optString("sourceAudioId").take(512),
            json.optString("coverUrl").take(4096), json.optString("lyricist").take(512), json.optString("composer").take(512))
    }
}

internal data class MusicListeningFrame(
    val roomId: String, val playbackId: String, val sequence: Long, val capturedAt: Long,
    val song: MusicListeningSong, val positionMs: Long, val durationMs: Long, val playing: Boolean,
    val event: String = "TICK", val lyrics: List<MusicListeningLine>? = null,
    val queue: List<MusicListeningSong> = emptyList(), val queueIndex: Int = -1,
    val buffering: Boolean = false,
    val lyricsReady: Boolean = true,
    val actionVersion: Int = 1,
) {
    val currentLine: MusicListeningLine? get() = lyrics?.lastOrNull { positionMs >= it.startMs }
    fun toJson(): JSONObject = JSONObject().put("roomId", roomId).put("playbackId", playbackId).put("sequence", sequence)
        .put("capturedAt", capturedAt).put("song", song.toJson()).put("positionMs", positionMs).put("durationMs", durationMs)
        .put("playing", playing).put("event", event).put("lyrics", lyrics?.let { JSONArray(it.map(MusicListeningLine::toJson)) })
        .put("queue", JSONArray(queue.map(MusicListeningSong::toJson))).put("queueIndex", queueIndex).put("buffering", buffering).put("lyricsReady", lyricsReady).put("actionVersion", actionVersion)
    companion object {
        fun fromJson(json: JSONObject): MusicListeningFrame {
            val lines = json.optJSONArray("lyrics")
            val queue = json.optJSONArray("queue")
            return MusicListeningFrame(json.optString("roomId"), json.getString("playbackId").take(80), json.getLong("sequence"),
                json.getLong("capturedAt"), MusicListeningSong.fromJson(json.getJSONObject("song")), json.getLong("positionMs").coerceAtLeast(0L),
                json.getLong("durationMs").coerceAtLeast(0L), json.getBoolean("playing"), json.optString("event", "TICK"),
                lines?.let { array -> List(minOf(array.length(), 1200)) { MusicListeningLine.fromJson(array.getJSONObject(it)) } },
                queue?.let { array -> List(minOf(array.length(), 50)) { MusicListeningSong.fromJson(array.getJSONObject(it)) } }.orEmpty(),
                json.optInt("queueIndex", -1), json.optBoolean("buffering"), json.optBoolean("lyricsReady", true),
                json.optInt("actionVersion", 1))
        }
    }
}

internal data class MusicListeningAction(
    val kind: String, val positionMs: Long = 0L, val queueIndex: Int = -1,
    val automatic: Boolean = false, val status: String = "PENDING",
    val reason: String = "", val resolvedAt: Long = 0L, val resultSong: MusicListeningSong? = null,
    val songTitle: String = "", val artist: String = "", val requestedByUser: Boolean = false,
    val candidateKey: String = "",
    val resultMessage: String = "", val targetSong: MusicListeningSong? = null,
    val explainReason: Boolean = true,
    val blockedArtists: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("positionMs", positionMs).put("queueIndex", queueIndex)
        .put("automatic", automatic).put("status", status).put("reason", reason)
        .put("resolvedAt", resolvedAt).put("resultSong", resultSong?.toJson())
        .put("songTitle", songTitle).put("artist", artist).put("requestedByUser", requestedByUser)
        .put("candidateKey", candidateKey)
        .put("resultMessage", resultMessage).put("targetSong", targetSong?.toJson())
        .put("explainReason", explainReason)
        .put("blockedArtists", JSONArray(blockedArtists.take(8)))
    companion object {
        fun fromJson(json: JSONObject) = MusicListeningAction(json.getString("kind"), json.optLong("positionMs"),
            json.optInt("queueIndex", -1), json.optBoolean("automatic"), json.optString("status", "PENDING"),
            json.optString("reason").take(1000), json.optLong("resolvedAt"),
            json.optJSONObject("resultSong")?.let(MusicListeningSong::fromJson),
            json.optString("songTitle").take(200), json.optString("artist").take(200), json.optBoolean("requestedByUser"),
            json.optString("candidateKey").take(1200),
            json.optString("resultMessage").take(500), json.optJSONObject("targetSong")?.let(MusicListeningSong::fromJson),
            json.optBoolean("explainReason", true),
            json.optJSONArray("blockedArtists")?.let { array ->
                List(minOf(array.length(), 8)) { array.optString(it).trim().take(120) }
                    .filter(String::isNotBlank)
            }.orEmpty())
    }
}

internal data class MusicListeningReaction(
    val id: String, val roomId: String, val playbackId: String, val song: MusicListeningSong,
    val behavior: String, val text: String, val scene: String = "",
    val lineStartMs: Long? = null, val createdAt: Long, val expiresAt: Long,
    val showBubble: Boolean = true, val saveChat: Boolean = true, val action: MusicListeningAction? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("roomId", roomId).put("playbackId", playbackId)
        .put("song", song.toJson()).put("behavior", behavior).put("text", text).put("scene", scene)
        .put("lineStartMs", lineStartMs).put("createdAt", createdAt).put("expiresAt", expiresAt)
        .put("showBubble", showBubble).put("saveChat", saveChat).put("action", action?.toJson())
    companion object {
        fun fromJson(json: JSONObject) = MusicListeningReaction(json.getString("id"), json.getString("roomId"),
            json.getString("playbackId"), MusicListeningSong.fromJson(json.getJSONObject("song")), json.getString("behavior"),
            json.optString("text").take(4000), json.optString("scene").take(1000),
            (json.opt("lineStartMs") as? Number)?.toLong(), json.getLong("createdAt"), json.getLong("expiresAt"),
            json.optBoolean("showBubble", true), json.optBoolean("saveChat", true), json.optJSONObject("action")?.let(MusicListeningAction::fromJson))
    }
}
