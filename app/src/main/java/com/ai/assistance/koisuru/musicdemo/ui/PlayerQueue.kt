package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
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
import com.ai.assistance.koisuru.musicdemo.MusicController
import com.ai.assistance.koisuru.musicdemo.MusicState
import com.ai.assistance.koisuru.musicdemo.PlayMode
import com.ai.assistance.koisuru.musicdemo.Track
import kotlinx.coroutines.launch

@Composable
internal fun PlayerQueue(
    state: MusicState,
    controller: MusicController,
    queueList: LazyListState,
    historyList: LazyListState,
    modifier: Modifier = Modifier,
) {
    var historyVisible by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < 310.dp
        val compact = maxHeight < 300.dp
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(if (narrow) 8.dp else 12.dp),
            ) {
                QueueModeButton(
                    title = "顺序播放",
                    icon = Icons.Rounded.FormatListNumbered,
                    selected = state.playMode == PlayMode.SEQUENTIAL,
                    narrow = narrow,
                    modifier = Modifier.weight(1f),
                    onClick = { controller.setPlayMode(PlayMode.SEQUENTIAL) },
                )
                QueueModeButton(
                    title = "循环播放",
                    icon = Icons.Rounded.Repeat,
                    selected = state.playMode == PlayMode.REPEAT,
                    narrow = narrow,
                    modifier = Modifier.weight(1f),
                    onClick = { controller.setPlayMode(PlayMode.REPEAT) },
                )
                QueueModeButton(
                    title = "随机播放",
                    icon = ShuffleIcon,
                    selected = state.playMode == PlayMode.SHUFFLE,
                    narrow = narrow,
                    modifier = Modifier.weight(1f),
                    onClick = { controller.setPlayMode(PlayMode.SHUFFLE) },
                )
            }

            Row(
                Modifier.fillMaxWidth().padding(top = if (compact) 10.dp else 19.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (narrow) 12.dp else 18.dp),
                ) {
                    QueueSectionTitle("播放列表", !historyVisible) { historyVisible = false }
                    QueueSectionTitle("历史记录", historyVisible) { historyVisible = true }
                }
                if (historyVisible) {
                    Text(
                        "清空本机记录",
                        color = Color.White.copy(alpha = if (state.history.isEmpty()) 0.24f else 0.58f),
                        fontSize = 13.sp,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = state.history.isNotEmpty(), role = Role.Button) {
                                controller.clearHistory()
                            }
                            .padding(start = 8.dp, top = 12.dp, bottom = 12.dp),
                    )
                } else {
                    val canLocate = state.queueIndex in state.queue.indices
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = canLocate, role = Role.Button) {
                                scope.launch { queueList.animateScrollToItem(state.queueIndex) }
                            }
                            .semantics { contentDescription = "定位当前播放的歌曲" }
                            .padding(start = 8.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            Icons.Rounded.MyLocation,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = if (canLocate) 0.58f else 0.24f),
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            "当前",
                            color = Color.White.copy(alpha = if (canLocate) 0.58f else 0.24f),
                            fontSize = 13.sp,
                        )
                    }
                }
            }

            Crossfade(
                targetState = historyVisible,
                modifier = Modifier.fillMaxWidth().weight(1f),
                animationSpec = tween(220),
                label = "queue-section",
            ) { showHistory ->
                val tracks = if (showHistory) state.history else state.queue
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = if (showHistory) historyList else queueList,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(Color.White, Color.Transparent),
                                        startY = (size.height - 30.dp.toPx()).coerceAtLeast(0f),
                                        endY = size.height,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            },
                        contentPadding = PaddingValues(top = 2.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 2.dp),
                    ) {
                        itemsIndexed(tracks, key = { index, track -> "${track.id}-$index" }) { index, track ->
                            val current = if (showHistory) track.id == state.current?.id else index == state.queueIndex
                            QueueTrackRow(
                                track = track,
                                current = current,
                                modifier = Modifier.animateItem(),
                                onClick = {
                                    if (showHistory) controller.playHistory(track) else controller.playAt(index)
                                },
                            )
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = tracks.isEmpty(),
                        enter = fadeIn(tween(200)),
                        exit = fadeOut(tween(150)),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        QueueEmptyState(showHistory)
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueModeButton(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    narrow: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val background by animateColorAsState(
        if (selected) Color.White.copy(alpha = 0.74f) else Color.White.copy(alpha = 0.11f),
        animationSpec = tween(240),
        label = "queue-mode-background",
    )
    val foreground by animateColorAsState(
        if (selected) Color(0xFF354038) else Color.White.copy(alpha = 0.94f),
        animationSpec = tween(240),
        label = "queue-mode-foreground",
    )
    Row(
        modifier
            .height(38.dp)
            .clip(RoundedCornerShape(50))
            .background(background)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(if (narrow) 17.dp else 19.dp))
        Spacer(Modifier.width(if (narrow) 4.dp else 6.dp))
        Text(
            title,
            color = foreground,
            fontSize = if (narrow) 10.sp else 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun QueueSectionTitle(title: String, selected: Boolean, onClick: () -> Unit) {
    val alpha by animateFloatAsState(if (selected) 1f else 0.44f, tween(200), label = "queue-tab-opacity")
    val fontSize by animateFloatAsState(if (selected) 18f else 14f, tween(200), label = "queue-tab-size")
    Text(
        title,
        color = Color.White.copy(alpha = alpha),
        fontSize = fontSize.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(vertical = 12.dp),
    )
}

@Composable
private fun QueueTrackRow(
    track: Track,
    current: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val titleColor by animateColorAsState(
        if (current) Color(0xFFE0EBDD) else Color.White,
        animationSpec = tween(240),
        label = "queue-track-color",
    )
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                if (current) contentDescription = "当前歌曲，${track.title}，${track.artists}"
            }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Box(
            Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.White.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.MusicNote, null, tint = Color.White.copy(alpha = 0.35f), modifier = Modifier.size(23.dp))
            if (track.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                color = titleColor,
                fontSize = 16.sp,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                track.artists,
                color = Color.White.copy(alpha = 0.48f),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        if (current) {
            Icon(
                Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = titleColor.copy(alpha = 0.86f),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun QueueEmptyState(history: Boolean) {
    Column(
        Modifier.padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            if (history) Icons.Rounded.History else Icons.AutoMirrored.Rounded.QueueMusic,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.30f),
            modifier = Modifier.size(30.dp),
        )
        Text(
            if (history) "还没有播放记录" else "播放列表为空",
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            if (history) "播放过的歌曲会显示在这里" else "选一首喜欢的歌曲开始播放",
            color = Color.White.copy(alpha = 0.38f),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
