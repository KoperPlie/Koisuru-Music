package com.ai.assistance.koisuru.musicdemo

import java.text.Normalizer
import java.util.Locale

internal object MusicListeningPlayerPolicy {
    private val lowQualityMarkers = listOf(
        "dj", "dj版", "remix", "sped up", "speed up", "slowed", "slower", "nightcore",
        "变速", "降速", "加速", "0.3倍", "0.5倍", "0.3x", "0.5x", "伴奏", "纯音乐",
        "instrumental", "铃声", "片段", "抖音版", "重混", "电音",
    )

    fun trackKeys(track: Track): Set<String> = setOf(
        "${track.sourceId}:${track.sourceAudioId}:${track.id}",
        "id:${track.id}",
        "${normalize(baseTitle(track.title))}|${normalize(track.artists)}",
        "${baseTitle(track.title)}\u0000${track.artists}",
        "${track.title}\u0000${track.artists}",
    ).filter(String::isNotBlank).toSet()

    fun canonicalKey(track: Track): String = "id:${track.id}"

    fun isLowQualityVariant(track: Track): Boolean {
        val raw = "${track.title} ${track.album} ${track.artists}".lowercase(Locale.ROOT)
        return lowQualityMarkers.any(raw::contains) || Regex("\\b0\\.[0-9]+x\\b").containsMatchIn(raw)
    }

    fun sameTrack(first: Track, second: Track): Boolean {
        val firstTitle = normalize(baseTitle(first.title))
        val secondTitle = normalize(baseTitle(second.title))
        if (firstTitle.isBlank() || firstTitle != secondTitle) return false
        val firstArtists = artistTokens(first.artists)
        val secondArtists = artistTokens(second.artists)
        return firstArtists.isEmpty() || secondArtists.isEmpty() || firstArtists.any(secondArtists::contains)
    }

    fun hasBlockedArtist(track: Track, blockedArtists: List<String>): Boolean =
        blockedArtists.any { blocked -> containsArtist(track, blocked) }

    fun containsArtist(track: Track, artist: String): Boolean {
        val requested = normalize(artist)
        if (requested.isBlank()) return false
        val trackArtists = artistTokens(track.artists)
        return normalize(track.artists) == requested || trackArtists.any { token ->
            token == requested || token.contains(requested) || requested.contains(token)
        }
    }

    fun requestedTrack(
        title: String,
        artist: String,
        tracks: List<Track>,
        preferOriginal: Boolean = true,
        allowLowQualityVersions: Boolean = false,
        avoidKeys: Set<String> = emptySet(),
    ): Track? {
        val name = normalize(title)
        if (name.isBlank()) return null
        val baseName = normalize(baseTitle(title))
        val performer = normalize(artist)
        val candidates = tracks.mapIndexedNotNull { index, track ->
            if (!allowLowQualityVersions && isLowQualityVariant(track)) return@mapIndexedNotNull null
            if (avoidKeys.isNotEmpty() && trackKeys(track).any(avoidKeys::contains)) return@mapIndexedNotNull null
            val titleRank = when {
                normalize(track.title) == name -> 0
                normalize(baseTitle(track.title)) == baseName -> 1
                else -> return@mapIndexedNotNull null
            }
            val artistRank = when {
                performer.isBlank() -> 0
                normalize(track.artists) == performer -> 0
                artistTokens(track.artists).contains(performer) -> 1
                normalize(track.artists).contains(performer) -> 1
                else -> return@mapIndexedNotNull null
            }
            val originalRank = if (preferOriginal && performer.isNotBlank()) artistRank else 0
            Candidate(originalRank * 10 + artistRank, titleRank, index, track)
        }
        return candidates.minWithOrNull(
            compareBy<Candidate> { it.artistRank }
                .thenBy { it.titleRank }
                .thenBy { it.index },
        )?.track
    }

    fun skipTarget(
        state: MusicState,
        forward: Boolean,
        avoidKeys: Set<String> = emptySet(),
        allowLowQualityVersions: Boolean = false,
    ): Track? {
        val current = state.current
        if (state.queue.size > 1 && state.queueIndex in state.queue.indices) {
            val indices = if (forward) {
                (1 until state.queue.size).map { (state.queueIndex + it) % state.queue.size }
            } else {
                (1 until state.queue.size).map { (state.queueIndex - it + state.queue.size) % state.queue.size }
            }
            return indices.asSequence().map { state.queue[it] }
                .filter { current == null || !sameTrack(it, current) }
                .filter { avoidKeys.isEmpty() || trackKeys(it).none(avoidKeys::contains) }
                .filter { allowLowQualityVersions || !isLowQualityVariant(it) }
                .firstOrNull()
        }
        val available = state.playlistTracks + state.dailyTracks + state.history
        return available.asSequence()
            .filter { current == null || !sameTrack(it, current) }
            .filter { avoidKeys.isEmpty() || trackKeys(it).none(avoidKeys::contains) }
            .filter { allowLowQualityVersions || !isLowQualityVariant(it) }
            .distinctBy { trackKeys(it) }
            .firstOrNull()
    }

    fun playbackFailure(state: MusicState, expectedId: Long): String? = when {
        state.current?.id != expectedId -> "播放内容已变化，请重试"
        state.error != null -> state.error
        !state.buffering && state.playing -> ""
        else -> null
    }

    private fun artistTokens(text: String): Set<String> = text
        .split('/', '／', ',', '，', '、', '&', '＆')
        .flatMap { part -> part.split(Regex("\\s+(?:feat\\.?|ft\\.?)\\s+", RegexOption.IGNORE_CASE)) }
        .map(::normalize)
        .filter(String::isNotBlank)
        .toSet()

    private fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun baseTitle(text: String): String = text.substringBefore('(').substringBefore('（')

    private data class Candidate(
        val artistRank: Int,
        val titleRank: Int,
        val index: Int,
        val track: Track,
    )
}
