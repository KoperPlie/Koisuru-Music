package com.ai.assistance.koisuru.musicdemo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicPluginContractTest {
    @Test
    fun acceptsSupportedHostRequest() {
        assertTrue(MusicPluginContract.accepts(
            MusicPluginContract.ACTION_OPEN_PLUGIN, 1, MusicPluginContract.HOST_PACKAGE,
        ))
    }

    @Test
    fun rejectsMissingOrUnsupportedProtocol() {
        listOf(-1, 0, 2, Int.MAX_VALUE).forEach { version ->
            assertFalse(MusicPluginContract.accepts(
                MusicPluginContract.ACTION_OPEN_PLUGIN, version, MusicPluginContract.HOST_PACKAGE,
            ))
        }
    }

    @Test
    fun rejectsMissingOrDifferentCaller() {
        listOf(null, "", "com.example.other", "com.ai.assistance.koisuru.musicdemo").forEach { caller ->
            assertFalse(MusicPluginContract.accepts(MusicPluginContract.ACTION_OPEN_PLUGIN, 1, caller))
        }
    }

    @Test
    fun rejectsMissingOrDifferentAction() {
        listOf(null, "", "android.intent.action.MAIN").forEach { action ->
            assertFalse(MusicPluginContract.accepts(action, 1, MusicPluginContract.HOST_PACKAGE))
        }
    }
}
