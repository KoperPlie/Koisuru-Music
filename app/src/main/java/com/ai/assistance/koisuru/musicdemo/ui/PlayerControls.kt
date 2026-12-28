package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.koisuru.musicdemo.MusicController
import com.ai.assistance.koisuru.musicdemo.MusicState

@Composable
internal fun PlayerControls(
    state: MusicState,
    controller: MusicController,
    lyricsVisible: Boolean,
    queueVisible: Boolean,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onQuality: () -> Unit,
    modifier: Modifier,
    onToggleListeningTogether: (() -> Unit)? = null,
    listeningTogetherActive: Boolean = false,
    onToggleListeningChat: (() -> Unit)? = null,
    listeningChatVisible: Boolean = false,
    chatPaneOnly: Boolean = false,
) {
    BoxWithConstraints(modifier) {
        val small = maxHeight < 185.dp
        val buttonSize = (maxHeight * .32f).coerceIn(44.dp, 76.dp)
        if (chatPaneOnly) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                PlayerPaneBar(
                    lyricsVisible = lyricsVisible,
                    queueVisible = queueVisible,
                    onToggleLyrics = onToggleLyrics,
                    onToggleQueue = onToggleQueue,
                    onToggleListeningTogether = onToggleListeningTogether,
                    listeningTogetherActive = listeningTogetherActive,
                    onToggleListeningChat = onToggleListeningChat,
                    listeningChatVisible = listeningChatVisible,
                    small = small,
                )
            }
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerTimeline(state, controller::seek, onQuality, small)
                Row(Modifier.weight(1f).fillMaxWidth(.94f), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    GlassControl(Transport.PREVIOUS, buttonSize, state.canSkipBack, controller::previous)
                    val action = when {
                        state.buffering && state.playWhenReady -> Transport.LOADING
                        state.playWhenReady -> Transport.PAUSE
                        else -> Transport.PLAY
                    }
                    GlassControl(action, buttonSize, true, controller::toggle)
                    GlassControl(Transport.NEXT, buttonSize, state.canSkipForward, controller::next)
                }
                PlayerPaneBar(
                    lyricsVisible = lyricsVisible,
                    queueVisible = queueVisible,
                    onToggleLyrics = onToggleLyrics,
                    onToggleQueue = onToggleQueue,
                    onToggleListeningTogether = onToggleListeningTogether,
                    listeningTogetherActive = listeningTogetherActive,
                    onToggleListeningChat = onToggleListeningChat,
                    listeningChatVisible = listeningChatVisible,
                    small = small,
                )
                Spacer(Modifier.height(if (small) 3.dp else this@BoxWithConstraints.maxHeight * .054f))
            }
        }
    }
}

@Composable
private fun PlayerPaneBar(
    lyricsVisible: Boolean,
    queueVisible: Boolean,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onToggleListeningTogether: (() -> Unit)?,
    listeningTogetherActive: Boolean,
    onToggleListeningChat: (() -> Unit)?,
    listeningChatVisible: Boolean,
    small: Boolean,
) {
    val showListeningChat = listeningTogetherActive && onToggleListeningChat != null
    Row(Modifier.fillMaxWidth(if (showListeningChat) .94f else .75f).height(if (small) 38.dp else 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        PlayerPaneButton(
            title = if (queueVisible) {
                if (lyricsVisible) "返回歌词" else "返回专辑封面"
            } else if (lyricsVisible) "显示专辑封面" else "显示歌词",
            active = lyricsVisible,
            onClick = onToggleLyrics,
        ) { tint ->
            AnimatedContent(lyricsVisible, contentAlignment = Alignment.Center, label = "lyrics-toggle",
                transitionSpec = {
                    (fadeIn(tween(160, 50)) + scaleIn(tween(220), initialScale = .72f))
                        .togetherWith(fadeOut(tween(110)) + scaleOut(tween(130), targetScale = .74f))
                }) { showAlbum ->
                Icon(if (showAlbum) Icons.Rounded.Album else Icons.Rounded.Lyrics,
                    null, Modifier.size(24.dp), tint = tint)
            }
        }
        Box(Modifier.size(48.dp)
            .then(if (onToggleListeningTogether == null) Modifier else Modifier
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "邀请联系人一起听", onClick = onToggleListeningTogether))
            .semantics {
                contentDescription = if (onToggleListeningTogether == null) "一起听歌，暂未开放" else "一起听"
                role = Role.Button
                if (onToggleListeningTogether == null) disabled()
            }, contentAlignment = Alignment.Center) {
            Icon(ListenTogetherIcon, null, Modifier.size(25.dp),
                tint = Color.White.copy(when {
                    onToggleListeningTogether == null -> .46f
                    listeningTogetherActive -> .96f
                    else -> .72f
                }))
        }
        if (showListeningChat) {
            PlayerPaneButton("一起听聊天", active = listeningChatVisible,
                onClick = requireNotNull(onToggleListeningChat)) { tint ->
                Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.size(25.dp), tint = tint)
            }
        }
        PlayerPaneButton(if (queueVisible) "收起播放列表" else "显示播放列表", queueVisible, onToggleQueue) { tint ->
            Icon(Icons.AutoMirrored.Rounded.List, null, Modifier.size(28.dp), tint = tint)
        }
    }
}

@Composable
private fun PlayerPaneButton(title: String, active: Boolean, onClick: () -> Unit, content: @Composable (Color) -> Unit) {
    val tint by animateColorAsState(Color.White.copy(if (active) 1f else .62f), tween(220), label = "pane-tint")
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = title }, contentAlignment = Alignment.Center) {
        content(tint)
    }
}

private val ListenTogetherIcon: ImageVector by lazy {
    ImageVector.Builder("ListenTogether", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round) {
            moveTo(2.8f, 15f)
            verticalLineTo(12f)
            curveTo(2.8f, 6.9f, 6.9f, 2.8f, 12f, 2.8f)
            curveTo(17.1f, 2.8f, 21.2f, 6.9f, 21.2f, 12f)
            verticalLineTo(15f)
        }
        path(fill = SolidColor(Color.Black)) {
            moveTo(4f, 12.5f)
            curveTo(5.5f, 12.5f, 6.4f, 13.4f, 6.4f, 14.8f)
            verticalLineTo(19f)
            curveTo(6.4f, 20.4f, 5.5f, 21.1f, 4.3f, 20.7f)
            curveTo(2.6f, 20.2f, 1.7f, 18.8f, 1.7f, 17f)
            verticalLineTo(14.8f)
            curveTo(1.7f, 13.4f, 2.6f, 12.5f, 4f, 12.5f)
            close()
            moveTo(20f, 12.5f)
            curveTo(18.5f, 12.5f, 17.6f, 13.4f, 17.6f, 14.8f)
            verticalLineTo(19f)
            curveTo(17.6f, 20.4f, 18.5f, 21.1f, 19.7f, 20.7f)
            curveTo(21.4f, 20.2f, 22.3f, 18.8f, 22.3f, 17f)
            verticalLineTo(14.8f)
            curveTo(22.3f, 13.4f, 21.4f, 12.5f, 20f, 12.5f)
            close()
            moveTo(12f, 11f)
            curveTo(10.5f, 8.9f, 7.8f, 10f, 7.8f, 12.2f)
            curveTo(7.8f, 13.9f, 9.8f, 15.4f, 12f, 17.2f)
            curveTo(14.2f, 15.4f, 16.2f, 13.9f, 16.2f, 12.2f)
            curveTo(16.2f, 10f, 13.5f, 8.9f, 12f, 11f)
            close()
        }
    }.build()
}

@Composable
private fun PlayerTimeline(state: MusicState, onSeek: (Long) -> Unit, onQuality: () -> Unit, small: Boolean) {
    val duration = state.durationMs.coerceAtLeast(0L)
    var scrub by remember(state.current?.id) { mutableStateOf<Long?>(null) }
    val position = (scrub ?: state.positionMs).coerceIn(0, duration)
    val fraction = if (duration == 0L) 0f else position.toFloat() / duration
    val progressColor by animateFloatAsState(if (scrub == null) .74f else 1f, tween(130), label = "seek-alpha")
    // The hit region is independent of the thin visible track. Seeking commits once on release.
    Canvas(Modifier.fillMaxWidth().height(if (small) 22.dp else 30.dp)
        .semantics {
            contentDescription = "播放进度"
            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
            stateDescription = playerTime(position) + " / " + playerTime(duration)
            if (duration > 0) setProgress { onSeek((it.coerceIn(0f, 1f) * duration).toLong()); true }
        }
        .pointerInput(state.current?.id, duration) {
            if (duration == 0L) return@pointerInput
            fun timestamp(x: Float) = ((x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f) * duration).toLong()
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                scrub = timestamp(down.position.x)
                try {
                    while (true) {
                        val point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (point.isConsumed) break
                        val time = timestamp(point.position.x)
                        point.consume()
                        scrub = time
                        if (!point.pressed) {
                            onSeek(time)
                            break
                        }
                    }
                } finally { scrub = null }
            }
        }) {
        val height = 3.dp.toPx()
        val origin = Offset(0f, center.y - height / 2)
        val radius = CornerRadius(height / 2)
        drawRoundRect(Color.White.copy(.22f), origin, Size(size.width, height), radius)
        if (fraction > 0f) drawRoundRect(Color.White.copy(progressColor), origin, Size(size.width * fraction, height), radius)
    }
    Box(Modifier.fillMaxWidth().height(if (small) 29.dp else 34.dp), contentAlignment = Alignment.Center) {
        val digits = TextStyle(color = Color.White.copy(.52f), fontSize = 13.sp,
            fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
        Text(playerTime(position), Modifier.align(Alignment.CenterStart), style = digits)
        Text("−" + playerTime(duration - position), Modifier.align(Alignment.CenterEnd), style = digits)
        val quality = state.actualQuality.substringBefore(" · ").ifBlank { "音质" }
        val label = if (state.trialDurationMs == null) quality else "试听 · $quality"
        Box(Modifier.fillMaxHeight().clip(CircleShape).clickable(role = Role.Button, onClickLabel = "设置播放音质",
            onClick = onQuality), contentAlignment = Alignment.Center) {
            Row(Modifier.clip(CircleShape).background(Color.White.copy(.105f))
                .border(.5.dp, Color.White.copy(.09f), CircleShape).padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Rounded.GraphicEq, null, Modifier.size(14.dp), tint = Color.White.copy(.72f))
                AnimatedContent(label, label = "quality", transitionSpec = {
                    fadeIn(tween(180)).togetherWith(fadeOut(tween(130)))
                }) { text ->
                    Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White.copy(.8f),
                        maxLines = 1, lineHeight = 16.sp)
                }
            }
        }
    }
}

private enum class Transport(val description: String) {
    PLAY("播放"), PAUSE("暂停"), LOADING("暂停加载中的歌曲"), PREVIOUS("上一首"), NEXT("下一首")
}

@Composable
private fun GlassControl(action: Transport, side: Dp, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .84f else 1f, spring(dampingRatio = .62f), label = "control-press")
    val opacity by animateFloatAsState(if (enabled) 1f else .23f, tween(200), label = "control-enabled")
    Box(Modifier.size(side).graphicsLayer { scaleX = scale; scaleY = scale; alpha = opacity }
        .semantics { contentDescription = action.description }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        AnimatedContent(action, label = "transport-icon", contentAlignment = Alignment.Center, transitionSpec = {
            (fadeIn(tween(160)) + scaleIn(tween(210), initialScale = .78f))
                .togetherWith(fadeOut(tween(110)) + scaleOut(tween(150), targetScale = .72f))
        }) { icon ->
            if (icon == Transport.LOADING) {
                CircularProgressIndicator(Modifier.size(side * .42f), color = Color.White.copy(.89f), strokeWidth = 2.8.dp)
            } else {
                GlassGlyph(icon, Modifier.size(side * .64f))
            }
        }
    }
}

// Shape the glass itself into a playback symbol; leave the space around it transparent.
@Composable
private fun GlassGlyph(icon: Transport, modifier: Modifier) {
    Canvas(modifier.graphicsLayer { if (icon == Transport.PREVIOUS) scaleX = -1f }) {
        val d = size.minDimension
        val path = Path()
        fun triangle(x: Float, y: Float, w: Float, h: Float) {
            fun px(t: Float) = (x + t * w) * d
            fun py(t: Float) = (y + t * h) * d
            path.moveTo(px(0f), py(.135f))
            path.cubicTo(px(0f), py(.01f), px(.045f), py(-.025f), px(.16f), py(.032f))
            path.lineTo(px(.92f), py(.416f))
            path.cubicTo(px(1.025f), py(.47f), px(1.025f), py(.53f), px(.92f), py(.584f))
            path.lineTo(px(.16f), py(.968f))
            path.cubicTo(px(.045f), py(1.025f), px(0f), py(.99f), px(0f), py(.865f))
            path.close()
        }
        when (icon) {
            Transport.PLAY -> triangle(.15f, .06f, .83f, .88f)
            Transport.PAUSE -> for (x in listOf(.15f, .57f)) {
                path.addRoundRect(RoundRect(Rect(x * d, .08f * d, (x + .28f) * d, .92f * d), CornerRadius(.075f * d)))
            }
            else -> {
                triangle(.015f, .22f, .49f, .56f)
                triangle(.49f, .22f, .49f, .56f)
            }
        }
        drawPath(path, Brush.linearGradient(
            0f to Color.White.copy(.99f), .39f to Color.White.copy(.91f), .52f to Color.White.copy(.66f),
            .82f to Color(0xffe7f8ff).copy(.82f), 1f to Color.White.copy(.97f),
            start = Offset(d * .36f, 0f), end = Offset(d * .6f, d),
        ))
        drawPath(path, Brush.linearGradient(listOf(Color.White, Color.White.copy(.24f), Color.White.copy(.87f))),
            style = Stroke(width = .95.dp.toPx()))
    }
}

private fun playerTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
