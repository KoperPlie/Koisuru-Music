package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A device-local, authenticated-encryption store for the official website session. */
internal class CredentialStore(context: Context) {
    private val preferences = (context.applicationContext ?: context)
        .getSharedPreferences("netease_credentials_v1", Context.MODE_PRIVATE)

    @get:Synchronized
    val hasCredential: Boolean
        get() = !preferences.getBoolean(REVOKED, false) && preferences.contains(PAYLOAD)

    @Synchronized
    fun read(): String? {
        if (!hasCredential) return null
        val stored = preferences.getString(PAYLOAD, null) ?: return null
        return try {
            val fields = stored.split('.')
            require(fields.size == 3 && fields[0] == "1")
            val iv = Base64.decode(fields[1], Base64.NO_WRAP)
            require(iv.size == 12)
            val ciphertext = Base64.decode(fields[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: throw GeneralSecurityException(), GCMParameterSpec(128, iv))
            cipher.updateAAD(BINDING)
            val bytes = cipher.doFinal(ciphertext)
            try {
                bytes.toString(Charsets.UTF_8)
            } finally {
                bytes.fill(0)
            }
        } catch (error: GeneralSecurityException) {
            throw IOException("登录凭据无法读取，请退出后重新登录", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("登录凭据已损坏，请退出后重新登录", error)
        }
    }

    @Synchronized
    fun save(value: String) {
        require(value.isNotBlank() && value.length <= 32768) { "登录凭据内容无效" }
        if (!preferences.edit().putBoolean(REVOKED, true).commit()) {
            throw IOException("登录状态无法保存，请检查设备存储空间后重试")
        }
        val bytes = value.toByteArray(Charsets.UTF_8)
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
            cipher.updateAAD(BINDING)
            val encoded = "1.${Base64.encodeToString(cipher.iv, Base64.NO_WRAP)}.${Base64.encodeToString(cipher.doFinal(bytes), Base64.NO_WRAP)}"
            if (!preferences.edit().putString(PAYLOAD, encoded).putBoolean(REVOKED, false).commit()) {
                throw IOException("登录状态无法保存，请检查设备存储空间后重新登录")
            }
        } catch (error: GeneralSecurityException) {
            throw IOException("设备安全存储不可用，请稍后重新登录", error)
        } finally {
            bytes.fill(0)
        }
    }

    @Synchronized
    fun clear() {
        val revoked = preferences.edit().putBoolean(REVOKED, true).commit()
        val removed = preferences.edit().remove(PAYLOAD).commit()
        if (!removed) {
            throw IOException(
                if (revoked) "已退出登录，旧凭据清理失败，请重试清理"
                else "登录凭据无法完整清理，请检查设备存储空间后重试退出登录",
            )
        }
    }

    private fun existingKey(): SecretKey? = KeyStore.getInstance("AndroidKeyStore").run {
        load(null)
        getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun createKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        generateKey()
    }

    private companion object {
        const val PAYLOAD = "payload"
        const val REVOKED = "revoked"
        const val KEY_ALIAS = "koisuru_music_demo_netease_session_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val BINDING = "koisuru-music-demo:https://music.163.com:v1".toByteArray(Charsets.UTF_8)
    }
}
