package com.ai.assistance.koisuru.musicdemo

import org.junit.Assert.*
import org.junit.Test

class MusicListeningPlayerPolicyTest {
    private val first = Track(1, "测试曲目", "作者甲")
    private val second = Track(2, "另一首", "作者乙")

    @Test
    fun requestedSongsMatchTitleAndOptionalArtistWithoutSelectingAnUnrelatedResult() {
        val alternate = first.copy(id = 3, artists = "作者丙")
        assertEquals(alternate, MusicListeningPlayerPolicy.requestedTrack("测试曲目", "作者丙", listOf(first, alternate)))
        assertEquals(first, MusicListeningPlayerPolicy.requestedTrack(" 测试曲目 ", "", listOf(first, second)))
        assertNull(MusicListeningPlayerPolicy.requestedTrack("另一首", "作者甲", listOf(first, second)))
        assertNull(MusicListeningPlayerPolicy.requestedTrack("测试", "", listOf(first, second)))
        assertNull(MusicListeningPlayerPolicy.requestedTrack("", "", listOf(first)))
    }

    @Test
    fun exactArtistWinsOverAFeaturingVersionWhenTheTitleMatches() {
        val collaboration = first.copy(id = 3, title = "测试曲目 (Live)", artists = "作者甲 / 作者乙")
        assertEquals(first, MusicListeningPlayerPolicy.requestedTrack(
            "测试曲目 (Live)", "作者甲", listOf(collaboration, first)))
    }

    @Test
    fun exactVersionsTakePriorityAndLiveVersionsRemainAvailable() {
        val live = first.copy(id = 3, title = "测试曲目 (Live)")
        assertEquals(first, MusicListeningPlayerPolicy.requestedTrack("测试曲目", "", listOf(live, first)))
        assertEquals(live, MusicListeningPlayerPolicy.requestedTrack("测试曲目", "作者甲", listOf(live)))
    }

    @Test
    fun queueExclusionMatchesEquivalentSongsAcrossProviderIdsAndVersions() {
        val queued = first.copy(id = 11, sourceId = "provider-a", sourceAudioId = "audio-a")
        val alternateId = first.copy(id = 22, title = "测试曲目（Live）", artists = "作者甲 / 作者乙",
            sourceId = "provider-b", sourceAudioId = "audio-b")
        val otherArtist = first.copy(id = 33, artists = "作者丙")
        assertTrue(MusicListeningPlayerPolicy.sameTrack(queued, alternateId))
        assertFalse(MusicListeningPlayerPolicy.sameTrack(queued, otherArtist))
        assertFalse(MusicListeningPlayerPolicy.sameTrack(queued, second))
    }

    @Test
    fun blockedArtistsIncludeCollaborationsAndLeaveOtherArtistsAvailable() {
        val collaboration = first.copy(artists = "作者甲 / 作者乙")
        assertTrue(MusicListeningPlayerPolicy.hasBlockedArtist(collaboration, listOf("作者乙")))
        assertFalse(MusicListeningPlayerPolicy.hasBlockedArtist(first, listOf("作者乙")))
        assertTrue(MusicListeningPlayerPolicy.hasBlockedArtist(first, listOf("作者甲")))
    }

    @Test
    fun singleSongQueuesCanUseLoadedTracksAndEmptyLibrariesReportNoAlternative() {
        val state = MusicState(current = first, queue = listOf(first), queueIndex = 0)
        assertNull(MusicListeningPlayerPolicy.skipTarget(state, true))
        assertEquals(second, MusicListeningPlayerPolicy.skipTarget(state.copy(history = listOf(first, second)), true))
        assertEquals(second, MusicListeningPlayerPolicy.skipTarget(state.copy(playlistTracks = listOf(second)), true))
    }

    @Test
    fun manualSkipsWrapAtSequentialQueueEndsAndPreserveDirection() {
        val state = MusicState(current = first, queue = listOf(first, second), queueIndex = 0)
        assertEquals(second, MusicListeningPlayerPolicy.skipTarget(state, false))
        assertEquals(first, MusicListeningPlayerPolicy.skipTarget(state.copy(current = second, queueIndex = 1), true))
    }

    @Test
    fun playbackMustActuallyStartBeforeItCanBeReportedAsExecuted() {
        val pending = MusicState(current = second, buffering = true, playWhenReady = true)
        assertNull(MusicListeningPlayerPolicy.playbackFailure(pending, second.id))
        assertEquals("", MusicListeningPlayerPolicy.playbackFailure(pending.copy(buffering = false, playing = true), second.id))
        assertEquals("音源暂不可用", MusicListeningPlayerPolicy.playbackFailure(pending.copy(error = "音源暂不可用"), second.id))
        assertTrue(MusicListeningPlayerPolicy.playbackFailure(pending.copy(current = first), second.id)!!.isNotBlank())
    }

    @Test
    fun lowQualityVersionsAreFilteredUnlessTheSettingAllowsThem() {
        val clean = first.copy(id = 4)
        val dj = first.copy(id = 5, title = "测试曲目 DJ版")
        val slowed = first.copy(id = 6, album = "测试曲目 0.3x 降速")
        assertEquals(clean, MusicListeningPlayerPolicy.requestedTrack(
            "测试曲目", "", listOf(dj, slowed, clean), allowLowQualityVersions = false,
        ))
        assertEquals(dj, MusicListeningPlayerPolicy.requestedTrack(
            "测试曲目 DJ版", "", listOf(dj), allowLowQualityVersions = true,
        ))
        assertTrue(MusicListeningPlayerPolicy.isLowQualityVariant(dj))
        assertTrue(MusicListeningPlayerPolicy.isLowQualityVariant(slowed))
    }

    @Test
    fun originalArtistWinsAndACleanCoverCanBeUsedWhenOriginalIsMissing() {
        val cover = first.copy(id = 7, artists = "知名翻唱歌手")
        val original = first.copy(id = 8, artists = "原唱歌手")
        assertEquals(original, MusicListeningPlayerPolicy.requestedTrack(
            "测试曲目", "原唱歌手", listOf(cover, original), preferOriginal = true,
        ))
        assertEquals(cover, MusicListeningPlayerPolicy.requestedTrack(
            "测试曲目", "", listOf(cover), preferOriginal = true,
        ))
    }

    @Test
    fun repeatedTrackKeysAreExcludedFromPointSongSearch() {
        val current = first.copy(id = 9, sourceId = "netease", sourceAudioId = "a")
        val alternate = first.copy(id = 10, artists = "作者乙")
        val avoid = MusicListeningPlayerPolicy.trackKeys(current)
        assertEquals(alternate, MusicListeningPlayerPolicy.requestedTrack(
            "测试曲目", "", listOf(current, alternate), avoidKeys = avoid,
        ))
        assertNull(MusicListeningPlayerPolicy.requestedTrack(
            "测试曲目", "", listOf(current), avoidKeys = avoid,
        ))
    }

    @Test
    fun nextSkipsRecentTargetsInsteadOfCyclingBackToTheSameSong() {
        val third = Track(3, "第三首", "作者丙")
        val state = MusicState(current = first, queue = listOf(first, second, third), queueIndex = 0)
        assertEquals(third, MusicListeningPlayerPolicy.skipTarget(
            state, true, MusicListeningPlayerPolicy.trackKeys(second),
        ))
        assertNull(MusicListeningPlayerPolicy.skipTarget(
            state.copy(queue = listOf(first, second), queueIndex = 0), true,
            MusicListeningPlayerPolicy.trackKeys(second),
        ))
    }

    @Test
    fun nextSkipsDjVersionsWhenLowQualityVersionsAreDisabled() {
        val dj = second.copy(title = "另一首 DJ版")
        val clean = Track(3, "干净版本", "作者丙")
        val state = MusicState(current = first, queue = listOf(first, dj, clean), queueIndex = 0)
        assertEquals(clean, MusicListeningPlayerPolicy.skipTarget(state, true, allowLowQualityVersions = false))
        assertEquals(dj, MusicListeningPlayerPolicy.skipTarget(state, true, allowLowQualityVersions = true))
    }
}
