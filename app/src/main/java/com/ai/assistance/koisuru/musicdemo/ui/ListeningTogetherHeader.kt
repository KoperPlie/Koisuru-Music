package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.isActive

data class ListeningTogetherState(
    val currentAvatar: String?,
    val partnerAvatar: String?,
    val playing: Boolean,
    val accentColor: Color,
    val connected: Boolean,
)

@Composable
fun ListeningTogetherHeader(
    state: ListeningTogetherState,
    modifier: Modifier = Modifier,
    avatarSize: Dp = 40.dp,
    waveWidth: Dp = 42.dp,
    opacity: Float = 1f,
    motionStrength: Float = 1f,
    audioSpectrum: List<Float>? = null,
) {
    val waveMotion = remember { Animatable(.58f) }
    LaunchedEffect(state.playing, audioSpectrum == null) {
        if (state.playing && audioSpectrum == null) {
            while (isActive) {
                waveMotion.animateTo(.92f, tween(560, easing = FastOutSlowInEasing))
                waveMotion.animateTo(.34f, tween(560, easing = FastOutSlowInEasing))
            }
        } else {
            waveMotion.animateTo(.58f, tween(180))
        }
    }
    val displayedBands = List(9) { index ->
        val fallback = if (state.playing && audioSpectrum == null) waveMotion.value else .58f
        val target = if (state.playing) audioSpectrum?.getOrNull(index) ?: fallback else .58f
        animateFloatAsState(target, tween(90), label = "audio-spectrum-$index").value
    }

    AnimatedVisibility(
        visible = state.connected,
        modifier = modifier,
        enter = fadeIn(tween(410)) + expandVertically(tween(410)) +
            slideInVertically(tween(410)) { -it / 10 },
        exit = fadeOut(tween(230)) + shrinkVertically(tween(320)) +
            slideOutVertically(tween(300)) { -it / 12 },
    ) {
        Column(
            Modifier.fillMaxWidth().height(78.dp).padding(horizontal = 20.dp)
                .alpha(opacity.coerceIn(0f, 1f)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(47.dp)) {
                val avatarOuterSize = avatarSize + 6.dp
                val avatarCenterOffset = maxWidth * .20f - avatarOuterSize / 2
                Canvas(Modifier.fillMaxSize()) {
                    val y = size.height / 2f
                    val center = size.width / 2f
                    val outerRadius = avatarOuterSize.toPx() / 2f
                    val leftStart = size.width * .20f + outerRadius
                    val rightEnd = size.width * .80f - outerRadius
                    val halfWave = waveWidth.toPx() / 2f
                    val leftWave = center - halfWave
                    val rightWave = center + halfWave
                    val curve = 5.dp.toPx()
                    val leftPath = Path().apply {
                        moveTo(leftStart, y)
                        cubicTo(
                            leftStart + (leftWave - leftStart) * .32f, y + curve,
                            leftStart + (leftWave - leftStart) * .70f, y - curve,
                            leftWave, y,
                        )
                    }
                    val rightPath = Path().apply {
                        moveTo(rightWave, y)
                        cubicTo(
                            rightWave + (rightEnd - rightWave) * .30f, y - curve,
                            rightWave + (rightEnd - rightWave) * .68f, y + curve,
                            rightEnd, y,
                        )
                    }
                    val accent = state.accentColor
                    val lineBrush = Brush.horizontalGradient(
                        0f to accent.copy(alpha = .18f),
                        .24f to accent.copy(alpha = .68f),
                        .5f to Color.White,
                        .76f to accent.copy(alpha = .68f),
                        1f to accent.copy(alpha = .18f),
                    )
                    val paths = listOf(leftPath, rightPath)
                    paths.forEach { path ->
                        drawPath(path, accent.copy(alpha = .20f), style = Stroke(8.dp.toPx(), cap = StrokeCap.Round))
                        drawPath(path, accent.copy(alpha = .28f), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
                        drawPath(path, lineBrush, style = Stroke(1.35.dp.toPx(), cap = StrokeCap.Round))
                    }

                    val baseHeights = floatArrayOf(.30f, .42f, .62f, .86f, 1f, .80f, .57f, .39f, .25f)
                    val maxHeight = 30.dp.toPx()
                    val barWidth = 1.55.dp.toPx()
                    val spacing = 3.4.dp.toPx()
                    val total = baseHeights.size * barWidth + (baseHeights.size - 1) * spacing
                    val start = center - total / 2f
                    baseHeights.forEachIndexed { index, heightRatio ->
                        val amplitude = displayedBands.getOrElse(index) { .58f }.coerceIn(.08f, 1f)
                        val barHeight = (maxHeight * heightRatio * (.28f + amplitude * .92f) *
                            motionStrength.coerceIn(0f, 1f) + maxHeight * heightRatio * (1f - motionStrength.coerceIn(0f, 1f)))
                            .coerceAtLeast(3.dp.toPx())
                        val left = start + index * (barWidth + spacing)
                        val top = y - barHeight / 2f
                        drawRoundRect(
                            accent.copy(alpha = .25f),
                            androidx.compose.ui.geometry.Offset(left - 1.1.dp.toPx(), top - 1.4.dp.toPx()),
                            androidx.compose.ui.geometry.Size(barWidth + 2.2.dp.toPx(), barHeight + 2.8.dp.toPx()),
                            androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                        )
                        drawRoundRect(
                            Brush.verticalGradient(listOf(Color.White, accent.copy(alpha = .95f))),
                            androidx.compose.ui.geometry.Offset(left, top),
                            androidx.compose.ui.geometry.Size(barWidth, barHeight),
                            androidx.compose.ui.geometry.CornerRadius(1.dp.toPx()),
                        )
                    }
                }
                Box(
                    Modifier.align(Alignment.CenterStart).offset(x = avatarCenterOffset),
                    contentAlignment = Alignment.Center,
                ) {
                    TogetherAvatar(state.currentAvatar, "当前用户头像", state.accentColor, avatarSize)
                }
                Box(
                    Modifier.align(Alignment.CenterEnd).offset(x = -avatarCenterOffset),
                    contentAlignment = Alignment.Center,
                ) {
                    TogetherAvatar(state.partnerAvatar, "共同听歌者头像", state.accentColor, avatarSize)
                }
            }
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(width = 14.dp, height = 1.dp)
                    .background(state.accentColor.copy(alpha = .54f), CircleShape))
                Text("♫ 一起听", color = Color.White.copy(.91f), fontSize = 14.sp, lineHeight = 18.sp)
                Box(Modifier.size(width = 14.dp, height = 1.dp)
                    .background(state.accentColor.copy(alpha = .54f), CircleShape))
            }
        }
    }
}

@Composable
private fun TogetherAvatar(image: String?, description: String, accent: Color, avatarSize: Dp) {
    Box(
        Modifier.size(avatarSize + 6.dp)
            .shadow(7.dp, CircleShape, ambientColor = accent.copy(alpha = .30f), spotColor = accent.copy(alpha = .30f))
            .background(accent.copy(alpha = .24f), CircleShape)
            .border(1.dp, Color.White.copy(alpha = .80f), CircleShape)
            .padding(2.dp)
            .clip(CircleShape)
            .background(Color(0xff34313d)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Person, null, Modifier.size(avatarSize * .48f), tint = Color.White.copy(.74f))
        if (!image.isNullOrBlank()) {
            AsyncImage(image, description, Modifier.fillMaxSize().clip(CircleShape))
        }
    }
}
