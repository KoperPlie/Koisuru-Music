package com.ai.assistance.koisuru.musicdemo

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.ai.assistance.koisuru.musicdemo.data.ListeningStore
import com.ai.assistance.koisuru.musicdemo.data.MusicCacheStore
import com.ai.assistance.koisuru.musicdemo.data.NeteaseRepository
import com.ai.assistance.koisuru.musicdemo.data.MusicRepository
import com.ai.assistance.koisuru.musicdemo.data.QqRepository
import com.ai.assistance.koisuru.musicdemo.data.QishuiRepository
import com.ai.assistance.koisuru.musicdemo.data.KugouRepository
import com.ai.assistance.koisuru.musicdemo.data.PersonaLocalPlaylist
import com.ai.assistance.koisuru.musicdemo.data.PersonaPlaylistStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MusicController private constructor(context: Context) {
    private val app = context.applicationContext
    private val uiSettings = MusicSettingsStore(app)
    private val neteaseRepository = NeteaseRepository(app)
    internal val qqRepository = QqRepository(app)
    internal val qishuiRepository = QishuiRepository(app)
    internal val kugouRepository = KugouRepository(app)
    private val playbackPreferences = MusicPlaybackPreferencesStore(app)
    private var activePlatform = playbackPreferences.loadPlatform()
    private val playbackSnapshotStore = MusicPlaybackSnapshotStore(app)
    private val restoredPlayback = playbackSnapshotStore.load(activePlatform)
    private var repository: MusicRepository = when (activePlatform) {
        MusicPlatform.NETEASE -> neteaseRepository
        MusicPlatform.QQ -> qqRepository
        MusicPlatform.QISHUI -> qishuiRepository
        MusicPlatform.KUGOU -> kugouRepository
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(
        MusicState(
            platform = activePlatform,
            quality = restoredPlayback?.quality ?: playbackPreferences.loadQuality(),
            current = restoredPlayback?.queue?.getOrNull(restoredPlayback.queueIndex),
            queue = restoredPlayback?.queue.orEmpty(),
            queueIndex = restoredPlayback?.queueIndex ?: -1,
            playMode = restoredPlayback?.playMode ?: PlayMode.SEQUENTIAL,
            positionMs = restoredPlayback?.positionMs ?: 0L,
            durationMs = restoredPlayback?.queue?.getOrNull(restoredPlayback.queueIndex)?.durationMs ?: 0L,
        ),
    )
    val state: StateFlow<MusicState> = mutable.asStateFlow()
    private val mutableAudioSpectrum = MutableStateFlow(List(10) { .12f })
    val audioSpectrum: StateFlow<List<Float>> = mutableAudioSpectrum.asStateFlow()
    private var opened = false
    private var session = 0L
    private var playback = 0L
    private var homeJob: Job? = null
    private var accountJob: Job? = null
    private var libraryJob: Job? = null
    private var likesJob: Job? = null
    private var saveJob: Job? = null
    private var dailyJob: Job? = null
    private var searchJob: Job? = null
    private var playlistJob: Job? = null
    private var playJob: Job? = null
    private var lyricJob: Job? = null
    private var ticker: Job? = null
    private var player: ExoPlayer? = null
    private var desiredPlay = false
    private var lastSnapshotAt = 0L
    private var lastSnapshotTrackId = Long.MIN_VALUE
    private var lastSnapshotPositionMs = -1L
    private var lastSnapshotWasPlaying: Boolean? = null
    private var sourceQueue: List<Track> = emptyList()
    private data class PlaybackPlan(val queue: List<Track>, val index: Int) {
        val track get() = queue[index]
    }
    private data class PreparedNext(
        val plan: PlaybackPlan,
        val stream: Stream,
        val mediaId: String,
    )
    private var preloadJob: Job? = null
    private var preloadPlan: PlaybackPlan? = null
    private var preparedNext: PreparedNext? = null
    private var activeMediaId = ""
    private var nextMediaSequence = 0L
    private val listeningStore = ListeningStore(app)
    private val cacheStore = MusicCacheStore(app)
    private val listeningLock = Mutex()
    private val qualityOptionCache = mutableMapOf<Triple<MusicPlatform, Long, Long>, List<Quality>>()
    private var countedPlay = false
    internal val playbackId get() = playback
    val platform: MusicPlatform get() = activePlatform
    internal val listeningBridge = MusicListeningBridge(app, this)
    internal val personaPlaylists = PersonaPlaylistStore(app)

    init {
        sourceQueue = restoredPlayback?.queue.orEmpty()
        listeningBridge.start(scope)
    }

    fun setPlatform(platform: MusicPlatform) {
        playbackPreferences.savePlatform(platform)
        if (platform == activePlatform) {
            if (repository.hasSession) {
                refreshAccount()
                refreshHome()
            }
            if (state.value.current != null && player == null && playJob == null) resume()
            return
        }
        session++
        cancelAccountWork()
        stop()
        activePlatform = platform
        repository = when (platform) {
            MusicPlatform.NETEASE -> neteaseRepository
            MusicPlatform.QQ -> qqRepository
            MusicPlatform.QISHUI -> qishuiRepository
            MusicPlatform.KUGOU -> kugouRepository
        }
        playbackSnapshotStore.clear()
        update { MusicState(platform = platform, quality = it.quality) }
        opened = false
        open()
    }
    private fun update(block: (MusicState)->MusicState) {
        mutable.value = block(mutable.value)
        persistPlaybackSnapshot()
    }

    private fun persistPlaybackSnapshot(force: Boolean = false) {
        val snapshot = state.value
        val current = snapshot.current
        if (current == null) {
            playbackSnapshotStore.clear()
            lastSnapshotTrackId = Long.MIN_VALUE
            lastSnapshotPositionMs = -1L
            lastSnapshotWasPlaying = null
            return
        }

        val now = android.os.SystemClock.elapsedRealtime()
        val position = if (player?.currentMediaItem?.mediaId == activeMediaId) {
            player?.currentPosition?.coerceAtLeast(0L) ?: snapshot.positionMs
        } else snapshot.positionMs
        val playing = snapshot.playWhenReady || snapshot.playing || snapshot.buffering
        val trackChanged = current.id != lastSnapshotTrackId
        val playbackIntentChanged = lastSnapshotWasPlaying != playing
        val positionAdvanced = kotlin.math.abs(position - lastSnapshotPositionMs) >= 2_000L
        if (!force && !trackChanged && !playbackIntentChanged &&
            (!playing || !positionAdvanced || now - lastSnapshotAt < 1_500L)
        ) return

        playbackSnapshotStore.save(
            MusicPlaybackSnapshot(
                platform = snapshot.platform,
                queue = snapshot.queue,
                queueIndex = snapshot.queueIndex,
                positionMs = position,
                quality = snapshot.quality,
                playMode = snapshot.playMode,
            ),
        )
        lastSnapshotAt = now
        lastSnapshotTrackId = current.id
        lastSnapshotPositionMs = position
        lastSnapshotWasPlaying = playing
    }

    fun open() {
        if (opened) return
        opened = true
        val saved = restoredPlayback
        if (saved != null && state.value.current != null) {
            sourceQueue = saved.queue
            opened = true
            start(
                queue = saved.queue,
                index = saved.queueIndex,
                mode = saved.playMode,
                position = saved.positionMs,
                autoplay = false,
                samePlay = true,
            )
        }
        refreshHome()
        if (repository.hasSession) {
            // Show the last cached account/lists immediately, then always refresh
            // from the network and replace them when the server returns newer data.
            val generation = session
            val platform = activePlatform
            scope.launch {
                val cached = withContext(Dispatchers.IO) { cacheStore.loadSnapshot(platform) }
                if (generation != session) return@launch
                if (cached != null) applyCachedSnapshot(cached)
                syncAccount()
            }
        } else updateListening()
    }

    private fun applyCachedSnapshot(snapshot: MusicCacheStore.AccountSnapshot) {
        update { s ->
            s.copy(
                account = s.account ?: snapshot.account,
                playlists = if (s.playlists.isEmpty()) snapshot.playlists else s.playlists,
                likedIds = s.likedIds ?: snapshot.likedIds,
                dailyTracks = if (s.dailyTracks.isEmpty()) snapshot.dailyTracks else s.dailyTracks,
                dailyPlaylists = if (s.dailyPlaylists.isEmpty()) snapshot.dailyPlaylists else s.dailyPlaylists,
                recommended = if (s.recommended.isEmpty()) snapshot.recommended else s.recommended,
            )
        }
    }

    private fun persistStateCache(accountId: Long, platform: MusicPlatform = activePlatform) {
        if (accountId <= 0L) return
        val current = state.value
        val snapshot = MusicCacheStore.StateSnapshot(
            playlists = current.playlists,
            likedIds = current.likedIds,
            dailyTracks = current.dailyTracks,
            dailyPlaylists = current.dailyPlaylists,
            recommended = current.recommended,
        )
        scope.launch(Dispatchers.IO) { cacheStore.saveState(platform, accountId, snapshot) }
    }

    fun refreshHome() {
        homeJob?.cancel()
        val generation = session
        val platform = activePlatform
        homeJob = scope.launch {
            update { it.copy(homeLoading = true, homeError = null) }
            try {
                val items = repository.recommended()
                ensureActive()
                if (isActive && generation == session) {
                    update { it.copy(recommended = items, homeLoading = false) }
                    state.value.account?.id?.let { persistStateCache(it, platform) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isActive && generation == session) update { it.copy(homeLoading = false, homeError = e.message ?: "推荐加载失败") } }
        }
    }
    fun login(cookie: String) {
        session++
        cancelAccountWork()
        val guest = state.value.account == null
        if (!guest) {
            stop()
        }
        try {
            repository.saveCredential(cookie)
            // A login opened from the player must keep the song that prompted it.
            update { old ->
                if (guest) old.copy(accountLoading = true, searching = false, error = null)
                else MusicState(platform = activePlatform, recommended = old.recommended, accountLoading = true, quality = old.quality)
            }
            if (guest) {
                val s = state.value
                if (s.playlistLoading) selectPlaylist(s.selectedPlaylist)
                if (s.current != null && (s.buffering || s.trialDurationMs != null || s.lyricsLoading)) {
                    restartStream(s.positionMs + s.trialStartMs, s.playWhenReady)
                }
            }
            syncAccount()
            refreshHome()
        } catch (e: Exception) { update { it.copy(accountLoading = false, error = e.message ?: "登录状态保存失败") } }
    }
    fun logout() {
        session++
        cancelAccountWork()
        stop()
        var error: String? = null
        try { repository.clearSession() } catch (e: Exception) { error = e.message ?: "退出失败，请重试" }
        cacheStore.clearPlatform(activePlatform)
        update { MusicState(platform = activePlatform, recommended = it.recommended, quality = it.quality, error = error) }
        updateListening()
        refreshHome()
    }
    private fun cancelAccountWork() {
        qualityOptionCache.clear()
        accountJob?.cancel(); dailyJob?.cancel(); playlistJob?.cancel(); searchJob?.cancel(); homeJob?.cancel()
        libraryJob?.cancel(); likesJob?.cancel(); saveJob?.cancel()
    }
    fun refreshAccount() {
        if (state.value.account == null && !repository.hasSession) {
            update { it.copy(error = "请先登录${activePlatform.displayName}") }
            return
        }
        syncAccount()
    }
    private fun syncAccount() {
        accountJob?.cancel()
        libraryJob?.cancel()
        likesJob?.cancel()
        val generation = session
        val platform = activePlatform
        accountJob = scope.launch {
            update { it.copy(accountLoading = true, error = null) }
            try {
                val account = repository.account()
                ensureActive()
                if (generation != session) return@launch
                withContext(Dispatchers.IO) { cacheStore.saveAccount(platform, account) }
                if (account.id != state.value.account?.id) {
                    val cached = withContext(Dispatchers.IO) { cacheStore.loadState(platform, account.id) }
                    if (generation != session) return@launch
                    update {
                        it.copy(
                            account = account,
                            history = emptyList(),
                            selectedPlaylist = null,
                            playlistTracks = emptyList(),
                            playlistLoading = false,
                            playlists = cached?.playlists.orEmpty(),
                            likedIds = cached?.likedIds,
                            dailyTracks = cached?.dailyTracks.orEmpty(),
                            dailyPlaylists = cached?.dailyPlaylists.orEmpty(),
                            recommended = cached?.recommended.orEmpty(),
                        )
                    }
                    updateListening()
                } else update { it.copy(account = account) }
                loadDaily()
                if (platform == MusicPlatform.KUGOU) refreshHome()
                refreshLibrary(account)
                if (state.value.savingTrackId == null) {
                    if (state.value.likedIds == null) {
                        val cachedLiked = withContext(Dispatchers.IO) { cacheStore.loadState(platform, account.id)?.likedIds }
                        if (generation == session && cachedLiked != null) {
                            update { if (it.likedIds == null) it.copy(likedIds = cachedLiked) else it }
                        }
                    }
                    likesJob = scope.launch {
                        try {
                            val liked = repository.likedIds(account.id)
                            ensureActive()
                            if (generation == session && account.id == state.value.account?.id) {
                                update { it.copy(likedIds = liked) }
                                persistStateCache(account.id, platform)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* An empty heart explicitly requests a like. */ }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isActive && generation == session) update { it.copy(accountLoading = false, error = e.message ?: "账户歌单同步失败") } }
        }
    }
    private fun refreshLibrary(account: Account) {
        libraryJob?.cancel()
        val generation = session
        val platform = activePlatform
        libraryJob = scope.launch {
            try {
                if (state.value.playlists.isEmpty()) {
                    val cached = withContext(Dispatchers.IO) { cacheStore.loadState(platform, account.id)?.playlists }
                    if (generation == session && state.value.playlists.isEmpty() && !cached.isNullOrEmpty()) {
                        update { it.copy(playlists = cached) }
                    }
                }
                val playlists = repository.playlists(account.id)
                ensureActive()
                if (generation == session && account.id == state.value.account?.id) {
                    update { it.copy(playlists = playlists, accountLoading = false) }
                    persistStateCache(account.id, platform)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (isActive && generation == session) update {
                    it.copy(accountLoading = false, error = e.message ?: "账户歌单同步失败")
                }
            }
        }
    }

    fun toggleLike(track: Track) = saveToLibrary(track, null)

    fun addToPlaylist(track: Track, playlist: Playlist) = saveToLibrary(track, playlist)

    fun removeFromPlaylist(playlist: Playlist, track: Track) {
        val s = state.value
        if (s.selectedPlaylist?.id != playlist.id || !playlist.canAdd(s.account) || playlist.isFavorites ||
            s.savingTrackId != null || s.playlistTracks.none { it.id == track.id }) return
        val generation = session
        saveJob = scope.launch {
            update { it.copy(savingTrackId = track.id, savingPlaylistId = playlist.id) }
            try {
                repository.removeTrack(playlist.id, track.id)
                ensureActive()
                if (generation != session || s.account?.id != state.value.account?.id) return@launch
                update { old ->
                    if (old.selectedPlaylist?.id != playlist.id) old else {
                        val songs = old.playlistTracks.filterNot { it.id == track.id }
                        old.copy(playlistTracks = songs, selectedPlaylist = old.selectedPlaylist.copy(trackCount = songs.size))
                    }
                }
                s.account?.let { account ->
                    persistStateCache(account.id)
                    val platform = activePlatform
                    val songs = state.value.playlistTracks
                    scope.launch(Dispatchers.IO) {
                        cacheStore.savePlaylistTracks(platform, account.id, playlist.id, songs)
                    }
                }
                if (state.value.selectedPlaylist?.id == playlist.id && state.value.playlistLoading) selectPlaylist(playlist)
                Toast.makeText(app, "已从「${playlist.name}」移除《${track.title}》", Toast.LENGTH_SHORT).show()
                s.account?.let(::refreshLibrary)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == session) Toast.makeText(app, e.message ?: "移除失败，请稍后重试", Toast.LENGTH_LONG).show()
            } finally {
                if (generation == session) update { it.copy(savingTrackId = null, savingPlaylistId = null) }
            }
        }
    }

    private fun editLibrary(success: String, edit: suspend MusicRepository.() -> Unit, onSuccess: () -> Unit = {}) {
        val account = state.value.account ?: return
        val generation = session
        val provider = repository
        scope.launch {
            try {
                provider.edit()
                ensureActive()
                if (generation != session || account.id != state.value.account?.id) return@launch
                onSuccess()
                Toast.makeText(app, success, Toast.LENGTH_SHORT).show()
                refreshLibrary(account)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == session) Toast.makeText(app, e.message ?: "歌单更新失败，请稍后重试", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun createPlaylist(name: String) {
        editLibrary("歌单已创建", { createPlaylist(name, false) })
    }

    fun renamePlaylist(playlist: Playlist, name: String) {
        if (!playlist.canAdd(state.value.account) || playlist.isFavorites) return
        editLibrary("歌单已重命名", { renamePlaylist(playlist.id, name) }) {
            update { old -> if (old.selectedPlaylist?.id == playlist.id)
                old.copy(selectedPlaylist = old.selectedPlaylist.copy(name = name)) else old }
        }
    }

    fun deletePlaylist(playlist: Playlist) {
        val accountId = state.value.account?.id ?: return
        if (!playlist.canAdd(state.value.account) || playlist.isFavorites) return
        val platform = activePlatform
        editLibrary("歌单已删除", { deletePlaylist(playlist.id) }) {
            if (state.value.selectedPlaylist?.id == playlist.id) selectPlaylist(null)
            scope.launch(Dispatchers.IO) { cacheStore.deletePlaylistTracks(platform, accountId, playlist.id) }
        }
    }

    fun setPlaylistSubscribed(playlist: Playlist, subscribed: Boolean) {
        if (playlist.isFavorites || playlist.canAdd(state.value.account)) return
        editLibrary(if (subscribed) "已收藏歌单" else "已取消收藏歌单", { setPlaylistSubscribed(playlist.id, subscribed) }) {
            update { old -> if (old.selectedPlaylist?.id == playlist.id)
                old.copy(selectedPlaylist = old.selectedPlaylist.copy(subscribed = subscribed)) else old }
        }
    }

    private fun saveToLibrary(track: Track, playlist: Playlist?) {
        val s = state.value
        val account = s.account ?: return
        if (track.id <= 0 || s.savingTrackId != null || (playlist != null && !playlist.canAdd(account))) return
        val favorites = playlist == null || playlist.isFavorites
        val add = playlist != null || s.likedIds?.contains(track.id) != true
        val generation = session
        saveJob = scope.launch {
            update { it.copy(savingTrackId = track.id, savingPlaylistId = playlist?.id) }
            try {
                repository.restoreTrack(track)
                if (favorites) {
                    // A late initial load must never overwrite a successful user action.
                    likesJob?.join()
                    if (state.value.likedIds?.contains(track.id) != add) {
                        repository.setLiked(track.id, add)
                    }
                } else {
                    repository.addTrack(requireNotNull(playlist).id, track.id)
                }
                ensureActive()
                if (generation != session || account.id != state.value.account?.id) return@launch
                val target = playlist ?: state.value.playlists.firstOrNull { it.isFavorites && it.canAdd(account) }
                update { old ->
                    val affected = target != null && old.selectedPlaylist?.id == target.id
                    val songs = if (!affected) old.playlistTracks else {
                        val others = old.playlistTracks.filterNot { it.id == track.id }
                        if (add) listOf(track) + others else others
                    }
                    old.copy(
                        likedIds = if (!favorites) old.likedIds else if (add) old.likedIds.orEmpty() + track.id
                            else old.likedIds.orEmpty() - track.id,
                        playlistTracks = songs,
                        selectedPlaylist = if (affected) old.selectedPlaylist?.copy(trackCount = songs.size) else old.selectedPlaylist,
                    )
                }
                persistStateCache(account.id)
                if (target != null && state.value.selectedPlaylist?.id == target.id) {
                    val platform = activePlatform
                    val songsNow = state.value.playlistTracks
                    scope.launch(Dispatchers.IO) {
                        cacheStore.savePlaylistTracks(platform, account.id, target.id, songsNow)
                    }
                }
                if (target != null && state.value.playlistLoading && state.value.selectedPlaylist?.id == target.id) {
                    selectPlaylist(target)
                }
                refreshLibrary(account)
                val message = when {
                    playlist != null -> "已收藏到「${playlist.name}」"
                    add -> "已添加到我喜欢的音乐"
                    else -> "已取消喜欢"
                }
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == session) Toast.makeText(app, e.message ?: "同步失败，请稍后重试", Toast.LENGTH_LONG).show()
            } finally {
                if (generation == session) update { it.copy(savingTrackId = null, savingPlaylistId = null) }
            }
        }
    }

    fun loadDaily() {
        val account = state.value.account
        if (account == null) { update { it.copy(dailyError = "请先登录${activePlatform.displayName}，获取属于你的每日推荐") }; return }
        dailyJob?.cancel()
        val generation = session
        val platform = activePlatform
        dailyJob = scope.launch {
            if (state.value.dailyTracks.isEmpty() && state.value.dailyPlaylists.isEmpty()) {
                val cached = withContext(Dispatchers.IO) { cacheStore.loadState(platform, account.id) }
                if (generation == session && cached != null) {
                    update { s ->
                        if (s.dailyTracks.isEmpty() && s.dailyPlaylists.isEmpty()) s.copy(
                            dailyTracks = cached.dailyTracks,
                            dailyPlaylists = cached.dailyPlaylists,
                        ) else s
                    }
                }
            }
            update { it.copy(dailyLoading = true, dailyError = null) }
            supervisorScope {
                val songs = launch {
                    try {
                        val tracks = repository.dailyTracks()
                        ensureActive()
                        if (isActive && generation == session) update { it.copy(dailyTracks = tracks) }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { if (isActive && generation == session) update { it.copy(dailyError = e.message ?: "每日歌曲加载失败") } }
                }
                val lists = launch {
                    try {
                        val playlists = repository.dailyPlaylists()
                        ensureActive()
                        if (isActive && generation == session) update { it.copy(dailyPlaylists = playlists) }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { if (isActive && generation == session) update { it.copy(dailyError = e.message ?: "日推歌单加载失败") } }
                }
                songs.join(); lists.join()
            }
            if (isActive && generation == session) {
                update { it.copy(dailyLoading = false) }
                persistStateCache(account.id, platform)
            }
        }
    }
    fun selectPlaylist(playlist: Playlist?) {
        playlistJob?.cancel()
        val accountId = state.value.account?.id ?: 0L
        val platform = activePlatform
        update { it.copy(selectedPlaylist = playlist, playlistTracks = emptyList(), playlistLoading = playlist != null, error = null) }
        if (playlist == null) return
        val generation = session
        playlistJob = scope.launch {
            try {
                if (accountId > 0L) {
                    val cached = withContext(Dispatchers.IO) {
                        cacheStore.loadPlaylistTracks(platform, accountId, playlist.id)
                    }
                    if (generation != session || state.value.selectedPlaylist?.id != playlist.id) return@launch
                    if (cached != null) {
                        update { it.copy(playlistTracks = cached) }
                    }
                }
                val tracks = repository.playlistTracks(playlist.id)
                ensureActive()
                if (generation == session && state.value.selectedPlaylist?.id == playlist.id) {
                    update { it.copy(playlistTracks = tracks, playlistLoading = false) }
                    if (accountId > 0L) {
                        withContext(Dispatchers.IO) {
                            cacheStore.savePlaylistTracks(platform, accountId, playlist.id, tracks)
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (isActive && generation == session) update {
                    it.copy(playlistLoading = false, error = e.message ?: "歌单加载失败")
                }
            }
        }
    }
    suspend fun cachedListeningRecords(userId: Long, ranking: Boolean): List<ListeningRecord>? {
        if (userId != state.value.account?.id) return null
        val platform = activePlatform
        return withContext(Dispatchers.IO) { cacheStore.loadListening(platform, userId, ranking) }
    }

    // These reads belong to the visible page. Disposing it cancels the underlying OkHttp call.
    suspend fun listeningRecords(userId: Long, ranking: Boolean): List<ListeningRecord> {
        val generation = session
        val platform = activePlatform
        if (userId != state.value.account?.id) throw CancellationException("账号已切换")
        val result = repository.listeningRecords(userId, ranking)
        if (generation != session || userId != state.value.account?.id) throw CancellationException("账号已切换")
        withContext(Dispatchers.IO) { cacheStore.saveListening(platform, userId, ranking, result) }
        return result
    }

    suspend fun suggestions(query: String): SearchSuggestions {
        val generation = session
        val suggestions = repository.suggestions(query)
        if (generation != session) throw CancellationException("账号已切换")
        return suggestions
    }

    fun search(query: String, append: Boolean = false) {
        searchJob?.cancel()
        val text = query.trim().take(120)
        val offset = if (append && text == state.value.query) state.value.results.size else 0
        update { it.copy(query = text, searching = text.isNotEmpty(), searchHasMore = offset > 0 && it.searchHasMore,
            results = if (offset == 0) emptyList() else it.results,
            artistResults = if (offset == 0) emptyList() else it.artistResults,
            albumResults = if (offset == 0) emptyList() else it.albumResults,
            error = null) }
        if (text.isEmpty()) return
        val generation = session
        searchJob = scope.launch {
            try {
                val result = supervisorScope {
                    val songs = async { repository.search(text, offset) }
                    val artists = if (offset == 0) async<List<MusicArtist>> {
                        try { repository.searchArtists(text).distinctBy { it.id } }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { emptyList() }
                    } else null
                    val albums = if (offset == 0) async<List<MusicAlbum>> {
                        try { repository.searchAlbums(text).distinctBy { it.id } }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { emptyList() }
                    } else null
                    Triple(songs.await(), artists?.await(), albums?.await())
                }
                ensureActive()
                if (isActive && generation == session) update { old -> old.copy(
                    results = (if (offset > 0) old.results + result.first else result.first).distinctBy { t -> t.id },
                    artistResults = result.second ?: old.artistResults,
                    albumResults = result.third ?: old.albumResults,
                    searching = false,
                    searchHasMore = result.first.size >= repository.searchPageSize,
                ) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isActive && generation == session) update { it.copy(searching = false, error = e.message ?: "搜索失败") } }
        }
    }

    suspend fun catalogDetails(item: MusicItem): CatalogDetails {
        val generation = session
        val provider = repository
        val platform = activePlatform
        val result = when (item) {
            is MusicArtist -> {
                if (item.platform != platform) throw CancellationException("音乐平台已切换")
                val artist = if (item.sourceId.isNotBlank()) item else {
                    provider.searchArtists(item.name).firstOrNull { it.name.trim().equals(item.name, ignoreCase = true) }
                        ?: throw IllegalStateException("无法确定歌手，请在搜索中选择歌手")
                }
                provider.artistDetails(artist)
            }
            is MusicAlbum -> {
                if (item.platform != platform) throw CancellationException("音乐平台已切换")
                provider.albumDetails(item)
            }
            is Track -> error("歌曲详情不需要请求目录")
        }
        if (generation != session) throw CancellationException("账号已切换")
        return result
    }

    internal suspend fun requestedListeningTrack(
        title: String,
        artist: String,
        candidateKey: String = "",
        blockedArtists: List<String> = emptyList(),
        preferOriginal: Boolean = true,
        allowLowQualityVersions: Boolean = false,
        avoidTrackKeys: Set<String> = emptySet(),
        allowAvoidedMatch: Boolean = false,
    ): Track? {
        val generation = session
        val provider = repository
        val knownTracks = (state.value.queue + state.value.playlistTracks + state.value.dailyTracks +
            state.value.history + state.value.results)
            .filterNot { MusicListeningPlayerPolicy.hasBlockedArtist(it, blockedArtists) }
            .distinctBy { it.id }
        suspend fun search(query: String): List<Track> = try {
            withTimeout(12_000L) { provider.search(query.take(400)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        val queries = buildList {
            add(listOf(title, artist).filter(String::isNotBlank).joinToString(" "))
            if (artist.isNotBlank()) add(title)
        }.filter(String::isNotBlank).distinct()
        for (query in queries) {
            val results = search(query).filterNot { MusicListeningPlayerPolicy.hasBlockedArtist(it, blockedArtists) }
            if (candidateKey.isNotBlank()) {
                results.firstOrNull { MusicListeningPlayerPolicy.trackKeys(it).contains(candidateKey) }
                    ?.let { track ->
                        if (allowLowQualityVersions || !MusicListeningPlayerPolicy.isLowQualityVariant(track)) {
                            check(generation == session && provider === repository) { "音乐账号或音源已切换，请重试" }
                            return track
                        }
                    }
            }
            MusicListeningPlayerPolicy.requestedTrack(
                title, artist, results, preferOriginal, allowLowQualityVersions,
                avoidKeys = if (allowAvoidedMatch) emptySet() else avoidTrackKeys,
            )?.let { track ->
                check(generation == session && provider === repository) { "音乐账号或音源已切换，请重试" }
                return track
            }
            if (artist.isNotBlank()) {
                MusicListeningPlayerPolicy.requestedTrack(
                    title, "", results, preferOriginal, allowLowQualityVersions,
                    avoidKeys = if (allowAvoidedMatch) emptySet() else avoidTrackKeys,
                )?.let { track ->
                    check(generation == session && provider === repository) { "音乐账号或音源已切换，请重试" }
                    return track
                }
            }
        }
        check(generation == session && provider === repository) { "音乐账号或音源已切换，请重试" }
        val filteredKeys = if (allowAvoidedMatch) emptySet() else avoidTrackKeys
        if (candidateKey.isNotBlank()) {
            knownTracks.firstOrNull { MusicListeningPlayerPolicy.trackKeys(it).contains(candidateKey) }
                ?.let { track ->
                    if (allowLowQualityVersions || !MusicListeningPlayerPolicy.isLowQualityVariant(track)) return track
                }
        }
        return MusicListeningPlayerPolicy.requestedTrack(
            title, artist, knownTracks, preferOriginal, allowLowQualityVersions, filteredKeys,
        ) ?: if (artist.isNotBlank()) MusicListeningPlayerPolicy.requestedTrack(
            title, "", knownTracks, preferOriginal, allowLowQualityVersions, filteredKeys,
        ) else null
    }

    internal suspend fun searchListeningCandidates(query: String, limit: Int): List<Track> {
        val generation = session
        val provider = repository
        val tracks = withTimeout(12_000L) { provider.search(query.take(400), 0) }
            .distinctBy { MusicListeningPlayerPolicy.canonicalKey(it) }
            .take(limit.coerceIn(1, MusicCatalogContract.MAX_RESULTS))
        check(generation == session && provider === repository) { "音乐账号或音源已切换，请重试" }
        return tracks
    }

    internal suspend fun addListeningTrackToAccountPlaylist(track: Track, name: String): String {
        val account = state.value.account ?: error("请先登录当前音乐平台，才能同步角色歌单")
        val generation = session
        val provider = repository
        val playlistName = name.trim().ifBlank { "角色喜欢的歌" }.take(80)
        provider.restoreTrack(track)
        var playlist = state.value.playlists.firstOrNull {
            !it.isFavorites && it.name == playlistName && it.canAdd(account)
        }
        if (playlist == null) {
            playlist = provider.playlists(account.id).firstOrNull {
                !it.isFavorites && it.name == playlistName && it.canAdd(account)
            }
        }
        if (playlist == null) playlist = provider.createPlaylist(playlistName, false)
        val target = requireNotNull(playlist)
        val existing = runCatching { provider.playlistTracks(target.id) }.getOrDefault(emptyList())
        if (existing.any { it.id == track.id && it.sourceId == track.sourceId && it.sourceAudioId == track.sourceAudioId }) {
            return "《${track.title}》已经在角色歌单「$playlistName」中"
        }
        provider.addTrack(target.id, track.id)
        check(generation == session && account.id == state.value.account?.id) { "音乐账号已切换，请稍后重试" }
        update { old ->
            val updated = old.playlists.map { item ->
                if (item.id == target.id) item.copy(trackCount = (item.trackCount + 1).coerceAtLeast(1)) else item
            }.let { items -> if (items.any { it.id == target.id }) items else items + target }
            old.copy(playlists = updated)
        }
        persistStateCache(account.id)
        return "已将《${track.title}》加入角色歌单「$playlistName」"
    }

    internal fun playPersonaPlaylist(playlist: PersonaLocalPlaylist) {
        if (playlist.tracks.isEmpty()) return
        playSequential(playlist.tracks)
    }

    fun playNext(track: Track) {
        val s = state.value
        val current = s.current
        if (current == null || s.queueIndex !in s.queue.indices) {
            play(track, listOf(track))
            return
        }
        if (current.id == track.id) return
        // Move an existing occurrence, including one before the current song, without restarting playback.
        fun insertAfterCurrent(queue: List<Track>): List<Track> {
            val order = queue.filterNot { it.id == track.id }.toMutableList()
            val index = order.indexOfFirst { it.id == current.id }
            if (index < 0) order.add(0, current)
            order.add(index.coerceAtLeast(0) + 1, track)
            return order
        }
        val order = insertAfterCurrent(s.queue)
        sourceQueue = if (s.playMode == PlayMode.SHUFFLE) insertAfterCurrent(sourceQueue) else order
        update { it.copy(queue = order, queueIndex = order.indexOfFirst { song -> song.id == current.id }) }
        player?.let { prepareUpcoming(it, playback) }
        Toast.makeText(app, "下一首播放《${track.title}》", Toast.LENGTH_SHORT).show()
    }

    // Keep the original order so switching out of shuffle never restarts the song.
    fun play(track: Track, queue: List<Track>) {
        val tracks = if (queue.any { it.id == track.id }) queue else listOf(track) + queue
        sourceQueue = tracks
        val order = if (state.value.playMode == PlayMode.SHUFFLE) shuffledFrom(track) else tracks
        start(order, order.indexOfFirst { it.id == track.id })
    }

    fun playSequential(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        sourceQueue = tracks
        start(tracks, 0, PlayMode.SEQUENTIAL)
    }

    fun playShuffled(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        sourceQueue = tracks
        start(tracks.shuffled(), 0, PlayMode.SHUFFLE)
    }

    private fun shuffledFrom(current: Track): List<Track> {
        val index = sourceQueue.indexOfFirst { it.id == current.id }
        return listOf(current) + sourceQueue.filterIndexed { i, _ -> i != index }.shuffled()
    }

    fun setPlayMode(mode: PlayMode) {
        val s = state.value
        val track = s.current ?: return
        if (s.playMode == mode) return
        val order = if (mode == PlayMode.SHUFFLE) shuffledFrom(track) else sourceQueue
        val index = order.indexOfFirst { it.id == track.id }
        if (index >= 0) {
            update { it.copy(playMode = mode, queue = order, queueIndex = index) }
            player?.let { prepareUpcoming(it, playback) }
        }
    }

    fun playAt(index: Int, direction: TrackChangeDirection = TrackChangeDirection.NEXT) {
        val s = state.value
        if (index in s.queue.indices) start(s.queue, index, direction = direction)
    }

    fun playHistory(track: Track) {
        val s = state.value
        val index = s.queue.indexOfFirst { it.id == track.id }
        if (index >= 0) {
            playAt(index)
        } else {
            val insertion = (s.queueIndex + 1).coerceIn(0, s.queue.size)
            val order = s.queue.toMutableList().apply { add(insertion, track) }
            sourceQueue = if (s.playMode == PlayMode.SHUFFLE) sourceQueue + track else order
            start(order, insertion)
        }
    }

    fun clearHistory() = updateListening { owner -> clearRecent(owner) }

    // Serialize reads, clears and play events, including those arriving during an account change.
    private fun updateListening(change: ListeningStore.(Long) -> Unit = {}) {
        val owner = state.value.account?.id ?: 0L
        scope.launch {
            listeningLock.withLock {
                try {
                    val history = withContext(Dispatchers.IO) {
                        listeningStore.change(owner)
                        listeningStore.load(owner)
                    }
                    if ((state.value.account?.id ?: 0L) == owner) {
                        update { it.copy(history = history) }
                    }
                } catch (e: android.database.SQLException) {
                    if ((state.value.account?.id ?: 0L) == owner) {
                        Toast.makeText(app, "本机播放记录暂时无法更新，请检查存储空间", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun invalidate() {
        playback++
        playJob?.cancel(); lyricJob?.cancel(); ticker?.cancel()
        preloadJob?.cancel()
        preloadJob = null
        preloadPlan = null
        preparedNext = null
        activeMediaId = ""
        val previous = player
        player = null
        previous?.release()
    }
    private fun restartStream(position: Long, autoplay: Boolean) {
        val s = state.value
        start(s.queue, s.queueIndex, s.playMode, position, autoplay, samePlay = true, direction = s.trackChangeDirection)
    }

    private fun start(
        queue: List<Track>, index: Int, mode: PlayMode = state.value.playMode,
        position: Long = 0, autoplay: Boolean = true, samePlay: Boolean = false,
        direction: TrackChangeDirection = TrackChangeDirection.NEXT,
    ) {
        val track = queue.getOrNull(index) ?: return
        val keepLyrics = state.value.current?.id == track.id && state.value.lyrics.isNotEmpty()
        val knownQualities = track.maxQuality?.let(Quality::supportedThrough).orEmpty()
        invalidate()
        val request = playback
        if (!samePlay) countedPlay = false
        desiredPlay = autoplay
        val mediaId = newMediaId(request, index, track)
        activeMediaId = mediaId
        update { it.copy(current = track, queue = queue, queueIndex = index, playMode = mode, positionMs = position, durationMs = track.durationMs,
            trackChangeDirection = direction,
            lyrics = if (keepLyrics) it.lyrics else emptyList(), lyricsLoading = !keepLyrics, lyricsError = null,
            playing = false, playWhenReady = autoplay, buffering = true,
            actualQuality = "", availableQualities = knownQualities, qualityOptionsLoading = false,
            trialStartMs = 0, trialDurationMs = null, error = null) }
        playJob = scope.launch {
            try {
                repository.restoreTrack(track)
                val stream = repository.stream(track.id, state.value.quality)
                ensureActive()
                if (request != playback) return@launch
                // Start the foreground service only after a playable stream exists,
                // so an immediate provider failure (or unsupported Qishui playback)
                // cannot call stopService() before Service.startForeground() runs.
                if (!startService(request)) return@launch
                val p = createPlayer(request)
                val availableDuration = stream.trialDurationMs ?: track.durationMs
                val pendingSeek = (state.value.positionMs - stream.trialStartMs).coerceIn(0, availableDuration.coerceAtLeast(0))
                val supported = qualityOptionCache[Triple(activePlatform, state.value.account?.id ?: 0L, track.id)]
                    ?: track.maxQuality?.let(Quality::supportedThrough)
                    ?.takeIf { options -> stream.qualityLevel in options }
                    ?: if (activePlatform == MusicPlatform.KUGOU) listOf(stream.qualityLevel) else Quality.supportedThrough(stream.qualityLevel)
                update { it.copy(quality = stream.qualityLevel, availableQualities = supported,
                    actualQuality = stream.quality, trialDurationMs = stream.trialDurationMs, trialStartMs = stream.trialStartMs,
                    durationMs = availableDuration, positionMs = pendingSeek,
                    error = stream.qualityFallbackReason?.takeIf { samePlay }?.let { reason ->
                        "$reason，已使用${stream.quality}播放"
                    }) }
                p.setMediaItem(createMediaItem(track, stream, mediaId), pendingSeek)
                p.prepare()
                p.playWhenReady = desiredPlay
                prepareUpcoming(p, request)
                // Old history rows and some playlist entries predate cover enrichment.
                // Keep playback independent of this request and cancel it on track changes.
                if (track.coverUrl.isBlank()) launch {
                    val full = repository.resolveArtwork(track)
                    ensureActive()
                    if (request == playback && full.coverUrl.isNotBlank()) {
                        update { it.copy(current = full) }
                    }
                }
                if (keepLyrics) return@launch
                lyricJob = scope.launch {
                    try {
                        val lines = repository.lyrics(track.id)
                        ensureActive()
                        if (request == playback) update { it.copy(lyrics = lines, lyricsLoading = false) }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { if (request == playback) update { it.copy(lyricsLoading = false, lyricsError = e.message ?: "歌词加载失败") } }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (request == playback) fail(request, e.message ?: "播放失败") }
        }
    }

    private fun createMediaItem(track: Track, stream: Stream, mediaId: String): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artists)
            .setAlbumTitle(track.album)
            .apply {
                if (track.coverUrl.isNotBlank()) setArtworkUri(android.net.Uri.parse(track.coverUrl))
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(stream.url)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun newMediaId(request: Long, index: Int, track: Track): String =
        "$request:${++nextMediaSequence}:$index:${track.id}"

    private fun upcomingPlaybackPlan(snapshot: MusicState): PlaybackPlan? {
        if (snapshot.current == null || snapshot.queueIndex !in snapshot.queue.indices) return null
        if (snapshot.queueIndex < snapshot.queue.lastIndex) {
            return PlaybackPlan(snapshot.queue, snapshot.queueIndex + 1)
        }
        return when (snapshot.playMode) {
            PlayMode.SEQUENTIAL -> null
            PlayMode.REPEAT -> PlaybackPlan(snapshot.queue, 0)
            PlayMode.SHUFFLE -> {
                val nextRound = sourceQueue.shuffled().toMutableList()
                if (nextRound.isEmpty()) return null
                if (nextRound.first().id == snapshot.current.id && nextRound.size > 1) {
                    java.util.Collections.swap(nextRound, 0, nextRound.lastIndex)
                }
                PlaybackPlan(nextRound, 0)
            }
        }
    }

    private fun prepareUpcoming(p: ExoPlayer, request: Long) {
        cancelUpcoming(p)
        val plan = upcomingPlaybackPlan(state.value) ?: return
        preloadPlan = plan
        if (!uiSettings.load().gaplessPlayback) return

        val expectedCurrentId = state.value.current?.id ?: return
        val provider = repository
        val preferredQuality = state.value.quality
        preloadJob = scope.launch {
            try {
                provider.restoreTrack(plan.track)
                val stream = provider.stream(plan.track.id, preferredQuality)
                ensureActive()
                if (player !== p || request != playback || provider !== repository ||
                    state.value.current?.id != expectedCurrentId || preloadPlan != plan ||
                    !uiSettings.load().gaplessPlayback
                ) return@launch

                val currentIndex = p.currentMediaItemIndex
                val insertIndex = currentIndex + 1
                if (insertIndex < 0 || insertIndex > p.mediaItemCount) return@launch
                val mediaId = newMediaId(request, plan.index, plan.track)
                preparedNext = PreparedNext(plan, stream, mediaId)
                p.addMediaItem(insertIndex, createMediaItem(plan.track, stream, mediaId))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Resolving the next resource is opportunistic. Current playback keeps going.
            }
        }
    }

    private fun cancelUpcoming(p: ExoPlayer? = player) {
        preloadJob?.cancel()
        preloadJob = null
        preloadPlan = null
        preparedNext = null
        if (p !== player || p == null) return
        val removeFrom = p.currentMediaItemIndex + 1
        if (removeFrom in 0 until p.mediaItemCount) {
            p.removeMediaItems(removeFrom, p.mediaItemCount)
        }
    }

    private fun handleMediaItemTransition(p: ExoPlayer, request: Long, mediaItem: MediaItem?) {
        if (player !== p || request != playback) return
        val prepared = preparedNext ?: return
        if (mediaItem?.mediaId != prepared.mediaId) return

        preloadJob?.cancel()
        preloadJob = null
        preparedNext = null
        preloadPlan = null
        activeMediaId = prepared.mediaId
        if (p.currentMediaItemIndex > 0) p.removeMediaItems(0, p.currentMediaItemIndex)

        val track = prepared.plan.track
        val stream = prepared.stream
        val duration = stream.trialDurationMs ?: track.durationMs
        val cachedQualities = qualityOptionCache[
            Triple(activePlatform, state.value.account?.id ?: 0L, track.id)
        ]
        val supportedQualities = cachedQualities
            ?: track.maxQuality?.let(Quality::supportedThrough)
                ?.takeIf { stream.qualityLevel in it }
            ?: if (activePlatform == MusicPlatform.KUGOU) listOf(stream.qualityLevel)
            else Quality.supportedThrough(stream.qualityLevel)

        countedPlay = false
        listeningBridge.trackChanged()
        lyricJob?.cancel()
        update {
            it.copy(
                current = track,
                queue = prepared.plan.queue,
                queueIndex = prepared.plan.index,
                trackChangeDirection = TrackChangeDirection.NEXT,
                positionMs = p.currentPosition.coerceAtLeast(0L),
                durationMs = duration,
                lyrics = emptyList(),
                lyricsLoading = true,
                lyricsError = null,
                playing = p.isPlaying,
                playWhenReady = p.playWhenReady,
                buffering = p.playbackState == Player.STATE_BUFFERING,
                quality = stream.qualityLevel,
                availableQualities = supportedQualities,
                qualityOptionsLoading = false,
                actualQuality = stream.quality,
                trialDurationMs = stream.trialDurationMs,
                trialStartMs = stream.trialStartMs,
                error = stream.qualityFallbackReason,
            )
        }
        if (p.isPlaying) recordCurrentTrack(track)

        val lyricsProvider = repository
        lyricJob = scope.launch {
            try {
                val lines = lyricsProvider.lyrics(track.id)
                ensureActive()
                if (player === p && request == playback && state.value.current?.id == track.id) {
                    update { it.copy(lyrics = lines, lyricsLoading = false) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (player === p && request == playback && state.value.current?.id == track.id) {
                    update { it.copy(lyricsLoading = false, lyricsError = error.message ?: "歌词加载失败") }
                }
            }
        }
        if (track.coverUrl.isBlank()) {
            scope.launch {
                val full = runCatching { repository.resolveArtwork(track) }.getOrNull() ?: return@launch
                if (player === p && request == playback && state.value.current?.id == track.id && full.coverUrl.isNotBlank()) {
                    update { it.copy(current = full) }
                }
            }
        }
        prepareUpcoming(p, request)
    }

    private fun recordCurrentTrack(track: Track) {
        if (countedPlay) return
        countedPlay = true
        updateListening { owner -> record(owner, track) }
        val provider = repository
        scope.launch { runCatching { provider.reportPlayed(track.id) } }
    }

    @OptIn(UnstableApi::class)
    private fun createPlayer(request: Long): ExoPlayer {
        val http = DefaultHttpDataSource.Factory().setUserAgent("KoisuruMusic/0.1")
            .setConnectTimeoutMs(15000).setReadTimeoutMs(20000)
            .setDefaultRequestProperties(mapOf(
                "Referer" to when (activePlatform) {
                    MusicPlatform.QQ -> "https://y.qq.com/"
                    MusicPlatform.QISHUI -> "https://music.douyin.com/"
                    MusicPlatform.KUGOU -> "https://www.kugou.com/"
                    MusicPlatform.NETEASE -> "https://music.163.com/"
                },
            ))
        val dataSource = androidx.media3.datasource.DefaultDataSource.Factory(app, http)
        val spectrumProcessor = AudioSpectrumProcessor { spectrum -> mutableAudioSpectrum.value = spectrum }
        val renderersFactory = object : DefaultRenderersFactory(app) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioOutputPlaybackParams)
                .setAudioProcessors(arrayOf(spectrumProcessor))
                .build()
        }
        return ExoPlayer.Builder(app, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setAudioAttributes(audioAttributes(), !uiSettings.load().allowOtherAppsAudio)
            .setHandleAudioBecomingNoisy(true).build().also { p ->
                player = p
                p.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (player !== p) return
                        if (!isPlaying) mutableAudioSpectrum.value = List(10) { .12f }
                        if (isPlaying) state.value.current?.let(::recordCurrentTrack)
                        update { it.copy(playing = isPlaying) }
                    }
                    override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
                        if (player !== p) return
                        desiredPlay = ready && p.playbackState != Player.STATE_ENDED
                        update { it.copy(playWhenReady = desiredPlay) }
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (player !== p) return
                        update { it.copy(buffering = playbackState == Player.STATE_BUFFERING,
                            playWhenReady = if (playbackState == Player.STATE_ENDED) false else it.playWhenReady) }
                        if (playbackState == Player.STATE_ENDED) {
                            listeningBridge.finished(state.value)
                            desiredPlay = false
                            next()
                        }
                    }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (activeMediaId != mediaItem?.mediaId) {
                            handleMediaItemTransition(p, request, mediaItem)
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) { if (player === p) fail(request, "播放失败，请切换音质或重试（${error.errorCodeName}）") }
                })
                ticker = scope.launch {
                    while (isActive && player === p) {
                        if (p.currentMediaItem != null) update { it.copy(positionMs = p.currentPosition.coerceAtLeast(0), durationMs = p.duration.takeIf { t -> t > 0 } ?: it.durationMs) }
                        delay(50)
                    }
                }
            }
    }
    private fun audioAttributes() = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    @OptIn(UnstableApi::class)
    fun setAllowOtherAppsAudio(enabled: Boolean) {
        player?.setAudioAttributes(audioAttributes(), !enabled)
    }

    fun setGaplessPlayback(enabled: Boolean) {
        player?.let { p ->
            if (enabled) prepareUpcoming(p, playback) else cancelUpcoming(p)
        }
    }
    fun toggle() { if (state.value.playWhenReady) pause() else resume() }
    internal fun pause() {
        desiredPlay = false
        player?.pause()
        update { it.copy(playWhenReady = false) }
        persistPlaybackSnapshot(force = true)
    }
    internal fun resume() {
        if (state.value.current == null) return
        val p = player
        if (p == null || p.playbackState == Player.STATE_IDLE) {
            restartStream(state.value.positionMs + state.value.trialStartMs, true)
            return
        }
        desiredPlay = true
        if (!startService(playback)) return
        if (p.playbackState == Player.STATE_ENDED) {
            countedPlay = false
            p.seekTo(0)
        }
        p.play()
        update { it.copy(playWhenReady = true) }
    }
    fun previous() {
        val s = state.value
        if (s.canSkipBack) playAt(if (s.queueIndex > 0) s.queueIndex - 1 else s.queue.lastIndex, TrackChangeDirection.PREVIOUS)
        else seek(0)
    }
    fun next() {
        val s = state.value
        val plan = preloadPlan ?: upcomingPlaybackPlan(s) ?: return
        val p = player
        val prepared = preparedNext
        if (p != null && prepared?.plan == plan && p.currentMediaItemIndex + 1 < p.mediaItemCount) {
            if (!startService(playback)) return
            desiredPlay = true
            p.playWhenReady = true
            p.seekToNextMediaItem()
            return
        }
        start(plan.queue, plan.index, direction = TrackChangeDirection.NEXT)
    }
    fun seek(ms: Long) {
        listeningBridge.seekChanged()
        val position = ms.coerceIn(0, state.value.durationMs.coerceAtLeast(0))
        player?.seekTo(position)
        update { it.copy(positionMs = position) }
    }

    fun loadQualityOptions() {
        val snapshot = state.value
        val track = snapshot.current ?: return
        val cacheKey = Triple(activePlatform, snapshot.account?.id ?: 0L, track.id)
        val known = track.maxQuality?.let(Quality::supportedThrough) ?: qualityOptionCache[cacheKey]
        if (known != null) {
            update { if (it.current?.id == track.id) it.copy(availableQualities = known, qualityOptionsLoading = false) else it }
            return
        }
        update { if (it.current?.id == track.id) it.copy(qualityOptionsLoading = true) else it }
        val generation = session
        val provider = repository
        scope.launch {
            try {
                val options = withTimeoutOrNull(18_000L) {
                    provider.supportedQualities(track.id)
                }.orEmpty()
                ensureActive()
                if (generation != session) return@launch
                if (options.isNotEmpty()) qualityOptionCache[cacheKey] = options
                update {
                    if (it.current?.id == track.id) it.copy(
                        availableQualities = options.ifEmpty {
                            it.actualQuality.substringBefore(" · ").let { label ->
                                Quality.entries.firstOrNull { quality -> quality.labelFor(snapshot.platform) == label }
                            }?.let { actual -> listOf(actual) }.orEmpty()
                        },
                        qualityOptionsLoading = false,
                        quality = if (it.quality in options) it.quality else options.lastOrNull() ?: it.quality,
                    ) else it
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (generation != session) return@launch
                update {
                    if (it.current?.id == track.id) it.copy(
                        qualityOptionsLoading = false,
                        availableQualities = it.actualQuality.substringBefore(" · ").let { label ->
                            Quality.entries.firstOrNull { quality -> quality.labelFor(snapshot.platform) == label }
                        }?.let { actual -> listOf(actual) }.orEmpty(),
                    ) else it
                }
            }
        }
    }

    fun setQuality(quality: Quality) {
        playbackPreferences.saveQuality(quality)
        if (quality == state.value.quality) return
        val s = state.value
        update { it.copy(quality = quality, qualityOptionsLoading = false) }
        if (s.current != null) restartStream(s.positionMs + s.trialStartMs, s.playWhenReady)
    }

    fun authorizeKugouPlayback(credential: String): Boolean = try {
        kugouRepository.saveConceptPlaybackCredential(credential)
        if (activePlatform == MusicPlatform.KUGOU) {
            val snapshot = state.value
            update { it.copy(quality = playbackPreferences.loadQuality(), error = null) }
            if (snapshot.current != null) restartStream(snapshot.positionMs + snapshot.trialStartMs, snapshot.playWhenReady)
        }
        true
    } catch (error: Exception) {
        update { it.copy(error = error.message ?: "酷狗概念版播放授权保存失败") }
        false
    }

    private fun startService(request: Long): Boolean = try {
        ContextCompat.startForegroundService(app, Intent(app, PlaybackService::class.java).putExtra(PlaybackService.EXTRA_PLAYBACK_REQUEST_ID, request)); true
    } catch (e: Exception) { fail(request, "无法启动音乐后台服务，请回到应用重试"); false }
    private fun fail(request: Long, message: String) {
        if (playback != request) return
        invalidate()
        update { it.copy(playing = false, playWhenReady = false, buffering = false, lyricsLoading = false, error = message) }
        app.stopService(Intent(app, PlaybackService::class.java))
    }
    internal fun serviceFailed(request: Long) = fail(request, "系统未能启动音乐媒体服务，请返回应用重试")
    internal fun serviceDestroyed(request: Long) {
        if (request != playback) return
        val current = state.value
        if (current.current != null && !current.playing && !current.playWhenReady && !current.buffering) return
        clearPlayback()
    }
    private fun clearPlayback() {
        invalidate()
        desiredPlay = false
        sourceQueue = emptyList()
        playbackSnapshotStore.clear()
        update { it.copy(current = null, queue = emptyList(), queueIndex = -1, playing = false, playWhenReady = false, buffering = false,
            lyrics = emptyList(), positionMs = 0, durationMs = 0, lyricsLoading = false, trialDurationMs = null, trialStartMs = 0) }
    }
    fun stop() {
        clearPlayback()
        app.stopService(Intent(app, PlaybackService::class.java))
    }
    fun clearError() = update { it.copy(error = null) }
    companion object {
        @Volatile private var instance: MusicController? = null
        fun get(context: Context): MusicController = instance ?: synchronized(this) { instance ?: MusicController(context).also { instance = it } }
    }
}
