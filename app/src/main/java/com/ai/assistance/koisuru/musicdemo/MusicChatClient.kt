package com.ai.assistance.koisuru.musicdemo

import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.json.JSONArray

internal data class MusicChatMessage(
    val id: String,
    val content: String,
    val fromUser: Boolean,
    val createdAtEpochMillis: Long,
    val segments: List<MusicChatSegment>,
)

internal data class MusicChatSegment(
    val text: String,
    val isScene: Boolean,
)

internal data class MusicChatSnapshot(
    val companionName: String,
    val messages: List<MusicChatMessage>,
    val messageCount: Int,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
) {
    companion object {
        fun fromBundle(bundle: Bundle): MusicChatSnapshot {
            val payload = JSONArray(bundle.getString("messages").orEmpty())
            val messages = List(payload.length()) { index ->
                val item = payload.getJSONObject(index)
                val content = item.optString("content")
                val rawSegments = item.optJSONArray("sceneParts")
                val segments = if (rawSegments == null || rawSegments.length() == 0) {
                    listOf(MusicChatSegment(content, isScene = false))
                } else {
                    List(rawSegments.length()) { segmentIndex ->
                        val segment = rawSegments.getJSONObject(segmentIndex)
                        MusicChatSegment(segment.optString("text"), segment.optBoolean("isScene"))
                    }.filter { it.text.isNotBlank() }
                }
                MusicChatMessage(
                    id = item.optString("id"),
                    content = content,
                    fromUser = item.optBoolean("fromUser"),
                    createdAtEpochMillis = item.optLong("createdAtEpochMillis"),
                    segments = segments,
                )
            }
            return MusicChatSnapshot(
                companionName = bundle.getString("companionName").orEmpty(),
                messages = messages,
                messageCount = bundle.getInt("messageCount", messages.size),
                startedAtEpochMillis = bundle.getLong("startedAtEpochMillis"),
                endedAtEpochMillis = bundle.getLong("endedAtEpochMillis"),
            )
        }
    }
}

internal object MusicChatClient {
    fun load(context: Context, roomId: String): MusicChatSnapshot =
        MusicChatSnapshot.fromBundle(call(context, roomId, "listening_chat"))

    fun send(context: Context, roomId: String, content: String): MusicChatSnapshot =
        MusicChatSnapshot.fromBundle(
            call(
                context,
                roomId,
                "listening_chat_send",
                Bundle().apply { putString("content", content) },
            ),
        )

    fun openKoisuru(context: Context, roomId: String) {
        val result = call(context, roomId, "listening_chat")
        val personaId = result.getString("personaId")?.takeIf(String::isNotBlank)
            ?: error("Koisuru 聊天联系人不可用")
        val conversationId = result.getString("conversationId")?.takeIf(String::isNotBlank)
            ?: error("Koisuru 聊天会话不可用")
        context.startActivity(
            Intent().setClassName(MusicPluginContract.HOST_PACKAGE, "${MusicPluginContract.HOST_PACKAGE}.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("music_chat_persona_id", personaId)
                .putExtra("music_chat_conversation_id", conversationId),
        )
    }

    private fun call(context: Context, roomId: String, method: String, extras: Bundle? = null): Bundle =
        context.contentResolver.call(MusicInvitationContract.roomUri(roomId), method, roomId, extras)
            ?: error("Koisuru 聊天连接不可用")
}
