package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.koisuru.musicdemo.MusicController
import com.ai.assistance.koisuru.musicdemo.MusicState
import com.ai.assistance.koisuru.musicdemo.Quality

private val SheetSurface = Color(0xF02A2932)
private val SheetAccent = Color(0xFFE0D2E4)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QualitySheet(
    state: MusicState,
    controller: MusicController,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(state.current?.id) { controller.loadQualityOptions() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SheetSurface,
        contentColor = Color.White,
        scrimColor = Color.Black.copy(alpha = 0.52f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp),
        ) {
            Text("播放音质", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.07f))
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                Icon(Icons.Rounded.SignalCellularAlt, null, tint = SheetAccent, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f)) {
                    Text("当前实际音质", color = Color.White.copy(alpha = 0.57f), fontSize = 12.sp)
                    Text(
                        state.actualQuality.ifBlank { "正在等待音源信息" },
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }

            if (state.qualityOptionsLoading) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = SheetAccent, strokeWidth = 2.dp)
                    Text("正在读取这首歌支持的音质", color = Color.White.copy(.65f), fontSize = 13.sp,
                        modifier = Modifier.padding(start = 10.dp))
                }
            } else if (state.availableQualities.isEmpty()) {
                Text(
                    "暂时无法读取这首歌可用的音质，请稍后重试。",
                    color = Color.White.copy(.58f),
                    fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 22.dp),
                )
            }
            state.availableQualities.forEach { quality ->
                val selected = quality == state.quality
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 7.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(if (selected) Color.White.copy(alpha = 0.105f) else Color.Transparent)
                        .clickable { controller.setQuality(quality); onDismiss() }
                        .padding(horizontal = 13.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(36.dp).clip(RoundedCornerShape(11.dp))
                            .background(if (selected) SheetAccent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.07f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            when (quality) {
                                Quality.STANDARD -> Icons.Rounded.MusicNote
                                Quality.HIGHER -> Icons.Rounded.SignalCellularAlt
                                Quality.HIGH -> Icons.Rounded.SignalCellularAlt
                                Quality.LOSSLESS -> Icons.Rounded.GraphicEq
                                Quality.HIRES -> Icons.Rounded.GraphicEq
                                Quality.DOLBY -> Icons.Rounded.GraphicEq
                                Quality.SKY -> Icons.Rounded.GraphicEq
                                Quality.JYEFFECT -> Icons.Rounded.GraphicEq
                                Quality.MASTER -> Icons.Rounded.Album
                            },
                            contentDescription = null,
                            tint = if (selected) SheetAccent else Color.White.copy(alpha = 0.66f),
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            quality.labelFor(state.platform),
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                        Text(
                            when (quality) {
                                Quality.STANDARD -> "平台标准音源"
                                Quality.HIGHER -> "平台较高音源"
                                Quality.HIGH -> "平台极高音源"
                                Quality.LOSSLESS -> "平台无损音源"
                                Quality.HIRES -> "Hi-Res 高解析度音源"
                                Quality.DOLBY -> "杜比全景声音源"
                                Quality.SKY -> "沉浸环绕声音源"
                                Quality.JYEFFECT -> "高清环绕声音效"
                                Quality.MASTER -> "平台母带音源"
                            },
                            color = Color.White.copy(alpha = 0.45f),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (selected) Icon(Icons.Rounded.Check, "已选择", tint = SheetAccent, modifier = Modifier.size(21.dp))
                }
            }

            Text(
                "选项根据当前歌曲的可用等级显示。账号权益或歌曲版权受限时，会自动降到该歌曲可用的最高等级。",
                color = Color.White.copy(alpha = 0.46f),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 12.dp, bottom = 22.dp),
            )
        }
    }
}

@Composable
private fun SheetDragHandle() {
    Box(
        Modifier.padding(top = 10.dp, bottom = 16.dp).size(width = 36.dp, height = 4.dp)
            .clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.25f)),
    )
}

