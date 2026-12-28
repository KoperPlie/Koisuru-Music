package com.ai.assistance.koisuru.musicdemo.ui

import android.net.Uri
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.roundToInt

internal val LocalMusicBackdrop = staticCompositionLocalOf<Backdrop?> { null }
internal val MusicPillShape = RoundedCornerShape(50.dp)

@Composable
internal fun MusicBackdrop(backgroundUri: String?, content: @Composable BoxScope.() -> Unit) {
    val backdrop = rememberLayerBackdrop()
    val background = MaterialTheme.colorScheme.background
    val dark = background.luminance() < .5f
    Box(Modifier.fillMaxSize()) {
        // Record only the wallpaper. Panels can slide and scroll without capturing one another.
        Box(Modifier.matchParentSize().layerBackdrop(backdrop).defaultWallpaper()) {
            if (backgroundUri != null) {
                AsyncImage(
                    model = Uri.parse(backgroundUri),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        val veil = when {
            backgroundUri == null -> .32f
            dark -> .72f
            else -> .68f
        }
        Box(Modifier.matchParentSize().background(background.copy(alpha = veil)))
        CompositionLocalProvider(LocalMusicBackdrop provides backdrop) { content() }
    }
}

// Broad arcs give the glass an edge to bend even before a photo is selected.
@Composable
internal fun Modifier.defaultWallpaper(): Modifier {
    val palette = MaterialTheme.colorScheme
    val accent = palette.primary
    val dark = palette.background.luminance() < .5f
    val sky = if (dark) Color(0xFF182640) else Color(0xFFDFE7FA)
    val sea = if (dark) Color(0xFF17535D) else Color(0xFFA5DCD9)
    val base = palette.background
    return drawWithCache {
        val span = size.minDimension
        val warm = lerp(base, accent, if (dark) .46f else .48f)
        val horizon = Brush.linearGradient(listOf(sky, base, lerp(base, sea, .4f)))
        val upper = Offset(size.width * 1.07f, size.height * .12f)
        val lower = Offset(-.15f * size.width, size.height * .63f)
        val far = Offset(size.width * .95f, size.height * 1.11f)
        val upperRadius = span * .77f
        val lowerRadius = span * .55f
        val farRadius = span * .79f
        val upperLight = Brush.radialGradient(
            listOf(lerp(sky, warm, .52f), sky, warm), upper, upperRadius,
        )
        val lowerLight = Brush.radialGradient(listOf(base, lerp(sky, sea, .42f), sea), lower, lowerRadius)
        val farLight = Brush.radialGradient(listOf(sky, warm, lerp(warm, base, .48f)), far, farRadius)
        val edge = Color.White.copy(alpha = if (dark) .22f else .66f)
        onDrawBehind {
            drawRect(horizon)
            drawCircle(upperLight, upperRadius, upper)
            drawCircle(edge, upperRadius, upper, style = Stroke(1.2.dp.toPx()))
            drawCircle(lowerLight, lowerRadius, lower)
            drawCircle(edge, lowerRadius, lower, style = Stroke(1.dp.toPx()))
            drawCircle(farLight, farRadius, far)
            drawCircle(edge, farRadius, far, style = Stroke(1.2.dp.toPx()))
        }
    }
}

@Composable
internal fun Modifier.musicGlass(
    shape: Shape = RoundedCornerShape(26.dp),
    raised: Boolean = false,
    tint: Color = Color.Transparent,
): Modifier {
    val backdrop = LocalMusicBackdrop.current
    val surface = MaterialTheme.colorScheme.surface
    val dark = surface.luminance() < .5f
    val elevation = if (raised) 12.dp else 7.dp
    val frost = if (raised) 4.dp else 6.dp
    val tone = when {
        Build.VERSION.SDK_INT < 31 -> .73f
        Build.VERSION.SDK_INT < 33 || opticalShaderUnavailable -> .56f
        raised -> .09f
        else -> .16f
    }
    if (backdrop == null) {
        // Dialogs and overlays created outside MusicBackdrop still use glass
        // buttons; fall back to a flat surface instead of failing composition.
        var fallback = this.clip(shape).background(surface.copy(alpha = tone), shape)
        if (tint.alpha > 0f) fallback = fallback.background(tint, shape)
        return fallback
    }
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            if (Build.VERSION.SDK_INT >= 31) blur(frost.toPx())
            if (Build.VERSION.SDK_INT >= 33) opticalLens(if (raised) 1f else .78f, dark)
        },
        highlight = {
            Highlight(width = 1.dp, blurRadius = 1.6.dp, alpha = if (dark) .42f else .70f)
        },
        shadow = {
            Shadow(radius = elevation, color = Color.Black.copy(alpha = if (dark) .23f else .105f))
        },
        onDrawSurface = {
            drawRect(surface.copy(alpha = tone))
            if (tint.alpha > 0f) drawRect(tint)
        },
    ).clip(shape)
}

@Composable
internal fun MusicSegments(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    icons: List<ImageVector> = emptyList(),
) {
    val position = animateFloatAsState(selected.toFloat(), tween(260), label = "glass-selection")
    Box(modifier.height(50.dp).selectableGroup()) {
        BoxWithConstraints(Modifier.matchParentSize()) {
            val segmentWidth = maxWidth / labels.size
            Box(
                Modifier.offset { IntOffset((segmentWidth.toPx() * position.value).roundToInt(), 0) }
                    .width(segmentWidth).height(42.dp).align(Alignment.CenterStart)
                    .musicGlass(MusicPillShape, raised = true, tint = MaterialTheme.colorScheme.primary.copy(.16f)),
            )
        }
        Row(Modifier.fillMaxSize()) {
            labels.forEachIndexed { index, label ->
                val active = index == selected
                val tint = animateColorAsState(if (active) MusicAccent else MusicMuted, tween(180), label = "tab-tint")
                Row(
                    Modifier.weight(1f).fillMaxHeight().clip(MusicPillShape)
                        .selectable(active, role = Role.Tab) { onSelect(index) }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    icons.getOrNull(index)?.let { Icon(it, null, Modifier.size(20.dp), tint = tint.value) }
                    Text(label, color = tint.value, fontSize = 13.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}
