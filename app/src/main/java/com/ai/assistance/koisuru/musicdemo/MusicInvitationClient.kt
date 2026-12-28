package com.ai.assistance.koisuru.musicdemo

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.json.JSONObject

internal object MusicInvitationClient {
    private val component = ComponentName(MusicPluginContract.HOST_PACKAGE,
        "${MusicPluginContract.HOST_PACKAGE}.music.MusicInvitationActivity")

    @Suppress("DEPRECATION")
    fun inviteIntent(context: Context, invitation: MusicInvitation): Intent {
        val info = try {
            context.packageManager.getActivityInfo(component, PackageManager.GET_META_DATA)
        } catch (_: PackageManager.NameNotFoundException) {
            throw ActivityNotFoundException("请先安装支持一起听邀请的最新版 Koisuru")
        }
        if (!info.enabled || !info.applicationInfo.enabled || !info.exported ||
            info.metaData?.getInt(MusicInvitationContract.METADATA_API_VERSION) != MusicInvitationContract.API_VERSION
        ) {
            throw ActivityNotFoundException("请更新并启用 Koisuru 后重试")
        }
        return Intent(MusicInvitationContract.ACTION_INVITE).setComponent(component)
            .putExtra(MusicPluginContract.EXTRA_PROTOCOL_VERSION, MusicInvitationContract.API_VERSION)
            .putExtra(MusicInvitationContract.EXTRA_INVITATION, MusicInvitationJsonCodec.encode(invitation).toString())
    }

    fun observeRoom(context: Context, invitationId: String) = callbackFlow {
        val resolver = context.contentResolver
        val uri = MusicInvitationContract.roomUri(invitationId)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        resolver.registerContentObserver(uri, false, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate().map {
        context.contentResolver.query(MusicInvitationContract.roomUri(invitationId), null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) MusicRoomSnapshot.fromJson(JSONObject(cursor.getString(cursor.getColumnIndexOrThrow("snapshot"))))
            else null
        } ?: MusicRoomSnapshot(invitationId, MusicRoomStatus.ENDED, "此邀请已失效，请重新邀请")
    }.flowOn(Dispatchers.IO)

    fun roomAction(context: Context, invitationId: String, action: String): MusicRoomSnapshot {
        val result = context.contentResolver.call(MusicInvitationContract.roomUri(invitationId), action, invitationId, null)
        val payload = result?.getString("snapshot") ?: error("一起听房间不可用，请重新邀请")
        return MusicRoomSnapshot.fromJson(JSONObject(payload))
    }
}
