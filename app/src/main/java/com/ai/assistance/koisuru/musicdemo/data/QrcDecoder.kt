package com.ai.assistance.koisuru.musicdemo.data

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** QQ Music's private 3DES-like QRC codec, ported from the local AMLL decoder. */
internal object QrcDecoder {
    private const val MASK32 = 0xffffffffL
    private const val MASK28 = 0xfffffff0L
    private val keys = arrayOf(
        "!@#)(*$%".toByteArray(Charsets.UTF_8),
        "123ZXC!@".toByteArray(Charsets.UTF_8),
        "!@#)(NHL".toByteArray(Charsets.UTF_8),
    )
    private val sBoxes by lazy { arrayOf(SBOX1, SBOX2, SBOX3, SBOX4, SBOX5, SBOX6, SBOX7, SBOX8) }

    /** Accepts the hexadecimal payload used by QQ and returns the XML/QRC plaintext. */
    fun decryptHex(hex: String): String? {
        val clean = hex.trim().replace(Regex("\\s+"), "")
        if (clean.length < 16 || clean.length % 2 != 0 || !clean.matches(Regex("[0-9a-fA-F]+"))) return null
        val encrypted = ByteArray(clean.length / 2)
        for (i in encrypted.indices) encrypted[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        if (encrypted.size % 8 != 0) return null
        return runCatching {
            val first = cryptAll(encrypted, schedule(keys[2], decrypt = true))
            val second = cryptAll(first, schedule(keys[1], decrypt = false))
            val plain = cryptAll(second, schedule(keys[0], decrypt = true))
            inflate(plain)
        }.getOrNull()?.let { bytes ->
            val withoutBom = if (bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) {
                bytes.copyOfRange(3, bytes.size)
            } else bytes
            withoutBom.toString(Charsets.UTF_8)
        }
    }

    private fun cryptAll(data: ByteArray, key: IntArray): ByteArray {
        val result = ByteArray(data.size)
        for (offset in data.indices step 8) cryptBlock(data, offset, result, offset, key)
        return result
    }

    private fun cryptBlock(input: ByteArray, inputOffset: Int, output: ByteArray, outputOffset: Int, key: IntArray) {
        var value = 0L
        repeat(8) { value = (value shl 8) or (input[inputOffset + it].toLong() and 0xffL) }
        val initial = permute(value, IP_RULE)
        var left = (initial ushr 32).toInt()
        var right = initial.toInt()
        repeat(15) {
            val oldRight = right
            right = (left xor f(right, key[it * 2], key[it * 2 + 1]))
            left = oldRight
        }
        left = left xor f(right, key[30], key[31])
        val finalValue = permute(((left.toLong() and MASK32) shl 32) or (right.toLong() and MASK32), INV_IP_RULE)
        repeat(8) { output[outputOffset + it] = (finalValue ushr (56 - it * 8)).toByte() }
    }

    private fun f(state: Int, keyHigh: Int, keyLow: Int): Int {
        var expanded = 0L
        E_BOX_TABLE.forEach { position -> expanded = (expanded shl 1) or (((state.toLong() and MASK32) ushr (32 - position)) and 1L) }
        val mixed = expanded xor ((keyHigh.toLong() and 0xffffffL) shl 24) xor (keyLow.toLong() and 0xffffffL)
        var substituted = 0
        repeat(8) { index ->
            val six = ((mixed ushr (42 - index * 6)) and 0x3fL).toInt()
            val boxIndex = (six and 0x20) or ((six and 0x1f) ushr 1) or ((six and 1) shl 4)
            substituted = (substituted shl 4) or sBoxes[index][boxIndex]
        }
        var output = 0
        P_BOX.forEachIndexed { index, source ->
            if ((substituted and (1 shl (32 - source))) != 0) output = output or (1 shl (31 - index))
        }
        return output
    }

    private fun schedule(keyBytes: ByteArray, decrypt: Boolean): IntArray {
        var c = permuteKey(keyBytes, KEY_PERM_C) shl 4
        var d = permuteKey(keyBytes, KEY_PERM_D) shl 4
        val result = IntArray(32)
        KEY_RND_SHIFT.forEachIndexed { round, amount ->
            c = rotate28(c, amount)
            d = rotate28(d, amount)
            val target = if (decrypt) 15 - round else round
            var subkey = 0L
            KEY_COMPRESSION.forEachIndexed { index, position ->
                val bit = if (position < 28) (c ushr (31 - position)) and 1L else (d ushr (31 - (position - 27))) and 1L
                if (bit != 0L) subkey = subkey or (1L shl (47 - index))
            }
            result[target * 2] = ((subkey ushr 24) and 0xffffffL).toInt()
            result[target * 2 + 1] = (subkey and 0xffffffL).toInt()
        }
        return result
    }

    private fun permuteKey(key: ByteArray, table: IntArray): Long {
        var result = 0L
        var mask = 1L shl (table.size - 1)
        table.forEach { position ->
            val word = position ushr 5
            val bitInWord = position and 31
            val byteInWord = bitInWord ushr 3
            val bitInByte = bitInWord and 7
            val byteIndex = word * 4 + 3 - byteInWord
            if (((key[byteIndex].toInt() ushr (7 - bitInByte)) and 1) != 0) result = result or mask
            mask = mask ushr 1
        }
        return result
    }

    private fun rotate28(value: Long, amount: Int): Long {
        val normalized = value and MASK28
        return ((normalized shl amount) or (normalized ushr (28 - amount))) and MASK28
    }

    private fun permute(value: Long, rule: IntArray): Long {
        var result = 0L
        rule.forEach { position -> result = (result shl 1) or ((value ushr (64 - position)) and 1L) }
        return result
    }

    private fun inflate(input: ByteArray): ByteArray {
        val inflater = Inflater()
        inflater.setInput(input)
        val output = ByteArrayOutputStream(input.size * 2)
        val buffer = ByteArray(4096)
        try {
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) output.write(buffer, 0, count)
                else if (inflater.needsDictionary() || inflater.needsInput()) break
            }
            if (!inflater.finished()) throw DataFormatException("QRC zlib stream is incomplete")
            return output.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private val SBOX1 = intArrayOf(14, 4, 13, 1, 2, 15, 11, 8, 3, 10, 6, 12, 5, 9, 0, 7, 0, 15, 7, 4, 14, 2, 13, 1, 10, 6, 12, 11, 9, 5, 3, 8, 4, 1, 14, 8, 13, 6, 2, 11, 15, 12, 9, 7, 3, 10, 5, 0, 15, 12, 8, 2, 4, 9, 1, 7, 5, 11, 3, 14, 10, 0, 6, 13)
    private val SBOX2 = intArrayOf(15, 1, 8, 14, 6, 11, 3, 4, 9, 7, 2, 13, 12, 0, 5, 10, 3, 13, 4, 7, 15, 2, 8, 15, 12, 0, 1, 10, 6, 9, 11, 5, 0, 14, 7, 11, 10, 4, 13, 1, 5, 8, 12, 6, 9, 3, 2, 15, 13, 8, 10, 1, 3, 15, 4, 2, 11, 6, 7, 12, 0, 5, 14, 9)
    private val SBOX3 = intArrayOf(10, 0, 9, 14, 6, 3, 15, 5, 1, 13, 12, 7, 11, 4, 2, 8, 13, 7, 0, 9, 3, 4, 6, 10, 2, 8, 5, 14, 12, 11, 15, 1, 13, 6, 4, 9, 8, 15, 3, 0, 11, 1, 2, 12, 5, 10, 14, 7, 1, 10, 13, 0, 6, 9, 8, 7, 4, 15, 14, 3, 11, 5, 2, 12)
    private val SBOX4 = intArrayOf(7, 13, 14, 3, 0, 6, 9, 10, 1, 2, 8, 5, 11, 12, 4, 15, 13, 8, 11, 5, 6, 15, 0, 3, 4, 7, 2, 12, 1, 10, 14, 9, 10, 6, 9, 0, 12, 11, 7, 13, 15, 1, 3, 14, 5, 2, 8, 4, 3, 15, 0, 6, 10, 10, 13, 8, 9, 4, 5, 11, 12, 7, 2, 14)
    private val SBOX5 = intArrayOf(2, 12, 4, 1, 7, 10, 11, 6, 8, 5, 3, 15, 13, 0, 14, 9, 14, 11, 2, 12, 4, 7, 13, 1, 5, 0, 15, 10, 3, 9, 8, 6, 4, 2, 1, 11, 10, 13, 7, 8, 15, 9, 12, 5, 6, 3, 0, 14, 11, 8, 12, 7, 1, 14, 2, 13, 6, 15, 0, 9, 10, 4, 5, 3)
    private val SBOX6 = intArrayOf(12, 1, 10, 15, 9, 2, 6, 8, 0, 13, 3, 4, 14, 7, 5, 11, 10, 15, 4, 2, 7, 12, 9, 5, 6, 1, 13, 14, 0, 11, 3, 8, 9, 14, 15, 5, 2, 8, 12, 3, 7, 0, 4, 10, 1, 13, 11, 6, 4, 3, 2, 12, 9, 5, 15, 10, 11, 14, 1, 7, 6, 0, 8, 13)
    private val SBOX7 = intArrayOf(4, 11, 2, 14, 15, 0, 8, 13, 3, 12, 9, 7, 5, 10, 6, 1, 13, 0, 11, 7, 4, 9, 1, 10, 14, 3, 5, 12, 2, 15, 8, 6, 1, 4, 11, 13, 12, 3, 7, 14, 10, 15, 6, 8, 0, 5, 9, 2, 6, 11, 13, 8, 1, 4, 10, 7, 9, 5, 0, 15, 14, 2, 3, 12)
    private val SBOX8 = intArrayOf(13, 2, 8, 4, 6, 15, 11, 1, 10, 9, 3, 14, 5, 0, 12, 7, 1, 15, 13, 8, 10, 3, 7, 4, 12, 5, 6, 11, 0, 14, 9, 2, 7, 11, 4, 1, 9, 12, 14, 2, 0, 6, 10, 13, 15, 3, 5, 8, 2, 1, 14, 7, 4, 10, 8, 13, 15, 12, 9, 0, 3, 5, 6, 11)
    private val P_BOX = intArrayOf(16, 7, 20, 21, 29, 12, 28, 17, 1, 15, 23, 26, 5, 18, 31, 10, 2, 8, 24, 14, 32, 27, 3, 9, 19, 13, 30, 6, 22, 11, 4, 25)
    private val E_BOX_TABLE = intArrayOf(32, 1, 2, 3, 4, 5, 4, 5, 6, 7, 8, 9, 8, 9, 10, 11, 12, 13, 12, 13, 14, 15, 16, 17, 16, 17, 18, 19, 20, 21, 20, 21, 22, 23, 24, 25, 24, 25, 26, 27, 28, 29, 28, 29, 30, 31, 32, 1)
    private val KEY_RND_SHIFT = intArrayOf(1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1)
    private val KEY_PERM_C = intArrayOf(56, 48, 40, 32, 24, 16, 8, 0, 57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35)
    private val KEY_PERM_D = intArrayOf(62, 54, 46, 38, 30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 60, 52, 44, 36, 28, 20, 12, 4, 27, 19, 11, 3)
    private val KEY_COMPRESSION = intArrayOf(13, 16, 10, 23, 0, 4, 2, 27, 14, 5, 20, 9, 22, 18, 11, 3, 25, 7, 15, 6, 26, 19, 12, 1, 40, 51, 30, 36, 46, 54, 29, 39, 50, 44, 32, 47, 43, 48, 38, 55, 33, 52, 45, 41, 49, 35, 28, 31)
    private val IP_RULE = intArrayOf(34, 42, 50, 58, 2, 10, 18, 26, 36, 44, 52, 60, 4, 12, 20, 28, 38, 46, 54, 62, 6, 14, 22, 30, 40, 48, 56, 64, 8, 16, 24, 32, 33, 41, 49, 57, 1, 9, 17, 25, 35, 43, 51, 59, 3, 11, 19, 27, 37, 45, 53, 61, 5, 13, 21, 29, 39, 47, 55, 63, 7, 15, 23, 31)
    private val INV_IP_RULE = intArrayOf(37, 5, 45, 13, 53, 21, 61, 29, 38, 6, 46, 14, 54, 22, 62, 30, 39, 7, 47, 15, 55, 23, 63, 31, 40, 8, 48, 16, 56, 24, 64, 32, 33, 1, 41, 9, 49, 17, 57, 25, 34, 2, 42, 10, 50, 18, 58, 26, 35, 3, 43, 11, 51, 19, 59, 27, 36, 4, 44, 12, 52, 20, 60, 28)
}
