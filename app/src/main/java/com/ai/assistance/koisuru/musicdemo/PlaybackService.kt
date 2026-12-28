package com.ai.assistance.koisuru.musicdemo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private data class NotificationLyric(val original: String, val translation: String? = null)

/** Foreground media playback with Android lock-screen and headset controls. */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: MusicController
    private lateinit var session: MediaSession
    private val settingsStore by lazy { MusicSettingsStore(applicationContext) }
    private data class Artwork(val url: String, val bitmap: Bitmap)
    private val artwork = MutableStateFlow<Artwork?>(null)
    private var playbackRequestId = -1L
    private var initializationFailed = false

    override fun onCreate() {
        super.onCreate()
        controller = MusicController.get(this)
        playbackRequestId = controller.playbackId
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "音乐播放", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "歌曲播放与媒体控制"; setShowBadge(false) },
            )
        }
        session = MediaSession(this, "KoisuruMusic").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = this@PlaybackService.controller.resume()
                override fun onPause() = this@PlaybackService.controller.pause()
                override fun onSkipToNext() = this@PlaybackService.controller.next()
                override fun onSkipToPrevious() = this@PlaybackService.controller.previous()
                override fun onSeekTo(pos: Long) = this@PlaybackService.controller.seek(pos)
                override fun onStop() = this@PlaybackService.controller.stop()
            })
            isActive = true
        }
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        if (!promoteToForeground(controller.state.value, type)) return
        scope.launch {
            controller.state.map { it.current?.coverUrl }.distinctUntilChanged().collectLatest { url ->
                artwork.value = null
                if (url.isNullOrBlank()) return@collectLatest
                // A bounded software bitmap can be shared with System UI, even with the activity closed.
                val request = ImageRequest.Builder(applicationContext)
                    .data(url).size(384).scale(Scale.FIT).precision(Precision.EXACT)
                    .allowHardware(false).build()
                val result = imageLoader.execute(request) as? SuccessResult ?: return@collectLatest
                val bitmap = (result.drawable as? BitmapDrawable)?.bitmap ?: return@collectLatest
                artwork.value = Artwork(url, bitmap)
            }
        }
        scope.launch {
            var lastTrack: Track? = null
            var lastDuration = -1L
            var lastCover: Bitmap? = null
            var lastLyric: NotificationLyric? = null
            var lastLyricPosition: NotificationLyricPosition? = null
            var lastLyricMode: NotificationLyricMode? = null
            var lastTranslationOrder: NotificationLyricTranslationOrder? = null
            var lastControls: List<Any?>? = null
            var previousPosition = 0L
            controller.state.combine(artwork) { state, image ->
                state to image?.takeIf { it.url == state.current?.coverUrl }?.bitmap
            }.collect { (state, cover) ->
                if (state.current == null && !state.buffering) {
                    ServiceCompat.stopForeground(this@PlaybackService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collect
                }
                val lyric = state.currentLyric()
                val settings = settingsStore.load()
                val lyricPosition = settings.notificationLyricPosition
                val lyricMode = settings.notificationLyricMode
                val translationOrder = settings.notificationLyricTranslationOrder
                val trackChanged = lastTrack != state.current || lastDuration != state.durationMs
                val metadataChanged = trackChanged || lastCover !== cover || lastLyric != lyric ||
                    lastLyricPosition != lyricPosition || lastLyricMode != lyricMode ||
                    lastTranslationOrder != translationOrder
                if (metadataChanged) {
                    lastTrack = state.current
                    lastDuration = state.durationMs
                    lastCover = cover
                    lastLyric = lyric
                    lastLyricPosition = lyricPosition
                    lastLyricMode = lyricMode
                    lastTranslationOrder = translationOrder
                    session.setMetadata(metadata(state, cover, lyric, lyricPosition, lyricMode, translationOrder))
                }
                val key = listOf(state.current?.id, state.playing, state.playWhenReady, state.buffering,
                    state.canSkipBack, state.canSkipForward)
                val controlsChanged = key != lastControls
                lastControls = key
                val delta = state.positionMs - previousPosition
                previousPosition = state.positionMs
                // Session advances its own clock. Artwork and line changes only refresh the card.
                if (trackChanged || controlsChanged || delta !in 0..200L || (!state.playing && delta != 0L)) {
                    updatePlaybackState(state)
                }
                if (controlsChanged || metadataChanged) {
                    if (controlsChanged && (state.playing || state.playWhenReady || state.buffering)) {
                        if (!promoteToForeground(state, type)) return@collect
                    } else {
                        try {
                            getSystemService(NotificationManager::class.java).notify(
                                NOTIFICATION_ID,
                                notification(state, cover, lyric, lyricPosition, lyricMode, translationOrder),
                            )
                        } catch (error: Exception) {
                            initializationFailed = true
                            controller.serviceFailed(controller.playbackId)
                            stopSelf()
                            return@collect
                        }
                        if (controlsChanged) {
                            ServiceCompat.stopForeground(this@PlaybackService, ServiceCompat.STOP_FOREGROUND_DETACH)
                        }
                    }
                }
            }
        }
    }

    private fun updatePlaybackState(state: MusicState) {
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP
        if (state.canSkipBack) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (state.canSkipForward) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        session.setPlaybackState(PlaybackState.Builder().setActions(actions).setState(when {
            state.buffering -> PlaybackState.STATE_BUFFERING
            state.playing -> PlaybackState.STATE_PLAYING
            state.playWhenReady -> PlaybackState.STATE_BUFFERING
            state.current == null -> PlaybackState.STATE_STOPPED
            else -> PlaybackState.STATE_PAUSED
        }, state.positionMs, if (state.playing) 1f else 0f).build())
    }

    private fun MusicState.currentLyric(): NotificationLyric? {
        if (lyrics.isEmpty()) return null
        val time = positionMs + trialStartMs
        val index = lyrics.binarySearchBy(time) { it.startMs }
        val currentIndex = if (index >= 0) index else -index - 2
        val current = lyrics.getOrNull(currentIndex) ?: return null
        val next = lyrics.getOrNull(currentIndex + 1)
        fun lineOf(line: LyricLine?): NotificationLyric? {
            val original = line?.text?.take(180)?.replace('\n', ' ')?.trim().orEmpty()
            if (original.isEmpty()) return null
            val translation = line?.translation?.take(180)?.replace('\n', ' ')?.trim()
                ?.takeIf { it.isNotEmpty() }
            return NotificationLyric(original, translation)
        }
        // LRC provides start times only. Estimate an end for unusually long intervals and
        // for the final line so the title can return after the singing ends.
        val estimatedLrcEnd = current.words.isEmpty() && (
            next != null && next.startMs - current.startMs > LRC_LONG_INTERVAL_THRESHOLD_MS ||
                next == null && current.endMs == Long.MAX_VALUE
            )
        val lineEnd = if (estimatedLrcEnd) {
            current.startMs + LRC_ESTIMATED_LINE_DURATION_MS
        } else {
            current.endMs
        }
        val gap = next?.let { it.startMs - lineEnd } ?: 0L
        if (next != null && gap > LRC_LONG_INTERVAL_THRESHOLD_MS && time >= lineEnd) {
            return NotificationLyric(INTERLUDE_NOTE)
        }
        if (next != null && gap in 1..LRC_LONG_INTERVAL_THRESHOLD_MS) {
            val transitionTime = next.startMs - gap / 2
            val line = if (time >= transitionTime) next else current
            return lineOf(line) ?: NotificationLyric(INTERLUDE_NOTE)
        }
        if (time >= lineEnd) return null
        return lineOf(current) ?: if (next != null) NotificationLyric(INTERLUDE_NOTE) else null
    }

    private fun metadata(
        state: MusicState,
        cover: Bitmap?,
        lyric: NotificationLyric?,
        position: NotificationLyricPosition,
        mode: NotificationLyricMode,
        translationOrder: NotificationLyricTranslationOrder,
    ): MediaMetadata {
        val track = state.current
        val title = track?.title ?: "音乐播放"
        val artist = track?.artists.orEmpty()
        val (displayTitle, displaySubtitle) = notificationLines(
            title, artist, lyric?.original, lyric?.translation, position, mode, translationOrder,
        )
        return MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, displayTitle)
            .putString(
                MediaMetadata.METADATA_KEY_ARTIST,
                displaySubtitle,
            )
            .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, track?.album.orEmpty())
            .putLong(MediaMetadata.METADATA_KEY_DURATION, state.durationMs)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, displayTitle)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, displaySubtitle)
            .apply {
                if (lyric != null && mode != NotificationLyricMode.MAIN_ONLY) {
                    putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, lyric.original)
                }
                if (track != null) putString(MediaMetadata.METADATA_KEY_MEDIA_ID, track.id.toString())
                if (cover != null) putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover)
            }.build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (initializationFailed) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.hasExtra(EXTRA_PLAYBACK_REQUEST_ID) == true) {
            val request = intent.getLongExtra(EXTRA_PLAYBACK_REQUEST_ID, -1L)
            if (request != controller.playbackId) return START_NOT_STICKY
            playbackRequestId = request
            // Each startForegroundService call needs a foreground transition, including resume.
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            if (!promoteToForeground(controller.state.value, type)) return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_TOGGLE -> controller.toggle()
            ACTION_NEXT -> controller.next()
            ACTION_PREVIOUS -> controller.previous()
            ACTION_STOP -> controller.stop()
        }
        return START_NOT_STICKY
    }

    private fun promoteToForeground(state: MusicState, type: Int): Boolean = try {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(state), type)
        true
    } catch (error: Exception) {
        initializationFailed = true
        controller.serviceFailed(controller.playbackId)
        stopSelf()
        false
    }

    @Suppress("DEPRECATION")
    private fun notification(
        state: MusicState,
        cover: Bitmap? = artwork.value?.takeIf { it.url == state.current?.coverUrl }?.bitmap,
        lyric: NotificationLyric? = state.currentLyric(),
        position: NotificationLyricPosition = settingsStore.load().notificationLyricPosition,
        mode: NotificationLyricMode = settingsStore.load().notificationLyricMode,
        translationOrder: NotificationLyricTranslationOrder = settingsStore.load().notificationLyricTranslationOrder,
    ): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(this, MainActivity::class.java)
        val contentIntent = PendingIntent.getActivity(this, 30, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else Notification.Builder(this)
        val playing = state.playing || state.playWhenReady || state.buffering
        val publicNotification = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else Notification.Builder(this))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Koisuru 音乐")
            .setContentText(when {
                state.buffering -> "正在准备播放"
                state.playing -> "正在播放"
                state.playWhenReady -> "等待恢复播放"
                else -> "已暂停"
            })
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setShowWhen(false)
            .build()
        val compact = mutableListOf<Int>()
        val title = state.current?.title ?: "正在准备音乐"
        val artist = state.current?.artists.orEmpty()
        val (contentTitle, contentText) = notificationLines(
            title, artist, lyric?.original, lyric?.translation, position, mode, translationOrder,
        )
        return builder.setSmallIcon(android.R.drawable.ic_media_play)
            .apply { if (cover != null) setLargeIcon(cover) }
            .setContentTitle(contentTitle)
            .setContentText(contentText.ifBlank {
                when {
                    state.buffering -> "正在准备播放"
                    state.playWhenReady && !state.playing -> "等待恢复播放"
                    else -> ""
                }
            })
            .setContentIntent(contentIntent)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)
            .setDeleteIntent(actionIntent(ACTION_STOP, 34))
            .apply {
                if (state.canSkipBack) {
                    compact += compact.size
                    addAction(android.R.drawable.ic_media_previous, "上一首", actionIntent(ACTION_PREVIOUS, 31))
                }
                compact += compact.size
            }
            .addAction(when {
                state.buffering -> android.R.drawable.ic_menu_close_clear_cancel
                state.playWhenReady -> android.R.drawable.ic_media_pause
                else -> android.R.drawable.ic_media_play
            }, when {
                state.buffering -> "取消"
                state.playWhenReady -> "暂停"
                else -> "播放"
            }, actionIntent(if (state.buffering) ACTION_STOP else ACTION_TOGGLE, 32))
            .apply {
                if (state.canSkipForward) {
                    compact += compact.size
                    addAction(android.R.drawable.ic_media_next, "下一首", actionIntent(ACTION_NEXT, 33))
                }
            }
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", actionIntent(ACTION_STOP, 34))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(*compact.toIntArray()))
            .build()
    }

    private fun actionIntent(action: String, request: Int): PendingIntent = PendingIntent.getService(this, request,
        Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Removing the UI task does not mean the user stopped this media session.
        // Keep paused track and queue state so the home mini-player can resume them.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        if (::session.isInitialized) {
            session.isActive = false
            session.release()
        }
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        if (::controller.isInitialized) controller.serviceDestroyed(playbackRequestId)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        internal const val EXTRA_PLAYBACK_REQUEST_ID = "playback_request_id"
        private const val CHANNEL = "music_playback"
        private const val NOTIFICATION_ID = 7304
        private const val ACTION_TOGGLE = "com.ai.assistance.koisuru.musicdemo.TOGGLE"
        private const val ACTION_NEXT = "com.ai.assistance.koisuru.musicdemo.NEXT"
        private const val ACTION_PREVIOUS = "com.ai.assistance.koisuru.musicdemo.PREVIOUS"
        private const val ACTION_STOP = "com.ai.assistance.koisuru.musicdemo.STOP"
        private const val LRC_LONG_INTERVAL_THRESHOLD_MS = 10_000L
        private const val LRC_ESTIMATED_LINE_DURATION_MS = 6_000L
    }
}
