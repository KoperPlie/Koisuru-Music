package com.ai.assistance.koisuru.musicdemo

import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import java.io.File
import java.util.UUID

/** Keeps the invited contact available to both standalone and plugin player activities. */
internal class ListeningTogetherStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("listening_together", Context.MODE_PRIVATE)
    private val directory = File(context.applicationContext.filesDir, "listening_together")

    fun load(): MusicInvitation? = try {
        preferences.getString("invitation", null)?.let(MusicInvitationJsonCodec::decode)
            ?.takeIf { it.companionId.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    fun save(invitation: MusicInvitation, receipt: Intent? = null) = synchronized(preferences) {
        require(invitation.companionId.isNotBlank())
        if (receipt != null) {
            writeAvatar(userAvatarFile(), receipt.getByteArrayExtra(MusicInvitationContract.EXTRA_USER_AVATAR))
            writeAvatar(companionAvatarFile(invitation.companionId), receipt.getByteArrayExtra(MusicInvitationContract.EXTRA_COMPANION_AVATAR))
        }
        check(preferences.edit().putString("invitation", MusicInvitationJsonCodec.encode(invitation).toString()).commit())
    }

    fun loadRoom(id: String): MusicRoomSnapshot = try {
        preferences.getString("room", null)?.let { MusicRoomSnapshot.fromJson(org.json.JSONObject(it)) }
            ?.takeIf { it.invitationId == id } ?: MusicRoomSnapshot(id)
    } catch (_: Exception) {
        MusicRoomSnapshot(id)
    }

    fun saveRoom(snapshot: MusicRoomSnapshot) = synchronized(preferences) {
        if (load()?.id == snapshot.invitationId) {
            check(preferences.edit().putString("room", snapshot.toJson().toString()).commit())
        }
    }

    fun clearIfMatches(invitationId: String) = synchronized(preferences) {
        if (load()?.id == invitationId) clear()
    }

    fun clear() = synchronized(preferences) {
        check(preferences.edit().remove("invitation").remove("room").commit())
    }

    fun userAvatar(): String? = userAvatarFile().takeIf(File::isFile)?.toURI()?.toString()

    fun companionAvatar(companionId: String): String? = companionAvatarFile(companionId).takeIf(File::isFile)?.toURI()?.toString()

    private fun userAvatarFile() = File(directory, "user.jpg")

    private fun companionAvatarFile(id: String) = File(directory, "${UUID.nameUUIDFromBytes(id.toByteArray(Charsets.UTF_8))}.jpg")

    private fun writeAvatar(file: File, data: ByteArray?) {
        val atomic = AtomicFile(file)
        if (data == null || data.isEmpty() || data.size > 65_536) {
            atomic.delete()
            return
        }
        check(directory.isDirectory || directory.mkdirs())
        val output = atomic.startWrite()
        try {
            output.write(data)
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }
}
