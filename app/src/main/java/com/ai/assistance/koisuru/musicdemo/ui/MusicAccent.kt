package com.ai.assistance.koisuru.musicdemo.ui

import android.app.WallpaperManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import com.ai.assistance.koisuru.musicdemo.MusicSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val MusicAccents = listOf(
    Color(0xFFE75D68), Color(0xFF778DFF), Color(0xFF4DBB9B), Color(0xFFD78A48), Color(0xFFAA7CE0),
)

internal data class AccentSource(val color: Color, val label: String)

@Composable
internal fun rememberAccentSource(settings: MusicSettings): AccentSource {
    val manual = MusicAccents[settings.accentIndex]
    if (!settings.followWallpaper) return AccentSource(manual, "手动选择")
    val background = settings.backgroundUri
    if (background == null) {
        val systemColor = if (Build.VERSION.SDK_INT >= 27) systemWallpaperColor() else null
        return if (systemColor != null) AccentSource(systemColor, "系统壁纸")
        else AccentSource(manual, "系统取色不可用，暂用手选色")
    }

    val context = LocalContext.current
    // A new URI owns a new result. Cancellation can't replace a newer wallpaper or manual color.
    var source by remember(background) { mutableStateOf<AccentSource?>(null) }
    LaunchedEffect(background) {
        source = try {
            val argb = withContext(Dispatchers.Default) {
                BackgroundThemeColorExtractor.extract(context, Uri.parse(background))
            }
            AccentSource(Color(argb), "应用壁纸")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            AccentSource(manual, "壁纸取色失败，暂用手选色")
        }
    }
    return source ?: AccentSource(manual, "正在从壁纸取色")
}

@RequiresApi(27)
@Composable
private fun systemWallpaperColor(): Color? {
    val context = LocalContext.current
    val manager = remember(context) { WallpaperManager.getInstance(context) }
    var color by remember(manager) { mutableStateOf<Color?>(null) }
    DisposableEffect(manager) {
        val listener = WallpaperManager.OnColorsChangedListener { colors, which ->
            if (which and WallpaperManager.FLAG_SYSTEM != 0) {
                color = colors?.primaryColor?.toArgb()?.let { Color(it) }
            }
        }
        val registered = runCatching {
            manager.addOnColorsChangedListener(listener, Handler(Looper.getMainLooper()))
        }.isSuccess
        onDispose {
            if (registered) runCatching { manager.removeOnColorsChangedListener(listener) }
        }
    }
    LaunchedEffect(manager) {
        val initial = withContext(Dispatchers.IO) {
            runCatching { manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb() }.getOrNull()
        }
        if (color == null && initial != null) color = Color(initial)
    }
    return color
}

// Adjust lightness independently of hue. Reserve travel in both directions even for black/white art.
internal fun Color.withTone(tone: Int): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    val base = hsl[2].coerceIn(.30f, .73f)
    hsl[2] = if (tone < 0) base + (base - .16f) * tone / 100f else base + (.90f - base) * tone / 100f
    return Color(ColorUtils.HSLToColor(hsl))
}

internal fun Color.foreground(): Color = if (luminance() > .179f) Color.Black else Color.White

// Only the small text/icon variant needs contrast correction. Filled controls retain the chosen tone.
internal fun Color.accentInk(dark: Boolean): Color {
    val original = toArgb()
    val ink = if (dark) android.graphics.Color.WHITE else android.graphics.Color.BLACK
    val surface = if (dark) 0xff383942.toInt() else 0xffe5e5ea.toInt()
    for (step in 0..20) {
        val mixed = ColorUtils.blendARGB(original, ink, step * .05f)
        if (ColorUtils.calculateContrast(mixed, surface) >= 4.5) return Color(mixed)
    }
    return Color(ink)
}
