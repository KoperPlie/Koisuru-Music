package com.ai.assistance.koisuru.musicdemo

import org.json.JSONObject

internal enum class MusicRoomStatus {
    WAITING, ACCEPTED, DECLINED, FAILED, ENDED,
}

internal data class MusicRoomSnapshot(
    val invitationId: String,
    val status: MusicRoomStatus = MusicRoomStatus.WAITING,
    val response: String = "",
    val updatedAtEpochMillis: Long = 0L,
) {
    val isClosed: Boolean
        get() = status == MusicRoomStatus.DECLINED || status == MusicRoomStatus.ENDED

    val label: String
        get() = when (status) {
            MusicRoomStatus.WAITING -> "等待角色同意"
            MusicRoomStatus.ACCEPTED -> "一起听"
            MusicRoomStatus.DECLINED -> "角色已拒绝邀请"
            MusicRoomStatus.FAILED -> "等待重试"
            MusicRoomStatus.ENDED -> "一起听已结束"
        }

    fun toJson(): JSONObject = JSONObject()
        .put("invitationId", invitationId)
        .put("status", status.name)
        .put("response", response)
        .put("updatedAtEpochMillis", updatedAtEpochMillis)

    companion object {
        fun fromJson(json: JSONObject): MusicRoomSnapshot = MusicRoomSnapshot(
            invitationId = json.getString("invitationId"),
            status = MusicRoomStatus.valueOf(json.getString("status")),
            response = json.optString("response"),
            updatedAtEpochMillis = json.optLong("updatedAtEpochMillis"),
        )
    }
}
