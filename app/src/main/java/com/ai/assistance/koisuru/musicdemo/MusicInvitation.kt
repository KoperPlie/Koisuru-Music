package com.ai.assistance.koisuru.musicdemo

import java.net.URI
import java.util.UUID

/** A durable song snapshot. Playback URLs and account credentials never enter chat history. */
data class MusicInvitation(
    val id: String,
    val platform: String,
    val trackId: Long,
    val sourceId: String = "",
    val sourceAudioId: String = "",
    val title: String,
    val artists: String = "",
    val album: String = "",
    val coverUrl: String = "",
    val durationMs: Long = 0L,
    val companionId: String = "",
    val companionName: String = "",
) {
    val messageText: String
        get() = "邀请你一起听《$title》" + artists.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()

    fun validated(): MusicInvitation = apply {
        require(id.length == 36 && UUID.fromString(id).toString() == id) { "邀请编号无效" }
        require(platform in setOf("NETEASE", "QQ", "QISHUI", "KUGOU")) { "音乐平台无效" }
        require(title.isNotBlank() && title.length <= 2048) { "歌曲名称无效" }
        require(artists.length <= 2048 && album.length <= 2048) { "歌曲信息过长" }
        require(sourceId.length <= 512 && sourceAudioId.length <= 512) { "歌曲编号过长" }
        require(durationMs >= 0L) { "歌曲时长无效" }
        require(coverUrl.length <= 4096) { "封面地址过长" }
        if (coverUrl.isNotBlank()) {
            val cover = URI(coverUrl)
            require(cover.scheme in setOf("https", "http") && !cover.host.isNullOrBlank() && cover.userInfo == null) {
                "封面地址无效"
            }
        }
        require(companionId.isEmpty() || companionId.matches(Regex("[A-Za-z0-9._-]{1,128}"))) { "联系人编号无效" }
        require(companionName.length <= 256) { "联系人名称过长" }
    }
}
