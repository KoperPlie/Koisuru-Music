package com.ai.assistance.koisuru.musicdemo.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.catch
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ai.assistance.koisuru.musicdemo.*
import com.ai.assistance.koisuru.musicdemo.data.PersonaLocalPlaylist

private fun musicColors(dark: Boolean, accent: Color) = if (dark) darkColorScheme(
    primary = accent, onPrimary = accent.foreground(),
    primaryContainer = accent.copy(alpha = .24f), onPrimaryContainer = accent.accentInk(dark),
    background = Color(0xFF101317), onBackground = Color(0xFFF1EFF2),
    surface = Color(0xFF1A1D22), onSurface = Color(0xFFF1EFF2), onSurfaceVariant = Color(0xFFD2D0DA),
    surfaceVariant = Color(0xFF292C32), outlineVariant = Color(0xFF3A3D43),
) else lightColorScheme(
    primary = accent, onPrimary = accent.foreground(),
    primaryContainer = accent.copy(alpha = .14f), onPrimaryContainer = accent.accentInk(dark),
    background = Color(0xFFF8F6F3), onBackground = Color(0xFF29282C),
    surface = Color(0xFFFFFDFC), onSurface = Color(0xFF29282C), onSurfaceVariant = Color(0xFF53515B),
    surfaceVariant = Color(0xFFF0EBE8), outlineVariant = Color(0xFFEAE4E2),
)

private enum class MusicPage(val title: String = "Koisuru Music") {
    Home, Search, Library,
    Daily("每日推荐"), Playlist("歌单"), Ranking("常听歌曲排行榜"), Recent("最近播放"),
    TrackDetails("歌曲详情"), ArtistDetails("歌手主页"), AlbumDetails("专辑详情");

    val isDetail get() = ordinal > Library.ordinal
}

private data class MusicRoute(val page: MusicPage, val item: MusicItem? = null)

@Composable
fun MusicApp(controller: MusicController, initialInvitation: MusicInvitation? = null) {
    val context = LocalContext.current
    val settingsStore = remember(context) { MusicSettingsStore(context) }
    var settings by remember { mutableStateOf(settingsStore.load()) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var showSettingsGuide by rememberSaveable { mutableStateOf(!settingsStore.hasSeenSettingsGuide()) }
    var brandBounds by remember { mutableStateOf<Rect?>(null) }
    fun updateSettings(value: MusicSettings) {
        val previous = settings
        settings = value
        settingsStore.save(value)
        if (previous.allowOtherAppsAudio != value.allowOtherAppsAudio) {
            controller.setAllowOtherAppsAudio(value.allowOtherAppsAudio)
        }
        if (previous.gaplessPlayback != value.gaplessPlayback) {
            controller.setGaplessPlayback(value.gaplessPlayback)
        }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    fun openSettings() {
        focusManager.clearFocus()
        keyboard?.hide()
        settingsOpen = true
        showSettingsGuide = false
        settingsStore.markSettingsGuideSeen()
    }
    val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
            updateSettings(settings.copy(backgroundUri = uri.toString()))
        }
    }
    val source = rememberAccentSource(settings)
    val colors = remember(settings.darkMode, source.color, settings.accentTone) {
        musicColors(settings.darkMode, source.color.withTone(settings.accentTone))
    }
    val deviceDensity = LocalDensity.current
    val appDensity = remember(deviceDensity, settings.appDpiScale) {
        Density(deviceDensity.density * settings.appDpiScale, deviceDensity.fontScale)
    }
    MaterialTheme(colorScheme = colors) {
      CompositionLocalProvider(
        LocalDensity provides appDensity,
        LocalContentColor provides colors.onSurface,
      ) {
        val state by controller.state.collectAsStateWithLifecycle()
        val personaPlaylists by controller.personaPlaylists.state.collectAsStateWithLifecycle()
        val listeningError by controller.listeningBridge.error.collectAsStateWithLifecycle()
        val chatDestination by controller.listeningBridge.chatDestination.collectAsStateWithLifecycle()
        val chatAvatarSource by controller.listeningBridge.chatAvatarSource.collectAsStateWithLifecycle()
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
        var showLogin by rememberSaveable { mutableStateOf(false) }
        var conceptPlaybackAuthorization by rememberSaveable(state.platform) { mutableStateOf(false) }
        var showPlayer by rememberSaveable { mutableStateOf(false) }
        var playerLyricsVisible by rememberSaveable { mutableStateOf(false) }
        val togetherStore = remember(context) { ListeningTogetherStore(context) }
        var listeningInvitation by remember { mutableStateOf(togetherStore.load()) }
        var roomSnapshot by remember { mutableStateOf(listeningInvitation?.let { togetherStore.loadRoom(it.id) }) }
        var roomObservationAttempt by remember { mutableIntStateOf(0) }
        var pendingInvitation by rememberSaveable { mutableStateOf<String?>(null) }
        var togetherOptionsOpen by remember { mutableStateOf(false) }
        val invitationScope = rememberCoroutineScope()
        val lifecycleOwner = LocalLifecycleOwner.current
        val inviteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val expected = pendingInvitation
            pendingInvitation = null
            if (result.resultCode == Activity.RESULT_OK && expected != null) {
                try {
                    val receipt = requireNotNull(result.data)
                    require(receipt.getIntExtra(MusicPluginContract.EXTRA_PROTOCOL_VERSION, 0) == MusicInvitationContract.API_VERSION)
                    val invitation = MusicInvitationJsonCodec.decode(requireNotNull(receipt.getStringExtra(MusicInvitationContract.EXTRA_INVITATION)))
                    require(invitation.companionId.isNotBlank() && invitation.companionName.isNotBlank())
                    require(invitation.copy(companionId = "", companionName = "") == MusicInvitationJsonCodec.decode(expected))
                    invitationScope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                togetherStore.save(invitation, receipt)
                                val payload = requireNotNull(receipt.getStringExtra(MusicInvitationContract.EXTRA_ROOM_STATE))
                                togetherStore.saveRoom(MusicRoomSnapshot.fromJson(org.json.JSONObject(payload)))
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            Toast.makeText(context, "邀请已发送，一起听状态暂时无法保存", Toast.LENGTH_LONG).show()
                        }
                        roomSnapshot = togetherStore.loadRoom(invitation.id)
                        listeningInvitation = invitation
                        Toast.makeText(context, "已邀请 ${invitation.companionName} 一起听", Toast.LENGTH_SHORT).show()
                    }
                } catch (_: Exception) {
                    Toast.makeText(context, "邀请结果无法读取，请更新 Koisuru 后重试", Toast.LENGTH_LONG).show()
                }
            } else {
                result.data?.getStringExtra(MusicInvitationContract.EXTRA_ERROR)?.let {
                    Toast.makeText(context, it, Toast.LENGTH_LONG).show()
                }
            }
        }
        fun inviteContact() {
            val track = state.current ?: return
            if (pendingInvitation != null) return
            try {
                val invitation = MusicInvitation(
                    id = UUID.randomUUID().toString(), platform = state.platform.name,
                    trackId = track.id, sourceId = track.sourceId, sourceAudioId = track.sourceAudioId,
                    title = track.title, artists = track.artists, album = track.album,
                    coverUrl = track.coverUrl, durationMs = track.durationMs,
                ).validated()
                val intent = MusicInvitationClient.inviteIntent(context, invitation)
                pendingInvitation = MusicInvitationJsonCodec.encode(invitation).toString()
                inviteLauncher.launch(intent)
            } catch (error: RuntimeException) {
                pendingInvitation = null
                Toast.makeText(context, error.message ?: "无法打开 Koisuru 联系人", Toast.LENGTH_LONG).show()
            }
        }
        DisposableEffect(lifecycleOwner, togetherStore) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) listeningInvitation = togetherStore.load()
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        LaunchedEffect(lifecycleOwner, listeningInvitation?.id, roomObservationAttempt) {
            val invitation = listeningInvitation ?: return@LaunchedEffect
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                MusicInvitationClient.observeRoom(context, invitation.id).catch { error ->
                    if (error is CancellationException) throw error
                    emit(MusicRoomSnapshot(invitation.id, MusicRoomStatus.FAILED, "暂时无法获取角色响应，请打开 Koisuru 后重试"))
                }.collect { snapshot ->
                    if (snapshot.invitationId == listeningInvitation?.id) {
                        roomSnapshot = snapshot
                        try {
                            withContext(Dispatchers.IO) { togetherStore.saveRoom(snapshot) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            Toast.makeText(context, "房间状态暂时无法保存", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        LaunchedEffect(roomSnapshot?.invitationId, roomSnapshot?.status) {
            val closed = roomSnapshot?.takeIf { it.isClosed } ?: return@LaunchedEffect
            if (listeningInvitation?.id != closed.invitationId) return@LaunchedEffect
            togetherOptionsOpen = false
            try {
                withContext(Dispatchers.IO) { togetherStore.clearIfMatches(closed.invitationId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, "房间退出状态暂时无法保存", Toast.LENGTH_SHORT).show()
            }
            if (listeningInvitation?.id == closed.invitationId && roomSnapshot?.isClosed == true) {
                listeningInvitation = null
                roomSnapshot = null
                if (closed.status == MusicRoomStatus.DECLINED) {
                    Toast.makeText(context, closed.response.ifBlank { "角色拒绝了邀请，已退出等待房间" }, Toast.LENGTH_LONG).show()
                }
            }
        }
        LaunchedEffect(initialInvitation?.id) {
            val invitation = initialInvitation ?: return@LaunchedEffect
            listeningInvitation = invitation
            roomSnapshot = togetherStore.loadRoom(invitation.id)
            try {
                withContext(Dispatchers.IO) { togetherStore.save(invitation) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, "一起听状态暂时无法保存", Toast.LENGTH_SHORT).show()
            }
            val platform = MusicPlatform.valueOf(invitation.platform)
            val current = controller.state.value
            // Opening an invitation card while the same track is already playing must only
            // restore the room, never restart the current playback position.
            if (current.platform != platform || current.current?.id != invitation.trackId) {
                if (current.platform != platform) controller.setPlatform(platform)
                val track = Track(id = invitation.trackId, title = invitation.title, artists = invitation.artists,
                    album = invitation.album, coverUrl = invitation.coverUrl, durationMs = invitation.durationMs,
                    sourceId = invitation.sourceId, sourceAudioId = invitation.sourceAudioId)
                controller.play(track, listOf(track))
            }
            showPlayer = true
        }
        var detail by rememberSaveable { mutableStateOf<MusicPage?>(null) }
        val itemStack = remember(state.platform) { mutableStateListOf<MusicItem>() }
        var category by rememberSaveable(state.query, state.platform) { mutableIntStateOf(0) }
        var panel by remember(state.platform, state.account?.id) { mutableStateOf<LibraryPanel?>(null) }
        var focusSearch by remember { mutableStateOf(false) }
        var showPlatforms by remember { mutableStateOf(false) }
        var showAccount by remember { mutableStateOf(false) }
        val view = LocalView.current
        val homeListState = rememberLazyListState()
        val dailyCarouselState = rememberLazyListState()
        val recommendedCarouselState = rememberLazyListState()
        val searchListState = rememberLazyListState()
        val libraryListState = rememberLazyListState()
        val collectionList = remember(state.selectedPlaylist?.id, detail) { LazyListState() }
        val visibleItem = itemStack.lastOrNull()
        val currentPage = when (visibleItem) {
            is MusicArtist -> MusicPage.ArtistDetails
            is MusicAlbum -> MusicPage.AlbumDetails
            is Track -> MusicPage.TrackDetails
            null -> detail
        } ?: when {
            state.selectedPlaylist != null -> MusicPage.Playlist
            tab == 1 -> MusicPage.Search
            tab == 2 -> MusicPage.Library
            else -> MusicPage.Home
        }
        DisposableEffect(view, settings.darkMode) {
            val window = view.context.findMusicActivity()?.window
            val insets = window?.let { WindowCompat.getInsetsController(it, view) }
            val oldStatusIcons = insets?.isAppearanceLightStatusBars
            val oldNavigationIcons = insets?.isAppearanceLightNavigationBars
            insets?.isAppearanceLightStatusBars = !settings.darkMode
            insets?.isAppearanceLightNavigationBars = !settings.darkMode
            onDispose {
                if (oldStatusIcons != null) insets?.isAppearanceLightStatusBars = oldStatusIcons
                if (oldNavigationIcons != null) insets?.isAppearanceLightNavigationBars = oldNavigationIcons
            }
        }
        LaunchedEffect(controller) { controller.open() }
        LaunchedEffect(state.account) { if (state.account != null) showLogin = false }
        LaunchedEffect(state.current == null) { if (state.current == null) { showPlayer = false; playerLyricsVisible = false } }
        fun closeSubpage() {
            if (itemStack.isNotEmpty()) {
                itemStack.removeAt(itemStack.lastIndex)
                return
            }
            detail = null
            if (state.selectedPlaylist != null) controller.selectPlaylist(null)
        }
        fun openItem(item: MusicItem) {
            focusManager.clearFocus()
            keyboard?.hide()
            val old = itemStack.indexOf(item)
            if (old >= 0) {
                while (itemStack.lastIndex > old) itemStack.removeAt(itemStack.lastIndex)
            } else itemStack.add(item)
        }
        fun openTrackDetails(track: Track) = openItem(track)
        fun openArtistDetails(artist: MusicArtist) = openItem(artist)
        fun openAlbumDetails(album: MusicAlbum) = openItem(album)
        fun openSongAlbum(track: Track) {
            if (track.hasAlbumReference(state.platform)) openAlbumDetails(track.albumFor(state.platform)) else openTrackDetails(track)
        }
        fun openDaily() {
            if (state.account == null) showLogin = true
            else {
                itemStack.clear()
                detail = MusicPage.Daily
                if (!state.dailyLoading) controller.loadDaily()
            }
        }
        fun openPlaylist(playlist: Playlist) {
            itemStack.clear()
            detail = null
            controller.selectPlaylist(playlist)
        }
        fun search(value: String) {
            focusSearch = tab == 0 && value.isBlank()
            tab = 1
            closeSubpage()
            query = TextFieldValue(value, TextRange(value.length))
            searchListState.requestScrollToItem(0)
            if (value.isNotBlank()) {
                keyboard?.hide()
                focusManager.clearFocus()
            }
            controller.search(value)
        }
        val subpage = currentPage.isDetail
        BackHandler(enabled = settingsOpen || subpage || tab != 0 || showPlayer) {
            when {
                showPlayer -> showPlayer = false
                settingsOpen -> settingsOpen = false
                subpage -> closeSubpage()
                else -> {
                    focusSearch = false
                    focusManager.clearFocus()
                    tab = 0
                }
            }
        }
        MusicBackdrop(settings.backgroundUri) {
            // The two scenes have the same size. Keep the bars inside their scene so
            // returning from settings never changes the list viewport mid-transition.
            AnimatedContent(
                targetState = settingsOpen,
                modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().clipToBounds(),
                contentAlignment = Alignment.TopStart,
                transitionSpec = {
                    val direction = if (targetState) -1 else 1
                    (slideInHorizontally(tween(320)) { direction * it } togetherWith
                        slideOutHorizontally(tween(320)) { -direction * it }).using(null)
                },
                label = "settings-slide",
            ) { inSettings ->
                Column(Modifier.fillMaxSize().clipToBounds()) {
                    MusicTopBar(
                        title = if (inSettings) "设置" else currentPage.title.takeIf { subpage },
                        account = state.account,
                        platformName = state.platform.displayName,
                        onBack = { if (inSettings) settingsOpen = false else closeSubpage() },
                        onOpenSettings = ::openSettings,
                        onBrandPositioned = { brandBounds = it },
                        onPlatforms = { showPlatforms = true },
                        onAccount = { if (state.account == null) showLogin = true else showAccount = true },
                    )
                    if (inSettings) {
                        SettingsScreen(
                            settings = settings,
                            source = source,
                            track = state.current,
                            onChange = ::updateSettings,
                            onPreviewTone = { settings = settings.copy(accentTone = it) },
                            onCommitTone = { settingsStore.save(settings) },
                            onPickBackground = { backgroundPicker.launch(arrayOf("image/*")) },
                            onClearBackground = { updateSettings(settings.copy(backgroundUri = null)) },
                        )
                    } else {
                        Column(Modifier.fillMaxSize().imePadding()) {
                            if (state.error != null && !showLogin && !showPlayer) {
                                Box(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
                                    MusicNotice(state.error!!, "关闭", controller::clearError)
                                }
                            }
                            AnimatedContent(
                                targetState = MusicRoute(currentPage, visibleItem),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                transitionSpec = {
                                    val direction = when {
                                        targetState.page.isDetail -> 1
                                        initialState.page.isDetail -> -1
                                        targetState.page.ordinal > initialState.page.ordinal -> 1
                                        else -> -1
                                    }
                                    (fadeIn(tween(170)) + slideInHorizontally(tween(200)) { direction * it / 18 }) togetherWith
                                        (fadeOut(tween(130)) + slideOutHorizontally(tween(180)) { -direction * it / 24 })
                                },
                                label = "music-page",
                            ) { route ->
                                val page = route.page
                                when (page) {
                                    MusicPage.Home -> MusicHomeScreen(state, ::search, ::openDaily, { showLogin = true },
                                        controller::refreshHome, ::openPlaylist, { detail = MusicPage.Ranking },
                                        homeListState, dailyCarouselState, recommendedCarouselState)
                                    MusicPage.Search -> SearchMusicScreen(state, query, { next ->
                                        if (next.text != query.text && next.text.isBlank()) controller.search("")
                                        query = next
                                    }, ::search, { controller.search(state.query, append = true) }, controller::play, searchListState,
                                        focusSearch, { focusSearch = false }, controller,
                                        active = !settingsOpen && currentPage == MusicPage.Search && !showPlayer && !showLogin && !showAccount && !showPlatforms,
                                        selectedCategory = category, onCategory = { category = it },
                                        onAlbumDetails = ::openAlbumDetails, onTrackDetails = ::openTrackDetails,
                                        onArtistDetails = ::openArtistDetails)
                                    MusicPage.Library -> MyMusicScreen(state, personaPlaylists.filter { it.ownerKey.startsWith("${state.platform.name}:") },
                                        onLogin = { showLogin = true }, onPlaylist = ::openPlaylist,
                                        onRefresh = controller::refreshAccount, onDaily = ::openDaily,
                                        onRecent = { detail = MusicPage.Recent }, listState = libraryListState,
                                        onCreatePlaylist = { panel = LibraryPanel.Name() },
                                        onPersonaPlaylist = { controller.playPersonaPlaylist(it); showPlayer = true })
                                    MusicPage.Ranking, MusicPage.Recent -> ListeningScreen(page == MusicPage.Ranking, state, controller,
                                        onLogin = { showLogin = true }, onTrackDetails = ::openTrackDetails,
                                        onArtistDetails = ::openArtistDetails)
                                    MusicPage.TrackDetails -> (route.item as? Track)?.let { song ->
                                        TrackDetailScreen(song, state, onPlay = controller::play,
                                            onArtist = ::openArtistDetails, onAlbum = ::openAlbumDetails)
                                    }
                                    MusicPage.ArtistDetails, MusicPage.AlbumDetails -> route.item?.let { item ->
                                        CatalogDetailScreen(item, state, controller, onTrackDetails = ::openTrackDetails,
                                            onArtistDetails = ::openArtistDetails, onAlbumDetails = ::openAlbumDetails,
                                            onMore = { panel = LibraryPanel.Song(it) },
                                            backgroundUri = settings.backgroundUri)
                                    }
                                    MusicPage.Daily, MusicPage.Playlist -> {
                                        val daily = page == MusicPage.Daily
                                        // Hold the outgoing list only until its exit animation finishes.
                                        val content = remember(page) { mutableStateOf(state) }
                                        val displayed = if (page == currentPage) state else content.value
                                        if (page == currentPage) SideEffect { content.value = state }
                                        TrackCollectionScreen(displayed, daily, onPlay = controller::play,
                                            onPlaySequential = controller::playSequential, onPlayShuffled = controller::playShuffled,
                                            onRetry = { if (daily) controller.loadDaily() else displayed.selectedPlaylist?.let(controller::selectPlaylist) },
                                            onLogin = { showLogin = true },
                                            onTrackDetails = ::openTrackDetails, onArtistDetails = ::openArtistDetails,
                                            listState = collectionList,
                                            onPlaylistMenu = { playlist, bottom -> panel = LibraryPanel.Menu(playlist, bottom) },
                                            onTrackMenu = { track ->
                                                panel = LibraryPanel.Song(track, if (daily) null else displayed.selectedPlaylist)
                                            })
                                    }
                                }
                            }
                            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                AnimatedVisibility(visible = state.current != null,
                                    enter = fadeIn(tween(160)) + androidx.compose.animation.slideInVertically(tween(200)) { it / 3 },
                                    exit = fadeOut(tween(120)) + androidx.compose.animation.slideOutVertically(tween(150)) { it / 3 }) {
                                    state.current?.let { track ->
                                        MiniPlaybackBar(state, track, onOpen = { showPlayer = true }, onToggle = controller::toggle, onNext = controller::next)
                                    }
                                }
                                FloatingMusicNavigation(tab) { next ->
                                    focusSearch = false
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                    tab = next
                                    itemStack.clear()
                                    closeSubpage()
                                }
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = showPlayer && state.current != null,
                modifier = Modifier.fillMaxSize(),
                enter = fadeIn(tween(180)) + androidx.compose.animation.slideInVertically(tween(220)) { it / 16 },
                exit = fadeOut(tween(140)) + androidx.compose.animation.slideOutVertically(tween(180)) { it / 18 },
            ) {
                PlayerScreen(state, controller, lyricsVisible = playerLyricsVisible,
                    lyricFontSizeSp = settings.lyricFontSizeSp,
                    listeningChatFontSizeSp = settings.listeningChatFontSizeSp,
                    listeningChatBubbleScale = settings.listeningChatBubbleScale,
                    onLyricsVisibleChange = { playerLyricsVisible = it },
                    onClose = { showPlayer = false }, onLogin = { showLogin = true },
                    onAddToPlaylist = { song -> panel = LibraryPanel.Add(song) },
                    onTrackDetails = { song -> showPlayer = false; openSongAlbum(song) },
                    onArtistDetails = { artist -> showPlayer = false; openArtistDetails(artist) },
                    listeningChatRoomId = listeningInvitation?.id
                        ?.takeIf { chatDestination == "KOISURU_MUSIC" && roomSnapshot?.status == MusicRoomStatus.ACCEPTED },
                    listeningTogether = ListeningTogetherState(
                        currentAvatar = if (chatAvatarSource == "MUSIC_PLATFORM") {
                            state.account?.avatarUrl
                        } else {
                            togetherStore.userAvatar()
                        },
                        partnerAvatar = listeningInvitation?.takeIf { roomSnapshot?.status == MusicRoomStatus.ACCEPTED }
                            ?.let { togetherStore.companionAvatar(it.companionId) },
                        playing = state.playWhenReady || state.playing,
                        accentColor = Color.White,
                        connected = listeningInvitation != null && roomSnapshot?.isClosed != true,
                        partnerName = listeningInvitation?.companionName,
                        partnerJoined = roomSnapshot?.status == MusicRoomStatus.ACCEPTED,
                        statusText = roomSnapshot?.label ?: "等待角色同意",
                    ),
                    onToggleListeningTogether = {
                        if (listeningInvitation == null) inviteContact() else togetherOptionsOpen = true
                    })
            }
            LibraryOverlay(panel, state, controller, onPanel = { panel = it },
                onLogin = { showLogin = true }, onDetails = ::openItem)
        }
        if (togetherOptionsOpen && listeningInvitation != null) {
            ListeningTogetherDialog(
                companionName = listeningInvitation?.companionName.orEmpty(),
                companionAvatar = listeningInvitation?.let { togetherStore.companionAvatar(it.companionId) },
                room = roomSnapshot,
                interactionError = listeningError,
                onRetry = {
                    val invitation = listeningInvitation
                    if (invitation != null) invitationScope.launch {
                        try {
                            roomSnapshot = withContext(Dispatchers.IO) {
                                MusicInvitationClient.roomAction(context, invitation.id, "retry")
                            }
                            roomObservationAttempt++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            Toast.makeText(context, "无法重新判断邀请，请打开 Koisuru 后重试", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onInvite = { togetherOptionsOpen = false; inviteContact() },
                onEnd = {
                    val invitation = listeningInvitation
                    togetherOptionsOpen = false
                    if (invitation != null) invitationScope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                MusicInvitationClient.roomAction(context, invitation.id, "end")
                                togetherStore.clearIfMatches(invitation.id)
                            }
                            if (listeningInvitation?.id == invitation.id) {
                                listeningInvitation = null
                                roomSnapshot = null
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            Toast.makeText(context, "一起听状态保存失败，请重试", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onDismiss = { togetherOptionsOpen = false },
            )
        }
        if (showSettingsGuide && !settingsOpen && !showPlayer && !showLogin && !showAccount && !showPlatforms) {
            SettingsOnboardingOverlay(brandBounds) { openSettings() }
        }
        if (showLogin && state.platform == MusicPlatform.NETEASE) LoginDialog(loading = state.accountLoading, error = state.error,
            onCookie = controller::login, onDismiss = { showLogin = false })
        if (showLogin && state.platform == MusicPlatform.QQ) QqLoginDialog(repository = controller.qqRepository,
            loading = state.accountLoading, error = state.error, onToken = controller::login,
            onDismiss = { showLogin = false })
        if (showLogin && state.platform == MusicPlatform.QISHUI) QishuiLoginDialog(repository = controller.qishuiRepository,
            loading = state.accountLoading, error = state.error,
            onToken = { token -> controller.login(token); showLogin = false }, onDismiss = { showLogin = false })
        if (showLogin && state.platform == MusicPlatform.KUGOU) KugouLoginDialog(repository = controller.kugouRepository,
            loading = state.accountLoading, error = state.error,
            onToken = { token ->
                if (conceptPlaybackAuthorization) {
                    if (controller.authorizeKugouPlayback(token)) {
                        showLogin = false
                        conceptPlaybackAuthorization = false
                    }
                } else {
                    controller.login(token)
                    showLogin = false
                }
            }, onDismiss = { showLogin = false; conceptPlaybackAuthorization = false },
            conceptPlayback = conceptPlaybackAuthorization)
        if (showPlatforms) AlertDialog(onDismissRequest = { showPlatforms = false },
            title = { Text("音乐平台") }, text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(MusicPlatform.NETEASE, MusicPlatform.QQ, MusicPlatform.QISHUI, MusicPlatform.KUGOU).forEach { platform ->
                    Row(Modifier.fillMaxWidth().clickable {
                        if (platform != state.platform) {
                            itemStack.clear()
                            detail = null
                        }
                        controller.setPlatform(platform)
                        showPlatforms = false
                        if (!controller.state.value.accountLoading && controller.state.value.account == null) showLogin = true
                    }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(if (state.platform == platform) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            null, tint = if (state.platform == platform) MusicAccent else MusicMuted)
                        Text(platform.displayName)
                    }
                }
                Text("网易云和 QQ 音乐直连官方接口。汽水与酷狗使用官方二维码会话，播放能力受平台签名和版权限制。", color = MusicMuted, fontSize = 13.sp)
            } }, confirmButton = { TextButton(onClick = { showPlatforms = false }) { Text("完成") } })
        if (showAccount) AlertDialog(onDismissRequest = { showAccount = false },
            title = { Text(state.account?.nickname.orEmpty()) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.platform == MusicPlatform.KUGOU) {
                    TextButton(onClick = {
                        controller.clearError()
                        showAccount = false
                        conceptPlaybackAuthorization = true
                        showLogin = true
                    }) { Text("概念版会员授权") }
                }
                Text("退出后清除本机 ${state.platform.displayName} 登录状态，并停止播放。")
            } },
            confirmButton = { TextButton(onClick = {
                clearMusicWebLoginCookies()
                itemStack.clear()
                closeSubpage()
                controller.logout()
                showAccount = false
            }) { Text("退出登录") } },
            dismissButton = { TextButton(onClick = { showAccount = false }) { Text("取消") } })

      }
    }
}

private fun Context.findMusicActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val base = current.baseContext
        if (base === current) return null
        current = base
    }
    return current as? Activity
}

@Composable
private fun MusicTopBar(
    title: String?,
    account: Account?,
    platformName: String,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onBrandPositioned: (Rect) -> Unit,
    onPlatforms: () -> Unit,
    onAccount: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (title != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(42.dp).musicGlass(MusicPillShape, raised = true)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = MusicInk, modifier = Modifier.size(22.dp))
            }
            Text(title, Modifier.weight(1f),
                fontSize = if (title == MusicPage.Ranking.title) 16.sp else 18.sp,
                fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp, color = MusicInk,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            Row(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                .onGloballyPositioned { onBrandPositioned(it.boundsInRoot()) }
                .clickable(onClick = onOpenSettings).heightIn(min = 44.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.GraphicEq, null, tint = MusicAccent, modifier = Modifier.size(27.dp))
                Text("Koisuru Music", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = (-.5).sp, color = MusicInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.musicGlass(MusicPillShape).clickable(onClick = onPlatforms)
            .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(MusicAccent))
            Text(" $platformName", fontSize = 10.sp, fontWeight = FontWeight.Medium, color = MusicInk)
            Icon(Icons.Rounded.ExpandMore, "音乐平台", Modifier.size(14.dp), tint = MusicMuted)
        }
        Box(Modifier.size(36.dp).musicGlass(MusicPillShape).clickable(onClick = onAccount),
            contentAlignment = Alignment.Center) {
            if (account != null) MusicArtwork(account.avatarUrl, Modifier.fillMaxSize(), 36)
            else Icon(Icons.Rounded.PersonOutline, "登录", tint = MusicInk, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun FloatingMusicNavigation(selected: Int, onSelect: (Int) -> Unit) {
    MusicSegments(
        labels = listOf("发现", "搜索", "我的"),
        icons = listOf(Icons.Rounded.Explore, Icons.Rounded.Search, Icons.Rounded.LibraryMusic),
        selected = selected,
        onSelect = onSelect,
        modifier = Modifier.fillMaxWidth().musicGlass(MusicPillShape, raised = true).padding(6.dp),
    )
}

@Composable
private fun MiniPlaybackBar(state: MusicState, track: Track, onOpen: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit) {
    Column(Modifier.fillMaxWidth().musicGlass(RoundedCornerShape(24.dp))) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 8.dp, top = 7.dp, bottom = 7.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            MusicArtwork(track.coverUrl, Modifier.size(42.dp), 15)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(track.title, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artists, color = MusicMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(36.dp)) {
                if (state.buffering) CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 1.6.dp)
                else Icon(if (state.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (state.playWhenReady) "暂停" else "播放", tint = MusicInk, modifier = Modifier.size(25.dp))
            }
            IconButton(onClick = onNext, enabled = state.canSkipForward, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.SkipNext, "下一首", tint = MusicInk.copy(alpha = if (state.canSkipForward) 1f else .25f))
            }
        }
        if (state.durationMs > 0) LinearProgressIndicator(progress = { (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(2.dp), color = MusicAccent.copy(alpha = .72f),
            trackColor = MaterialTheme.colorScheme.surfaceVariant)
    }
}

@Composable
private fun MyMusicScreen(state: MusicState, personaPlaylists: List<PersonaLocalPlaylist>, onLogin: () -> Unit, onPlaylist: (Playlist) -> Unit,
    onRefresh: () -> Unit, onDaily: () -> Unit, onRecent: () -> Unit, listState: LazyListState,
    onCreatePlaylist: () -> Unit, onPersonaPlaylist: (PersonaLocalPlaylist) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), state = listState,
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 164.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)) {
        item { HomeSectionHeading("我的音乐", "喜欢的声音，一直在这里") }
        item {
            Row(Modifier.fillMaxWidth().musicGlass()
                .clickable(enabled = state.account == null, onClick = onLogin).padding(18.dp),
                horizontalArrangement = Arrangement.spacedBy(15.dp), verticalAlignment = Alignment.CenterVertically) {
                MusicArtwork(state.account?.avatarUrl, Modifier.size(54.dp), 54)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(state.account?.nickname ?: "登录${state.platform.displayName}", color = MusicInk,
                        fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(if (state.account == null) "同步歌单与每日推荐" else "${state.playlists.size} 张歌单 · 云端同步",
                        fontSize = 11.sp, color = MusicMuted)
                }
                if (state.account == null) Icon(Icons.Rounded.ChevronRight, "登录", tint = MusicMuted)
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = onDaily, modifier = Modifier.weight(1f).musicGlass(MusicPillShape)) {
                    Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(17.dp), tint = MusicAccent)
                    Spacer(Modifier.width(7.dp))
                    Text("每日推荐", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                }
                TextButton(onClick = onRecent, modifier = Modifier.weight(1f).musicGlass(MusicPillShape)) {
                    Icon(Icons.Rounded.History, null, Modifier.size(17.dp), tint = MusicAccent)
                    Spacer(Modifier.width(7.dp))
                    Text("最近播放", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HomeSectionHeading("收藏与创建", modifier = Modifier.weight(1f))
                if (state.account != null) IconButton(onClick = onCreatePlaylist) {
                    Icon(Icons.Rounded.AddCircleOutline, "创建歌单", tint = MusicAccent)
                }
                if (state.accountLoading) CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
            }
        }
        if (personaPlaylists.isNotEmpty()) {
            item {
                Text("角色本地歌单", color = MusicInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text("由角色喜欢的歌曲自动整理，只保存在此设备。", color = MusicMuted, fontSize = 11.sp)
            }
            itemsIndexed(personaPlaylists, key = { _, playlist -> "persona-playlist-${playlist.ownerKey}-${playlist.name}" }) { _, playlist ->
                val cover = playlist.tracks.firstOrNull()?.coverUrl
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onPersonaPlaylist(playlist) }
                    .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    MusicArtwork(cover, Modifier.size(66.dp), 18)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(playlist.name, color = MusicInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("${playlist.tracks.size} 首 · 本地角色歌单", color = MusicMuted, fontSize = 11.sp)
                    }
                    Icon(Icons.Rounded.PlayArrow, "播放角色歌单", tint = MusicAccent)
                }
            }
        }
        if (state.playlists.isEmpty()) item {
            MusicNotice(if (state.accountLoading) "正在同步你的歌单…" else if (state.account == null) "登录后，收藏和创建的歌单会出现在这里。" else "暂时没有同步到歌单。",
                if (state.account == null) "登录" else "刷新", if (state.account == null) onLogin else onRefresh)
        }
        itemsIndexed(state.playlists.chunked(2), key = { index, _ -> "my-playlist-row-$index" }) { _, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                row.forEach { playlist ->
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable { onPlaylist(playlist) },
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MusicArtwork(playlist.coverUrl, Modifier.fillMaxWidth().aspectRatio(1f), 21)
                        Text(playlist.name, color = MusicInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${playlist.trackCount} 首", fontSize = 11.sp, lineHeight = 16.sp, color = MusicMuted,
                            modifier = Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 3.dp))
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun TrackCollectionScreen(state: MusicState, daily: Boolean, onPlay: (Track, List<Track>) -> Unit,
    onPlaySequential: (List<Track>) -> Unit, onPlayShuffled: (List<Track>) -> Unit,
    onRetry: () -> Unit, onLogin: () -> Unit,
    onTrackDetails: (Track) -> Unit, onArtistDetails: (MusicArtist) -> Unit,
    listState: LazyListState,
    onPlaylistMenu: (Playlist, Float) -> Unit,
    onTrackMenu: (Track) -> Unit) {
    val tracks = if (daily) state.dailyTracks else state.playlistTracks
    val loading = if (daily) state.dailyLoading else state.playlistLoading
    val playlist = state.selectedPlaylist
    LazyColumn(Modifier.fillMaxSize(), state = listState,
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                MusicArtwork(if (daily) state.dailyPlaylists.firstOrNull()?.coverUrl else state.selectedPlaylist?.coverUrl,
                    Modifier.size(110.dp), 25)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(if (daily) "今天的专属歌单" else state.selectedPlaylist?.name.orEmpty(),
                        color = MusicInk, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(if (daily) "为你的音乐品味而来" else "${tracks.size} 首歌曲", color = MusicMuted, fontSize = 11.sp)
                }
                if (!daily && playlist != null && !playlist.isFavorites && state.account != null) {
                    var anchorBottom by remember { mutableFloatStateOf(0f) }
                    IconButton(onClick = { onPlaylistMenu(playlist, anchorBottom) },
                        modifier = Modifier.align(Alignment.Top).size(48.dp).offset(x = 10.dp, y = (-11).dp)
                            .onGloballyPositioned { anchorBottom = it.boundsInRoot().bottom }) {
                        Icon(Icons.Rounded.MoreHoriz, "歌单操作", tint = MusicInk, modifier = Modifier.size(26.dp))
                    }
                }
            }
        }
        item { CollectionPlaybackButtons(tracks, onPlaySequential, onPlayShuffled) }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 10.dp)) }
        if (daily && state.dailyError != null) item { MusicNotice(state.dailyError, "重试", onRetry) }
        if (!loading && tracks.isEmpty()) item {
            MusicNotice(if (daily && state.account == null) "登录后获取你的专属每日推荐。" else "暂时没有可显示的歌曲。",
                if (daily && state.account == null) "登录" else "刷新", if (daily && state.account == null) onLogin else onRetry)
        }
        itemsIndexed(tracks, key = { index, track -> "${track.id}-$index" }) { index, track ->
            MusicTrackRow(track, index, state.current?.id == track.id, onClick = { onPlay(track, tracks) },
                onMore = { onTrackMenu(track) })
        }
    }
}
