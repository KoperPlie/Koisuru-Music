package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ai.assistance.koisuru.musicdemo.MusicArtist
import com.ai.assistance.koisuru.musicdemo.MusicAlbum
import com.ai.assistance.koisuru.musicdemo.MusicItem
import com.ai.assistance.koisuru.musicdemo.CatalogDetails
import com.ai.assistance.koisuru.musicdemo.MusicController
import com.ai.assistance.koisuru.musicdemo.MusicState
import com.ai.assistance.koisuru.musicdemo.Track
import kotlinx.coroutines.CancellationException

@Composable
internal fun TrackDetailScreen(
    track: Track,
    state: MusicState,
    onPlay: (Track, List<Track>) -> Unit,
    onArtist: (MusicArtist) -> Unit,
    onAlbum: (MusicAlbum) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp)) {
        item {
            Column(Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(26.dp)).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MusicArtwork(track.coverUrl, Modifier.size(196.dp).clip(RoundedCornerShape(22.dp)), 22)
                Text(track.title, color = MusicInk, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(track.artists.ifBlank { "未知歌手" }, color = MusicMuted, fontSize = 14.sp,
                    modifier = if (track.artistsFor(state.platform).isNotEmpty()) Modifier.clickable {
                        onArtist(track.artistsFor(state.platform).first())
                    } else Modifier)
                Button(onClick = { onPlay(track, listOf(track)) }) {
                    Icon(Icons.Rounded.PlayArrow, null)
                    Text("播放歌曲", Modifier.padding(start = 7.dp))
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().musicGlass().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("歌曲信息", color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("专辑", color = MusicMuted, fontSize = 12.sp, modifier = Modifier.weight(.32f))
                    Text(track.album.ifBlank { "暂无专辑信息" }, color = MusicInk, fontSize = 12.sp,
                        modifier = Modifier.weight(.68f).clickable(enabled = track.album.isNotBlank() && track.hasAlbumReference(state.platform)) {
                            onAlbum(track.albumFor(state.platform))
                        }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                DetailRow("歌手", track.artists.ifBlank { "暂无歌手信息" })
                DetailRow("平台", state.platform.displayName)
                if (track.durationMs > 0) DetailRow("时长", "%d:%02d".format(track.durationMs / 60_000, track.durationMs / 1_000 % 60))
            }
        }
    }
}

@Composable
internal fun CatalogDetailScreen(
    item: MusicItem,
    state: MusicState,
    controller: MusicController,
    onTrackDetails: (Track) -> Unit,
    onArtistDetails: (MusicArtist) -> Unit,
    onAlbumDetails: (MusicAlbum) -> Unit,
    onMore: (Track) -> Unit,
    backgroundUri: String? = null,
) {
    var details by remember(item) { mutableStateOf<CatalogDetails?>(null) }
    var loading by remember(item) { mutableStateOf(true) }
    var error by remember(item) { mutableStateOf<String?>(null) }
    var retry by remember(item) { mutableIntStateOf(0) }
    var showFullIntro by remember(item) { mutableStateOf(false) }
    var introOverflow by remember(item, details?.description) { mutableStateOf(false) }
    LaunchedEffect(item, retry) {
        loading = true
        error = null
        try {
            details = controller.catalogDetails(item)
            if (details?.tracks.isNullOrEmpty() && details?.trackError != null) error = details?.trackError
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "详情加载失败"
        } finally {
            loading = false
        }
    }
    val title = when (item) {
        is MusicArtist -> item.name
        is MusicAlbum -> item.name
        is Track -> item.title
    }
    val subtitle = when (item) {
        is MusicArtist -> "${item.platform.displayName} · 歌手"
        is MusicAlbum -> item.artist.ifBlank { "${item.platform.displayName} · 专辑" }
        is Track -> item.artists
    }
    val introText = remember(details?.description) { cleanIntroText(details?.description.orEmpty()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)) {
        // Song / album introduction sits at the very top when the platform provides one.
        if (introText.isNotBlank()) {
            item {
                Column(
                    Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(18.dp))
                        .clickable(enabled = introOverflow) { showFullIntro = true }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (item is MusicAlbum) "专辑介绍" else "歌手介绍", color = MusicInk, fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (introOverflow) {
                            Text("点击查看全部", color = MusicAccent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    Text(
                        introText,
                        color = MusicMuted,
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layout -> if (layout.hasVisualOverflow) introOverflow = true },
                    )
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(26.dp)).padding(18.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                MusicArtwork(details?.imageUrl ?: when (item) {
                    is MusicArtist -> item.imageUrl
                    is MusicAlbum -> item.coverUrl
                    is Track -> item.coverUrl
                }, Modifier.size(86.dp), if (item is MusicArtist) 43 else 18)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(details?.title ?: title, color = MusicInk, fontSize = 21.sp,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(details?.subtitle?.ifBlank { subtitle } ?: subtitle, color = MusicMuted, fontSize = 12.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val infoRows = details?.infoRows.orEmpty()
        if (infoRows.isNotEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    infoRows.forEach { (label, value) -> DetailRow(label, value) }
                }
            }
        }
        val albums = details?.albums.orEmpty()
        if (item is MusicArtist && albums.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("专辑", color = MusicInk, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f))
                    Text("${albums.size} 张", color = MusicMuted, fontSize = 12.sp)
                }
            }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(albums.size) { index ->
                        val album = albums[index]
                        Column(Modifier.width(128.dp).clickable { onAlbumDetails(album) },
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MusicArtwork(album.coverUrl, Modifier.size(128.dp), 18)
                            Text(album.name, color = MusicInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(album.artist.ifBlank { "专辑" }, color = MusicMuted, fontSize = 11.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (item is MusicArtist) "歌曲" else "专辑曲目", color = MusicInk, fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (details != null && details!!.tracks.isNotEmpty()) Text("${details!!.tracks.size} 首",
                    color = MusicMuted, fontSize = 12.sp)
            }
        }
        if (loading) item { Row(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(Modifier.size(25.dp), strokeWidth = 2.dp)
        } }
        if (!loading && error != null) item { MusicNotice(error!!, "重试") { retry++ } }
        val songs = details?.tracks.orEmpty()
        itemsIndexed(songs, key = { index, song -> "catalog-${song.id}-$index" }) { index, song ->
            MusicTrackRow(
                song, index, state.current?.id == song.id,
                onClick = { controller.play(song, songs) },
                onMore = { onMore(song) },
                onArtistClick = if (item is MusicAlbum) {
                    artistForTrack(song, state.platform)?.let { artist -> ({ onArtistDetails(artist) }) }
                } else null,
            )
        }
    }
    val fullDescription = introText
    if (showFullIntro && fullDescription.isNotBlank()) {
        Dialog(
            onDismissRequest = { showFullIntro = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            MusicBackdrop(backgroundUri) {
                Column(
                    Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (item is MusicAlbum) "专辑介绍" else "歌手介绍",
                            color = MusicInk, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { showFullIntro = false },
                            modifier = Modifier.size(42.dp).musicGlass(MusicPillShape, raised = true),
                        ) {
                            Icon(Icons.Rounded.Close, "关闭介绍", tint = MusicInk)
                        }
                    }
                    Column(
                        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                            .musicGlass(RoundedCornerShape(22.dp)).padding(18.dp),
                    ) {
                        Text(fullDescription, color = MusicInk.copy(alpha = .86f), fontSize = 14.sp, lineHeight = 22.sp)
                    }
                }
            }
        }
    }
}

private fun cleanIntroText(raw: String): String {
    if (raw.isBlank()) return ""
    val withoutCdata = raw.replace("<![CDATA[", "").replace("]]>", "")
    val plain = android.text.Html.fromHtml(withoutCdata, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
        .replace('\u00a0', ' ')
    return plain.lines().joinToString("\n") { it.trimEnd() }
        .replace(Regex("\n{3,}"), "\n\n").trim()
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, color = MusicMuted, fontSize = 12.sp, modifier = Modifier.weight(.32f))
        Text(value, color = MusicInk, fontSize = 12.sp, modifier = Modifier.weight(.68f),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
