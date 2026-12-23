package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ai.assistance.koisuru.musicdemo.*
import java.time.LocalDate

internal val MusicInk: Color
    @Composable get() = MaterialTheme.colorScheme.onSurface
internal val MusicMuted: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val MusicAccent: Color
    @Composable get() = MaterialTheme.colorScheme.onPrimaryContainer

internal fun artistForTrack(track: Track, platform: MusicPlatform): MusicArtist? =
    track.artistsFor(platform).firstOrNull()

@Composable
internal fun MusicHomeScreen(
    state: MusicState,
    onSearch: (String) -> Unit,
    onDaily: () -> Unit,
    onLogin: () -> Unit,
    onRefresh: () -> Unit,
    onPlaylist: (Playlist) -> Unit,
    onRanking: () -> Unit,
    listState: LazyListState,
    dailyCarouselState: LazyListState,
    recommendedCarouselState: LazyListState,
) {
    val date = LocalDate.now()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("${date.monthValue} 月 ${date.dayOfMonth} 日  ·  ${if (state.account != null) state.account.nickname else "好音乐，常相伴"}",
                    fontSize = 12.sp, color = MusicMuted, fontWeight = FontWeight.Medium)
                Text("听见你的此刻", style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold, color = MusicInk, letterSpacing = (-0.8).sp)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().musicGlass(MusicPillShape)
                .clickable { onSearch("") }.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.Search, null, Modifier.size(22.dp), tint = MusicMuted)
                Text("歌曲、歌手，或此刻的心情", color = MusicMuted, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.Tune, null, Modifier.size(19.dp), tint = MusicMuted)
            }
        }
        item {
            DailyFeatureCard(state, date.dayOfMonth, onDaily)
        }
        item {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HomeQuickAction("每日歌曲", "属于今天的旋律", Icons.Rounded.CalendarMonth,
                    Modifier.weight(1f), onDaily)
                HomeQuickAction("常听歌曲排行榜", "${state.platform.displayName}听歌排行", Icons.Rounded.Equalizer,
                    Modifier.weight(1f), onRanking)
            }
        }
        if (state.account != null && state.dailyPlaylists.isNotEmpty()) {
            item { HomeSectionHeading("为你而来", if (state.platform == MusicPlatform.KUGOU) "酷狗账号推荐歌单" else "账号的每日推荐歌单") }
            item {
                PlaylistCarousel(state.dailyPlaylists, onPlaylist, dailyCarouselState)
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                HomeSectionHeading("发现好歌单", "来自${state.platform.displayName}的个性化推荐", Modifier.weight(1f))
                IconButton(onClick = onRefresh, enabled = !state.homeLoading) {
                    if (state.homeLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 1.8.dp)
                    else Icon(Icons.Rounded.Refresh, "刷新推荐", tint = MusicMuted, modifier = Modifier.size(20.dp))
                }
            }
        }
        if (state.recommended.isNotEmpty()) {
            item { PlaylistCarousel(state.recommended, onPlaylist, recommendedCarouselState) }
        } else if (state.homeLoading) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    repeat(2) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(22.dp))
                                .background(Brush.linearGradient(listOf(
                                    MaterialTheme.colorScheme.surfaceVariant,
                                    MaterialTheme.colorScheme.surface,
                                ))))
                            Box(Modifier.fillMaxWidth(.7f).height(9.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant))
                        }
                    }
                }
            }
        } else {
            item { MusicNotice(state.homeError ?: "推荐歌单暂时为空", "重新加载", onRefresh) }
        }
        if (state.homeError != null && state.recommended.isNotEmpty()) {
            item { MusicNotice(state.homeError, "重试", onRefresh) }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                HomeSectionHeading("随心听听", "从一种心情出发")
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    listOf("轻音乐", "爵士", "电子", "华语").forEach { label ->
                        Box(Modifier.weight(1f).height(48.dp).musicGlass(MusicPillShape)
                            .clickable { onSearch(label) }, contentAlignment = Alignment.Center) {
                            Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MusicInk)
                        }
                    }
                }
            }
        }
        if (state.account == null) {
            item {
                Row(Modifier.fillMaxWidth().musicGlass()
                    .clickable(onClick = onLogin).padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.FavoriteBorder, null, tint = MusicAccent, modifier = Modifier.size(24.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("把喜欢的音乐带过来", color = MusicInk, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text("登录后同步歌单与每日推荐", color = MusicMuted, fontSize = 12.sp)
                    }
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, "登录${state.platform.displayName}", tint = MusicMuted, modifier = Modifier.size(19.dp))
                }
            }
        }
        item { Text("K O I S U R U   M U S I C", fontSize = 9.sp, color = MusicMuted.copy(alpha = .6f),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
    }
}

@Composable
private fun DailyFeatureCard(state: MusicState, day: Int, onClick: () -> Unit) {
    val cover = state.dailyPlaylists.firstOrNull()?.coverUrl ?: state.recommended.firstOrNull()?.coverUrl
    Box(Modifier.fillMaxWidth().height(224.dp).clip(RoundedCornerShape(29.dp))
        .background(Brush.linearGradient(listOf(Color(0xFF746A6E), Color(0xFFB59D91), Color(0xFFD3B8A0))))
        .clickable(onClick = onClick)) {
        if (!cover.isNullOrBlank()) AsyncImage(cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            listOf(Color(0xFF27262C).copy(alpha = .74f), Color(0xFF342B34).copy(alpha = .18f)))))
        Box(Modifier.size(190.dp).align(Alignment.CenterEnd).offset(x = 46.dp, y = 48.dp)
            .border(1.dp, Color.White.copy(alpha = .12f), CircleShape))
        Column(Modifier.fillMaxSize().padding(23.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(CircleShape).background(Color.White.copy(alpha = .16f)).padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(12.dp), tint = Color.White)
                    Text("DAILY MIX", fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp, color = Color.White)
                }
                Spacer(Modifier.weight(1f))
                Text(day.toString().padStart(2, '0'), color = Color.White.copy(alpha = .84f),
                    fontSize = 28.sp, fontWeight = FontWeight.Light)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("让今天\n有自己的旋律", fontSize = 29.sp, lineHeight = 36.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = (-.7).sp, color = Color.White)
                    Text(if (state.account == null) "登录，开启你的每日推荐" else "每日推荐 · 为你更新",
                        color = Color.White.copy(alpha = .76f), fontSize = 12.sp)
                }
                Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun HomeQuickAction(title: String, subtitle: String, icon: ImageVector,
    modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxHeight().musicGlass(RoundedCornerShape(22.dp))
        .clickable(onClick = onClick).padding(horizontal = 11.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MusicAccent, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = MusicInk, fontSize = 13.sp,
                maxLines = 2, lineHeight = 17.sp, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = MusicMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun HomeSectionHeading(title: String, subtitle: String = "", modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, color = MusicInk, fontSize = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.3).sp)
        if (subtitle.isNotBlank()) Text(subtitle, color = MusicMuted, fontSize = 11.sp)
    }
}

@Composable
internal fun PlaylistCarousel(
    playlists: List<Playlist>,
    onClick: (Playlist) -> Unit,
    listState: LazyListState = rememberLazyListState(),
) {
    LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
        items(playlists, key = { it.id }) { playlist ->
            Column(Modifier.width(152.dp).clip(RoundedCornerShape(20.dp)).clickable { onClick(playlist) },
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                MusicArtwork(playlist.coverUrl, Modifier.size(152.dp), corner = 21)
                Text(playlist.name, color = MusicInk, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                    lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (playlist.trackCount > 0) Text("${playlist.trackCount} 首", fontSize = 10.sp, color = MusicMuted)
            }
        }
    }
}

@Composable
internal fun MusicArtwork(url: String?, modifier: Modifier = Modifier, corner: Int = 18) {
    Box(modifier.clip(RoundedCornerShape(corner.dp)).background(Brush.linearGradient(
        listOf(Color(0xFFDCD4CE), Color(0xFFAAA5B4), Color(0xFF8F8C9D)))), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Album, null, Modifier.size(34.dp), tint = Color.White.copy(alpha = .6f))
        if (!url.isNullOrBlank()) AsyncImage(url, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun MusicTrackRow(track: Track, index: Int, current: Boolean, onMore: (() -> Unit)? = null,
    onClick: () -> Unit, onTitleClick: (() -> Unit)? = null, onArtistClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).clickable(onClick = onClick).padding(vertical = 9.dp, horizontal = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        MusicArtwork(track.coverUrl, Modifier.size(48.dp), 12)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(track.title, color = if (current) MusicAccent else MusicInk, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = if (onTitleClick == null) Modifier else Modifier.clickable(onClick = onTitleClick))
            Text(track.artists.ifBlank { track.album }, color = MusicMuted, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = if (onArtistClick == null) Modifier else Modifier.clickable(onClick = onArtistClick))
        }
        if (onMore != null) IconButton(onClick = onMore, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.MoreHoriz, "${track.title}的歌曲操作", tint = MusicMuted, modifier = Modifier.size(23.dp))
        } else if (current) Icon(Icons.Rounded.GraphicEq, "当前歌曲", Modifier.size(20.dp), tint = MusicAccent)
        else Text((index + 1).toString().padStart(2, '0'), color = MusicMuted.copy(alpha = .6f), fontSize = 11.sp)
    }
}

@Composable
internal fun MusicNotice(message: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(18.dp))
        .padding(start = 15.dp, top = 8.dp, bottom = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(message, color = MusicMuted, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action, color = MusicAccent, fontSize = 12.sp) }
    }
}
