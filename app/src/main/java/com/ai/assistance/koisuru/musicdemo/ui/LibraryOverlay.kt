package com.ai.assistance.koisuru.musicdemo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.koisuru.musicdemo.*
import kotlin.math.roundToInt

internal sealed interface LibraryPanel {
    data class Menu(val playlist: Playlist, val anchorBottom: Float) : LibraryPanel
    data class Name(val playlist: Playlist? = null) : LibraryPanel
    data class Delete(val playlist: Playlist) : LibraryPanel
    data class Song(val track: Track, val playlist: Playlist? = null) : LibraryPanel
    data class Add(val track: Track, val source: Song? = null) : LibraryPanel
    data class Remove(val source: Song, val playlist: Playlist) : LibraryPanel
    data class Artists(val source: Song) : LibraryPanel

    fun parent(): LibraryPanel? = when (this) {
        is Add -> source
        is Remove -> source
        is Artists -> source
        else -> null
    }
}

// Stay in the wallpaper's window so the glass samples the same layer as the page underneath.
@Composable
internal fun LibraryOverlay(
    panel: LibraryPanel?,
    state: MusicState,
    controller: MusicController,
    onPanel: (LibraryPanel?) -> Unit,
    onLogin: () -> Unit,
    onDetails: (MusicItem) -> Unit,
) {
    val current by rememberUpdatedState(panel)
    BackHandler(enabled = panel != null) { onPanel(panel?.parent()) }
    AnimatedVisibility(panel != null, enter = fadeIn(tween(160)), exit = fadeOut(tween(155))) {
        var retained by remember { mutableStateOf(panel) }
        if (panel != null) SideEffect { retained = panel }
        val visible = panel ?: retained ?: return@AnimatedVisibility
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(if (visible is LibraryPanel.Menu) .17f else .36f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onClickLabel = "关闭操作面板") { onPanel(null) })
            AnimatedContent(visible, modifier = Modifier.fillMaxSize(), transitionSpec = {
                (fadeIn(tween(150, 65)) togetherWith fadeOut(tween(90))).using(null)
            }, label = "library-actions") { shown ->
                // An exiting panel is still composed. Only the visible one may submit a change.
                fun change(next: LibraryPanel?) { if (shown === current) onPanel(next) }
                fun finish(action: () -> Unit) {
                    if (shown !== current) return
                    onPanel(null)
                    action()
                }
                val dismiss = { change(null) }
                val back = { change(shown.parent()) }
                Box(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                    if (shown is LibraryPanel.Menu) {
                        val top = with(LocalDensity.current) { shown.anchorBottom.toDp() }
                        Column(Modifier.align(Alignment.TopEnd).padding(top = top, end = 16.dp).width(196.dp)
                            .animateEnterExit(
                                enter = scaleIn(tween(185), initialScale = .85f, transformOrigin = TransformOrigin(.92f, 0f)),
                                exit = fadeOut(tween(100)),
                            ).panelGlass(23).verticalScroll(rememberScrollState()).padding(7.dp)) {
                            val playlist = shown.playlist
                            if (playlist.canAdd(state.account)) {
                                ActionRow(Icons.Rounded.Edit, "重命名歌单") { change(LibraryPanel.Name(playlist)) }
                                PanelDivider()
                                ActionRow(Icons.Rounded.DeleteOutline, "删除歌单", danger = true) {
                                    change(LibraryPanel.Delete(playlist))
                                }
                            } else {
                                val saved = playlist.subscribed
                                ActionRow(if (saved) Icons.Rounded.BookmarkRemove else Icons.Rounded.BookmarkAdd,
                                    if (saved) "取消收藏歌单" else "收藏歌单") {
                                    finish { controller.setPlaylistSubscribed(playlist, !saved) }
                                }
                            }
                        }
                    } else {
                        val centered = shown is LibraryPanel.Name || shown is LibraryPanel.Delete || shown is LibraryPanel.Remove
                        val motion = if (centered) Modifier.animateEnterExit(
                            enter = scaleIn(tween(185), initialScale = .94f), exit = fadeOut(tween(120)),
                        ) else Modifier.animateEnterExit(
                            enter = slideInVertically(tween(245)) { it }, exit = slideOutVertically(tween(180)) { it },
                        )
                        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding()
                            .padding(horizontal = if (centered) 24.dp else 12.dp, vertical = 10.dp),
                            contentAlignment = if (centered) Alignment.Center else Alignment.BottomCenter) {
                            val card = motion.widthIn(max = if (centered) 400.dp else 540.dp).fillMaxWidth()
                            if (centered) {
                                Column(card.panelGlass(30).verticalScroll(rememberScrollState()).padding(22.dp),
                                    verticalArrangement = Arrangement.spacedBy(17.dp)) {
                                    when (shown) {
                                        is LibraryPanel.Name -> PlaylistNameForm(shown.playlist, dismiss) { title ->
                                            finish {
                                                if (shown.playlist == null) controller.createPlaylist(title)
                                                else controller.renamePlaylist(shown.playlist, title)
                                            }
                                        }
                                        is LibraryPanel.Delete -> ConfirmRemoval("删除歌单",
                                            "确定删除「${shown.playlist.name}」吗？此操作会同步到${state.platform.displayName}。",
                                            "删除歌单", dismiss) { finish { controller.deletePlaylist(shown.playlist) } }
                                        is LibraryPanel.Remove -> {
                                            val song = shown.source.track
                                            ConfirmRemoval("从此歌单删除", "确定将《${song.title}》从「${shown.playlist.name}」移除吗？其他歌单不会受影响。",
                                                "确认移除", back, enabled = state.savingTrackId == null) {
                                                finish { controller.removeFromPlaylist(shown.playlist, song) }
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                            } else {
                                DrawerCard(card.heightIn(max = maxHeight * .88f), dismiss) {
                                    when (shown) {
                                        is LibraryPanel.Song -> SongActions(shown, state,
                                            onAdd = {
                                                if (state.account == null) finish(onLogin)
                                                else change(LibraryPanel.Add(shown.track, shown))
                                            },
                                            onNext = { finish { controller.playNext(shown.track) } },
                                            onRemove = { change(LibraryPanel.Remove(shown, it)) },
                                            onDetails = { item -> finish { onDetails(item) } },
                                            onArtists = { change(LibraryPanel.Artists(shown)) })
                                        is LibraryPanel.Add -> PlaylistPicker(shown, state, back, controller::refreshAccount) {
                                            finish { controller.addToPlaylist(shown.track, it) }
                                        }
                                        is LibraryPanel.Artists -> {
                                            PickerHeading("选择歌手", back)
                                            LazyColumn {
                                                items(shown.source.track.artistsFor(state.platform)) { artist ->
                                                    ActionRow(Icons.Rounded.PersonOutline, artist.name) {
                                                        finish { onDetails(artist) }
                                                    }
                                                }
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.panelGlass(corner: Int): Modifier = musicGlass(
    RoundedCornerShape(corner.dp), raised = true, tint = MaterialTheme.colorScheme.surface.copy(.46f),
).pointerInput(Unit) { detectTapGestures { } }

@Composable
private fun DrawerCard(modifier: Modifier, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var distance by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val resting by animateFloatAsState(distance, tween(if (dragging) 0 else 210), label = "sheet-snap")
    val threshold = with(LocalDensity.current) { 80.dp.toPx() }
    Column(modifier.offset { IntOffset(0, (if (dragging) distance else resting).roundToInt()) }
        .panelGlass(32).draggable(
            state = rememberDraggableState { delta -> distance = (distance + delta).coerceAtLeast(0f) },
            orientation = Orientation.Vertical, onDragStarted = { dragging = true },
            onDragStopped = { speed ->
                dragging = false
                if (distance > threshold || (distance > 0 && speed > threshold * 10)) dismiss() else distance = 0f
            },
        ).semantics { paneTitle = "歌曲操作" }.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
        Box(Modifier.align(Alignment.CenterHorizontally).padding(vertical = 12.dp).size(36.dp, 4.dp)
            .background(MusicMuted.copy(.35f), CircleShape))
        content()
    }
}

@Composable
private fun SongActions(
    source: LibraryPanel.Song,
    state: MusicState,
    onAdd: () -> Unit,
    onNext: () -> Unit,
    onRemove: (Playlist) -> Unit,
    onDetails: (MusicItem) -> Unit,
    onArtists: () -> Unit,
) {
    val track = source.track
    val artists = remember(track, state.platform) { track.artistsFor(state.platform) }
    val playlist = source.playlist
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        TrackHeading(track)
        PanelDivider()
        ActionRow(Icons.Rounded.AddCircleOutline, "添加到…", forward = true, onClick = onAdd)
        ActionRow(Icons.Rounded.PlaylistPlay, "放到下一首播放",
            hint = if (state.current?.id == track.id) "正在播放" else "",
            enabled = state.current?.id != track.id, onClick = onNext)
        PanelDivider()
        ActionRow(Icons.Rounded.Album, "专辑", track.album,
            forward = track.hasAlbumReference(state.platform), enabled = track.hasAlbumReference(state.platform)) {
            onDetails(track.albumFor(state.platform))
        }
        ActionRow(Icons.Rounded.PersonOutline, "歌手", track.artists.ifBlank { "暂无歌手信息" },
            forward = artists.isNotEmpty(), enabled = artists.isNotEmpty()) {
            if (artists.size == 1) onDetails(artists.first()) else onArtists()
        }
        if (playlist != null && !playlist.isFavorites && playlist.canAdd(state.account)) {
            PanelDivider()
            ActionRow(Icons.Rounded.RemoveCircleOutline, "从此歌单删除", danger = true,
                enabled = state.savingTrackId == null) { onRemove(playlist) }
        }
    }
}

@Composable
private fun PanelDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), color = MusicInk.copy(.10f))
}

@Composable
private fun ActionRow(
    icon: ImageVector, label: String, hint: String = "", forward: Boolean = false,
    danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) {
    val color = when {
        !enabled -> MusicMuted.copy(.55f)
        danger -> MaterialTheme.colorScheme.error
        else -> MusicInk
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).clickable(enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = 54.dp).padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (enabled && !danger) MusicAccent else color)
        Text(label, color = color, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            modifier = if (hint.isEmpty()) Modifier.weight(1f) else Modifier)
        if (hint.isNotEmpty()) {
            Text(hint, Modifier.weight(1f), color = MusicMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.End, fontSize = 12.sp)
        }
        if (forward) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = MusicMuted)
    }
}

@Composable
private fun TrackHeading(track: Track) {
    Row(Modifier.fillMaxWidth().padding(start = 11.dp, end = 11.dp, top = 2.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        MusicArtwork(track.coverUrl, Modifier.size(54.dp), 14)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(track.title, fontSize = 17.sp, color = MusicInk, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artists.ifBlank { track.album }, color = MusicMuted, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PickerHeading(label: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) { Icon(Icons.Rounded.ChevronLeft, "返回", tint = MusicInk) }
        Text(label, color = MusicInk, fontSize = 19.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PlaylistPicker(
    panel: LibraryPanel.Add, state: MusicState, back: () -> Unit, refresh: () -> Unit,
    select: (Playlist) -> Unit,
) {
    val sourceId = panel.source?.playlist?.id
    val targets = remember(state.playlists, state.account, sourceId) {
        state.playlists.filter { it.canAdd(state.account) && it.id != sourceId }.distinctBy { it.id }
    }
    PickerHeading("添加到歌单", back)
    LazyColumn(Modifier.fillMaxWidth()) {
        item { TrackHeading(panel.track); PanelDivider() }
        if (targets.isEmpty()) item {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                if (state.accountLoading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else MusicNotice(state.error ?: "暂无其他可编辑的歌单，可以先在「我的」创建歌单。", "刷新", refresh)
            }
        }
        items(targets, key = { it.id }) { playlist ->
            val liked = playlist.isFavorites && state.likedIds?.contains(panel.track.id) == true
            val saving = state.savingTrackId == panel.track.id && state.savingPlaylistId == playlist.id
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp))
                .clickable(enabled = !liked && state.savingTrackId == null) { select(playlist) }
                .padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MusicArtwork(playlist.coverUrl, Modifier.size(46.dp), 12)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(playlist.name, color = MusicInk, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold)
                    Text("${playlist.trackCount} 首", color = MusicMuted, fontSize = 12.sp)
                }
                if (saving) CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
                else Icon(if (liked) Icons.Rounded.Check else Icons.Rounded.Add,
                    if (liked) "已喜欢" else "添加到${playlist.name}", tint = MusicAccent)
            }
        }
    }
}

@Composable
private fun PlaylistNameForm(playlist: Playlist?, dismiss: () -> Unit, save: (String) -> Unit) {
    var name by remember(playlist) { mutableStateOf(playlist?.name.orEmpty()) }
    val valid = name.isNotBlank() && name.trim() != playlist?.name
    val submit = { if (valid) save(name.trim()) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(if (playlist == null) Icons.Rounded.LibraryMusic else Icons.Rounded.Edit, null, tint = MusicAccent)
        Text(if (playlist == null) "创建歌单" else "重命名歌单", color = MusicInk, fontSize = 20.sp,
            fontWeight = FontWeight.Bold)
    }
    OutlinedTextField(
        value = name, onValueChange = { name = it.take(80) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), placeholder = { Text("输入歌单名称", color = MusicMuted) },
        shape = RoundedCornerShape(18.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MusicInk.copy(.045f), focusedContainerColor = MusicInk.copy(.045f),
            focusedBorderColor = MusicAccent.copy(.75f), unfocusedBorderColor = MusicInk.copy(.12f),
            cursorColor = MusicAccent, focusedTextColor = MusicInk, unfocusedTextColor = MusicInk,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
    )
    PanelButtons(if (playlist == null) "创建" else "保存", valid, false, dismiss, submit)
}

@Composable
private fun ConfirmRemoval(
    title: String, message: String, label: String, cancel: () -> Unit,
    enabled: Boolean = true, confirm: () -> Unit,
) {
    Text(title, color = MusicInk, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    Text(message, color = MusicMuted, fontSize = 15.sp, lineHeight = 24.sp)
    PanelButtons(label, enabled, true, cancel, confirm)
}

@Composable
private fun PanelButtons(label: String, enabled: Boolean, danger: Boolean, cancel: () -> Unit, confirm: () -> Unit) {
    val tint = if (danger) MaterialTheme.colorScheme.error else MusicAccent
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = cancel, modifier = Modifier.weight(1f).musicGlass(MusicPillShape,
            tint = MaterialTheme.colorScheme.surface.copy(.38f))) {
            Text("取消", color = MusicInk)
        }
        TextButton(onClick = confirm, enabled = enabled, modifier = Modifier.weight(1f)
            .musicGlass(MusicPillShape, raised = true, tint = tint.copy(if (enabled) .20f else .05f))) {
            Text(label, color = if (enabled) tint else MusicMuted.copy(.55f), fontWeight = FontWeight.SemiBold)
        }
    }
}
