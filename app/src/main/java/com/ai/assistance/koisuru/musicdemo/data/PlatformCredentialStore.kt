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

/** Small device-local encrypted store for provider sessions. */
internal class PlatformCredentialStore(
    context: Context,
    private val preferencesName: String,
    private val keyAlias: String,
    private val binding: String,
) {
    private val preferences = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    val hasCredential: Boolean get() = preferences.contains(PAYLOAD)

    @Synchronized
    fun read(): String? = preferences.getString(PAYLOAD, null)?.let { encoded ->
        try {
            val parts = encoded.split('.')
            require(parts.size == 3 && parts[0] == "1")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[1], Base64.NO_WRAP)))
            cipher.updateAAD(binding.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(Base64.decode(parts[2], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (error: Exception) {
            throw MusicApiException("音乐平台登录凭据无法读取，请退出后重新登录", 401, error)
        }
    }

    @Synchronized
    fun save(value: String) {
        require(value.isNotBlank() && value.length <= 64 * 1024) { "登录凭据内容无效" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(binding.toByteArray(Charsets.UTF_8))
        val payload = "1.${Base64.encodeToString(cipher.iv, Base64.NO_WRAP)}.${Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)}"
        check(preferences.edit().putString(PAYLOAD, payload).commit()) { "登录状态无法保存，请检查设备存储空间" }
    }

    fun clear() { preferences.edit().remove(PAYLOAD).commit() }

    private fun key(): SecretKey = KeyStore.getInstance("AndroidKeyStore").run {
        load(null)
        (getKey(keyAlias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    private companion object { const val PAYLOAD = "payload"; const val TRANSFORMATION = "AES/GCM/NoPadding" }
}
