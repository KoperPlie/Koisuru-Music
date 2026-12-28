package com.ai.assistance.koisuru.musicdemo.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.core.view.WindowCompat
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import coil.size.Scale
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.ai.assistance.koisuru.musicdemo.*
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

private const val ARTWORK_DURATION = 460

private enum class PlayerPane { COVER, LYRICS, CHAT, QUEUE }

@Composable
internal fun PlayerScreen(
    state: MusicState,
    controller: MusicController,
    lyricsVisible: Boolean,
    lyricFontSizeSp: Float = 31f,
    listeningChatFontSizeSp: Float = 15f,
    listeningChatBubbleScale: Float = 1f,
    onLyricsVisibleChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    onLogin: () -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onTrackDetails: (Track) -> Unit,
    onArtistDetails: (MusicArtist) -> Unit,
    listeningTogether: ListeningTogetherState? = null,
    onToggleListeningTogether: (() -> Unit)? = null,
    listeningChatRoomId: String? = null,
) {
    val track = state.current ?: return
    val playerBackdrop = rememberLayerBackdrop()
    val audioSpectrum by controller.audioSpectrum.collectAsState()
    val view = LocalView.current
    DisposableEffect(view) {
        val bars = view.context.playerActivity()?.window?.let { WindowCompat.getInsetsController(it, view) }
        val status = bars?.isAppearanceLightStatusBars
        val navigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            if (status != null) bars.isAppearanceLightStatusBars = status
            if (navigation != null) bars.isAppearanceLightNavigationBars = navigation
        }
    }

    var queueVisible by remember { mutableStateOf(false) }
    var queueVisit by remember { mutableIntStateOf(0) }
    var chatVisible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listeningChatRoomId) {
        if (listeningChatRoomId == null) chatVisible = false
    }
    val pane = when {
        queueVisible -> PlayerPane.QUEUE
        chatVisible && listeningChatRoomId != null -> PlayerPane.CHAT
        lyricsVisible -> PlayerPane.LYRICS
        else -> PlayerPane.COVER
    }
    val thumbnail = pane != PlayerPane.COVER
    val progress by animateFloatAsState(
        if (thumbnail) 1f else 0f, tween(ARTWORK_DURATION, easing = FastOutSlowInEasing),
        label = "album-to-header",
    )
    // Fade out the actual outgoing page, including when closing the queue directly to the cover.
    var lastDetail by remember { mutableStateOf(pane) }
    if (thumbnail) SideEffect { lastDetail = pane }
    val detailPane = if (thumbnail || progress == 0f) pane else lastDetail
    // Keep both scroll positions outside the pane transition. A new play order starts on the current song.
    val queueList = rememberSaveable(state.queue, saver = LazyListState.Saver) {
        LazyListState(firstVisibleItemIndex = state.queueIndex.coerceAtLeast(0))
    }
    val historyList = rememberLazyListState()
    var qualityOpen by remember { mutableStateOf(false) }
    val pageDragScope = rememberCoroutineScope()
    var pageOffset by remember { mutableFloatStateOf(0f) }
    var pageSettleJob by remember { mutableStateOf<Job?>(null) }
    val latestOnClose by rememberUpdatedState(onClose)
    fun toggleLyrics() {
        if (queueVisible) {
            queueVisible = false
            return
        }
        if (chatVisible) {
            chatVisible = false
            onLyricsVisibleChange(true)
            return
        }
        onLyricsVisibleChange(!lyricsVisible)
    }
    fun toggleQueue() {
        if (queueVisit == 0 && state.queueIndex in state.queue.indices) {
            queueList.requestScrollToItem(state.queueIndex)
        }
        // A fast reopen can reuse the outgoing composition, including its selected history tab.
        if (!queueVisible) queueVisit++
        queueVisible = !queueVisible
    }
    BackHandler(enabled = !qualityOpen) {
        when {
            queueVisible -> queueVisible = false
            chatVisible -> chatVisible = false
            else -> onClose()
        }
    }
    val context = LocalContext.current
    fun withAccount(action: () -> Unit) {
        when {
            state.account != null -> action()
            state.accountLoading -> Toast.makeText(context, "正在同步${state.platform.displayName}账号", Toast.LENGTH_SHORT).show()
            else -> onLogin()
        }
    }

    Box(Modifier.fillMaxSize()
        // Gesture area stays fixed; only the inner content is translated.
        .pointerInput(pane) {
            if (pane != PlayerPane.COVER) return@pointerInput
            detectVerticalDragGestures(
                onDragStart = {
                    pageSettleJob?.cancel()
                },
                onVerticalDrag = { change, dragAmount ->
                    change.consume()
                    pageOffset = (pageOffset + dragAmount).coerceAtLeast(0f)
                },
                onDragEnd = {
                    val height = size.height.toFloat().coerceAtLeast(1f)
                    val threshold = maxOf(height * .18f, 80.dp.toPx())
                    val shouldClose = pageOffset >= threshold
                    val target = if (shouldClose) height else 0f
                    pageSettleJob?.cancel()
                    pageSettleJob = pageDragScope.launch {
                        val animation = androidx.compose.animation.core.Animatable(pageOffset)
                        withTimeoutOrNull(650L) {
                            animation.animateTo(
                                targetValue = target,
                                animationSpec = tween(
                                    durationMillis = if (shouldClose) 250 else 230,
                                    easing = FastOutSlowInEasing,
                                ),
                            ) {
                                pageOffset = value
                            }
                        }
                        if (shouldClose) latestOnClose()
                    }
                },
                onDragCancel = {
                    pageSettleJob?.cancel()
                    pageSettleJob = pageDragScope.launch {
                        val animation = androidx.compose.animation.core.Animatable(pageOffset)
                        withTimeoutOrNull(650L) {
                            animation.animateTo(
                                targetValue = 0f,
                                animationSpec = tween(durationMillis = 230, easing = FastOutSlowInEasing),
                            ) {
                                pageOffset = value
                            }
                        }
                    }
                },
            )
        }) {
        Box(Modifier.fillMaxSize()
            .graphicsLayer {
                translationY = pageOffset
                alpha = 1f - (pageOffset / size.height.coerceAtLeast(1f)).coerceIn(0f, .35f)
            }
            .background(Color(0xff192b2b))) {
        Crossfade(
            track.coverUrl,
            Modifier.fillMaxSize().layerBackdrop(playerBackdrop),
            tween(580),
            label = "album-light",
        ) { url ->
            PlayerBackground(url)
        }
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().clipToBounds()) {
            val wide = maxWidth > maxHeight * 1.2f && maxWidth > 520.dp
            val compact = maxHeight < 620.dp
            val inset = (maxWidth * 0.079f).coerceIn(20.dp, if (wide) 32.dp else 48.dp)
            // Preserve the vertical position of the original player header after
            // removing its visible drag bar. The space stays transparent and
            // non-interactive, so no return affordance is added back.
            val topSpacing = if (compact || wide) 24.dp else 34.dp
            val bottom = if (wide) (maxHeight * .48f).coerceIn(132.dp, 200.dp)
                else (maxHeight * .325f).coerceIn(if (compact) 144.dp else 182.dp, 290.dp)
            val lyricsMode = pane == PlayerPane.LYRICS
            var controlsVisible by remember { mutableStateOf(true) }
            var lyricsScrolling by remember { mutableStateOf(false) }
            var controlsTouchActive by remember { mutableStateOf(false) }
            var controlsInteraction by remember { mutableIntStateOf(0) }
            LaunchedEffect(lyricsMode, lyricsScrolling, controlsTouchActive, controlsInteraction, qualityOpen, track.id) {
                controlsVisible = true
                if (lyricsMode && !lyricsScrolling && !controlsTouchActive && !qualityOpen) {
                    delay(2000)
                    controlsVisible = false
                }
            }
            val onLyricsScrolling: (Boolean) -> Unit = { lyricsScrolling = it }
            val showControls = !lyricsMode || controlsVisible
            val animatedControlsHeight by animateDpAsState(
                targetValue = if (showControls) bottom else 0.dp,
                animationSpec = tween(
                    durationMillis = 360,
                    delayMillis = if (showControls) 0 else 260,
                ),
                label = "controls-height",
            )
            val animatedControlsAlpha by animateFloatAsState(
                targetValue = if (showControls) 1f else 0f,
                animationSpec = tween(
                    durationMillis = if (showControls) 220 else 260,
                    delayMillis = if (showControls) 180 else 0,
                ),
                label = "controls-alpha",
            )
            val panelWidth = minOf(maxWidth, if (wide) 960.dp else 620.dp)
            val artworkWidth = if (wide) panelWidth * .45f else panelWidth
            // Both ends of the transition use the same decoded image, even when opened on lyrics.
            val pixels = with(LocalDensity.current) { artworkWidth.roundToPx().coerceAtLeast(1) }
            val artwork = rememberPlayerArtwork(track, pixels)
            val coverAccent = rememberArtworkAccentColor(artwork)
            val togetherState = listeningTogether?.takeIf { pane != PlayerPane.QUEUE }?.copy(
                playing = state.playWhenReady || state.playing,
                accentColor = coverAccent,
            )
            val info: @Composable (Boolean) -> Unit = { onCover ->
                SongInfo(
                    track, state, compact || wide, onCover,
                    onTrackDetails = { onTrackDetails(track) },
                    onArtistDetails = { artist -> onArtistDetails(artist) },
                    onLike = { withAccount { controller.toggleLike(track) } },
                    onAdd = { withAccount { onAddToPlaylist(track) } },
                    // The ordinary lyrics header follows the old left-aligned Row.
                    // Centering is reserved for the title row above together mode.
                    centerMetadata = !onCover && togetherState?.connected == true,
                    actionsVisible = onCover || showControls,
                    actionsAlpha = if (onCover) 1f else animatedControlsAlpha,
                )
            }
            val coverSide = if (wide) artworkWidth else 0.dp
            val coverBottomGap = if (wide) ((maxHeight - bottom - 68.dp) / 2).coerceAtLeast(0.dp) else 0.dp
            val dockStart = coverSide * (1f - progress)
            val dockGap = coverBottomGap * (1f - progress)
            val lyricsOverlap = if (pane == PlayerPane.LYRICS && togetherState?.connected == true) 96.dp else 0.dp
            val togetherTitleLift by animateDpAsState(
                targetValue = if ((pane == PlayerPane.LYRICS || pane == PlayerPane.CHAT) && togetherState?.connected == true) 24.dp else 0.dp,
                animationSpec = tween(300),
                label = "together-title-lift",
            )

            AnimatedVisibility(
                visible = pane == PlayerPane.CHAT && listeningChatRoomId != null,
                modifier = Modifier.fillMaxSize(),
                enter = fadeIn(tween(230)) + slideInVertically(tween(280)) { it / 18 },
                exit = fadeOut(tween(150)) + slideOutVertically(tween(210)) { -it / 24 },
            ) {
                val chatRoomId = listeningChatRoomId
                if (chatRoomId != null) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.fillMaxWidth().height(topSpacing - togetherTitleLift))
                    Box(
                        Modifier.width(panelWidth).height(66.dp + togetherTitleLift)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) { info(false) }
                    togetherState?.let { together ->
                        ListeningTogetherHeader(
                            state = together,
                            modifier = Modifier.width(panelWidth).height(50.dp),
                            avatarSize = 40.dp,
                            audioSpectrum = audioSpectrum,
                            showStatusLabel = false,
                        )
                    }
                    Box(Modifier.width(panelWidth).weight(1f)) {
                        CompositionLocalProvider(LocalMusicBackdrop provides playerBackdrop) {
                            ListeningChatContent(
                                roomId = chatRoomId,
                                modifier = Modifier.fillMaxSize(),
                                fontSizeSp = listeningChatFontSizeSp,
                                bubbleScale = listeningChatBubbleScale,
                            )
                        }
                    }
                    Box(Modifier.width(panelWidth).height(52.dp), contentAlignment = Alignment.Center) {
                        PlayerControls(
                            state = state,
                            controller = controller,
                            lyricsVisible = lyricsVisible,
                            queueVisible = queueVisible,
                            onToggleLyrics = ::toggleLyrics,
                            onToggleQueue = ::toggleQueue,
                            onQuality = { qualityOpen = true },
                            modifier = Modifier.fillMaxSize().padding(horizontal = inset).offset(y = (-8).dp),
                            onToggleListeningTogether = onToggleListeningTogether,
                            listeningTogetherActive = listeningTogether?.partnerJoined == true,
                            onToggleListeningChat = { chatVisible = !chatVisible },
                            listeningChatVisible = true,
                            chatPaneOnly = true,
                        )
                    }
                }
                }
            }
            AnimatedVisibility(
                visible = pane != PlayerPane.CHAT || listeningChatRoomId == null,
                modifier = Modifier.fillMaxSize(),
                enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 24 },
                exit = fadeOut(tween(130)) + slideOutVertically(tween(190)) { it / 32 },
            ) {
                Column(
                    Modifier.fillMaxSize()
                        .pointerInput(lyricsMode) {
                            if (!lyricsMode) return@pointerInput
                            // Observe touches before child controls handle them, including
                            // taps on the empty lyrics page and holds on the seek bar.
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                controlsTouchActive = true
                                controlsVisible = true
                                try {
                                    do {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                    } while (event.changes.any { it.pressed })
                                } finally {
                                    controlsTouchActive = false
                                    controlsInteraction++
                                }
                            }
                        }
                        .semantics {
                            if (lyricsMode && !showControls) {
                                onClick(label = "显示播放控制") {
                                    controlsVisible = true
                                    controlsInteraction++
                                    true
                                }
                            }
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                Spacer(Modifier.fillMaxWidth().height(topSpacing - togetherTitleLift))
                togetherState?.let { together ->
                    AnimatedVisibility(
                        visible = together.connected,
                        modifier = Modifier.width(panelWidth).zIndex(1f),
                        enter = fadeIn(tween(300)) + expandVertically(tween(380)),
                        exit = fadeOut(tween(220)) + shrinkVertically(tween(320)),
                    ) {
                        AnimatedContent(
                            targetState = pane == PlayerPane.LYRICS || pane == PlayerPane.CHAT,
                            modifier = Modifier.fillMaxWidth(),
                            transitionSpec = {
                                (fadeIn(tween(300)) + slideInVertically(tween(360)) { if (targetState) it / 5 else -it / 5 })
                                    .togetherWith(fadeOut(tween(220)) + slideOutVertically(tween(300)) { if (targetState) -it / 5 else it / 5 })
                                    .using(SizeTransform(clip = false))
                            },
                            label = "together-song-order",
                        ) { lyricsPage ->
                            Column(Modifier.fillMaxWidth()) {
                                if (lyricsPage) {
                                    Box(
                                        Modifier.fillMaxWidth().height(66.dp + togetherTitleLift)
                                            .padding(horizontal = 12.dp),
                                        contentAlignment = Alignment.TopCenter,
                                    ) { info(false) }
                                }
                                ListeningTogetherHeader(
                                    state = together,
                                    audioSpectrum = audioSpectrum,
                                    modifier = Modifier.fillMaxWidth().height(78.dp),
                                )
                            }
                        }
                    }
                }
                Box(Modifier.width(panelWidth).weight(1f)) {
                    AlbumAndDetails(
                        progress = progress,
                        wide = wide,
                        compact = compact,
                        inset = inset,
                        coverSide = coverSide,
                        coverBottom = bottom + coverBottomGap,
                        dockHeight = if (queueVisible) bottom else animatedControlsHeight,
                        togetherActive = togetherState?.connected == true,
                        lyricsOverlap = lyricsOverlap,
                        info = { onCover ->
                            if (!onCover && pane == PlayerPane.LYRICS && togetherState?.connected == true) {
                                // Keep the measured thumbnail slot during the transition while the
                                // visible title row is rendered above the shared together header.
                                Box(Modifier.fillMaxWidth().graphicsLayer { alpha = 0f }) { info(onCover) }
                            } else info(onCover)
                        },
                        artwork = {
                            SwipableCover(
                                artwork, state, controller, gestureEnabled = !thumbnail, progress = progress,
                                onArtwork = ::toggleLyrics,
                                artworkLabel = when (pane) {
                                    PlayerPane.QUEUE -> "收起播放列表"
                                    PlayerPane.LYRICS -> "显示专辑封面"
                                    PlayerPane.CHAT -> "显示歌词"
                                    PlayerPane.COVER -> "显示歌词"
                                },
                            )
                        },
                        details = {
                            if (detailPane == PlayerPane.QUEUE) {
                                key(queueVisit) {
                                    PlayerQueue(state, controller, queueList, historyList, Modifier.fillMaxSize())
                                }
                            } else if (detailPane == PlayerPane.LYRICS) {
                                key(track.id) {
                                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                        LyricViewport(
                                            state, Modifier.widthIn(max = 620.dp).weight(1f).fillMaxWidth(),
                                            onSeek = { controller.seek(it - state.trialStartMs) },
                                            onScrollingChanged = onLyricsScrolling,
                                            togetherActive = togetherState?.connected == true,
                                            topFadeHeight = lyricsOverlap,
                                            lyricFontSizeSp = lyricFontSizeSp,
                                        )
                                    }
                                }
                            } else if (detailPane == PlayerPane.CHAT && listeningChatRoomId != null) {
                                key(listeningChatRoomId) {
                                    ListeningChatContent(
                                        roomId = listeningChatRoomId,
                                        modifier = Modifier.fillMaxSize(),
                                        fontSizeSp = listeningChatFontSizeSp,
                                        bubbleScale = listeningChatBubbleScale,
                                    )
                                }
                            }
                        },
                    )
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = dockStart, bottom = dockGap)) {
                        ControlsDock(
                            height = animatedControlsHeight,
                            contentHeight = bottom,
                            alpha = animatedControlsAlpha,
                            maxWidth = panelWidth,
                            horizontalInset = inset,
                        ) { modifier ->
                            PlayerControls(state, controller, lyricsVisible, queueVisible, ::toggleLyrics,
                                ::toggleQueue, { qualityOpen = true }, modifier,
                                onToggleListeningTogether, listeningTogether?.partnerJoined == true,
                                onToggleListeningChat = if (listeningChatRoomId != null) {
                                    { chatVisible = !chatVisible }
                                } else null,
                                listeningChatVisible = chatVisible,
                            )
                        }
                    }
                }
                }
            }
            if (pane != PlayerPane.CHAT) state.error?.let { error ->
                Row(Modifier.align(Alignment.TopCenter).padding(horizontal = inset, vertical = 20.dp)
                    .clip(RoundedCornerShape(18.dp)).background(Color(0xF12B272F))
                    .clickable(onClick = controller::clearError).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(error, Modifier.weight(1f), color = Color.White, fontSize = 13.sp)
                    Icon(Icons.Rounded.Close, "关闭", Modifier.size(18.dp), tint = Color.White)
                }
            }
        }
    }
    }
    if (qualityOpen) QualitySheet(state, controller) { qualityOpen = false }
}

/**
 * Measure the two text rows before placing the single artwork. Its endpoints depend on the
 * actual font heights, but the cover endpoint never depends on the retracting lyrics controls.
 */
@Composable
private fun AlbumAndDetails(
    progress: Float,
    wide: Boolean,
    compact: Boolean,
    inset: Dp,
    coverSide: Dp,
    coverBottom: Dp,
    dockHeight: Dp,
    togetherActive: Boolean,
    lyricsOverlap: Dp,
    info: @Composable (Boolean) -> Unit,
    artwork: @Composable () -> Unit,
    details: @Composable () -> Unit,
) {
    val thumbnail = if (compact || wide) 44.dp else 56.dp
    val coverAlpha = (1f - progress * 3f).coerceIn(0f, 1f)
    val detailAlpha = ((progress - .70f) / .30f).coerceIn(0f, 1f)
    val headerAlpha = ((progress - .84f) / .16f).coerceIn(0f, 1f)
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            Box { info(true) }
            Box { info(false) }
            Box(contentAlignment = Alignment.TopCenter) { details() }
            Box { artwork() }
        },
    ) { children, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val side = coverSide.roundToPx()
        val margin = inset.roundToPx()
        val rowWidth = (w - 2 * margin).coerceAtLeast(0)
        val infoBottom = h - coverBottom.roundToPx() - (if (wide) 6.dp else if (compact) 2.dp else 10.dp).roundToPx()
        val lower = children[0].measure(Constraints.fixedWidth((rowWidth - side).coerceAtLeast(0))
            .copy(maxHeight = infoBottom.coerceAtLeast(0)))
        val titleGap = 11.dp.roundToPx()
        val thumbnailPx = thumbnail.roundToPx()
        val upperWidth = if (togetherActive) rowWidth
        else (rowWidth - thumbnailPx - titleGap).coerceAtLeast(0)
        val upper = children[1].measure(Constraints.fixedWidth(upperWidth).copy(maxHeight = h))
        // Together mode already renders the title row above the shared header.
        // Let lyrics occupy the space immediately below that header.
        val detailTop = if (lyricsOverlap > 0.dp) -lyricsOverlap.roundToPx() else if (togetherActive) 0 else {
            upper.height + (if (compact || wide) 8.dp else 16.dp).roundToPx()
        }
        val page = children[2].measure(Constraints.fixed(rowWidth, (h - detailTop - dockHeight.roundToPx()).coerceAtLeast(0)))
        val infoY = (infoBottom - lower.height).coerceAtLeast(0)
        val artMargin = if (wide) 12.dp.roundToPx() else (w * .06f).roundToInt()
        val largeWidth = ((if (wide) side else w) - 2 * artMargin).coerceAtLeast(1)
        val largeHeight = ((if (wide) h else infoY) - 16.dp.roundToPx()).coerceAtLeast(1)
        val small = thumbnailPx.coerceAtMost(upper.height).coerceAtLeast(1)
        // The ordinary lyrics page keeps the cover thumbnail beside the title.
        // Together mode moves that information above the shared header, so its
        // thumbnail fades out during the same transition.
        val thumbnailAlpha = if (togetherActive) {
            ((1f - progress) / .12f).coerceIn(0f, 1f)
        } else {
            1f
        }
        fun between(from: Int, to: Int) = (from + (to - from) * progress).roundToInt()
        val art = children[3].measure(Constraints.fixed(between(largeWidth, small), between(largeHeight, small)))
        val artX = between(artMargin, margin)
        layout(w, h) {
            if (coverAlpha > 0f) lower.placeRelativeWithLayer(side + margin, infoY) { alpha = coverAlpha }
            if (headerAlpha > 0f) {
                val upperX = if (togetherActive) artX + art.width - small else artX + art.width + titleGap
                upper.placeRelativeWithLayer(upperX, 0) { alpha = headerAlpha }
            }
            if (detailAlpha > 0f) page.placeRelativeWithLayer(margin, detailTop) { alpha = detailAlpha }
            art.placeRelativeWithLayer(artX, between(8.dp.roundToPx(), (upper.height - small) / 2)) {
                alpha = thumbnailAlpha
            }
        }
    }
}

@Composable
private fun ControlsDock(
    height: Dp,
    contentHeight: Dp,
    alpha: Float,
    maxWidth: Dp,
    horizontalInset: Dp,
    content: @Composable (Modifier) -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().height(height).clipToBounds(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier.fillMaxWidth().wrapContentHeight(Alignment.Bottom, unbounded = true)
                .height(contentHeight).graphicsLayer { this.alpha = alpha },
            contentAlignment = Alignment.Center,
        ) {
            content(Modifier.widthIn(max = maxWidth).fillMaxSize().padding(horizontal = horizontalInset))
        }
    }
}

@Composable
private fun SongInfo(
    track: Track, state: MusicState, compact: Boolean, onCover: Boolean,
    onTrackDetails: () -> Unit, onArtistDetails: (MusicArtist) -> Unit,
    onLike: () -> Unit, onAdd: () -> Unit,
    centerMetadata: Boolean,
    actionsVisible: Boolean,
    actionsAlpha: Float,
) {
    val actionsSpace by animateDpAsState(
        targetValue = if (actionsVisible) {
            if (centerMetadata) 96.dp else 88.dp
        } else 0.dp,
        animationSpec = tween(180, delayMillis = if (actionsVisible) 0 else 260),
        label = "song-actions-space",
    )
    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
        Crossfade(
            track,
            Modifier.fillMaxWidth().then(
                if (centerMetadata) Modifier.padding(start = actionsSpace, end = actionsSpace, top = 8.dp)
                else Modifier.padding(end = actionsSpace),
            ),
            tween(270),
            label = "song-info",
        ) { song ->
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = if (centerMetadata) Alignment.CenterHorizontally else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val marquee = if (onCover || (centerMetadata && !actionsVisible)) Modifier.basicMarquee() else Modifier
                Text(
                    song.title, color = Color.White,
                    fontSize = if (compact) 16.sp else if (onCover) 21.sp else 18.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = if (centerMetadata && !actionsVisible) TextOverflow.Clip else TextOverflow.Ellipsis,
                    textAlign = if (centerMetadata) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start,
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onTrackDetails).then(marquee),
                )
                val artist = artistForTrack(song, state.platform)
                Text(
                    song.artists, color = Color.White.copy(.58f),
                    fontSize = if (compact) 14.sp else if (onCover) 18.sp else 16.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = if (centerMetadata) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start,
                    modifier = Modifier.fillMaxWidth().then(
                        if (artist != null) Modifier.clickable { onArtistDetails(artist) } else Modifier),
                )
            }
        }
        if (actionsAlpha > 0f) {
            Row(
                Modifier.align(if (centerMetadata) Alignment.TopEnd else Alignment.CenterEnd)
                    .graphicsLayer { alpha = actionsAlpha },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val liked = state.likedIds?.contains(track.id) == true
                val busy = state.savingTrackId == track.id
                val enabled = actionsVisible && state.savingTrackId == null
                HeaderAction(onLike, enabled, busy && state.savingPlaylistId == null) {
                    AnimatedContent(liked, transitionSpec = {
                        (fadeIn() + scaleIn(spring(dampingRatio = .5f), initialScale = .52f))
                            .togetherWith(fadeOut(tween(110)) + scaleOut(tween(140)))
                    }, label = "like") { favorite ->
                        Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            if (favorite) "取消喜欢" else "喜欢这首歌", Modifier.size(20.dp),
                            tint = if (favorite) Color(0xffff788a) else Color.White)
                    }
                }
                HeaderAction(onAdd, enabled, busy && state.savingPlaylistId != null) {
                    Icon(Icons.Rounded.Add, "收藏到歌单", Modifier.size(23.dp), tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun HeaderAction(onClick: () -> Unit, enabled: Boolean, busy: Boolean, content: @Composable () -> Unit) {
    Box(Modifier.size(44.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(33.dp).clip(CircleShape).background(Color.White.copy(.16f))
            .border(.6.dp, Color.White.copy(.16f), CircleShape), contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(17.dp), color = Color.White, strokeWidth = 1.6.dp)
            else content()
        }
    }
}

@Composable
private fun SwipableCover(
    artwork: AlbumArtwork,
    state: MusicState,
    controller: MusicController,
    gestureEnabled: Boolean,
    progress: Float,
    artworkLabel: String,
    onArtwork: () -> Unit,
) {
    var drag by remember { mutableFloatStateOf(0f) }
    val offset by animateFloatAsState(drag, spring(stiffness = 600f), label = "album-drag")
    val coverScale by animateFloatAsState(
        if (state.playWhenReady) 1f else .89f,
        spring(stiffness = 180f),
        label = "cover-scale",
    )
    Box(Modifier.fillMaxSize().pointerInput(
        artwork.trackId, state.canSkipBack, state.canSkipForward, gestureEnabled,
    ) {
        if (!gestureEnabled) return@pointerInput
        val threshold = minOf(size.width * .16f, 58.dp.toPx())
        try {
            detectHorizontalDragGestures(
                onDragStart = { drag = 0f },
                onDragCancel = { drag = 0f },
                onDragEnd = {
                    when {
                        drag < -threshold && state.canSkipForward -> controller.next()
                        drag > threshold && state.canSkipBack -> controller.previous()
                    }
                    drag = 0f
                },
            ) { change, amount ->
                change.consume()
                drag = (drag + amount).coerceIn(-size.width.toFloat(), size.width.toFloat())
            }
        } finally { drag = 0f }
    }, contentAlignment = Alignment.Center) {
        AnimatedContent(CoverTransition(artwork, state.trackChangeDirection),
            modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
            contentKey = { it.artwork.trackId },
            transitionSpec = {
                val direction = if (targetState.direction == TrackChangeDirection.PREVIOUS) -1 else 1
                (slideInHorizontally(tween(360)) { it * direction } + fadeIn(tween(240)))
                    .togetherWith(slideOutHorizontally(tween(330)) { -it * direction } + fadeOut(tween(240)))
                    .using(SizeTransform(clip = false))
            }, label = "album-swipe") { target ->
            PlayerArtwork(target.artwork, Modifier.fillMaxSize().graphicsLayer {
                scaleX = coverScale + (1f - coverScale) * progress
                scaleY = scaleX
                translationX = offset * .62f
                rotationZ = offset / size.width.coerceAtLeast(1f) * 4
                alpha = 1f - (offset.absoluteValue / size.width.coerceAtLeast(1f)).coerceAtMost(.4f)
            }, artworkLabel, onArtwork)
        }
    }
}

@Composable
private fun PlayerBackground(url: String) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(
        listOf(Color(0xff405052), Color(0xff213e3b), Color(0xff573e2d), Color(0xff20363b))))) {
        if (url.isNotBlank()) {
            // Downsample first so even pre-Android 12 devices get diffuse album colours.
            val model = remember(url, context) {
                ImageRequest.Builder(context).data(url).size(10, 10).build()
            }
            val saturation = remember { ColorMatrix().apply { setToSaturation(1.22f) } }
            AsyncImage(model, null, contentScale = ContentScale.Crop,
                colorFilter = ColorFilter.colorMatrix(saturation), modifier = Modifier.fillMaxSize()
                .graphicsLayer { scaleX = 1.3f; scaleY = 1.3f; alpha = .73f }.blur(68.dp))
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color(0x800e141b), Color(0x660d181d), Color(0x8c0b1019),
        ))))
    }
}

private data class AlbumArtwork(val trackId: Long, val url: String, val painter: AsyncImagePainter)
private data class CoverTransition(val artwork: AlbumArtwork, val direction: TrackChangeDirection)

@Composable
private fun rememberPlayerArtwork(track: Track, pixels: Int): AlbumArtwork {
    val context = LocalContext.current
    val request = remember(context, track.coverUrl, pixels) {
        ImageRequest.Builder(context).data(track.coverUrl.takeIf { it.isNotBlank() })
            .size(pixels, pixels).scale(Scale.FIT).build()
    }
    val painter = key(request) { rememberAsyncImagePainter(request, contentScale = ContentScale.Fit) }
    return remember(track.id, track.coverUrl, painter) { AlbumArtwork(track.id, track.coverUrl, painter) }
}

@Composable
private fun rememberArtworkAccentColor(artwork: AlbumArtwork): Color {
    val fallback = MaterialTheme.colorScheme.primary
    var color by remember(artwork.trackId) { mutableStateOf(fallback) }
    val drawable = (artwork.painter.state as? AsyncImagePainter.State.Success)?.result?.drawable
    LaunchedEffect(artwork.trackId, drawable) {
        if (drawable != null) {
            runCatching {
                val sample = drawable.toBitmap(width = 36, height = 36)
                val pixels = IntArray(sample.width * sample.height)
                sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
                BackgroundThemeColor.fromPixels(pixels)?.toInt()?.let { Color(it) }
            }.getOrNull()?.let { color = it }
        }
    }
    return color
}

@Composable
private fun PlayerArtwork(artwork: AlbumArtwork, modifier: Modifier, label: String, onClick: () -> Unit) {
    val painter = artwork.painter
    val drawable = (painter.state as? AsyncImagePainter.State.Success)?.result?.drawable
    val aspect = if (drawable != null && drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
        drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight
    } else 1f
    Box(modifier, contentAlignment = Alignment.Center) {
        // Keep corners proportional to the fitted image throughout the transition.
        val shape = RoundedCornerShape(percent = 5)
        Box(Modifier.aspectRatio(aspect).clip(shape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .background(Brush.linearGradient(listOf(Color(0xff596273), Color(0xff283a48))))
            .border(.8.dp, Color.White.copy(.15f), shape), contentAlignment = Alignment.Center) {
            if (drawable != null) {
                Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else if (artwork.url.isBlank() || painter.state is AsyncImagePainter.State.Error) {
                Icon(Icons.Rounded.MusicNote, null, tint = Color.White.copy(.32f), modifier = Modifier.fillMaxSize(.35f))
            }
        }
    }
}

private fun Context.playerActivity(): Activity? {
    var context: Context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        val base = context.baseContext
        if (base === context) return null
        context = base
    }
    return context as? Activity
}
