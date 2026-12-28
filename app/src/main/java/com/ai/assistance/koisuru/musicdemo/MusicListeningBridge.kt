package com.ai.assistance.koisuru.musicdemo

import android.content.Context
import android.os.Bundle
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Uses the existing player snapshot, including lyrics already loaded for that playback. */
internal class MusicListeningBridge(private val context: Context, private val controller: MusicController) {
    private val store = ListeningTogetherStore(context)
    private val preferences = context.getSharedPreferences("music_listening_bridge", Context.MODE_PRIVATE)
    private val mutableReaction = MutableStateFlow<MusicListeningReaction?>(null)
    val reaction = mutableReaction.asStateFlow()
    private val mutableChatDestination = MutableStateFlow("KOISURU_MUSIC")
    val chatDestination = mutableChatDestination.asStateFlow()
    private val mutableChatAvatarSource = MutableStateFlow("KOISURU")
    val chatAvatarSource = mutableChatAvatarSource.asStateFlow()
    private val mutableError = MutableStateFlow("")
    val error = mutableError.asStateFlow()
    private val transport = Mutex()
    private val actionMutex = Mutex()
    private var playbackId = UUID.randomUUID().toString()
    private var controllerPlayback = -1L
    private var sequence = 0L
    private var previousPosition = 0L
    private var previousPlaying = false
    private var previousLine: Long? = null
    private var pendingEvent = "TRACK"
    private var lastLyrics: List<LyricLine>? = null
    private var lastRoom = ""
    private var lastLyricsSentAt = 0L
    private var lastLyricsSong = ""
    private var lastFrame: MusicListeningFrame? = null
    private var personaPlaylistStorage = "OFF"
    private var personaPlaylistName = "角色喜欢的歌"
    private var personaPlaylistId = ""
    private var preferOriginal = true
    private var allowLowQualityVersions = false
    private var avoidTrackKeys: Set<String> = emptySet()
    private lateinit var scope: CoroutineScope

    fun start(scope: CoroutineScope) {
        this.scope = scope
        scope.launch {
            while (isActive) {
                try {
                    val frame = frame(controller.state.value)
                    if (frame != null) sync(frame) else {
                        val previous = lastFrame
                        if (previous != null && previous.event != "STOP") {
                            val stopped = previous.copy(sequence = ++sequence, capturedAt = System.currentTimeMillis(),
                                playing = false, buffering = false, event = "STOP", lyrics = null)
                            lastFrame = stopped
                            sync(stopped)
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { mutableError.value = "听歌互动连接暂时中断" }
                delay(2000L)
            }
        }
    }

    fun seekChanged() {
        pendingEvent = "SEEK"
        playbackId = UUID.randomUUID().toString()
        lastLyrics = null
    }

    fun trackChanged() {
        pendingEvent = "TRACK"
        playbackId = UUID.randomUUID().toString()
        lastLyrics = null
        previousPosition = 0L
        previousLine = null
    }

    fun finished(state: MusicState) {
        val frame = frame(state.copy(positionMs = state.durationMs, playing = false))?.copy(event = "FINISH") ?: return
        scope.launch { try { sync(frame) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { } }
    }

    private fun frame(state: MusicState): MusicListeningFrame? {
        val song = state.current ?: return null
        if (controllerPlayback != controller.playbackId) {
            controllerPlayback = controller.playbackId
            playbackId = UUID.randomUUID().toString()
            lastLyrics = null
            previousLine = null
            pendingEvent = "TRACK"
        }
        val roomId = store.load()?.id.orEmpty()
        if (lastRoom != roomId) { lastLyrics = null; lastRoom = roomId }
        val position = state.positionMs + state.trialStartMs
        val line = state.lyrics.lastOrNull { it.startMs <= position }?.startMs
        val event = when {
            pendingEvent.isNotBlank() -> pendingEvent
            previousPlaying && !state.playing -> "PAUSE"
            !previousPlaying && state.playing -> "RESUME"
            kotlin.math.abs(position - previousPosition) > 7000L -> "SEEK"
            line != previousLine -> "LINE"
            else -> "TICK"
        }
        pendingEvent = ""
        previousPosition = position
        previousPlaying = state.playing
        previousLine = line
        val lyricsChanged = lastLyrics !== state.lyrics
        lastLyrics = state.lyrics
        var total = 0
        val lyrics = if (lyricsChanged) state.lyrics.take(1200).takeWhile {
            total += it.text.length + it.translation.length
            total <= 60_000
        }.map { MusicListeningLine(it.startMs, it.endMs, it.text, it.translation) } else null
        val credits = state.lyrics.take(20).map { it.text }
        fun credit(pattern: String): String = credits.firstNotNullOfOrNull { Regex(pattern, RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1)?.trim() }.orEmpty()
        val currentSong = song.snapshot(state.platform).copy(
            lyricist = credit("(?:作词|词作者|Lyrics by)\\s*[：:]\\s*(.+)"),
            composer = credit("(?:作曲|曲作者|Composed by)\\s*[：:]\\s*(.+)"),
        )
        val result = MusicListeningFrame(roomId, playbackId, ++sequence, System.currentTimeMillis(), currentSong,
            position, state.durationMs + state.trialStartMs, state.playing, event, lyrics,
            state.queue.take(50).map { it.snapshot(state.platform) }, state.queueIndex, state.buffering,
            lyricsReady = !state.lyricsLoading, actionVersion = 2)
        lastFrame = result
        return result
    }

    private suspend fun sync(frame: MusicListeningFrame) = transport.withLock {
        val config = withContext(Dispatchers.IO) { call("listening_config", frame.roomId) }
        mutableChatDestination.value = config.getString("chatDestination")
            ?.takeIf { it == "KOISURU" || it == "KOISURU_MUSIC" } ?: "KOISURU_MUSIC"
        mutableChatAvatarSource.value = config.getString("chatAvatarSource")
            ?.takeIf { it == "KOISURU" || it == "MUSIC_PLATFORM" } ?: "KOISURU"
        personaPlaylistStorage = config.getString("personaPlaylistStorage", "OFF")
        personaPlaylistName = config.getString("personaPlaylistName", "角色喜欢的歌").trim()
            .ifBlank { "角色喜欢的歌" }.take(80)
        personaPlaylistId = config.getString("personaPlaylistId", "").trim()
        preferOriginal = config.getBoolean("preferOriginal", true)
        allowLowQualityVersions = config.getBoolean("allowLowQualityVersions", false)
        avoidTrackKeys = config.getStringArrayList("avoidTrackKeys")?.map(String::trim)
            ?.filter(String::isNotBlank)?.toSet().orEmpty()
        if (!config.getBoolean("enabled")) {
            mutableReaction.value = null
            lastLyricsSentAt = 0L
            return@withLock
        }
        val pendingReceipts = preferences.all.filterKeys { it.startsWith("pendingResult_") }.values.take(8)
        for (raw in pendingReceipts) {
            val receipt = JSONObject(raw as String)
            val reaction = MusicListeningReaction.fromJson(receipt.getJSONObject("reaction"))
            sendReceipt(reaction, receipt)
        }
        val refreshKey = frame.roomId + frame.playbackId
        val needsLyrics = config.getBoolean("lyrics") &&
            (refreshKey != lastLyricsSong || System.currentTimeMillis() - lastLyricsSentAt > 10_000L)
        val sourceLyrics = frame.lyrics ?: if (needsLyrics && lastFrame?.playbackId == frame.playbackId) {
            var total = 0
            lastLyrics.orEmpty().take(1200).takeWhile { total += it.text.length + it.translation.length; total <= 60_000 }
                .map { MusicListeningLine(it.startMs, it.endMs, it.text, it.translation) }
        } else null
        val filtered = frame.copy(lyrics = sourceLyrics?.takeIf { config.getBoolean("lyrics") }?.map {
            if (config.getBoolean("translation")) it else it.copy(translation = "")
        })
        val result = withContext(Dispatchers.IO) { call("listening_frame", frame.roomId, Bundle().apply { putString("frame", filtered.toJson().toString()) }) }
        if (filtered.lyrics != null) {
            lastLyricsSentAt = System.currentTimeMillis()
            lastLyricsSong = refreshKey
        }
        mutableError.value = result.getString("error").orEmpty()
        val response = result.getString("reaction")?.let { MusicListeningReaction.fromJson(JSONObject(it)) }
        mutableReaction.value = response
        response?.takeIf { it.action?.status == "APPROVED" ||
            (it.action?.automatic == true && it.action.status == "PENDING") }?.let { perform(it, true) }
    }

    suspend fun perform(reaction: MusicListeningReaction, accepted: Boolean) = actionMutex.withLock {
        performAction(reaction, accepted)
    }

    private suspend fun performAction(reaction: MusicListeningReaction, accepted: Boolean) {
        val action = reaction.action ?: return
        if (!accepted) {
            val response = withContext(Dispatchers.IO) { actionCall(reaction, "DISMISSED") }
            mutableReaction.value = response.getString("reaction")?.let { MusicListeningReaction.fromJson(JSONObject(it)) }
            return
        }
        val consumed = preferences.getStringSet("consumedActions", emptySet()).orEmpty().toSet()
        if (reaction.id in consumed) {
            val receipt = preferences.getString("actionResult_${reaction.id}", null)?.let(::JSONObject)
                ?: JSONObject().put("status", "FAILED").put("resultMessage", "上次操作执行被中断，请重试")
            sendReceipt(reaction, receipt)
            return
        }
        val current = lastFrame ?: return
        if (current.roomId != reaction.roomId || current.playbackId != reaction.playbackId || reaction.expiresAt < System.currentTimeMillis()) return
        val claimedReaction = if (action.status == "APPROVED") reaction else {
            val claimed = withContext(Dispatchers.IO) { actionCall(reaction, "APPROVED") }
            claimed.getString("reaction")?.let { MusicListeningReaction.fromJson(JSONObject(it)) } ?: return
        }
        mutableReaction.value = claimedReaction
        if (claimedReaction.id != reaction.id || claimedReaction.action?.status != "APPROVED") return
        withContext(Dispatchers.IO) {
            val kept = (consumed + reaction.id).toList().takeLast(100).toSet()
            val editor = preferences.edit().putStringSet("consumedActions", kept)
            (consumed - kept).forEach { editor.remove("actionResult_$it").remove("pendingResult_$it") }
            check(editor.commit()) { "操作状态保存失败" }
        }
        var status = "EXECUTED"
        var target: MusicListeningSong? = null
        val detail = try {
            checkCurrentPlayback(reaction)
            val result = executeAction(reaction, current)
            target = result.second
            result.first
        } catch (_: TimeoutCancellationException) {
            status = "FAILED"
            "音乐操作超时，请稍后重试"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            status = "FAILED"
            error.message.orEmpty().take(500).ifBlank { "音乐操作未完成，请重试" }
        }
        val resultFrame = frame(controller.state.value)?.takeIf { it.roomId == reaction.roomId }?.copy(lyrics = null)
        val receipt = JSONObject().put("status", status).put("resultMessage", detail).put("reaction", reaction.toJson())
            .put("resultFrame", resultFrame?.toJson()).put("targetSong", target?.toJson())
        withContext(Dispatchers.IO) {
            check(preferences.edit().putString("actionResult_${reaction.id}", receipt.toString())
                .putString("pendingResult_${reaction.id}", receipt.toString()).commit())
        }
        sendReceipt(reaction, receipt)
    }

    private fun checkCurrentPlayback(reaction: MusicListeningReaction) {
        check(playbackId == reaction.playbackId && controller.playbackId == controllerPlayback) { "播放内容已变化，请重试" }
        check(store.load()?.id == reaction.roomId) { "一起听房间已变化，请重试" }
    }

    private suspend fun executeAction(reaction: MusicListeningReaction, current: MusicListeningFrame): Pair<String, MusicListeningSong?> {
        val action = requireNotNull(reaction.action)
        val state = controller.state.value
        var target: Track? = null
        val detail = when (action.kind) {
            "REPLAY", "SEEK" -> {
                check(action.positionMs in state.trialStartMs..(state.durationMs + state.trialStartMs)) { "跳转位置超出当前音源可播放的范围" }
                controller.seek(action.positionMs - state.trialStartMs)
                if (action.kind == "REPLAY") {
                    controller.resume()
                    awaitPlayback(requireNotNull(state.current))
                }
                "已跳转到${action.positionMs / 1000}秒"
            }
            "PAUSE" -> {
                controller.pause()
                check(withTimeoutOrNull(5000L) { controller.state.first { !it.playing && !it.playWhenReady } } != null) { "暂停播放未完成" }
                "已暂停播放"
            }
            "RESUME" -> {
                controller.resume()
                awaitPlayback(requireNotNull(state.current))
                "已继续播放"
            }
            "NEXT", "PREVIOUS" -> {
                val forward = action.kind == "NEXT"
                target = MusicListeningPlayerPolicy.skipTarget(
                    state,
                    forward,
                    avoidTrackKeys,
                    allowLowQualityVersions = allowLowQualityVersions,
                )
                checkNotNull(target) { "当前队列和已加载歌单中没有其他歌曲，可以先点一首歌" }
                val index = state.queue.indexOfFirst { it.id == target.id }
                if (index >= 0) {
                    controller.playAt(index, if (forward) TrackChangeDirection.NEXT else TrackChangeDirection.PREVIOUS)
                } else controller.playHistory(target)
                awaitPlayback(target)
                "已切换到《${target.title}》"
            }
            "QUEUE" -> {
                check(action.requestedByUser) { "角色自主选歌请使用当前音源点播队列外的歌曲" }
                val expected = action.targetSong ?: current.queue.getOrNull(action.queueIndex)
                val index = state.queue.indexOfFirst { it.snapshot(state.platform).key == expected?.key }
                check(index >= 0) { "指定歌曲已不在当前队列中" }
                target = state.queue[index]
                controller.playAt(index)
                awaitPlayback(target)
                "已播放《${target.title}》"
            }
            "PLAY", "PLAY_NEXT" -> {
                target = controller.requestedListeningTrack(
                    action.songTitle,
                    action.artist,
                    candidateKey = action.candidateKey,
                    blockedArtists = action.blockedArtists,
                    preferOriginal = preferOriginal,
                    allowLowQualityVersions = allowLowQualityVersions,
                    avoidTrackKeys = avoidTrackKeys,
                    allowAvoidedMatch = action.requestedByUser,
                )
                checkNotNull(target) { "当前音源搜索不到《${action.songTitle}》${action.artist.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()}，可以换个歌名或歌手重试" }
                checkCurrentPlayback(reaction)
                if (action.kind == "PLAY_NEXT") {
                    check(target.id != controller.state.value.current?.id) { "这首歌正在播放，可以使用重听操作" }
                    controller.playNext(target)
                    val updated = controller.state.value
                    check(updated.queue.getOrNull(updated.queueIndex + 1)?.id == target.id) { "添加到下一首播放未完成" }
                    "已添加《${target.title}》到下一首播放"
                } else {
                    controller.playHistory(target)
                    awaitPlayback(target)
                    "已点播《${target.title}》"
                }
            }
            "FAVORITE" -> {
                val track = state.current
                check(track != null && state.account != null && state.likedIds != null) { "请先登录当前音源后收藏歌曲" }
                if (track.id !in state.likedIds) {
                    controller.toggleLike(track)
                    val saved = withTimeoutOrNull(15_000L) {
                        controller.state.first { it.savingTrackId == null }.likedIds?.contains(track.id) == true
                    }
                    check(saved == true) { "收藏歌曲未完成，请重试" }
                }
                "已收藏当前歌曲"
            }
            "SHARED_SONG" -> "已记作共同歌曲"
            "ADD_PERSONA_PLAYLIST" -> {
                val track = state.current
                check(track != null && track.id == current.song.trackId) { "当前播放歌曲已变化，请稍后重试" }
                when (personaPlaylistStorage) {
                    "LOCAL" -> {
                        val owner = "${state.platform.name}:${personaPlaylistId.ifBlank { reaction.roomId }}"
                        val added = controller.personaPlaylists.add(owner, personaPlaylistName, track)
                        if (added) "已将《${track.title}》加入本地角色歌单「$personaPlaylistName」"
                        else "《${track.title}》已经在本地角色歌单「$personaPlaylistName」中"
                    }
                    "ACCOUNT" -> controller.addListeningTrackToAccountPlaylist(track, personaPlaylistName)
                    else -> error("角色歌单尚未启用")
                }
            }
            else -> error("当前版本暂不支持此听歌操作")
        }
        return detail to target?.snapshot(controller.state.value.platform)
    }

    private suspend fun awaitPlayback(target: Track) {
        val expected = controller.playbackId
        val state = withTimeoutOrNull(15_000L) {
            controller.state.first { controller.playbackId != expected ||
                MusicListeningPlayerPolicy.playbackFailure(it, target.id) != null }
        } ?: error("播放器启动超时，请切换音质或重试")
        check(controller.playbackId == expected) { "播放内容已变化，请重试" }
        val failure = MusicListeningPlayerPolicy.playbackFailure(state, target.id)
        check(failure == "") { failure.orEmpty().ifBlank { "播放未完成，请重试" } }
    }

    private suspend fun sendReceipt(reaction: MusicListeningReaction, receipt: JSONObject) {
        val resultFrame = receipt.optJSONObject("resultFrame")?.let(MusicListeningFrame::fromJson)
            ?.takeIf { System.currentTimeMillis() - it.capturedAt in 0L..20_000L }
        val response = withContext(Dispatchers.IO) {
            actionCall(reaction, receipt.getString("status"), resultFrame, receipt.optString("resultMessage"),
                receipt.optJSONObject("targetSong")?.let(MusicListeningSong::fromJson))
        }
        val resolved = response.getString("reaction")?.let { MusicListeningReaction.fromJson(JSONObject(it)) }
        mutableReaction.value = resolved
        if (resolved?.id == reaction.id && resolved.action?.status in setOf("EXECUTED", "FAILED", "DISMISSED")) {
            withContext(Dispatchers.IO) { check(preferences.edit().remove("pendingResult_${reaction.id}").commit()) }
        }
    }

    private fun actionCall(reaction: MusicListeningReaction, status: String,
        resultFrame: MusicListeningFrame? = null, resultMessage: String = "", targetSong: MusicListeningSong? = null): Bundle =
        call("listening_action", reaction.roomId, Bundle().apply {
            putString("reactionId", reaction.id)
            putString("status", status)
            putString("resultMessage", resultMessage.take(500))
            targetSong?.let { putString("targetSong", it.toJson().toString()) }
            resultFrame?.let { putString("resultFrame", it.copy(lyrics = null).toJson().toString()) }
        })

    private fun call(method: String, roomId: String, extras: Bundle? = null): Bundle =
        context.contentResolver.call(MusicInvitationContract.roomUri(roomId), method, roomId, extras) ?: Bundle.EMPTY

    private fun Track.snapshot(platform: MusicPlatform) = MusicListeningSong("${platform.name}:$sourceId:$sourceAudioId:$id", platform.name,
        id, title, artists, album, sourceId, sourceAudioId, coverUrl)
}
