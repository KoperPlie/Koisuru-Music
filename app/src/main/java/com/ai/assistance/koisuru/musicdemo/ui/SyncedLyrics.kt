package com.ai.assistance.koisuru.musicdemo.ui

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.koisuru.musicdemo.LyricLine
import com.ai.assistance.koisuru.musicdemo.LyricWord
import com.ai.assistance.koisuru.musicdemo.MusicState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.absoluteValue
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

private val lyricGlowSideInset = 20.dp
private const val MIN_GLYPH_GLOW_DURATION_MS = 1_000L
private const val GLYPH_FLOAT_DURATION_MULTIPLIER = 1.4
private const val GLYPH_STAGGER_DIVISOR = 2.5
private val speakerPrefix = Regex("^\\s*([^\\s:：]{1,16})\\s*[:：]")

/** Interpolate only the small gap between authoritative 50 ms playback samples. */
@Composable
private fun lyricClock(state: MusicState, animate: Boolean): Long {
    var absolute by remember(state.current?.id) { mutableLongStateOf(state.positionMs + state.trialStartMs) }
    LaunchedEffect(state.current?.id, state.positionMs, state.trialStartMs, state.playing, state.buffering, animate) {
        val sampled = state.positionMs + state.trialStartMs
        absolute = sampled
        if (animate && state.playing && !state.buffering) {
            var firstFrame = 0L
            while (true) {
                withFrameNanos { now ->
                    if (firstFrame == 0L) firstFrame = now
                    val advance = ((now - firstFrame) / 1_000_000).coerceIn(0, 120)
                    absolute = sampled + advance
                }
            }
        }
    }
    return absolute
}

@Composable
internal fun LyricViewport(
    state: MusicState,
    modifier: Modifier = Modifier,
    onScrollingChanged: (Boolean) -> Unit = {},
    onSeek: (Long) -> Unit,
    togetherActive: Boolean = false,
    topFadeHeight: androidx.compose.ui.unit.Dp = 0.dp,
    lyricFontSizeSp: Float = 31f,
) {
    val latestOnScrolling by rememberUpdatedState(onScrollingChanged)
    DisposableEffect(Unit) { onDispose { latestOnScrolling(false) } }
    if (state.lyrics.isEmpty()) {
        val track = state.current
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start) {
            if (state.lyricsLoading) CircularProgressIndicator(Modifier.size(24.dp), color = Color.White.copy(alpha = 0.6f), strokeWidth = 2.dp)
            else if (track?.title.isNullOrBlank()) Icon(Icons.Rounded.Lyrics, null,
                tint = Color.White.copy(alpha = 0.3f), modifier = Modifier.size(34.dp))
            Text(track?.title?.takeIf { it.isNotBlank() } ?: if (state.lyricsLoading) "歌词正在路上" else "此刻，让音乐说话",
                color = Color.White.copy(alpha = 0.80f),
                fontSize = (lyricFontSizeSp * 27f / 31f).sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 17.dp))
            val subtitle = when {
                state.lyricsLoading -> "正在获取歌曲的同步歌词"
                state.lyricsError != null -> state.lyricsError
                else -> track?.artists?.takeIf { it.isNotBlank() } ?: "这首歌暂时没有可用的同步歌词"
            }
            Text(subtitle,
                color = Color.White.copy(alpha = 0.37f), fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 10.dp))
        }
        return
    }
    val absoluteTime = lyricClock(state, animate = true)
    val latestStartedIndex = state.lyrics.indexOfLast { it.startMs <= absoluteTime }
    val lyricDisplayEndMs = remember(state.lyrics) { lyricLinesDisplayEndMs(state.lyrics) }
    val highlightedLineIndices = highlightedLyricLineIndices(state.lyrics, absoluteTime, lyricDisplayEndMs)
    val duetLineIndices = remember(state.lyrics) { rightAlignedDuetLineIndices(state.lyrics) }
    val active = highlightedLineIndices.minOrNull() ?: latestStartedIndex
    val list = rememberLazyListState(initialFirstVisibleItemIndex = active.coerceAtLeast(0))
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var follow by remember(state.current?.id) { mutableStateOf(true) }
    var userScrolling by remember { mutableStateOf(false) }
    val lastInteraction = remember { AtomicLong(SystemClock.uptimeMillis()) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    follow = false
                    userScrolling = true
                    lastInteraction.set(SystemClock.uptimeMillis())
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    lastInteraction.set(SystemClock.uptimeMillis())
                    if (!list.isScrollInProgress) userScrolling = false
                }
                else -> {}
            }
        }
    }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.distinctUntilChanged().collect { scrolling ->
            lastInteraction.set(SystemClock.uptimeMillis())
            if (!scrolling) userScrolling = false
        }
    }
    LaunchedEffect(userScrolling) { latestOnScrolling(userScrolling) }
    // After 4 seconds without touching/scrolling lyrics, smoothly return to the current line.
    LaunchedEffect(follow, dragged, state.current?.id) {
        if (follow) return@LaunchedEffect
        while (isActive && !follow) {
            if (!dragged && !list.isScrollInProgress) {
                if (SystemClock.uptimeMillis() - lastInteraction.get() >= 4_000L) {
                    follow = true
                    break
                }
            } else {
                lastInteraction.set(SystemClock.uptimeMillis())
            }
            delay(100)
        }
    }
    LaunchedEffect(active, follow, dragged, state.current?.id) {
        if (active >= 0 && follow && !dragged && !list.isScrollInProgress) {
            list.animateScrollToItem(active)
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val topPadding = if (togetherActive) {
            topFadeHeight + maxHeight * 0.125f
        } else {
            maxHeight * 0.125f
        }
        val lineGap = if (maxHeight < 300.dp) 14.dp else 22.dp
        val density = LocalDensity.current
        val visibleOffsets by remember {
            derivedStateOf {
                list.layoutInfo.visibleItemsInfo.associate { item -> item.index to item.offset }
            }
        }
        val topBlurRangePx = with(density) {
            if (togetherActive && topFadeHeight > 0.dp) topFadeHeight.toPx() else 110.dp.toPx()
        }
        LazyColumn(
            state = list,
            // Leave room for the transport controls without pushing the final lines
            // into the long, blurred tail that used to cover most of the viewport.
            contentPadding = PaddingValues(top = topPadding, bottom = maxHeight * 0.28f),
            modifier = Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val mask = if (togetherActive) {
                        val topFadeFraction = (with(density) { topFadeHeight.toPx() } /
                            size.height.coerceAtLeast(1f)).coerceIn(0.01f, 0.45f)
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            (topFadeFraction * .72f).coerceAtLeast(0.01f) to Color.White,
                            topFadeFraction to Color.White,
                            0.985f to Color.White,
                            1f to Color.Transparent,
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.045f to Color.White,
                            0.985f to Color.White,
                            1f to Color.Transparent,
                        )
                    }
                    drawRect(mask, blendMode = BlendMode.DstIn)
                },
            verticalArrangement = Arrangement.spacedBy(lineGap),
        ) {
            itemsIndexed(state.lyrics, key = { index, line -> "${line.startMs}-$index" }) { index, line ->
                val distance = (index - active).absoluteValue
                val highlighted = index in highlightedLineIndices
                val duetLine = index in duetLineIndices
                val allowed = state.trialDurationMs == null ||
                    line.startMs in state.trialStartMs..(state.trialStartMs + state.trialDurationMs)
                val opacityTarget = if (highlighted) 1f else when {
                    active < 0 && index == 0 -> 0.67f
                    distance == 1 -> 0.60f
                    distance == 2 -> 0.48f
                    else -> 0.37f
                }
                val opacity by animateFloatAsState(opacityTarget, tween(260), label = "lyric-opacity-$index")
                val scaleTarget = when {
                    highlighted -> 1f
                    distance == 1 -> 0.975f
                    distance == 2 -> 0.945f
                    else -> 0.92f
                }
                val lineScale by animateFloatAsState(scaleTarget, tween(320), label = "lyric-scale-$index")
                val itemOffset = visibleOffsets[index]
                val topBlurProgress = if (togetherActive && active >= 0 && itemOffset != null) {
                    ((topBlurRangePx - itemOffset).toFloat() / topBlurRangePx).coerceIn(0f, 1f)
                } else 0f
                val blurTarget = if (highlighted) 0f else maxOf(distance.coerceAtMost(3) * 0.72f, topBlurProgress * 5f)
                val lineBlur by animateFloatAsState(blurTarget, tween(320), label = "lyric-blur-$index")
                val upwardAlpha by animateFloatAsState(
                    if (highlighted) 1f else (1f - topBlurProgress * 0.55f).coerceIn(0.35f, 1f),
                    tween(320), label = "lyric-top-opacity-$index",
                )
                Column(
                    modifier = Modifier.fillMaxWidth().graphicsLayer {
                        alpha = opacity * upwardAlpha
                        scaleX = lineScale
                        scaleY = lineScale
                        transformOrigin = TransformOrigin(if (duetLine) 1f else 0f, 0.5f)
                    }.then(Modifier.blur(lineBlur.dp)).clickable(enabled = allowed) {
                        follow = true
                        onSeek(line.startMs)
                    }.padding(
                        start = if (duetLine) maxWidth * 0.15f else 0.dp,
                        end = if (duetLine) 0.dp else maxWidth * 0.15f,
                        top = 3.dp,
                        bottom = 3.dp,
                    ),
                    horizontalAlignment = if (duetLine) Alignment.End else Alignment.Start,
                ) {
                    WordHighlightText(line, absoluteTime, highlighted, lyricFontSizeSp, duetLine)
                    if (line.translation.isNotBlank()) Text(line.translation, color = Color.White.copy(alpha = 0.55f),
                        fontSize = (lyricFontSizeSp * 15f / 31f).sp,
                        lineHeight = (lyricFontSizeSp * 23f / 31f).sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = if (duetLine) TextAlign.End else TextAlign.Start,
                        modifier = Modifier.fillMaxWidth().padding(start = lyricGlowSideInset, top = 9.dp, end = lyricGlowSideInset))
                    if (line.romanization.isNotBlank()) Text(line.romanization, color = Color.White.copy(alpha = 0.43f),
                        fontSize = (lyricFontSizeSp * 13f / 31f).sp,
                        lineHeight = (lyricFontSizeSp * 20f / 31f).sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = if (duetLine) TextAlign.End else TextAlign.Start,
                        modifier = Modifier.fillMaxWidth().padding(start = lyricGlowSideInset, top = 5.dp, end = lyricGlowSideInset))
                }
            }
        }
    }
}

internal fun lyricLinesDisplayEndMs(lines: List<LyricLine>): Long =
    lines.maxOfOrNull { maxOf(lyricLinePlaybackEndMs(it), lyricEffectEndMs(it)) } ?: Long.MIN_VALUE

internal fun highlightedLyricLineIndices(lines: List<LyricLine>, timeMs: Long): Set<Int> =
    highlightedLyricLineIndices(lines, timeMs, lyricLinesDisplayEndMs(lines))

internal fun highlightedLyricLineIndices(lines: List<LyricLine>, timeMs: Long, displayEndMs: Long): Set<Int> {
    val latestStartedTime = lines.asSequence()
        .filter { it.startMs <= timeMs }
        .maxOfOrNull { it.startMs }
        ?: return emptySet()
    if (timeMs >= displayEndMs) return emptySet()

    return lines.indices.filterTo(linkedSetOf()) { index ->
        val line = lines[index]
        line.startMs <= timeMs && lyricLinePlaybackEndMs(line) > latestStartedTime
    }
}

internal fun rightAlignedDuetLineIndices(lines: List<LyricLine>): Set<Int> {
    var currentSpeakerIsDuet = false
    val speakerSides = mutableMapOf<String, Boolean>()
    return lines.indices.filterTo(linkedSetOf()) { index ->
        val line = lines[index]
        val speaker = speakerPrefix.find(line.text)?.groupValues?.get(1)
        if (speaker != null) {
            val key = speaker.lowercase()
            currentSpeakerIsDuet = when {
                key.startsWith("女") || key == "female" -> true
                key.startsWith("男") || key == "male" -> false
                else -> speakerSides.getOrPut(key) { speakerSides.isNotEmpty() }
            }
        }
        if (line.isDuet) currentSpeakerIsDuet = true
        line.isDuet || currentSpeakerIsDuet
    }
}

internal fun lyricLinePlaybackEndMs(line: LyricLine): Long =
    maxOf(line.endMs, line.words.maxOfOrNull { it.endMs } ?: line.startMs)

internal fun lyricEffectEndMs(line: LyricLine): Long = lyricWordRanges(line).filter { it.timing.hasEmphasis() }.maxOfOrNull { range ->
    val count = line.text.codePointCount(range.from, range.until).coerceAtLeast(1)
    val lastGlyph = count - 1
    glyphAnimationStartMs(range.timing, lastGlyph, count) +
        glyphFloatDurationMs(range.timing)
} ?: line.startMs

internal fun lyricWordRanges(line: LyricLine): List<WordRange> {
    val matches = mutableListOf<WordRange>()
    var cursor = 0
    line.words.forEach { word ->
        if (word.text.isNotEmpty()) {
            val start = line.text.indexOf(word.text, cursor)
            if (start >= 0) {
                matches += WordRange(start, start + word.text.length, word)
                cursor = start + word.text.length
            }
        }
    }
    var previousEnd = 0
    return matches.mapIndexed { index, match ->
        var start = match.from
        while (start > previousEnd) {
            val previousCodePoint = Character.codePointBefore(line.text, start)
            if (!previousCodePoint.isLyricPunctuation()) break
            start -= Character.charCount(previousCodePoint)
        }
        val nextStart = matches.getOrNull(index + 1)?.from ?: line.text.length
        var end = match.until
        while (end < nextStart) {
            val codePoint = Character.codePointAt(line.text, end)
            if (!codePoint.isLyricPunctuation()) break
            end += Character.charCount(codePoint)
        }
        previousEnd = end
        match.copy(from = start, until = end)
    }
}

private fun Int.isLyricPunctuation(): Boolean = when (Character.getType(this)) {
    Character.CONNECTOR_PUNCTUATION.toInt(),
    Character.DASH_PUNCTUATION.toInt(),
    Character.START_PUNCTUATION.toInt(),
    Character.END_PUNCTUATION.toInt(),
    Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
    Character.FINAL_QUOTE_PUNCTUATION.toInt(),
    Character.OTHER_PUNCTUATION.toInt(),
    Character.MATH_SYMBOL.toInt(),
    -> true
    else -> false
}

private fun LyricWord.hasEmphasis(): Boolean {
    val duration = (endMs - startMs).coerceAtLeast(0L)
    val characters = text.codePointCount(0, text.length).coerceAtLeast(1)
    val hasCjk = text.any { it in '\u3400'..'\u4dbf' || it in '\u4e00'..'\u9fff' }
    return duration >= 1_000L && (hasCjk || characters in 2..7)
}

internal data class WordRange(val from: Int, val until: Int, val timing: LyricWord)

internal data class GlyphRange(
    val from: Int,
    val until: Int,
    val word: WordRange,
    val index: Int,
    val count: Int,
)

private data class PositionedGlyph(
    val range: GlyphRange,
    val baseLayout: TextLayoutResult,
    val baseOrigin: Offset,
    val glowLayout: TextLayoutResult,
    val glowOrigin: Offset,
    val bounds: Rect,
)

/**
 * Apple Music-style emphasis adapted from public AMLL visual concepts.
 * The renderer stays native to this Compose screen and uses the existing word timings.
 */
@Composable
private fun WordHighlightText(line: LyricLine, timeMs: Long, active: Boolean, fontSizeSp: Float, duetLine: Boolean) {
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val density = LocalDensity.current
    val ranges = remember(line) { lyricWordRanges(line) }
    val glyphs = remember(ranges) { ranges.flatMap { word -> word.glyphs(line.text) } }
    val wordBounds = remember(layout, ranges) {
        val result = layout ?: return@remember emptyMap()
        ranges.mapNotNull { word -> textRangeBounds(result, word.from, word.until)?.let { word to it } }.toMap()
    }
    val style = MaterialTheme.typography.headlineLarge.copy(
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp * 41f / 31f).sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.45f * fontSizeSp / 31f).sp,
        textAlign = if (duetLine) TextAlign.End else TextAlign.Start,
    )
    val glowStyle = remember(style, density) {
        style.copy(shadow = Shadow(
            color = Color.White.copy(alpha = 0.60f),
            blurRadius = with(density) { 12.dp.toPx() },
        ))
    }
    val glowGlyphStyle = remember(glowStyle, density) {
        glowStyle.copy(lineHeight = (glowStyle.lineHeight.value + with(density) { 56.dp.toSp().value }).sp)
    }
    val textMeasurer = rememberTextMeasurer()
    val positionedGlyphs = remember(line, layout, glyphs, style, glowStyle, textMeasurer) {
        val lineLayout = layout ?: return@remember emptyList()
        glyphs.mapNotNull { glyph ->
            val bounds = lineLayout.getBoundingBox(glyph.from)
            if (bounds.width <= 0f || bounds.height <= 0f) return@mapNotNull null
            val glyphText = line.text.substring(glyph.from, glyph.until)
            val glowPaddingText = "\u00a0".repeat(6)
            val baseLayout = textMeasurer.measure(
                text = AnnotatedString(glyphText),
                style = style,
                softWrap = false,
                maxLines = 1,
            )
            val glyphLayout = textMeasurer.measure(
                text = AnnotatedString("$glowPaddingText$glyphText$glowPaddingText"),
                style = glowGlyphStyle,
                softWrap = false,
                maxLines = 1,
            )
            val baseBounds = baseLayout.getBoundingBox(0)
            val glyphBounds = glyphLayout.getBoundingBox(glowPaddingText.length)
            val lineNumber = lineLayout.getLineForOffset(glyph.from)
            val baseline = lineLayout.getLineBaseline(lineNumber)
            val baseOrigin = Offset(
                x = bounds.center.x - baseBounds.center.x,
                y = baseline - baseLayout.getLineBaseline(0),
            )
            val glowOrigin = Offset(
                x = bounds.center.x - glyphBounds.center.x,
                y = baseline - glyphLayout.getLineBaseline(0),
            )
            PositionedGlyph(glyph, baseLayout, baseOrigin, glyphLayout, glowOrigin, bounds)
        }
    }
    val floatDistance = with(density) { 4.dp.toPx() }
    val movingGlyphs = if (active) glyphs.filter { glyph ->
        val animation = glyphAnimation(glyph, timeMs)
        animation.glowAlpha > 0f || animation.lift > 0f
    } else emptyList()
    val restingText = remember(line.text, movingGlyphs) {
        buildAnnotatedString {
            append(line.text.ifBlank { "♪" })
            // Omit moving ink without subtracting antialiased edges from a painted copy.
            movingGlyphs.forEach { glyph ->
                addStyle(SpanStyle(color = Color.Transparent), glyph.from, glyph.until)
            }
        }
    }
    Box(Modifier.fillMaxWidth()) {
        Text(restingText, color = Color.White.copy(alpha = if (active && glyphs.isNotEmpty()) 0.36f else 1f),
            style = style,
            modifier = Modifier.padding(horizontal = lyricGlowSideInset, vertical = 28.dp).fillMaxWidth(),
            onTextLayout = { layout = it })
        if (active && glyphs.isNotEmpty()) {
            Text(
                restingText,
                color = Color.White,
                style = style,
                modifier = Modifier.padding(horizontal = lyricGlowSideInset, vertical = 28.dp)
                    .fillMaxWidth().clearAndSetSemantics { }.drawWithContent {
                    val result = layout ?: return@drawWithContent
                    ranges.forEach { word ->
                        val progress = wordProgress(word.timing, timeMs)
                        if (progress <= 0f) return@forEach
                        drawSweptWord(result, word, progress) {
                            this@drawWithContent.drawContent()
                        }
                    }
                },
            )
            Text(
                line.text,
                color = Color.White.copy(alpha = 0.54f),
                style = glowStyle,
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }.drawWithContent {
                    val leftInset = with(density) { lyricGlowSideInset.toPx() }
                    val topInset = with(density) { 28.dp.toPx() }
                    withTransform({ translate(leftInset, topInset) }) {
                        if (layout == null) return@drawWithContent
                        movingGlyphs.forEach { glyph ->
                            val positioned = positionedGlyphs.firstOrNull { it.range == glyph } ?: return@forEach
                            val sweepBounds = wordBounds[glyph.word] ?: return@forEach
                            val animation = glyphAnimation(glyph, timeMs)
                            drawAnimatedGlyph(
                                positioned = positioned,
                                sweepBounds = sweepBounds,
                                progress = wordProgress(glyph.word.timing, timeMs),
                                animation = animation,
                                floatDistance = floatDistance,
                            )
                        }
                    }
                }.padding(horizontal = lyricGlowSideInset, vertical = 28.dp),
            )
        }
    }
}

private fun WordRange.glyphs(text: String): List<GlyphRange> {
    val result = ArrayList<GlyphRange>()
    var offset = from
    var index = 0
    val count = text.substring(from, until).codePointCount(0, until - from).coerceAtLeast(1)
    while (offset < until) {
        val next = (offset + Character.charCount(Character.codePointAt(text, offset))).coerceAtMost(until)
        result += GlyphRange(offset, next, this, index, count)
        offset = next
        index++
    }
    return result
}

private fun wordProgress(word: LyricWord, timeMs: Long): Float = when {
    word.endMs <= word.startMs -> if (timeMs >= word.endMs) 1f else 0f
    timeMs <= word.startMs -> 0f
    timeMs >= word.endMs -> 1f
    else -> (timeMs - word.startMs).toFloat() / (word.endMs - word.startMs).toFloat()
}

internal data class GlyphAnimation(
    val glowAlpha: Float,
    val lift: Float,
    val scale: Float,
)

private fun glyphStaggerMs(word: LyricWord, index: Int, count: Int): Long =
    (glyphGlowDurationMs(word) / GLYPH_STAGGER_DIVISOR / count.coerceAtLeast(1) * index).roundToLong()

private fun glyphAnimationStartMs(word: LyricWord, index: Int, count: Int): Long =
    word.startMs + glyphStaggerMs(word, index, count)

private fun glyphGlowDurationMs(word: LyricWord): Long =
    (word.endMs - word.startMs).coerceAtLeast(MIN_GLYPH_GLOW_DURATION_MS)

private fun glyphFloatDurationMs(word: LyricWord): Long =
    (glyphGlowDurationMs(word) * GLYPH_FLOAT_DURATION_MULTIPLIER).roundToLong()

internal fun glyphAnimation(glyph: GlyphRange, timeMs: Long): GlyphAnimation {
    val word = glyph.word.timing
    if (!word.hasEmphasis()) return GlyphAnimation(0f, 0f, 1f)

    val wordDurationMs = word.endMs - word.startMs
    val elapsedMs = timeMs - glyphAnimationStartMs(word, glyph.index, glyph.count)
    val glowDurationMs = glyphGlowDurationMs(word)
    val floatDurationMs = glyphFloatDurationMs(word).toFloat()
    if (elapsedMs <= 0L || elapsedMs >= floatDurationMs) return GlyphAnimation(0f, 0f, 1f)

    val floatProgress = (elapsedMs / floatDurationMs).toFloat().coerceIn(0f, 1f)
    val lift = sin(floatProgress * Math.PI).toFloat()
    val glowProgress = (elapsedMs / glowDurationMs.toFloat()).coerceIn(0f, 1f)
    val glowAlpha = if (glowProgress < 0.5f) {
        smoothLyricStep(glowProgress / 0.5f)
    } else {
        1f - smoothLyricStep((glowProgress - 0.5f) / 0.5f)
    }
    var amount = wordDurationMs / 2_000f
    amount = if (amount > 1f) sqrt(amount.toDouble()).toFloat() else amount * amount * amount
    amount = (amount * 0.6f).coerceAtMost(1.2f)
    return GlyphAnimation(
        glowAlpha = if (elapsedMs < glowDurationMs) glowAlpha else 0f,
        lift = lift,
        scale = 1f + lift * 0.1f * amount,
    )
}

private fun smoothLyricStep(progress: Float): Float {
    val value = progress.coerceIn(0f, 1f)
    return value * value * (3f - 2f * value)
}

private fun DrawScope.drawAnimatedGlyph(
    positioned: PositionedGlyph,
    sweepBounds: Rect,
    progress: Float,
    animation: GlyphAnimation,
    floatDistance: Float,
) {
    val bounds = positioned.bounds
    if (bounds.width <= 0f || bounds.height <= 0f) return
    val glowPadding = (positioned.glowLayout.layoutInput.style.shadow?.blurRadius ?: 0f) * 2f + floatDistance
    val layerBounds = Rect(
        -glowPadding,
        -glowPadding - floatDistance,
        size.width + glowPadding,
        size.height + glowPadding + floatDistance,
    )
    withTransform({
        translate(0f, -animation.lift * floatDistance)
        scale(animation.scale, animation.scale, bounds.center)
    }) {
        drawText(
            textLayoutResult = positioned.baseLayout,
            color = Color.White.copy(alpha = 0.36f),
            topLeft = positioned.baseOrigin,
        )
        drawSweptMask(sweepBounds, progress) {
            drawText(
                textLayoutResult = positioned.baseLayout,
                color = Color.White,
                topLeft = positioned.baseOrigin,
            )
        }
        // Fade only the added glow. Sung letters keep their regular white highlight.
        drawContext.canvas.saveLayer(layerBounds, Paint().apply { alpha = animation.glowAlpha })
        try {
            drawText(
                textLayoutResult = positioned.glowLayout,
                color = Color.White.copy(alpha = 0.54f),
                topLeft = positioned.glowOrigin,
            )
        } finally {
            drawContext.canvas.restore()
        }
    }
}

private fun DrawScope.drawSweptWord(
    layout: TextLayoutResult,
    word: WordRange,
    progress: Float,
    drawContent: DrawScope.() -> Unit,
) {
    val bounds = textRangeBounds(layout, word.from, word.until) ?: return
    drawSweptMask(bounds, progress, drawContent)
}

private fun DrawScope.drawSweptMask(
    bounds: Rect,
    progress: Float,
    drawContent: DrawScope.() -> Unit,
) {
    if (progress <= 0f || bounds.width <= 0f) return
    if (progress >= 1f) {
        clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
            drawContent()
        }
        return
    }

    val layerBounds = Rect(0f, 0f, size.width, size.height)
    drawContext.canvas.saveLayer(layerBounds, Paint())
    try {
        clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
            drawContent()
            drawHighlightMask(bounds, progress)
        }
    } finally {
        drawContext.canvas.restore()
    }
}

private fun DrawScope.drawHighlightMask(
    bounds: Rect,
    progress: Float,
    maskBounds: Rect = Rect(0f, 0f, size.width, size.height),
) {
    if (progress >= 1f) return
    val feather = (bounds.height * 0.34f / bounds.width).coerceIn(0.025f, 0.22f)
    val featherWidth = bounds.width * feather
    val fadeEnd = bounds.left + progress * (bounds.width + featherWidth)
    val fadeStart = fadeEnd - featherWidth
    // Let the entire feather cross each edge so the first and last frames match the resting ink.
    drawRect(
        brush = Brush.horizontalGradient(listOf(Color.White, Color.Transparent), startX = fadeStart, endX = fadeEnd),
        topLeft = maskBounds.topLeft,
        size = maskBounds.size,
        blendMode = BlendMode.DstIn,
    )
}

private fun textRangeBounds(layout: TextLayoutResult, from: Int, until: Int): Rect? {
    var left = Float.POSITIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    var offset = from
    while (offset < until) {
        val bounds = layout.getBoundingBox(offset)
        if (bounds.width > 0f && bounds.height > 0f) {
            left = minOf(left, bounds.left)
            top = minOf(top, bounds.top)
            right = maxOf(right, bounds.right)
            bottom = maxOf(bottom, bounds.bottom)
        }
        offset += Character.charCount(Character.codePointAt(layout.layoutInput.text.text, offset))
    }
    return if (left.isFinite() && right > left && bottom > top) Rect(left, top, right, bottom) else null
}
