package com.ai.assistance.koisuru.musicdemo.ui

import com.ai.assistance.koisuru.musicdemo.LyricLine
import com.ai.assistance.koisuru.musicdemo.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LyricAnimationTest {
    @Test
    fun overlappingVocalLinesStayHighlightedUntilTheNextLineStarts() {
        val male = LyricLine(0L, 2_500L, "男：转身离开", listOf(LyricWord(0L, 4_000L, "转身离开")))
        val female = LyricLine(2_500L, 5_500L, "女：你有话说不出来")
        val next = LyricLine(6_000L, 8_000L, "合：再一起")
        val lines = listOf(male, female, next)

        assertEquals(setOf(0), highlightedLyricLineIndices(lines, 1_000L))
        assertEquals(setOf(0, 1), highlightedLyricLineIndices(lines, 2_500L))
        assertEquals(setOf(0, 1), highlightedLyricLineIndices(lines, 4_500L))
        assertEquals(setOf(2), highlightedLyricLineIndices(lines, 6_000L))
        assertTrue(highlightedLyricLineIndices(lines, 8_000L).isEmpty())
    }

    @Test
    fun standaloneSpeakerLabelsCarryAlignmentToTheirLyrics() {
        val lines = listOf(
            LyricLine(0L, 300L, "男："),
            LyricLine(300L, 1_000L, "转身离开"),
            LyricLine(1_000L, 1_300L, "女："),
            LyricLine(1_300L, 2_000L, "你有话说不出来"),
            LyricLine(2_000L, 2_300L, "男："),
            LyricLine(2_300L, 3_000L, "再见"),
            LyricLine(3_000L, 3_300L, "女：", isDuet = true),
            LyricLine(3_300L, 4_000L, "一起唱"),
        )

        assertEquals(setOf(2, 3, 6, 7), rightAlignedDuetLineIndices(lines))

        val namedLines = listOf(
            LyricLine(0L, 300L, "阿明："),
            LyricLine(300L, 1_000L, "转身离开"),
            LyricLine(1_000L, 1_300L, "小红："),
            LyricLine(1_300L, 2_000L, "你有话说不出来"),
            LyricLine(2_000L, 2_300L, "阿明："),
            LyricLine(2_300L, 3_000L, "再见"),
        )

        assertEquals(setOf(2, 3), rightAlignedDuetLineIndices(namedLines))

        val inlineLabels = listOf(
            LyricLine(0L, 2_500L, "阿明：转身离开"),
            LyricLine(2_000L, 4_000L, "小红：你有话说不出来"),
        )
        assertEquals(setOf(1), rightAlignedDuetLineIndices(inlineLabels))
    }

    @Test
    fun glowAndMotionApproachRestContinuouslyAtBothEnds() {
        val word = LyricWord(1_000L, 3_000L, "光")
        val glyph = glyph(word)
        val rest = GlyphAnimation(0f, 0f, 1f)

        assertEquals(rest, glyphAnimation(glyph, 1_000L))
        assertEquals(rest, glyphAnimation(glyph, 3_800L))
        for (timeMs in listOf(1_001L, 3_799L)) {
            val animation = glyphAnimation(glyph, timeMs)
            assertTrue(animation.glowAlpha < 0.0001f)
            assertTrue(animation.lift < 0.002f)
            assertEquals(1f, animation.scale, 0.0001f)
        }
    }

    @Test
    fun glowFadesInAndOutOverMultipleFrames() {
        val glyph = glyph(LyricWord(1_000L, 2_000L, "光"))
        val attack = (1_000L..1_480L step 16).map { glyphAnimation(glyph, it).glowAlpha }
        val release = (1_520L..2_000L step 16).map { glyphAnimation(glyph, it).glowAlpha }

        assertTrue(attack.zipWithNext().all { (before, after) -> after >= before })
        assertTrue(release.zipWithNext().all { (before, after) -> after <= before })
        val frames = (1_000L..2_400L step 16).map { glyphAnimation(glyph, it) }
        assertTrue(frames.zipWithNext().all { (before, after) -> abs(after.glowAlpha - before.glowAlpha) < 0.08f })
        assertTrue(frames.zipWithNext().all { (before, after) -> abs(after.lift - before.lift) < 0.05f })
    }

    @Test
    fun twoGlyphsCanGlowAndMoveAtTheSameTime() {
        val word = LyricWord(1_000L, 3_000L, "意义")
        val line = LyricLine(1_000L, 3_000L, word.text, listOf(word))
        val first = glyph(word, index = 0)
        val second = glyph(word, index = 1)
        val rest = GlyphAnimation(0f, 0f, 1f)

        assertTrue(glyphAnimation(first, 1_100L).glowAlpha > 0f)
        assertEquals(rest, glyphAnimation(second, 1_100L))
        assertTrue(glyphAnimation(first, 1_800L).glowAlpha > 0.5f)
        assertTrue(glyphAnimation(second, 1_800L).glowAlpha > 0.2f)
        assertTrue(glyphAnimation(first, 2_000L).glowAlpha > 0f)
        assertTrue(glyphAnimation(second, 2_000L).glowAlpha > 0f)

        val frames = (1_000L..4_200L step 16).map { timeMs ->
            listOf(glyphAnimation(first, timeMs), glyphAnimation(second, timeMs))
        }
        assertTrue(frames.any { animations -> animations.count { it.glowAlpha > 0f || it.lift > 0f } == 2 })
        assertEquals(4_200L, lyricEffectEndMs(line))
    }

    @Test
    fun recordedLyricGlyphsGlowTogetherAcrossAdjacentTimings() {
        val firstWord = LyricWord(1_000L, 2_000L, "蜚")
        val secondWord = LyricWord(2_000L, 3_000L, "语")
        val line = LyricLine(1_000L, 3_000L, "来面对流言蜚语", listOf(firstWord, secondWord))

        val firstAnimation = glyphAnimation(glyph(firstWord), 2_200L)
        val secondAnimation = glyphAnimation(glyph(secondWord), 2_200L)

        assertTrue(firstAnimation.lift > 0.4f)
        assertTrue(secondAnimation.glowAlpha > 0.3f)
        assertEquals(3_400L, lyricEffectEndMs(line))
    }

    @Test
    fun laterGlyphsKeepTheirOwnOrderedAnimationWindow() {
        val word = LyricWord(1_000L, 2_000L, "微光轻轻落下来")
        val first = glyph(word)
        val last = glyph(word, index = 6)
        val line = LyricLine(1_000L, 2_000L, word.text, listOf(word))

        assertTrue(glyphAnimation(first, 1_100L).glowAlpha > 0f)
        assertEquals(GlyphAnimation(0f, 0f, 1f), glyphAnimation(last, 1_100L))
        assertTrue(glyphAnimation(last, 2_400L).lift > 0f)
        assertEquals(GlyphAnimation(0f, 0f, 1f), glyphAnimation(last, lyricEffectEndMs(line)))
    }

    @Test
    fun effectContinuesThroughAnOverlappingLineStart() {
        val word = LyricWord(1_000L, 3_000L, "微光")
        val line = LyricLine(1_000L, 3_000L, word.text, listOf(word))
        val nextLine = LyricLine(2_900L, 4_000L, "轻轻落下")

        assertTrue(lyricEffectEndMs(line) > nextLine.startMs)
        assertTrue(glyphAnimation(glyph(word, index = 1), nextLine.startMs).lift > 0f)
        assertEquals(4_200L, lyricEffectEndMs(line))
    }

    @Test
    fun attachedTildeUsesThePreviousTimedWordsAnimation() {
        val word = LyricWord(1_000L, 3_000L, "喔")
        val line = LyricLine(1_000L, 3_000L, "喔~", listOf(word))
        val range = lyricWordRanges(line).single()
        val first = GlyphRange(0, 1, range, 0, 2)
        val tilde = GlyphRange(1, 2, range, 1, 2)

        assertEquals("喔~", line.text.substring(range.from, range.until))
        assertEquals(glyphAnimation(first, 1_200L), glyphAnimation(tilde, 1_600L))
        assertEquals(4_200L, lyricEffectEndMs(line))
    }

    @Test
    fun untimedAndShortWordsKeepTheirExistingHighlightBehavior() {
        val short = LyricWord(1_000L, 1_500L, "光")
        val line = LyricLine(1_000L, 2_000L, short.text, listOf(short))

        assertEquals(GlyphAnimation(0f, 0f, 1f), glyphAnimation(glyph(short), 1_250L))
        assertEquals(line.startMs, lyricEffectEndMs(line))
        assertEquals(line.startMs, lyricEffectEndMs(line.copy(words = emptyList())))
    }

    private fun glyph(word: LyricWord, index: Int = 0): GlyphRange {
        val count = word.text.codePointCount(0, word.text.length)
        val from = word.text.offsetByCodePoints(0, index)
        val until = word.text.offsetByCodePoints(from, 1)
        return GlyphRange(from, until, WordRange(0, word.text.length, word), index, count)
    }
}
