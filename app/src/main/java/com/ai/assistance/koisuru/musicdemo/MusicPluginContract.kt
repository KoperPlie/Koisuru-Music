package com.ai.assistance.koisuru.musicdemo

/** Entry contract shared by the plugin activity and its request validation tests. */
internal object MusicPluginContract {
    const val ACTION_OPEN_PLUGIN = "com.ai.assistance.koisuru.music.action.OPEN_PLUGIN"
    const val EXTRA_PROTOCOL_VERSION = "com.ai.assistance.koisuru.music.extra.PROTOCOL_VERSION"
    const val PROTOCOL_VERSION = 1
    const val HOST_PACKAGE = "com.ai.assistance.koisuru"
    const val ACTION_RETURN_FROM_QQ = "com.ai.assistance.koisuru.music.action.RETURN_FROM_QQ"
    const val EXTRA_NAVIGATION_SESSION = "com.ai.assistance.koisuru.music.extra.NAVIGATION_SESSION"

    fun accepts(action: String?, protocolVersion: Int, callingPackage: String?): Boolean =
        action == ACTION_OPEN_PLUGIN &&
            protocolVersion == PROTOCOL_VERSION &&
            callingPackage == HOST_PACKAGE

    fun acceptsReturn(action: String?, session: String?, expectedSession: String?): Boolean =
        action == ACTION_RETURN_FROM_QQ && !expectedSession.isNullOrBlank() && session == expectedSession
}
