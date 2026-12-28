package com.ai.assistance.koisuru.musicdemo.ui

import com.ai.assistance.koisuru.musicdemo.LyricLine
import com.ai.assistance.koisuru.musicdemo.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LyricAnimationTest {
    @Test
    fun glowAndMotionApproachRestContinuouslyAtBothEnds() {
        val word = LyricWord(1_000L, 3_000L, "光")
        val glyph = glyph(word)
        val rest = GlyphAnimation(0f, 0f, 1f)

        assertEquals(rest, glyphAnimation(glyph, 1_000L))
        assertEquals(rest, glyphAnimation(glyph, 3_500L))
        for (timeMs in listOf(1_001L, 3_499L)) {
            val animation = glyphAnimation(glyph, timeMs)
            assertTrue(animation.glowAlpha < 0.0001f)
            assertTrue(animation.lift < 0.0001f)
            assertEquals(1f, animation.scale, 0.0001f)
        }
    }

    @Test
    fun glowFadesInAndOutOverMultipleFrames() {
        val glyph = glyph(LyricWord(1_000L, 2_000L, "光"))
        val attack = (1_000L..1_320L step 16).map { glyphAnimation(glyph, it).glowAlpha }
        val release = (1_688L..2_500L step 16).map { glyphAnimation(glyph, it).glowAlpha }

        assertTrue(attack.zipWithNext().all { (before, after) -> after >= before })
        assertTrue(release.zipWithNext().all { (before, after) -> after <= before })
        val frames = (984L..2_520L step 16).map { glyphAnimation(glyph, it) }
        assertTrue(frames.zipWithNext().all { (before, after) -> abs(after.glowAlpha - before.glowAlpha) < 0.08f })
        assertTrue(frames.zipWithNext().all { (before, after) -> abs(after.lift - before.lift) < 0.05f })
    }

    @Test
    fun laterGlyphsHaveTheSameFadeDurationAsTheFirst() {
        val word = LyricWord(1_000L, 2_000L, "微光轻轻落下来")
        val first = glyph(word)
        val last = glyph(word, index = 6)
        val line = LyricLine(1_000L, 2_000L, word.text, listOf(word))
        val staggerMs = lyricEffectEndMs(line) - 2_500L

        assertTrue(staggerMs > 0L)
        for (timeMs in 984L..2_520L step 16) {
            assertEquals(glyphAnimation(first, timeMs), glyphAnimation(last, timeMs + staggerMs))
        }
        assertTrue(glyphAnimation(last, 2_500L).glowAlpha > 0f)
        assertEquals(GlyphAnimation(0f, 0f, 1f), glyphAnimation(last, lyricEffectEndMs(line)))
    }

    @Test
    fun effectContinuesThroughAnOverlappingLineStart() {
        val word = LyricWord(1_000L, 3_000L, "微光")
        val line = LyricLine(1_000L, 3_000L, word.text, listOf(word))
        val nextLine = LyricLine(2_900L, 4_000L, "轻轻落下")

        assertTrue(lyricEffectEndMs(line) > nextLine.startMs)
        assertTrue(glyphAnimation(glyph(word, index = 1), nextLine.startMs).glowAlpha > 0f)
        assertEquals(3_900L, lyricEffectEndMs(line))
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
        assertEquals(3_900L, lyricEffectEndMs(line))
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
