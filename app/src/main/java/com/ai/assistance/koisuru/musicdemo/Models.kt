package com.ai.assistance.koisuru.musicdemo

data class Account(val id: Long, val nickname: String, val avatarUrl: String)
enum class MusicPlatform(val displayName: String) {
    NETEASE("网易云音乐"),
    QQ("QQ 音乐"),
    QISHUI("汽水音乐"),
    KUGOU("酷狗音乐"),
}
sealed interface MusicItem
data class Track(
    val id: Long,
    val title: String,
    val artists: String,
    val album: String = "",
    val coverUrl: String = "",
    val durationMs: Long = 0,
    val maxQuality: Quality? = null,
    /** Provider-native identifier, for example QQ Music's songmid. */
    val sourceId: String = "",
    /** Provider-native IDs matching each name in `artists`, when available. */
    val artistIds: List<String> = emptyList(),
    /** NetEase album ID or QQ album MID, independent of the artwork ID. */
    val albumId: String = "",
    /** KuGou's album_audio_id can differ from the resource hash stored in sourceId. */
    val sourceAudioId: String = "",
) : MusicItem {
    fun hasAlbumReference(platform: MusicPlatform): Boolean = albumId.isNotBlank() &&
        (platform != MusicPlatform.KUGOU || albumId.toLongOrNull()?.let { it > 0 } == true)

    fun albumFor(platform: MusicPlatform) = MusicAlbum(
        albumId, album, artists, coverUrl, platform = platform, fromTrackId = id,
    )

    fun artistsFor(platform: MusicPlatform): List<MusicArtist> = artists.split(" / ").mapIndexedNotNull { index, raw ->
        val name = raw.trim().takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
        MusicArtist(artistIds.getOrNull(index).orEmpty(), name, platform = platform)
    }
}
data class MusicArtist(
    val id: String,
    val name: String,
    val imageUrl: String = "",
    val platform: MusicPlatform,
    val sourceId: String = id,
) : MusicItem
data class MusicAlbum(
    val id: String,
    val name: String,
    val artist: String = "",
    val coverUrl: String = "",
    val trackCount: Int = 0,
    val platform: MusicPlatform,
    val sourceId: String = id,
    val fromTrackId: Long? = null,
) : MusicItem
data class CatalogDetails(
    val title: String,
    val imageUrl: String,
    val tracks: List<Track>,
    val subtitle: String = "",
    val description: String = "",
    val trackError: String? = null,
    val albums: List<MusicAlbum> = emptyList(),
    val infoRows: List<Pair<String, String>> = emptyList(),
)
data class ListeningRecord(val track: Track, val plays: Int? = null)
data class SearchSuggestions(val terms: List<String>, val songs: List<Track>)
data class Playlist(
    val id: Long, val name: String, val coverUrl: String = "", val trackCount: Int = 0,
    val creatorId: Long = 0, val subscribed: Boolean = false, val isFavorites: Boolean = false,
) {
    fun canAdd(account: Account?) = account != null && account.id == creatorId && !subscribed
}
data class LyricWord(val startMs: Long, val endMs: Long, val text: String)
data class LyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val translation: String = "",
    val romanization: String = "",
    val isDuet: Boolean = false,
)
data class Stream(
    val url: String,
    val quality: String,
    val qualityLevel: Quality,
    val trialDurationMs: Long? = null,
    val trialStartMs: Long = 0,
    val qualityFallbackReason: String? = null,
)

enum class Quality(val label: String, val platformLevel: String, val rank: Int) {
    STANDARD("标准", "standard", 0),
    HIGHER("较高", "higher", 1),
    HIGH("极高", "exhigh", 2),
    LOSSLESS("无损", "lossless", 3),
    HIRES("Hi-Res", "hires", 4),
    DOLBY("杜比全景声", "dolby", 4),
    SKY("沉浸环绕声", "sky", 6),
    JYEFFECT("高清环绕声", "jyeffect", 7),
    MASTER("超清母带", "jymaster", 8),
    ;

    fun labelFor(platform: MusicPlatform): String = if (platform == MusicPlatform.KUGOU) when (this) {
        HIGH -> "高品质"
        SKY -> "蝰蛇全景声"
        JYEFFECT -> "蝰蛇超清"
        MASTER -> "蝰蛇母带"
        else -> label
    } else label

    companion object {
        fun fromPlatformLevel(level: String): Quality? = entries.firstOrNull {
            it.platformLevel.equals(level.trim(), ignoreCase = true)
        }

        fun fromBitrate(bitrate: Int): Quality = when {
            bitrate >= 3_500_000 -> MASTER
            bitrate >= 2_500_000 -> HIRES
            bitrate > 320_000 -> LOSSLESS
            bitrate >= 256_000 -> HIGH
            bitrate >= 160_000 -> HIGHER
            else -> STANDARD
        }

        fun supportedThrough(maximum: Quality): List<Quality> = entries.filter { it.rank <= maximum.rank }
        fun fallbackFrom(preferred: Quality): List<Quality> = buildList {
            add(preferred)
            addAll(entries.filter { it != preferred && it.rank < preferred.rank }.sortedByDescending { it.rank })
            addAll(entries.filter { it != preferred && it.rank == preferred.rank })
        }
    }
}
enum class PlayMode { SEQUENTIAL, REPEAT, SHUFFLE }
enum class TrackChangeDirection { PREVIOUS, NEXT }

data class MusicState(
    val platform: MusicPlatform = MusicPlatform.NETEASE,
    val account: Account? = null,
    val recommended: List<Playlist> = emptyList(),
    val dailyPlaylists: List<Playlist> = emptyList(),
    val dailyTracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val likedIds: Set<Long>? = null,
    val savingTrackId: Long? = null,
    val savingPlaylistId: Long? = null,
    val selectedPlaylist: Playlist? = null,
    val playlistTracks: List<Track> = emptyList(),
    val homeLoading: Boolean = false,
    val dailyLoading: Boolean = false,
    val accountLoading: Boolean = false,
    val playlistLoading: Boolean = false,
    val query: String = "",
    val results: List<Track> = emptyList(),
    val artistResults: List<MusicArtist> = emptyList(),
    val albumResults: List<MusicAlbum> = emptyList(),
    val searching: Boolean = false,
    val searchHasMore: Boolean = false,
    val current: Track? = null,
    val queue: List<Track> = emptyList(),
    val queueIndex: Int = -1,
    val trackChangeDirection: TrackChangeDirection = TrackChangeDirection.NEXT,
    val playMode: PlayMode = PlayMode.SEQUENTIAL,
    val history: List<Track> = emptyList(),
    val playing: Boolean = false,
    val playWhenReady: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val lyrics: List<LyricLine> = emptyList(),
    val lyricsLoading: Boolean = false,
    val lyricsError: String? = null,
    val quality: Quality = Quality.HIGH,
    val availableQualities: List<Quality> = emptyList(),
    val qualityOptionsLoading: Boolean = false,
    val actualQuality: String = "",
    val trialDurationMs: Long? = null,
    val trialStartMs: Long = 0,
    val homeError: String? = null,
    val dailyError: String? = null,
    val error: String? = null,
) {
    val canSkipForward: Boolean get() = queueIndex in queue.indices &&
        (queueIndex < queue.lastIndex || playMode != PlayMode.SEQUENTIAL)
    val canSkipBack: Boolean get() = queueIndex in queue.indices &&
        (queueIndex > 0 || playMode != PlayMode.SEQUENTIAL)
}
