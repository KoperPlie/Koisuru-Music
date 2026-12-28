package com.ai.assistance.koisuru.musicdemo.data

import java.math.BigInteger
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Encodes a NetEase WebAPI request using the same two-layer AES and RSA scheme as the official web client. */
internal object NeteaseWeapi {
    private const val BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private const val RSA_MODULUS =
        "e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b725152b3ab17a876aea8a5aa76d2e417629ec4ee341f56135fccf695280104e0312ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10b424d813cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db0a22b8e7"
    private val iv = "0102030405060708".toByteArray(Charsets.UTF_8)
    private val presetKey = "0CoJUm6Qyw8W8jud".toByteArray(Charsets.UTF_8)
    private val rsaModulus = BigInteger(RSA_MODULUS, 16)
    private val rsaExponent = BigInteger.valueOf(65537)
    private val random = SecureRandom()

    fun encode(json: String): List<Pair<String, String>> {
        val secretKey = ByteArray(16) { BASE62[random.nextInt(BASE62.length)].code.toByte() }
        val firstLayer = Base64.getEncoder().encodeToString(aesCbc(json.toByteArray(Charsets.UTF_8), presetKey))
        val params = Base64.getEncoder().encodeToString(aesCbc(firstLayer.toByteArray(Charsets.UTF_8), secretKey))
        val encryptedSecretKey = BigInteger(1, secretKey.reversedArray())
            .modPow(rsaExponent, rsaModulus)
            .toString(16)
            .padStart(256, '0')
        return listOf("params" to params, "encSecKey" to encryptedSecretKey)
    }

    private fun aesCbc(data: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }
}
