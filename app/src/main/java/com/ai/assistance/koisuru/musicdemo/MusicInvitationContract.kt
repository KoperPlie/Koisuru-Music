package com.ai.assistance.koisuru.musicdemo

internal object MusicInvitationContract {
    const val ACTION_INVITE = "com.ai.assistance.koisuru.music.action.INVITE_CONTACT"
    const val EXTRA_INVITATION = "com.ai.assistance.koisuru.music.extra.INVITATION"
    const val EXTRA_USER_AVATAR = "com.ai.assistance.koisuru.music.extra.USER_AVATAR"
    const val EXTRA_COMPANION_AVATAR = "com.ai.assistance.koisuru.music.extra.COMPANION_AVATAR"
    const val EXTRA_ERROR = "com.ai.assistance.koisuru.music.extra.ERROR"
    const val API_VERSION = 2
    const val EXTRA_ROOM_STATE = "com.ai.assistance.koisuru.music.extra.ROOM_STATE"
    const val ROOM_AUTHORITY = "com.ai.assistance.koisuru.musicrooms"

    fun roomUri(id: String): android.net.Uri = android.net.Uri.parse("content://$ROOM_AUTHORITY/rooms/$id")
    const val METADATA_API_VERSION = "com.ai.assistance.koisuru.music.INVITATION_API_VERSION"

}
