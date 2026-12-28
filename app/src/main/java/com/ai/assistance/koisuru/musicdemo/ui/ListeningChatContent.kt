package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.koisuru.musicdemo.MusicChatClient
import com.ai.assistance.koisuru.musicdemo.MusicChatMessage
import com.ai.assistance.koisuru.musicdemo.MusicChatSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun ListeningChatContent(
    roomId: String,
    modifier: Modifier = Modifier,
    fontSizeSp: Float = 15f,
    bubbleScale: Float = 1f,
) {
    var snapshot by remember(roomId) {
        mutableStateOf(MusicChatSnapshot("", emptyList(), 0, 0L, 0L))
    }
    var draft by rememberSaveable(roomId) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val inputShape = RoundedCornerShape(24.dp)
    var hasLoadedSnapshot by remember(roomId) { mutableStateOf(false) }
    var enteringMessageIds by remember(roomId) { mutableStateOf(emptySet<String>()) }

    fun acceptSnapshot(next: MusicChatSnapshot, animateNewMessages: Boolean = false) {
        if (hasLoadedSnapshot || animateNewMessages) {
            val existingIds = snapshot.messages.mapTo(mutableSetOf()) { it.id }
            val addedIds = next.messages.asSequence().map { it.id }.filterNot(existingIds::contains).toSet()
            if (addedIds.isNotEmpty()) {
                enteringMessageIds = (enteringMessageIds.toList() + addedIds).takeLast(12).toSet()
            }
        }
        if (!hasLoadedSnapshot) {
            hasLoadedSnapshot = true
        }
        snapshot = next
    }

    LaunchedEffect(roomId) {
        while (isActive) {
            try {
                acceptSnapshot(MusicChatClient.load(context, roomId))
                error = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                error = exception.message ?: "聊天连接暂时不可用"
            }
            delay(1500L)
        }
    }
    LaunchedEffect(snapshot.messages.lastOrNull()?.id) {
        if (snapshot.messages.isNotEmpty()) {
            listState.animateScrollToItem(snapshot.messages.lastIndex)
        }
    }

    Column(modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp, vertical = 4.dp)) {
        error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 3.dp),
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (snapshot.messages.isEmpty()) {
                Text(
                    "还没有聊天记录",
                    Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    items(snapshot.messages, key = { it.id }) { message ->
                        Column(Modifier.fillMaxWidth()) {
                            AnimatedVisibility(
                                visible = true,
                                enter = if (message.id in enteringMessageIds) {
                                    fadeIn(tween(210)) +
                                        slideInVertically(tween(280, easing = FastOutSlowInEasing)) { it / 5 } +
                                        scaleIn(tween(260, easing = FastOutSlowInEasing), initialScale = .96f)
                                } else EnterTransition.None,
                            ) {
                                ListeningChatBubble(
                                    message = message,
                                    listState = listState,
                                    fontSizeSp = fontSizeSp,
                                    bubbleScale = bubbleScale,
                                )
                            }
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth()
                .musicGlass(inputShape, tint = MaterialTheme.colorScheme.primary.copy(alpha = .035f))
                .border(1.dp, Color.White.copy(alpha = .16f), inputShape)
                .padding(start = 15.dp, end = 5.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = draft,
                onValueChange = { draft = it.take(12_000) },
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * 21f / 15f).sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 4,
                decorationBox = { innerTextField ->
                    Box {
                        if (draft.isBlank()) {
                            Text("聊聊这首歌…", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = (fontSizeSp * 14f / 15f).sp)
                        }
                        innerTextField()
                    }
                },
            )
            IconButton(
                onClick = {
                    val content = draft.trim()
                    if (content.isBlank() || sending) return@IconButton
                    sending = true
                    scope.launch {
                        try {
                            acceptSnapshot(
                                MusicChatClient.send(context, roomId, content),
                                animateNewMessages = true,
                            )
                            draft = ""
                            error = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (exception: Exception) {
                            error = exception.message ?: "消息发送失败"
                        } finally {
                            sending = false
                        }
                    }
                },
                enabled = draft.isNotBlank() && !sending,
            ) {
                if (sending) {
                    CircularProgressIndicator(Modifier.padding(3.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.AutoMirrored.Rounded.Send,
                        "发送",
                        tint = if (draft.isNotBlank()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ListeningChatBubble(
    message: MusicChatMessage,
    listState: androidx.compose.foundation.lazy.LazyListState,
    fontSizeSp: Float,
    bubbleScale: Float,
) {
    val shape = RoundedCornerShape(20.dp * bubbleScale)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val fadeProgress by remember(message.id, listState, density) {
        derivedStateOf {
            val layout = listState.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.key == message.id }
                ?: return@derivedStateOf 0f
            val fadeDistancePx = with(density) { 96.dp.toPx() }
            val top = item.offset - layout.viewportStartOffset
            ((-top) / fadeDistancePx).coerceIn(0f, 1f)
        }
    }
    Column(
        Modifier.fillMaxWidth()
            .graphicsLayer { alpha = 1f - fadeProgress * .58f }
            .blur(14.dp * fadeProgress),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        message.segments.forEach { segment ->
            if (segment.isScene) {
                Text(
                    segment.text,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 3.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = (fontSizeSp * 13f / 15f).sp,
                    fontStyle = FontStyle.Italic,
                    textAlign = TextAlign.Center,
                    lineHeight = (fontSizeSp * 18f / 15f).sp,
                )
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start,
                ) {
                    Text(
                        segment.text,
                        modifier = Modifier.widthIn(max = 360.dp * bubbleScale)
                            .musicGlass(
                                shape,
                                tint = if (message.fromUser) MaterialTheme.colorScheme.primary.copy(alpha = .07f)
                                    else Color.White.copy(alpha = .025f),
                            )
                            .border(1.dp, Color.White.copy(alpha = .12f), shape)
                            .padding(horizontal = 15.dp * bubbleScale, vertical = 11.dp * bubbleScale),
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = fontSizeSp.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = (fontSizeSp * 22f / 15f).sp,
                    )
                }
            }
        }
    }
}
