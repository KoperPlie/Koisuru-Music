package com.ai.assistance.koisuru.musicdemo.data

import org.junit.Assert.assertEquals
import org.junit.Test

class QqOAuthCredentialTest {
    @Test
    fun acceptsTheWechatMusicKeyWireNameAndNormalizesStoredAliases() {
        val credential = normalizeQqOAuthCredential(
            mapOf("uin" to 123456789, "musicKey" to "wechat-session-key"),
            loginType = 1,
        )

        assertEquals("123456789", credential["str_musicid"])
        assertEquals("123456789", credential["musicid"])
        assertEquals("wechat-session-key", credential["musickey"])
        assertEquals("wechat-session-key", credential["qqmusic_key"])
        assertEquals(1, credential["loginType"])
    }
}
