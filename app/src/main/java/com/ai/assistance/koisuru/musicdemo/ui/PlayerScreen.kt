package com.ai.assistance.koisuru.musicdemo.ui

import android.net.Uri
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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.core.view.WindowCompat
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.ai.assistance.koisuru.musicdemo.*
import kotlin.math.absoluteValue
import kotlin.math.abs

private enum class PlayerPane { COVER, LYRICS, QUEUE }

@Composable
fun PlayerScreen(
    state: MusicState,
    controller: MusicController,
    lyricsVisible: Boolean,
    onLyricsVisibleChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    onLogin: () -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onTrackDetails: (Track) -> Unit,
    onArtistDetails: (MusicArtist) -> Unit,
    customBackgroundUri: String? = null,
    manageStatusBarIcons: Boolean = true,
) {
    val track = state.current ?: return
    val view = LocalView.current
    DisposableEffect(view, manageStatusBarIcons) {
        val bars = view.context.playerActivity()?.window?.let { WindowCompat.getInsetsController(it, view) }
        val status = bars?.isAppearanceLightStatusBars
        val navigation = bars?.isAppearanceLightNavigationBars
        if (manageStatusBarIcons) bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            if (manageStatusBarIcons && status != null) bars.isAppearanceLightStatusBars = status
            if (navigation != null) bars.isAppearanceLightNavigationBars = navigation
        }
    }

    var queueVisible by remember { mutableStateOf(false) }
    var queueVisit by remember { mutableIntStateOf(0) }
    val pane = when {
        queueVisible -> PlayerPane.QUEUE
        lyricsVisible -> PlayerPane.LYRICS
        else -> PlayerPane.COVER
    }
    // Keep both scroll positions outside AnimatedContent. A new play order starts on the current song.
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
        if (queueVisible) queueVisible = false else onClose()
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
        Crossfade(customBackgroundUri to track.coverUrl, Modifier.fillMaxSize(), tween(580), label = "album-light") { (custom, url) ->
            PlayerBackground(url, custom)
        }
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().clipToBounds()) {
            val wide = maxWidth > maxHeight * 1.2f && maxWidth > 520.dp
            val compact = maxHeight < 620.dp
            val inset = (maxWidth * 0.079f).coerceIn(20.dp, if (wide) 32.dp else 48.dp)
            val bottom = if (wide) 0.dp else (maxHeight * .30f).coerceIn(if (compact) 144.dp else 182.dp, 290.dp)
            val overlayHeight = if (wide) (maxHeight * .48f).coerceIn(132.dp, 200.dp) else bottom
            val lyricsMode = (if (wide) !queueVisible else pane == PlayerPane.LYRICS) && state.lyrics.isNotEmpty()
            var controlsVisible by remember { mutableStateOf(true) }
            var lyricsScrolling by remember { mutableStateOf(false) }
            LaunchedEffect(lyricsMode, lyricsScrolling, track.id) {
                if (!lyricsMode) {
                    controlsVisible = true
                    return@LaunchedEffect
                }
                controlsVisible = true
                if (!lyricsScrolling) {
                    delay(2000)
                    controlsVisible = false
                }
            }
            val onLyricsScrolling: (Boolean) -> Unit = { lyricsScrolling = it }
            val controlsTargetHeight = if (wide) overlayHeight else bottom
            val animatedControlsHeight by animateDpAsState(
                targetValue = if (controlsVisible) controlsTargetHeight else 0.dp,
                animationSpec = tween(
                    durationMillis = 360,
                    delayMillis = if (controlsVisible) 0 else 260,
                ),
                label = "controls-height",
            )
            val animatedControlsAlpha by animateFloatAsState(
                targetValue = if (controlsVisible) 1f else 0f,
                animationSpec = tween(
                    durationMillis = if (controlsVisible) 220 else 260,
                    delayMillis = if (controlsVisible) 180 else 0,
                ),
                label = "controls-alpha",
            )
            val dockHeight = if (lyricsMode) animatedControlsHeight else controlsTargetHeight
            val dockAlpha = if (lyricsMode) animatedControlsAlpha else 1f
            val header: @Composable (Boolean) -> Unit = { headerCompact ->
                SongHeader(
                    track, state, headerCompact, lyricsVisible, onArtwork = {
                        if (queueVisible) queueVisible = false
                        else if (!lyricsVisible) onLyricsVisibleChange(true)
                    },
                    onTrackDetails = { onTrackDetails(track) },
                    onArtistDetails = { artist -> onArtistDetails(artist) },
                    onLike = { withAccount { controller.toggleLike(track) } },
                    onAdd = { withAccount { onAddToPlaylist(track) } },
                )
            }
            val controls: @Composable (Modifier) -> Unit = { modifier ->
                PlayerControls(state, controller, lyricsVisible, queueVisible, ::toggleLyrics,
                    ::toggleQueue, { qualityOpen = true }, modifier)
            }
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(if (compact || wide) 24.dp else 34.dp)
                    .clickable(role = Role.Button, onClickLabel = "收起播放器", onClick = onClose)
                    , contentAlignment = Alignment.Center) {
                    Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(Color.White.copy(.27f)))
                }
                if (wide) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = inset)) { header(true) }
                    Spacer(Modifier.height(6.dp))
                    if (queueVisible) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            key(queueVisit) {
                                PlayerQueue(
                                    state, controller, queueList, historyList,
                                    Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = inset),
                                )
                            }
                        }
                        ControlsDock(
                            height = overlayHeight,
                            contentHeight = overlayHeight,
                            alpha = 1f,
                            maxWidth = 960.dp,
                            horizontalInset = inset,
                        ) { modifier -> controls(modifier) }
                    } else {
                        // Landscape: cover on the left, lyrics on the right. Controls occupy their
                        // own dock below, so lyrics never show underneath the buttons while visible.
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                Row(Modifier.fillMaxSize().padding(horizontal = inset),
                                    horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                    SwipableCover(
                                        track, state, controller,
                                        gestureEnabled = true,
                                        artworkInset = 8.dp,
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                    )
                                    Box(Modifier.weight(1f).fillMaxHeight()) {
                                        key(track.id) {
                                            LyricViewport(
                                                state,
                                                Modifier.fillMaxSize().padding(horizontal = 6.dp),
                                                onSeek = { controller.seek(it - state.trialStartMs) },
                                                onScrollingChanged = onLyricsScrolling,
                                            )
                                        }
                                    }
                                }
                            }
                            ControlsDock(
                                height = dockHeight,
                                contentHeight = overlayHeight,
                                alpha = dockAlpha,
                                maxWidth = 960.dp,
                                horizontalInset = inset,
                            ) { modifier -> controls(modifier) }
                        }
                    }
                } else {
                    Box(Modifier.fillMaxWidth().widthIn(max = 620.dp).padding(horizontal = inset)) { header(compact) }
                    Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
                    when (pane) {
                        PlayerPane.QUEUE -> {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                key(queueVisit) {
                                    PlayerQueue(
                                        state, controller, queueList, historyList,
                                        Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = inset),
                                    )
                                }
                            }
                            ControlsDock(
                                height = bottom,
                                contentHeight = bottom,
                                alpha = 1f,
                                maxWidth = 620.dp,
                                horizontalInset = inset,
                            ) { modifier -> controls(modifier) }
                        }
                        PlayerPane.COVER -> {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                SwipableCover(
                                    track, state, controller,
                                    gestureEnabled = pane == PlayerPane.COVER,
                                    artworkInset = inset,
                                )
                            }
                            ControlsDock(
                                height = bottom,
                                contentHeight = bottom,
                                alpha = 1f,
                                maxWidth = 620.dp,
                                horizontalInset = inset,
                            ) { modifier -> controls(modifier) }
                        }
                        PlayerPane.LYRICS -> {
                            Column(Modifier.weight(1f).fillMaxWidth()) {
                                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    key(track.id) {
                                        LyricViewport(
                                            state,
                                            Modifier.widthIn(max = 620.dp).fillMaxSize().padding(horizontal = inset),
                                            onSeek = { controller.seek(it - state.trialStartMs) },
                                            onScrollingChanged = onLyricsScrolling,
                                        )
                                    }
                                }
                                ControlsDock(
                                    height = dockHeight,
                                    contentHeight = bottom,
                                    alpha = dockAlpha,
                                    maxWidth = 620.dp,
                                    horizontalInset = inset,
                                ) { modifier -> controls(modifier) }
                            }
                        }
                    }
                }
            }
            state.error?.let { error ->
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

@Composable
private fun ControlsDock(
    height: androidx.compose.ui.unit.Dp,
    contentHeight: androidx.compose.ui.unit.Dp,
    alpha: Float,
    maxWidth: androidx.compose.ui.unit.Dp,
    horizontalInset: androidx.compose.ui.unit.Dp,
    content: @Composable (Modifier) -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().height(height).clipToBounds(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier.fillMaxWidth().height(contentHeight).graphicsLayer { this.alpha = alpha },
            contentAlignment = Alignment.Center,
        ) {
            content(Modifier.widthIn(max = maxWidth).fillMaxSize().padding(horizontal = horizontalInset))
        }
    }
}

@Composable
private fun SongHeader(
    track: Track, state: MusicState, compact: Boolean, lyricsVisible: Boolean, onArtwork: () -> Unit,
    onTrackDetails: () -> Unit, onArtistDetails: (MusicArtist) -> Unit,
    onLike: () -> Unit, onAdd: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Crossfade(track, Modifier.weight(1f), tween(270), label = "song-info") { song ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                PlayerArtwork(song, Modifier.size(if (compact) 44.dp else 56.dp)
                    .clip(RoundedCornerShape(7.dp)).clickable(
                        onClickLabel = if (lyricsVisible) "专辑封面，使用左下角按钮返回" else "查看歌词",
                        onClick = onArtwork,
                    ), 7)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(song.title, color = Color.White, fontSize = if (compact) 16.sp else 18.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClick = onTrackDetails))
                    val artist = artistForTrack(song, state.platform)
                    Text(song.artists, color = Color.White.copy(.58f), fontSize = if (compact) 14.sp else 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = if (artist != null) Modifier.clickable { onArtistDetails(artist) } else Modifier)
                }
            }
        }
        val liked = state.likedIds?.contains(track.id) == true
        val busy = state.savingTrackId == track.id
        HeaderAction(onLike, state.savingTrackId == null, busy && state.savingPlaylistId == null) {
            AnimatedContent(liked, transitionSpec = {
                (fadeIn() + scaleIn(spring(dampingRatio = .5f), initialScale = .52f))
                    .togetherWith(fadeOut(tween(110)) + scaleOut(tween(140)))
            }, label = "like") { favorite ->
                Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if (favorite) "取消喜欢" else "喜欢这首歌", Modifier.size(20.dp),
                    tint = if (favorite) Color(0xffff788a) else Color.White)
            }
        }
        HeaderAction(onAdd, state.savingTrackId == null, busy && state.savingPlaylistId != null) {
            Icon(Icons.Rounded.Add, "收藏到歌单", Modifier.size(23.dp), tint = Color.White)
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
    track: Track,
    state: MusicState,
    controller: MusicController,
    gestureEnabled: Boolean,
    artworkInset: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    var drag by remember { mutableFloatStateOf(0f) }
    var direction by remember { mutableIntStateOf(1) }
    val offset by animateFloatAsState(drag, spring(stiffness = 600f), label = "album-drag")
    val coverScale by animateFloatAsState(
        if (state.playWhenReady) 1f else .89f,
        spring(stiffness = 180f),
        label = "cover-scale",
    )
    Box(modifier.fillMaxSize().pointerInput(
        track.id, state.canSkipBack, state.canSkipForward, gestureEnabled,
    ) {
        if (!gestureEnabled) return@pointerInput
        val threshold = minOf(size.width * .16f, 58.dp.toPx())
        try {
            detectHorizontalDragGestures(
                onDragStart = { drag = 0f },
                onDragCancel = { drag = 0f },
                onDragEnd = {
                    when {
                        drag < -threshold && state.canSkipForward -> { direction = 1; controller.next() }
                        drag > threshold && state.canSkipBack -> { direction = -1; controller.previous() }
                    }
                    drag = 0f
                },
            ) { change, amount ->
                change.consume()
                drag = (drag + amount).coerceIn(-size.width.toFloat(), size.width.toFloat())
            }
        } finally { drag = 0f }
    }, contentAlignment = Alignment.Center) {
        AnimatedContent(track, modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
            transitionSpec = {
                (slideInHorizontally(tween(360)) { it * direction } + fadeIn(tween(240)))
                    .togetherWith(slideOutHorizontally(tween(330)) { -it * direction } + fadeOut(tween(240)))
                    .using(SizeTransform(clip = false))
            }, label = "album-swipe") { song ->
            PlayerArtwork(song, Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = artworkInset)
                .fillMaxHeight(.91f).graphicsLayer {
                scaleX = coverScale
                scaleY = coverScale
                translationX = offset * .62f
                rotationZ = offset / size.width.coerceAtLeast(1f) * 4
                alpha = 1f - (offset.absoluteValue / size.width.coerceAtLeast(1f)).coerceAtMost(.4f)
            }, corner = 20)
        }
    }
}

@Composable
private fun PlayerBackground(url: String, customUri: String?) {
    val context = LocalContext.current
    val backgroundSource = customUri?.takeIf(String::isNotBlank) ?: url
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(
        listOf(Color(0xff405052), Color(0xff213e3b), Color(0xff573e2d), Color(0xff20363b))))) {
        if (backgroundSource.isNotBlank()) {
            // Downsample first so even pre-Android 12 devices get diffuse album colours.
            val model = remember(backgroundSource, context) {
                ImageRequest.Builder(context).data(
                    if (backgroundSource.startsWith("content://")) Uri.parse(backgroundSource) else backgroundSource,
                ).size(10, 10).precision(Precision.EXACT).build()
            }
            AsyncImage(model, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
                .graphicsLayer { scaleX = 1.3f; scaleY = 1.3f; alpha = .73f }.blur(68.dp))
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color(0x800e141b), Color(0x660d181d), Color(0x8c0b1019),
        ))))
    }
}

@Composable
private fun PlayerArtwork(track: Track, modifier: Modifier, corner: Int) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val context = LocalContext.current
        val width = constraints.maxWidth.coerceAtLeast(1)
        val height = constraints.maxHeight.coerceAtLeast(1)
        val request = remember(context, track.coverUrl, width, height) {
            ImageRequest.Builder(context).data(track.coverUrl.takeIf { it.isNotBlank() })
                .size(width, height).scale(Scale.FIT).build()
        }
        val painter = rememberAsyncImagePainter(request, contentScale = ContentScale.Fit)
        val drawable = (painter.state as? AsyncImagePainter.State.Success)?.result?.drawable
        // Size the rounded artwork frame to the fitted image, including portrait and landscape covers.
        val aspect = if (drawable != null && drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
            drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight
        } else 1f
        val shape = RoundedCornerShape(corner.dp)
        Box(Modifier.aspectRatio(aspect).clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xff596273), Color(0xff283a48))))
            .border(.8.dp, Color.White.copy(.15f), shape), contentAlignment = Alignment.Center) {
            if (drawable != null) {
                Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else if (track.coverUrl.isBlank() || painter.state is AsyncImagePainter.State.Error) {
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
