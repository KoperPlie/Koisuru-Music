package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.koisuru.musicdemo.ListeningRecord
import com.ai.assistance.koisuru.musicdemo.MusicController
import com.ai.assistance.koisuru.musicdemo.MusicArtist
import com.ai.assistance.koisuru.musicdemo.MusicPlatform
import com.ai.assistance.koisuru.musicdemo.MusicState
import com.ai.assistance.koisuru.musicdemo.Track
import com.ai.assistance.koisuru.musicdemo.data.MusicApiException
import kotlinx.coroutines.CancellationException

@Composable
internal fun ListeningScreen(
    ranking: Boolean,
    state: MusicState,
    controller: MusicController,
    onLogin: () -> Unit,
    onTrackDetails: (Track) -> Unit,
    onArtistDetails: (MusicArtist) -> Unit,
) {
    val account = state.account
    val symbol = if (ranking) Icons.Rounded.Equalizer else Icons.Rounded.History
    val accent = if (ranking) Color(0xFF8470B3) else MusicAccent
    val title = if (ranking) "听歌排行" else "最近播放"
    var entries by remember(account?.id, ranking) { mutableStateOf(emptyList<ListeningRecord>()) }
    var refresh by remember(account?.id, ranking) { mutableIntStateOf(0) }
    var loading by remember(account?.id, ranking) { mutableStateOf(account != null) }
    var error by remember(account?.id, ranking) { mutableStateOf<String?>(null) }
    var expired by remember(account?.id, ranking) { mutableStateOf(false) }
    LaunchedEffect(controller, account?.id, ranking, refresh) {
        if (account == null) return@LaunchedEffect
        error = null
        expired = false
        if (refresh == 0) {
            val cached = runCatching { controller.cachedListeningRecords(account.id, ranking) }.getOrNull()
            if (!cached.isNullOrEmpty()) {
                entries = cached
                loading = false
            }
        }
        if (refresh > 0 || entries.isEmpty()) loading = true
        try {
            entries = controller.listeningRecords(account.id, ranking)
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            expired = e is MusicApiException && (e.code == 301 || e.code == 401)
            error = e.message ?: "暂时无法同步${state.platform.displayName}$title"
        } finally {
            loading = false
        }
    }
    val records = entries
    val tracks = remember(records) { records.map { it.track } }
    val peak = remember(records) { records.maxOfOrNull { it.plays ?: 0 } ?: 0 }
    val currentId = state.current?.id
    val requiresLogin = account == null || expired
    val busy = loading || (account == null && state.accountLoading)
    val retry: () -> Unit = if (requiresLogin) onLogin else ({ refresh++ })
    if (tracks.isEmpty() || account == null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
            Icon(symbol, null, Modifier.size(72.dp).background(accent.copy(.10f), CircleShape).padding(17.dp), tint = accent)
            Text(when {
                busy -> "正在同步${state.platform.displayName}$title"
                error != null -> "同步失败"
                account == null -> "登录后查看$title"
                ranking -> "还没有上榜的歌曲"
                else -> "最近没有播放记录"
            }, color = MusicInk, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            if (busy) {
                CircularProgressIndicator(Modifier.size(22.dp), color = accent, strokeWidth = 2.dp)
            } else {
                Text(error ?: if (account == null) "同步你的${state.platform.displayName}账号记录" else "${state.platform.displayName} · ${account.nickname}",
                    color = MusicMuted, fontSize = 13.sp, textAlign = TextAlign.Center)
                FilledTonalButton(onClick = retry) {
                    Text(if (requiresLogin) "登录${state.platform.displayName}" else if (error != null) "重试" else "刷新")
                }
            }
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 24.dp)) {
        item(key = "summary") {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(symbol, null, Modifier.size(46.dp).background(accent.copy(.10f), RoundedCornerShape(15.dp))
                    .padding(10.dp), tint = accent)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        (if (ranking) {
                            if (state.platform == MusicPlatform.QISHUI) "本机常听排行" else "全部时间"
                        } else "最近播放") + " · ${tracks.size} 首",
                        color = MusicInk, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "${state.platform.displayName} · ${account.nickname}" +
                            if (ranking && state.platform == MusicPlatform.QISHUI) " · 按本机播放次数统计" else "",
                        color = MusicMuted, fontSize = 11.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = retry, enabled = !busy) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = accent, strokeWidth = 2.dp)
                    else Icon(Icons.Rounded.Refresh, if (requiresLogin) "重新登录" else "刷新$title",
                        Modifier.size(21.dp), tint = MusicMuted)
                }
            }
        }
        error?.let { message ->
            item(key = "error") {
                MusicNotice(message, if (requiresLogin) "登录" else "重试", retry)
                Spacer(Modifier.height(12.dp))
            }
        }
        item(key = "playback") {
            CollectionPlaybackButtons(tracks, controller::playSequential, controller::playShuffled)
            Spacer(Modifier.height(14.dp))
        }
        itemsIndexed(tracks, key = { _, song -> song.id }) { index, song ->
            if (ranking) {
                RankedSongRow(song, index + 1, records[index].plays, peak,
                    currentId == song.id, Modifier.animateItem(), onPlay = { controller.play(song, tracks) })
            } else {
                Box(Modifier.animateItem()) {
                    MusicTrackRow(song, index, currentId == song.id, onClick = { controller.play(song, tracks) })
                }
            }
        }
    }
}

@Composable
internal fun CollectionPlaybackButtons(
    tracks: List<Track>,
    onPlaySequential: (List<Track>) -> Unit,
    onPlayShuffled: (List<Track>) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { onPlaySequential(tracks) }, enabled = tracks.isNotEmpty(),
            shape = CircleShape, modifier = Modifier.weight(1f).height(48.dp)) {
            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(21.dp))
            Spacer(Modifier.width(8.dp))
            Text("播放全部", fontSize = 13.sp)
        }
        FilledTonalIconButton(
            onClick = { onPlayShuffled(tracks) }, enabled = tracks.isNotEmpty(),
            modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MusicAccent),
        ) {
            Icon(ShuffleIcon, "随机播放", Modifier.size(23.dp))
        }
    }
}

@Composable
private fun RankedSongRow(
    song: Track, rank: Int, plays: Int?, peak: Int, current: Boolean, modifier: Modifier, onPlay: () -> Unit,
) {
    val accent = when (rank) {
        1 -> Color(0xFFD55366)
        2 -> Color(0xFFD78742)
        3 -> Color(0xFF8971B7)
        else -> MusicMuted
    }
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onPlay)
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(rank.toString().padStart(2, '0'), modifier = Modifier.widthIn(min = 23.dp), color = accent,
            fontWeight = if (rank <= 3) FontWeight.Bold else FontWeight.Medium, fontSize = 14.sp,
            textAlign = TextAlign.Center)
        Box(contentAlignment = Alignment.Center) {
            MusicArtwork(song.coverUrl, Modifier.size(46.dp), 12)
            if (current) {
                Icon(Icons.Rounded.GraphicEq, "当前歌曲", Modifier.size(46.dp)
                    .background(Color.Black.copy(.36f), RoundedCornerShape(12.dp)).padding(11.dp), tint = Color.White)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(song.title, color = if (current) MusicAccent else MusicInk, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artists.ifBlank { song.album }, color = MusicMuted, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (plays != null) Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$plays 次", color = accent, fontWeight = FontWeight.Medium, fontSize = 12.sp)
            if (plays > 0) Box(Modifier.size(44.dp, 3.dp).background(accent.copy(.13f), CircleShape)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth((plays.toFloat() / peak.coerceAtLeast(1)).coerceIn(.06f, 1f))
                    .background(accent.copy(.76f), CircleShape))
            }
        }
    }
}
