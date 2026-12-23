package com.ai.assistance.koisuru.musicdemo.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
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
import kotlin.math.min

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
                fontSize = 27.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 17.dp))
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
    val active = state.lyrics.indexOfLast { it.startMs <= absoluteTime }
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
        if (follow && !dragged && !list.isScrollInProgress) list.animateScrollToItem(active.coerceAtLeast(0))
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val topPadding = maxHeight * 0.125f
        val lineGap = if (maxHeight < 300.dp) 14.dp else 22.dp
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(top = topPadding, bottom = maxHeight * 0.78f),
            modifier = Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(Brush.verticalGradient(
                        0f to Color.Transparent, 0.07f to Color.White,
                        0.69f to Color.White, 1f to Color.Transparent,
                    ), blendMode = BlendMode.DstIn)
                },
            verticalArrangement = Arrangement.spacedBy(lineGap),
        ) {
            itemsIndexed(state.lyrics, key = { index, line -> "${line.startMs}-$index" }) { index, line ->
                val distance = (index - active).absoluteValue
                val selected = index == active
                val allowed = state.trialDurationMs == null ||
                    line.startMs in state.trialStartMs..(state.trialStartMs + state.trialDurationMs)
                val opacityTarget = if (selected) 1f else when {
                    active < 0 && index == 0 -> 0.67f
                    distance == 1 -> 0.60f
                    distance == 2 -> 0.48f
                    else -> 0.37f
                }
                val opacity by animateFloatAsState(opacityTarget, tween(260), label = "lyric-opacity-$index")
                Column(Modifier.fillMaxWidth().graphicsLayer {
                    alpha = opacity
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }.clip(RoundedCornerShape(10.dp)).clickable(enabled = allowed) {
                    follow = true
                    onSeek(line.startMs)
                }.padding(vertical = 3.dp)) {
                    AnimatedContent(
                        targetState = selected,
                        transitionSpec = { fadeIn(tween(280)) togetherWith fadeOut(tween(210)) },
                        label = "lyric-highlight-$index",
                    ) { highlighted ->
                        Column(Modifier.fillMaxWidth()) {
                            WordHighlightText(line, if (highlighted) absoluteTime else 0, highlighted)
                            if (line.translation.isNotBlank()) Text(line.translation, color = Color.White.copy(alpha = 0.55f),
                                fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(top = 9.dp))
                            if (line.romanization.isNotBlank()) Text(line.romanization, color = Color.White.copy(alpha = 0.43f),
                                fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal,
                                modifier = Modifier.padding(top = 5.dp))
                        }
                    }
                }
            }
        }
    }
}

private data class WordRange(val from: Int, val until: Int, val timing: LyricWord)

/** Each sung glyph is clipped at its actual laid-out position, including wrapped words. */
@Composable
private fun WordHighlightText(line: LyricLine, timeMs: Long, active: Boolean) {
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val ranges = remember(line) {
        var cursor = 0
        buildList {
            line.words.forEach { word ->
                if (word.text.isNotEmpty()) {
                    val start = line.text.indexOf(word.text, cursor)
                    if (start >= 0) {
                        add(WordRange(start, start + word.text.length, word))
                        cursor = start + word.text.length
                    }
                }
            }
        }
    }
    val style = MaterialTheme.typography.headlineLarge.copy(fontSize = 31.sp, lineHeight = 41.sp,
        fontWeight = FontWeight.Bold, letterSpacing = (-0.45).sp, textAlign = TextAlign.Start)
    Box(Modifier.fillMaxWidth()) {
        Text(line.text.ifBlank { "♪" }, color = Color.White.copy(alpha = if (active && ranges.isNotEmpty()) 0.36f else 1f),
            style = style, modifier = Modifier.fillMaxWidth(), onTextLayout = { layout = it })
        if (active && ranges.isNotEmpty()) {
            Text(line.text, color = Color.White, style = style,
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }.drawWithContent {
                    val result = layout ?: return@drawWithContent
                    val path = Path()
                    ranges.forEach { range ->
                        val word = range.timing
                        val progress = when {
                            timeMs < word.startMs -> 0f
                            word.endMs <= word.startMs || timeMs >= word.endMs -> 1f
                            else -> (timeMs - word.startMs).toFloat() / (word.endMs - word.startMs).toFloat()
                        }
                        if (progress <= 0f) return@forEach
                        val glyphs = mutableListOf<Pair<Int, Rect>>()
                        var offset = range.from
                        while (offset < range.until && offset < result.layoutInput.text.length) {
                            val bounds = result.getBoundingBox(offset)
                            if (bounds.width > 0f && bounds.height > 0f) glyphs += offset to bounds
                            offset += Character.charCount(Character.codePointAt(line.text, offset))
                        }
                        var remaining = glyphs.sumOf { it.second.width.toDouble() }.toFloat() * progress
                        for ((index, bounds) in glyphs) {
                            if (remaining <= 0f) break
                            val width = min(bounds.width, remaining)
                            val rtl = result.getBidiRunDirection(index) == ResolvedTextDirection.Rtl
                            path.addRect(Rect(
                                left = if (rtl) bounds.right - width else bounds.left,
                                top = bounds.top,
                                right = if (rtl) bounds.right else bounds.left + width,
                                bottom = bounds.bottom,
                            ))
                            remaining -= bounds.width
                        }
                    }
                    clipPath(path) { this@drawWithContent.drawContent() }
                },
            )
        }
    }
}
