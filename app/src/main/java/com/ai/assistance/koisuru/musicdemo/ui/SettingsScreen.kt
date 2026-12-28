package com.ai.assistance.koisuru.musicdemo.ui

import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ai.assistance.koisuru.musicdemo.MusicSettings
import com.ai.assistance.koisuru.musicdemo.NotificationLyricMode
import com.ai.assistance.koisuru.musicdemo.NotificationLyricTranslationOrder
import com.ai.assistance.koisuru.musicdemo.NotificationLyricPosition
import com.ai.assistance.koisuru.musicdemo.Track
import com.ai.assistance.koisuru.musicdemo.notificationLines
import kotlin.math.roundToInt

@Composable
internal fun SettingsScreen(
    settings: MusicSettings,
    source: AccentSource,
    track: Track?,
    onChange: (MusicSettings) -> Unit,
    onPreviewTone: (Int) -> Unit,
    onCommitTone: () -> Unit,
    onPickBackground: () -> Unit,
    onClearBackground: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        SettingsGroup("外观") {
            WallpaperRow(settings.backgroundUri, onPickBackground, onClearBackground)
            SettingsDivider()
            SwitchRow("暗色模式", Icons.Rounded.DarkMode, settings.darkMode) {
                onChange(settings.copy(darkMode = it))
            }
        }
        SettingsGroup("显示") {
            AppDpiSetting(settings.appDpiScale) { scale ->
                onChange(settings.copy(appDpiScale = scale))
            }
            SettingsDivider()
            LyricFontSetting(settings.lyricFontSizeSp) { size ->
                onChange(settings.copy(lyricFontSizeSp = size))
            }
        }
        SettingsGroup("播放行为") {
            SwitchRow(
                "与其他应用同时播放",
                Icons.Rounded.GraphicEq,
                settings.allowOtherAppsAudio,
                "其他应用播放声音时，Koisuru Music 继续播放",
            ) { enabled ->
                onChange(settings.copy(allowOtherAppsAudio = enabled))
            }
            SettingsDivider()
            SwitchRow(
                "无缝播放",
                Icons.Rounded.SkipNext,
                settings.gaplessPlayback,
                "提前准备下一首，在曲目结束时直接衔接",
            ) { enabled ->
                onChange(settings.copy(gaplessPlayback = enabled))
            }
        }
        SettingsGroup("一起听聊天") {
            ListeningChatAppearance(settings, onChange)
        }
        SettingsGroup("强调色") {
            SwitchRow("跟随壁纸取色", Icons.Rounded.Palette, settings.followWallpaper, source.label) {
                onChange(settings.copy(followWallpaper = it))
            }
            AccentSwatches(settings) { index ->
                onChange(settings.copy(accentIndex = index, followWallpaper = false))
            }
            SettingsDivider()
            ToneSlider(source.color, settings.accentTone, onPreviewTone, onCommitTone)
        }
        SettingsGroup("状态栏歌词") {
            NotificationSettings(settings, track, onChange)
        }
    }
}

@Composable
private fun ListeningChatAppearance(settings: MusicSettings, onChange: (MusicSettings) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("消息字体大小", color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("调整聊天消息和场景文字", color = MusicMuted, fontSize = 12.sp)
            }
            Text("${settings.listeningChatFontSizeSp.roundToInt()} sp", color = MusicAccent,
                fontSize = 14.sp, fontWeight = FontWeight.Bold)
            TextButton(
                onClick = { onChange(settings.copy(listeningChatFontSizeSp = 15f)) },
                enabled = settings.listeningChatFontSizeSp != 15f,
            ) {
                Text("重置", color = if (settings.listeningChatFontSizeSp == 15f) MusicMuted else MusicAccent,
                    fontSize = 12.sp)
            }
        }
        Slider(
            value = settings.listeningChatFontSizeSp,
            onValueChange = { onChange(settings.copy(listeningChatFontSizeSp = it.roundToInt().toFloat())) },
            valueRange = 12f..22f,
            steps = 9,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "一起听消息字体大小" },
        )
        SettingsDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("气泡大小", color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("调整气泡留白和圆角", color = MusicMuted, fontSize = 12.sp)
            }
            Text("${(settings.listeningChatBubbleScale * 100).roundToInt()}%", color = MusicAccent,
                fontSize = 14.sp, fontWeight = FontWeight.Bold)
            TextButton(
                onClick = { onChange(settings.copy(listeningChatBubbleScale = 1f)) },
                enabled = settings.listeningChatBubbleScale != 1f,
            ) {
                Text("重置", color = if (settings.listeningChatBubbleScale == 1f) MusicMuted else MusicAccent,
                    fontSize = 12.sp)
            }
        }
        Slider(
            value = settings.listeningChatBubbleScale,
            onValueChange = { onChange(settings.copy(listeningChatBubbleScale = (it * 20).roundToInt() / 20f)) },
            valueRange = 0.8f..1.3f,
            steps = 9,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "一起听气泡大小" },
        )
        Column(
            Modifier.fillMaxWidth().padding(top = 10.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .52f), RoundedCornerShape(20.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "这段副歌的情绪一下就起来了。",
                Modifier.align(Alignment.Start)
                    .background(Color.White.copy(alpha = .045f), RoundedCornerShape(20.dp * settings.listeningChatBubbleScale))
                    .border(1.dp, Color.White.copy(alpha = .12f), RoundedCornerShape(20.dp * settings.listeningChatBubbleScale))
                    .padding(
                        horizontal = 15.dp * settings.listeningChatBubbleScale,
                        vertical = 11.dp * settings.listeningChatBubbleScale,
                    ),
                color = MusicInk,
                fontSize = settings.listeningChatFontSizeSp.sp,
                lineHeight = (settings.listeningChatFontSizeSp * 22f / 15f).sp,
                fontWeight = FontWeight.Medium,
            )
            Text("设置会同步应用到聊天消息。", color = MusicMuted, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun AppDpiSetting(scale: Float, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("全局 DPI", color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("调整 Koisuru Music 内所有页面的界面密度", color = MusicMuted, fontSize = 12.sp)
            }
            Text("${(scale * 100).roundToInt()}%", color = MusicAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = { onChange(1f) }, enabled = scale != 1f) {
                Text("重置", color = if (scale == 1f) MusicMuted else MusicAccent, fontSize = 12.sp)
            }
        }
        Slider(
            value = scale,
            onValueChange = { onChange((it * 20).roundToInt() / 20f) },
            valueRange = 0.8f..1.3f,
            steps = 9,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "全局 DPI" },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("紧凑", color = MusicMuted, fontSize = 11.sp)
            Text("默认", color = MusicMuted, fontSize = 11.sp)
            Text("宽松", color = MusicMuted, fontSize = 11.sp)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .52f), RoundedCornerShape(20.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Box(Modifier.size(40.dp).background(MusicAccent.copy(alpha = .2f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, null, tint = MusicAccent)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("歌曲标题预览", color = MusicInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("歌手名称 · 播放页面", color = MusicMuted, fontSize = 11.sp)
            }
            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp), tint = MusicAccent)
        }
    }
}

@Composable
private fun LyricFontSetting(sizeSp: Float, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("歌词页字体大小", color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("同步预览歌词原文与翻译", color = MusicMuted, fontSize = 12.sp)
            }
            Text("${sizeSp.roundToInt()} sp", color = MusicAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = { onChange(31f) }, enabled = sizeSp != 31f) {
                Text("重置", color = if (sizeSp == 31f) MusicMuted else MusicAccent, fontSize = 12.sp)
            }
        }
        Slider(
            value = sizeSp,
            onValueChange = { onChange(it.roundToInt().toFloat()) },
            valueRange = 20f..44f,
            steps = 23,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "歌词页字体大小" },
        )
        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .52f), RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("让音乐停在这一刻", color = MusicInk, fontSize = sizeSp.sp,
                lineHeight = (sizeSp * 1.32f).sp, fontWeight = FontWeight.Bold)
            Text("Let the music stay here", color = MusicMuted, fontSize = (sizeSp * 15f / 31f).sp,
                lineHeight = (sizeSp * 23f / 31f).sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.widthIn(max = 600.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(title, Modifier.padding(start = 6.dp), color = MusicInk, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(28.dp)).padding(vertical = 5.dp), content = content)
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 18.dp), thickness = .7.dp, color = MusicInk.copy(.13f))
}

@Composable
private fun WallpaperRow(uri: String?, onPick: () -> Unit, onClear: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clickable(role = Role.Button, onClick = onPick)
                .padding(start = 18.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            Box(Modifier.size(42.dp, 55.dp).clip(RoundedCornerShape(12.dp)).defaultWallpaper()
                .border(1.dp, Color.White.copy(.55f), RoundedCornerShape(12.dp))) {
                if (uri != null) {
                    AsyncImage(Uri.parse(uri), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("应用壁纸", color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(if (uri == null) "从相册选择" else "更换图片", color = MusicAccent, fontSize = 13.sp)
            }
            if (uri == null) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(22.dp), tint = MusicMuted)
        }
        if (uri != null) {
            TextButton(onClick = onClear, modifier = Modifier.musicGlass(MusicPillShape)) {
                Text("恢复默认", color = MusicInk, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    icon: ImageVector,
    checked: Boolean,
    detail: String? = null,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onToggle)
            .padding(horizontal = 18.dp, vertical = 9.dp).heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint = MusicAccent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (detail != null) Text(detail, color = MusicMuted, fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedBorderColor = MusicInk.copy(.18f),
                uncheckedTrackColor = MusicInk.copy(.14f),
                uncheckedBorderColor = MusicInk.copy(.22f),
                uncheckedThumbColor = MusicInk.copy(.76f),
            ),
        )
    }
}

@Composable
private fun AccentSwatches(settings: MusicSettings, onSelect: (Int) -> Unit) {
    val names = listOf("珊瑚红", "海蓝", "薄荷绿", "琥珀橙", "紫罗兰")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 10.dp).selectableGroup(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MusicAccents.forEachIndexed { index, swatch ->
            val selected = !settings.followWallpaper && settings.accentIndex == index
            val fill = swatch.withTone(settings.accentTone)
            Box(
                Modifier.weight(1f).height(50.dp).clip(CircleShape)
                    .selectable(selected, role = Role.RadioButton, onClick = { onSelect(index) })
                    .semantics { contentDescription = names[index] },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(43.dp)
                        .then(if (selected) Modifier.border(2.dp, MusicInk, CircleShape) else Modifier)
                        .padding(5.dp).background(fill, CircleShape)
                        .border(.8.dp, Color.White.copy(.48f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = fill.foreground())
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToneSlider(color: Color, tone: Int, onPreview: (Int) -> Unit, onCommit: () -> Unit) {
    val tones = remember(color) { Brush.horizontalGradient((-100..100 step 20).map { color.withTone(it) }) }
    val accent = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 4.dp, bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp).background(accent, CircleShape).border(.7.dp, MusicInk.copy(.20f), CircleShape))
            Text("颜色深浅", Modifier.weight(1f).padding(start = 10.dp), color = MusicInk,
                fontSize = 14.sp, fontWeight = FontWeight.Medium)
            TextButton(
                onClick = {
                    onPreview(0)
                    onCommit()
                },
                enabled = tone != 0,
                contentPadding = PaddingValues(horizontal = 5.dp),
            ) {
                Icon(Icons.Rounded.Restore, null, Modifier.size(16.dp), tint = if (tone == 0) MusicMuted else MusicAccent)
                Spacer(Modifier.width(4.dp))
                Text("重置", color = if (tone == 0) MusicMuted else MusicAccent, fontSize = 12.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("深", color = MusicMuted, fontSize = 12.sp)
            Slider(
                value = tone.toFloat(),
                onValueChange = { onPreview(it.roundToInt()) },
                valueRange = -100f..100f,
                onValueChangeFinished = onCommit,
                modifier = Modifier.weight(1f).semantics { contentDescription = "强调色深浅" },
                thumb = {
                    Box(Modifier.size(26.dp).shadow(4.dp, CircleShape)
                        .background(accent, CircleShape).border(3.dp, Color.White, CircleShape))
                },
                track = {
                    Box(Modifier.fillMaxWidth().height(9.dp).background(tones, CircleShape))
                },
            )
            Text("浅", color = MusicMuted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun NotificationSettings(settings: MusicSettings, track: Track?, onChange: (MusicSettings) -> Unit) {
    val position = settings.notificationLyricPosition
    val mode = settings.notificationLyricMode
    val translationOrder = settings.notificationLyricTranslationOrder
    val mainName = when (position) {
        NotificationLyricPosition.TITLE -> "歌名"
        NotificationLyricPosition.ARTIST -> "歌手"
        NotificationLyricPosition.BILINGUAL -> "歌词"
    }
    MusicSegments(
        labels = listOf("歌名行", "歌手行", "原文和翻译"),
        selected = position.ordinal,
        onSelect = { onChange(settings.copy(notificationLyricPosition = NotificationLyricPosition.entries[it])) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)
            .background(MusicInk.copy(.09f), CircleShape).padding(4.dp),
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (track != null && track.coverUrl.isNotBlank()) {
            MusicArtwork(track.coverUrl, Modifier.size(48.dp), 12)
        } else {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).defaultWallpaper(),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, null, tint = MusicInk)
            }
        }
        val title = track?.title?.ifBlank { null } ?: "歌曲名"
        val artist = track?.artists?.ifBlank { null } ?: "歌手名"
        val preview = notificationLines(
            title, artist, "我会在你身边", "I will stay by your side", position, mode, translationOrder,
        )
        Crossfade(preview, modifier = Modifier.weight(1f), animationSpec = tween(160), label = "lyric-preview") { lines ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(lines.first, color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(lines.second, color = MusicMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.Rounded.GraphicEq, "通知预览", Modifier.size(20.dp), tint = MusicAccent)
    }
    Spacer(Modifier.height(6.dp))
    SettingsDivider()
    if (position == NotificationLyricPosition.BILINGUAL) {
        Text(
            "歌词原文与翻译显示顺序",
            color = MusicMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 2.dp),
        )
        Column(Modifier.selectableGroup().padding(vertical = 2.dp)) {
            NotificationLyricTranslationOrder.entries.forEach { choice ->
                val selected = choice == translationOrder
                Row(
                    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                        onChange(settings.copy(notificationLyricTranslationOrder = choice))
                    }.padding(horizontal = 20.dp).heightIn(min = 46.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(choice.label, Modifier.weight(1f), color = MusicInk, fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(22.dp), tint = MusicAccent)
                }
            }
        }
    } else {
        Column(Modifier.selectableGroup().padding(vertical = 4.dp)) {
            NotificationLyricMode.entries.forEach { choice ->
                val selected = choice == mode
                val label = when (choice) {
                    NotificationLyricMode.MAIN_ONLY -> "只显示$mainName"
                    NotificationLyricMode.LYRICS_ONLY -> "只显示歌词"
                    NotificationLyricMode.MAIN_AND_LYRICS -> "${mainName}和歌词"
                }
                Row(
                    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                        onChange(settings.copy(notificationLyricMode = choice))
                    }.padding(horizontal = 20.dp).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, Modifier.weight(1f), color = MusicInk, fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(22.dp), tint = MusicAccent)
                }
            }
        }
    }
}

/** Darkens the screen, cuts out the brand area, and makes the highlighted area tappable. */
@Composable
internal fun SettingsOnboardingOverlay(target: Rect?, onOpen: () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawRect(Color.Black.copy(alpha = .79f))
            target?.let {
                drawRoundRect(Color.Transparent, Offset(it.left - 7.dp.toPx(), it.top - 5.dp.toPx()),
                    Size(it.width + 14.dp.toPx(), it.height + 10.dp.toPx()), CornerRadius(21.dp.toPx()),
                    blendMode = androidx.compose.ui.graphics.BlendMode.Clear)
                drawRoundRect(Color(0xFFFFC95C), Offset(it.left - 7.dp.toPx(), it.top - 5.dp.toPx()),
                    Size(it.width + 14.dp.toPx(), it.height + 10.dp.toPx()), CornerRadius(21.dp.toPx()),
                    style = Stroke(2.2.dp.toPx()))
            }
            drawContent()
        }
        .clickable { }) {
        target?.let { rect ->
            val left = with(density) { rect.left.toDp() }
            val top = with(density) { rect.top.toDp() }
            val width = with(density) { rect.width.toDp() }
            val height = with(density) { rect.height.toDp() }
            Box(Modifier.offset(left, top).size(width, height).clip(RoundedCornerShape(18.dp))
                .clickable(role = Role.Button, onClick = onOpen))
            Column(Modifier.align(Alignment.TopStart).offset(
                x = (left + 8.dp).coerceAtMost(245.dp), y = top + height + 14.dp,
            ).clip(RoundedCornerShape(17.dp)).background(Color(0xFFF8F2EB)).padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("个性化你的音乐空间", color = Color(0xFF28262A), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("轻点左上角这里进入设置", color = Color(0xFF716B68), fontSize = 12.sp)
            }
        }
    }
}
