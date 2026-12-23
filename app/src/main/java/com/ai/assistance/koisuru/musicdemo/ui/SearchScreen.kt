package com.ai.assistance.koisuru.musicdemo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.koisuru.musicdemo.MusicController
import com.ai.assistance.koisuru.musicdemo.MusicAlbum
import com.ai.assistance.koisuru.musicdemo.MusicArtist
import com.ai.assistance.koisuru.musicdemo.MusicPlatform
import com.ai.assistance.koisuru.musicdemo.MusicState
import com.ai.assistance.koisuru.musicdemo.SearchSuggestions
import com.ai.assistance.koisuru.musicdemo.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

@Composable
internal fun SearchMusicScreen(
    state: MusicState,
    query: TextFieldValue,
    onQuery: (TextFieldValue) -> Unit,
    onSearch: (String) -> Unit,
    onMore: () -> Unit,
    onPlay: (Track, List<Track>) -> Unit,
    listState: LazyListState,
    focusOnOpen: Boolean,
    onFocusHandled: () -> Unit,
    controller: MusicController,
    active: Boolean,
    selectedCategory: Int,
    onCategory: (Int) -> Unit,
    onAlbumDetails: (MusicAlbum) -> Unit,
    onTrackDetails: (Track) -> Unit,
    onArtistDetails: (MusicArtist) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    // Only an edit starts suggestions. Restoring a tab or moving the cursor must not send a request.
    var edited by remember(active, state.account?.id) { mutableStateOf(false) }
    val term = query.text.trim().take(120)
    val preview = active && focused && edited && term.isNotEmpty()
    val searching = state.searching && term == state.query

    LaunchedEffect(active, focusOnOpen) {
        if (!active && focused) focusManager.clearFocus()
        if (active && focusOnOpen) {
            focusRequester.requestFocus()
            onFocusHandled()
        }
    }
    BackHandler(enabled = active && focused) { focusManager.clearFocus() }

    fun submit(value: String) {
        if (!active || value.isBlank()) return
        edited = false
        focusManager.clearFocus()
        onSearch(value)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp)) {
        AnimatedVisibility(!focused) {
            HomeSectionHeading("找到你的下一首", "搜索${state.platform.displayName}", Modifier.padding(bottom = 15.dp))
        }
        OutlinedTextField(
            value = query,
            onValueChange = { next ->
                if (next.text != query.text) edited = active && focused
                onQuery(next)
            },
            modifier = Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(20.dp))
                .focusRequester(focusRequester).onFocusChanged {
                focused = it.isFocused
                if (!focused) edited = false
            },
            singleLine = true,
            shape = RoundedCornerShape(20.dp),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedBorderColor = Color.Transparent,
                focusedBorderColor = MusicAccent.copy(.7f),
                cursorColor = MusicAccent,
            ),
            placeholder = { Text("歌曲、歌手、专辑", fontSize = 14.sp) },
            leadingIcon = { Icon(Icons.Rounded.Search, null, Modifier.size(22.dp)) },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (query.text.isNotEmpty()) IconButton(onClick = {
                        edited = false
                        onQuery(TextFieldValue())
                    }) {
                        Icon(Icons.Rounded.Close, "清空输入", Modifier.size(18.dp), tint = MusicMuted)
                    }
                    IconButton(onClick = { submit(term) }, enabled = term.isNotEmpty() && !searching) {
                        if (searching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.ArrowOutward, "搜索", Modifier.size(21.dp))
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (!searching) submit(term) }),
        )
        // Preview scrolling and pagination of the submitted results are independent.
        if (preview) {
            key(term) {
                SuggestionList(term, controller, state.platform, state.current?.id, ::submit, onTrackDetails, onArtistDetails) { track, songs ->
                    keyboard?.hide()
                    onPlay(track, songs)
                }
            }
        } else {
            SearchResults(state, listState, onMore, onPlay, selectedCategory,
                onCategory = { category ->
                    if (category != selectedCategory) {
                        listState.requestScrollToItem(0)
                        onCategory(category)
                    }
                }, onTrackDetails = onTrackDetails, onAlbumDetails = onAlbumDetails,
                onArtistDetails = onArtistDetails)
        }
    }
}

@Composable
private fun SuggestionList(
    term: String,
    controller: MusicController,
    platform: MusicPlatform,
    currentId: Long?,
    onSearch: (String) -> Unit,
    onTrackDetails: (Track) -> Unit,
    onArtistDetails: (MusicArtist) -> Unit,
    onPlay: (Track, List<Track>) -> Unit,
) {
    var suggestions by remember { mutableStateOf<SearchSuggestions?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(controller, term) {
        delay(300)
        loading = true
        try {
            val response = controller.suggestions(term)
            ensureActive()
            suggestions = response
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ensureActive()
            failed = true
        } finally {
            loading = false
        }
    }

    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp).height(2.dp))
    AnimatedVisibility(
        visible = suggestions != null || failed,
        enter = fadeIn(tween(150)) + slideInVertically(tween(170)) { 12 },
    ) {
        val terms = suggestions?.terms.orEmpty()
        val songs = suggestions?.songs.orEmpty()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 14.dp)) {
            if (terms.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    terms.forEach { text ->
                        Row(Modifier.fillMaxWidth().musicGlass(MusicPillShape).clickable { onSearch(text) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Search, null, Modifier.size(16.dp), tint = MusicAccent)
                            Text(text, Modifier.weight(1f), color = MusicInk, fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (songs.isNotEmpty()) item {
                Text("相关歌曲", Modifier.padding(top = 15.dp, bottom = 4.dp),
                    color = MusicMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            itemsIndexed(songs, key = { _, song -> song.id }) { index, track ->
                MusicTrackRow(track, index, currentId == track.id, onClick = { onPlay(track, songs) })
            }
            if (terms.isEmpty() && songs.isEmpty()) item {
                MusicNotice(if (failed) "暂时无法获取搜索建议" else "暂无搜索建议", "直接搜索") { onSearch(term) }
            }
        }
    }
}

@Composable
private fun SearchResults(
    state: MusicState,
    listState: LazyListState,
    onMore: () -> Unit,
    onPlay: (Track, List<Track>) -> Unit,
    selectedCategory: Int,
    onCategory: (Int) -> Unit,
    onAlbumDetails: (MusicAlbum) -> Unit,
    onTrackDetails: (Track) -> Unit,
    onArtistDetails: (MusicArtist) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            MusicSegments(
                labels = listOf("单曲", "歌手", "专辑"),
                icons = listOf(Icons.Rounded.MusicNote, Icons.Rounded.PersonOutline, Icons.Rounded.Album),
                selected = selectedCategory, onSelect = onCategory,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    .musicGlass(MusicPillShape, raised = true).padding(5.dp),
            )
            Text("搜索结果 · ${state.query}", fontSize = 12.sp, color = MusicMuted,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 4.dp))
        }
        when (selectedCategory) {
            0 -> itemsIndexed(state.results, key = { index, song -> "song-${song.id}-$index" }) { index, track ->
                MusicTrackRow(track, index, state.current?.id == track.id, onClick = { onPlay(track, state.results) })
            }
            1 -> itemsIndexed(state.artistResults, key = { index, artist -> "artist-${artist.id}-$index" }) { _, artist ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).clickable { onArtistDetails(artist) }
                    .padding(horizontal = 3.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    MusicArtwork(artist.imageUrl, Modifier.size(48.dp), 24)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(artist.name, color = MusicInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("歌手 · ${artist.platform.displayName}", color = MusicMuted, fontSize = 11.sp)
                    }
                    Icon(Icons.Rounded.ChevronRight, null, tint = MusicMuted)
                }
            }
            else -> itemsIndexed(state.albumResults, key = { index, album -> "album-${album.id}-$index" }) { _, album ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).clickable { onAlbumDetails(album) }
                    .padding(horizontal = 3.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    MusicArtwork(album.coverUrl, Modifier.size(48.dp), 12)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(album.name, color = MusicInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOf(album.artist, "专辑", album.trackCount.takeIf { it > 0 }?.let { "$it 首" })
                            .filterNotNull().filter(String::isNotBlank).joinToString(" · "),
                            color = MusicMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Rounded.ChevronRight, null, tint = MusicMuted)
                }
            }
        }
        val empty = when (selectedCategory) {
            0 -> state.results.isEmpty()
            1 -> state.artistResults.isEmpty()
            else -> state.albumResults.isEmpty()
        }
        if (empty) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 38.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (state.searching) CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                else {
                    Icon(Icons.Rounded.MusicNote, null, Modifier.size(42.dp), tint = MusicMuted.copy(alpha = .72f))
                    Text(if (state.query.isBlank()) "每一种心情，都有一首歌" else "这个分类暂时没有结果", color = MusicMuted, fontSize = 13.sp)
                }
            }
        }
        if (selectedCategory == 0 && state.results.isNotEmpty() && state.searchHasMore) item {
            TextButton(onClick = onMore, enabled = !state.searching, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.searching) "加载中…" else "加载更多")
            }
        }
    }
}
