package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted storage for the complete QQ Music credential returned by Tencent OAuth. */
internal class QqCredentialStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("qq_music_credentials_v2", Context.MODE_PRIVATE)
    val hasCredential get() = prefs.contains(PAYLOAD)
    fun read(): String? = prefs.getString(PAYLOAD, null)?.let { encoded ->
        try {
            val parts = encoded.split('.')
            require(parts.size == 3 && parts[0] == "1")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[1], Base64.NO_WRAP)))
            cipher.updateAAD(BINDING)
            String(cipher.doFinal(Base64.decode(parts[2], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) { throw MusicApiException("QQ 音乐登录凭据无法读取，请重新登录", 401, e) }
    }
    fun save(value: String) {
        require(value.isNotBlank() && value.length <= 32768)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(BINDING)
        val payload = "1.${Base64.encodeToString(cipher.iv, Base64.NO_WRAP)}.${Base64.encodeToString(cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)}"
        check(prefs.edit().putString(PAYLOAD, payload).commit()) { "QQ 音乐登录状态无法保存" }
    }
    fun clear() { prefs.edit().remove(PAYLOAD).commit() }
    private fun key(): SecretKey = KeyStore.getInstance("AndroidKeyStore").run {
        load(null)
        (getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    private companion object {
        const val PAYLOAD = "payload"
        const val KEY_ALIAS = "koisuru_music_demo_qq_session_v2"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val BINDING = "koisuru-music-demo:qq-direct:v2".toByteArray()
    }
}
