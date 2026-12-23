package com.ai.assistance.koisuru.musicdemo

/** Entry contract shared by the plugin activity and its request validation tests. */
internal object MusicPluginContract {
    const val ACTION_OPEN_PLUGIN = "com.ai.assistance.koisuru.music.action.OPEN_PLUGIN"
    const val EXTRA_PROTOCOL_VERSION = "com.ai.assistance.koisuru.music.extra.PROTOCOL_VERSION"
    const val PROTOCOL_VERSION = 1
    const val HOST_PACKAGE = "com.ai.assistance.koisuru"

    fun accepts(action: String?, protocolVersion: Int, callingPackage: String?): Boolean =
        action == ACTION_OPEN_PLUGIN &&
            protocolVersion == PROTOCOL_VERSION &&
            callingPackage == HOST_PACKAGE
}
