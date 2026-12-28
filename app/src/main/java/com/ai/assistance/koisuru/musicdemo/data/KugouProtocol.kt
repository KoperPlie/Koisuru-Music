package com.ai.assistance.koisuru.musicdemo.data

import android.util.Base64
import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** KuGouMusicApi wire encryption using Android's JCA providers. */
internal object KugouProtocol {
    const val APP_ID = "1005"
    const val CLIENT_VERSION = "20489"
    const val CONCEPT_APP_ID = "3116"
    const val CONCEPT_CLIENT_VERSION = "11440"
    private const val APP_KEY = "OIlwieks28dk2k092lksi2UIkp"
    private const val CONCEPT_APP_KEY = "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"
    private const val WEB_KEY = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
    private const val PUBLIC_KEY = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDIAG7QOELSYoIJvTFJhMpe1s/gbjDJX51HBNnEl5HXqTW6lQ7LC8jr9fWZTwusknp+sVGzwd40MwP6U5yDE27M/X1+UR4tvOGOqp94TJtQ1EPnWGWXngpeIW5GxoQGao1rmYWAu6oi1z9XkChrsUdC6DJE5E221wf/4WLFxwAtRQIDAQAB"
    private val publicKey by lazy {
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.decode(PUBLIC_KEY, Base64.DEFAULT)))
    }
    private val random = SecureRandom()

    fun randomString(length: Int): String {
        val alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        return buildString { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }
    }

    fun md5(value: String): String = MessageDigest.getInstance("MD5")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun signature(params: Map<String, String>, body: String, web: Boolean = false, concept: Boolean = false): String {
        val salt = when {
            web -> WEB_KEY
            concept -> CONCEPT_APP_KEY
            else -> APP_KEY
        }
        return md5(salt + params.toSortedMap().entries.joinToString("") { "${it.key}=${it.value}" } + body + salt)
    }

    fun parameterKey(time: Long): String = md5(APP_ID + APP_KEY + CLIENT_VERSION + time)

    fun streamKey(hash: String, mid: String, userId: String, concept: Boolean = false): String {
        val salt = if (concept) "185672dd44712f60bb1736df5a377e82" else "57ae12eb6890223e355ccfcb74edf70d"
        val appId = if (concept) CONCEPT_APP_ID else APP_ID
        return md5(hash + salt + appId + mid + userId)
    }

    fun rsa(value: JSONObject, padded: Boolean = false): String {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(if (padded) "RSA/ECB/PKCS1Padding" else "RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        val input = if (padded) bytes else ByteArray(128).apply {
            require(bytes.size <= size) { "酷狗认证参数过长" }
            bytes.copyInto(this)
        }
        return cipher.doFinal(input).joinToString("") { "%02X".format(it.toInt() and 0xff) }
    }

    fun aes(bytes: ByteArray, key: String, iv: String, decrypt: Boolean = false): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(if (decrypt) Cipher.DECRYPT_MODE else Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"), IvParameterSpec(iv.toByteArray(Charsets.UTF_8)))
        return cipher.doFinal(bytes)
    }

    fun loginParameters(value: JSONObject, sessionKey: String): String {
        val key = md5(sessionKey)
        return aes(value.toString().toByteArray(Charsets.UTF_8), key, key.takeLast(16))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun loginResponse(value: String, sessionKey: String): String {
        require(value.length % 2 == 0) { "酷狗认证返回格式无效" }
        val bytes = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val key = md5(sessionKey)
        return aes(bytes, key, key.takeLast(16), decrypt = true).toString(Charsets.UTF_8)
    }
}
