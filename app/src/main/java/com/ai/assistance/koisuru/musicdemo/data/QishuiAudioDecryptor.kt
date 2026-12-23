package com.ai.assistance.koisuru.musicdemo.data

import android.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * CENC (cenc-aes-ctr) decryption for Qishui track_v2 audio.
 *
 * Ported from qsyy/app/bridge/lib/cenc.js (itself based on the official
 * QiShuiMusicPlugins restore cache code and qishui-api's audioDecryptor).
 * The signed PC `track_v2` response embeds a per-track `spade_a` token that
 * decodes to an AES-128 key; samples in the MP4 are encrypted with AES-CTR and
 * described by senc/tenc. After decrypting the samples we rename the encryption
 * boxes in place so ExoPlayer can open the resulting regular M4A file.
 */
internal object QishuiAudioDecryptor {
    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "udta")
    private val DROP = setOf("sinf", "senc", "saio", "saiz", "pssh")

    fun decodeSpadeA(spadeA: String): ByteArray {
        val bytes = Base64.decode(spadeA.trim(), Base64.DEFAULT)
        val length = bytes.size
        if (length < 3) error("spade_a too short")
        val paddingLength =
            ((bytes[0].toInt() and 0xff) xor (bytes[1].toInt() and 0xff) xor (bytes[2].toInt() and 0xff)) - 48
        if (paddingLength < 0 || length < paddingLength + 2) error("spade_a padding invalid")
        val inner = bytes.copyOfRange(1, length - paddingLength)
        val decoded = decryptSpadeInner(inner)
        if (decoded.isEmpty()) error("spade_a empty")
        val skipBytes = decodeBase36(decoded[0].toInt() and 0xff)
        val endIndex = inner.size - skipBytes
        if (endIndex < 1 || endIndex > decoded.size) error("spade_a length invalid")
        val key = String(decoded, 1, endIndex - 1, Charsets.UTF_8).trim()
        if (!Regex("^[0-9a-fA-F]{32}$").matches(key)) error("spade_a did not decode to an AES-128 key")
        return ByteArray(16) { index -> key.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    private fun decodeBase36(codePoint: Int): Int = when (codePoint) {
        in 48..57 -> codePoint - 48
        in 97..122 -> codePoint - 97 + 10
        else -> 0xff
    }

    private fun decryptSpadeInner(inner: ByteArray): ByteArray {
        val result = ByteArray(inner.size)
        for (index in inner.indices) {
            val bufferByte = when (index) {
                0 -> 0xfa
                1 -> 0x55
                else -> inner[index - 2].toInt() and 0xff
            }
            var value = ((inner[index].toInt() and 0xff) xor bufferByte) - Integer.bitCount(index) - 21
            while (value < 0) value += 0xff
            result[index] = (value and 0xff).toByte()
        }
        return result
    }

    fun decryptMp4(input: ByteArray, key: ByteArray): ByteArray {
        val samples = parseSamples(input)
        val output = input.copyOf()
        for (sample in samples) {
            if (sample.offset < 0 || sample.offset + sample.size > input.size) {
                error("Sample outside file at ${sample.offset}")
            }
            val encrypted = input.copyOfRange(sample.offset, sample.offset + sample.size)
            val plaintext = decryptSample(encrypted, key, sample)
            if (plaintext.size != sample.size) error("Decrypted sample size changed")
            System.arraycopy(plaintext, 0, output, sample.offset, plaintext.size)
        }
        stripEncryptionBoxes(output)
        return output
    }

    private data class Box(
        val type: String,
        val offset: Int,
        val size: Int,
        val header: Int,
        val payload: Int,
        val end: Int,
    )

    private data class Tables(
        val stco: Box,
        val stsc: Box,
        val stsz: Box,
        val senc: Box,
        val tenc: Box?,
    )

    private data class Subsample(val clear: Int, val encrypted: Int)
    private data class SampleMeta(val iv: ByteArray, val subsamples: List<Subsample>)
    private data class Sample(
        val offset: Int,
        val size: Int,
        val iv: ByteArray,
        val subsamples: List<Subsample>,
    )

    private fun readU16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xff) shl 8) or (b[off + 1].toInt() and 0xff)

    private fun readU32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xff) shl 24) or
            ((b[off + 1].toInt() and 0xff) shl 16) or
            ((b[off + 2].toInt() and 0xff) shl 8) or
            (b[off + 3].toInt() and 0xff)

    private fun readU64AsInt(b: ByteArray, off: Int): Int {
        val hi = readU32(b, off).toLong() and 0xffffffffL
        val lo = readU32(b, off + 4).toLong() and 0xffffffffL
        val value = (hi shl 32) or lo
        if (value > Int.MAX_VALUE) error("MP4 box too large")
        return value.toInt()
    }

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        String(b, off, len, Charsets.US_ASCII)

    private fun writeAscii(b: ByteArray, off: Int, value: String) {
        val bytes = value.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, b, off, minOf(bytes.size, 4))
    }

    private fun readBox(b: ByteArray, offset: Int, end: Int): Box? {
        if (offset + 8 > end) return null
        var size = readU32(b, offset).toLong() and 0xffffffffL
        var header = 8
        if (size == 1L) {
            if (offset + 16 > end) error("Invalid extended MP4 box")
            val hi = readU32(b, offset + 8).toLong() and 0xffffffffL
            val lo = readU32(b, offset + 12).toLong() and 0xffffffffL
            size = (hi shl 32) or lo
            header = 16
        } else if (size == 0L) {
            size = (end - offset).toLong()
        }
        if (size < header || offset + size > end) error("Invalid MP4 box at $offset")
        val sizeInt = size.toInt()
        return Box(
            type = ascii(b, offset + 4, 4),
            offset = offset,
            size = sizeInt,
            header = header,
            payload = offset + header,
            end = offset + sizeInt,
        )
    }

    private fun childBoxes(b: ByteArray, parent: Box): List<Box> {
        val result = mutableListOf<Box>()
        var offset = parent.payload
        while (offset + 8 <= parent.end) {
            val box = readBox(b, offset, parent.end) ?: break
            result += box
            offset += box.size
        }
        return result
    }

    private fun descendants(b: ByteArray, parent: Box, type: String): List<Box> {
        val result = mutableListOf<Box>()
        for (child in childBoxes(b, parent)) {
            if (child.type == type) result += child
            if (child.type !in setOf("mdat", "free", "skip", "wide")) {
                runCatching { result += descendants(b, child, type) }
            }
        }
        return result
    }

    private fun findRawBox(b: ByteArray, type: String, start: Int, end: Int): Box? {
        var cursor = start + 4
        while (cursor + 4 <= end) {
            if (ascii(b, cursor, 4) == type) {
                val box = readBox(b, cursor - 4, end)
                if (box != null && box.type == type) return box
            }
            cursor += 1
        }
        return null
    }

    private fun findTrackTables(b: ByteArray): Tables {
        val first = readBox(b, 0, b.size) ?: error("MP4 header missing")
        val moov = if (first.type == "ftyp") readBox(b, first.size, b.size) else first
        if (moov == null || moov.type != "moov") error("MP4 moov box not found")
        for (stbl in descendants(b, moov, "stbl")) {
            val direct = childBoxes(b, stbl)
            fun byType(type: String) = direct.firstOrNull { it.type == type }
            val stco = byType("stco") ?: byType("co64")
            val stsc = byType("stsc")
            val stsz = byType("stsz")
            val senc = byType("senc")
            if (stco != null && stsc != null && stsz != null && senc != null) {
                val stsd = byType("stsd")
                val tenc = stsd?.let { findRawBox(b, "tenc", it.payload, it.end) }
                return Tables(stco, stsc, stsz, senc, tenc)
            }
        }
        error("CENC audio sample tables not found")
    }

    private fun parseSamples(b: ByteArray): List<Sample> {
        val tables = findTrackTables(b)
        val senc = tables.senc
        var ivSize = 8
        var constantIv: ByteArray? = null
        val tenc = tables.tenc
        if (tenc != null) {
            val version = b[tenc.payload].toInt() and 0xff
            val candidates = if (version == 0) {
                intArrayOf(tenc.payload + 6, tenc.payload + 7)
            } else {
                intArrayOf(tenc.payload + 7, tenc.payload + 8)
            }
            val field = candidates.firstOrNull { offset ->
                val value = b[offset].toInt() and 0xff
                value == 8 || value == 16
            } ?: candidates[0]
            ivSize = b[field].toInt() and 0xff
            if (ivSize == 0) {
                val constantSize = b[field + 16].toInt() and 0xff
                constantIv = b.copyOfRange(field + 17, field + 17 + constantSize)
                ivSize = constantIv.size
            }
        }
        if (ivSize != 8 && ivSize != 16) error("Unsupported CENC IV size: $ivSize")

        val sencFlags = readU32(b, senc.payload) and 0x00ffffff
        val sencCount = readU32(b, senc.payload + 4)
        val stszFixed = readU32(b, tables.stsz.payload + 4)
        val sampleCount = readU32(b, tables.stsz.payload + 8)
        if (sencCount != sampleCount) error("senc/stsz count mismatch: $sencCount/$sampleCount")
        val sampleSizes = IntArray(sampleCount) { index ->
            if (stszFixed != 0) stszFixed else readU32(b, tables.stsz.payload + 12 + index * 4)
        }
        val sampleMeta = ArrayList<SampleMeta>(sencCount)
        var cursor = senc.payload + 8
        for (index in 0 until sencCount) {
            val iv: ByteArray
            if (constantIv != null) {
                iv = constantIv
            } else {
                if (cursor + ivSize > senc.end) error("senc IV out of range")
                iv = b.copyOfRange(cursor, cursor + ivSize)
                cursor += ivSize
            }
            val subsamples = mutableListOf<Subsample>()
            if (sencFlags and 2 != 0) {
                if (cursor + 2 > senc.end) error("senc subsample count out of range")
                val count = readU16(b, cursor)
                cursor += 2
                for (j in 0 until count) {
                    if (cursor + 6 > senc.end) error("senc subsample out of range")
                    subsamples += Subsample(readU16(b, cursor), readU32(b, cursor + 2))
                    cursor += 6
                }
            }
            sampleMeta += SampleMeta(iv, subsamples)
        }

        val stscCount = readU32(b, tables.stsc.payload + 4)
        val stscEntries = ArrayList<Pair<Int, Int>>(stscCount)
        for (i in 0 until stscCount) {
            val offset = tables.stsc.payload + 8 + i * 12
            stscEntries += readU32(b, offset) to readU32(b, offset + 4)
        }
        if (stscEntries.isEmpty()) error("stsc is empty")

        val chunkCount = readU32(b, tables.stco.payload + 4)
        val chunkOffsets = IntArray(chunkCount) { i ->
            val offset = tables.stco.payload + 8 + i * if (tables.stco.type == "co64") 8 else 4
            if (tables.stco.type == "co64") readU64AsInt(b, offset) else readU32(b, offset)
        }

        val result = ArrayList<Sample>(sampleCount)
        var sampleIndex = 0
        var chunk = 1
        while (chunk <= chunkCount) {
            var entry = stscEntries[0]
            for (candidate in stscEntries) {
                if (candidate.first <= chunk) entry = candidate else break
            }
            var offset = chunkOffsets[chunk - 1]
            var i = 0
            while (i < entry.second && sampleIndex < sampleCount) {
                val size = sampleSizes[sampleIndex]
                val meta = sampleMeta[sampleIndex]
                result += Sample(offset, size, meta.iv, meta.subsamples)
                offset += size
                sampleIndex += 1
                i += 1
            }
            chunk += 1
        }
        if (sampleIndex != sampleCount) error("Sample table ended early: $sampleIndex/$sampleCount")
        return result
    }

    private fun decryptSample(input: ByteArray, key: ByteArray, sample: Sample): ByteArray {
        val iv = if (sample.iv.size == 16) sample.iv else sample.iv + ByteArray(16 - sample.iv.size)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        if (sample.subsamples.isEmpty()) return cipher.doFinal(input)
        val output = ByteArray(input.size)
        var src = 0
        var dst = 0
        for (part in sample.subsamples) {
            if (part.clear + part.encrypted <= 0) continue
            if (src + part.clear > input.size) error("Subsample clear out of range")
            System.arraycopy(input, src, output, dst, part.clear)
            src += part.clear
            dst += part.clear
            if (part.encrypted > 0) {
                if (src + part.encrypted > input.size) error("Subsample encrypted out of range")
                val segment = input.copyOfRange(src, src + part.encrypted)
                val plain = cipher.update(segment)
                if (plain != null && plain.isNotEmpty()) {
                    if (dst + plain.size > output.size) error("Subsample output overflow")
                    System.arraycopy(plain, 0, output, dst, plain.size)
                    dst += plain.size
                }
                src += part.encrypted
            }
        }
        if (src < input.size) {
            if (dst + (input.size - src) > output.size) error("Subsample tail overflow")
            System.arraycopy(input, src, output, dst, input.size - src)
            dst += input.size - src
        }
        val tail = cipher.doFinal()
        if (tail.isNotEmpty()) {
            if (dst + tail.size > output.size) error("Subsample final overflow")
            System.arraycopy(tail, 0, output, dst, tail.size)
            dst += tail.size
        }
        if (dst != input.size) error("Subsample decrypted size mismatch: $dst/${input.size}")
        return output
    }

    private fun findFrma(buf: ByteArray, start: Int, end: Int): String {
        var off = start
        while (off + 8 <= end) {
            val size = readU32(buf, off).toLong() and 0xffffffffL
            val type = ascii(buf, off + 4, 4)
            if (size < 8 || off + size > end) return ""
            if (type == "sinf") {
                var inner = off + 8
                val sinfEnd = off + size.toInt()
                while (inner + 8 <= sinfEnd) {
                    val childSize = readU32(buf, inner).toLong() and 0xffffffffL
                    if (ascii(buf, inner + 4, 4) == "frma") return ascii(buf, inner + 8, 4)
                    if (childSize < 8 || inner + childSize > sinfEnd) break
                    inner += childSize.toInt()
                }
            }
            off += size.toInt()
        }
        return ""
    }

    private fun stripEncryptionBoxes(buf: ByteArray) {
        val log = mutableListOf<String>()
        fun walk(start: Int, end: Int) {
            var off = start
            while (off + 8 <= end) {
                var size = readU32(buf, off).toLong() and 0xffffffffL
                val type = ascii(buf, off + 4, 4)
                var header = 8
                if (size == 1L) {
                    if (off + 16 > end) break
                    val hi = readU32(buf, off + 8).toLong() and 0xffffffffL
                    val lo = readU32(buf, off + 12).toLong() and 0xffffffffL
                    size = (hi shl 32) or lo
                    header = 16
                } else if (size == 0L) {
                    size = (end - off).toLong()
                }
                if (size < 8 || off + size > end) break
                val sizeInt = size.toInt()
                when {
                    type in DROP -> {
                        writeAscii(buf, off + 4, "free")
                        log += type
                    }
                    type in CONTAINERS -> walk(off + header, off + sizeInt)
                    type == "stsd" -> walk(off + header + 8, off + sizeInt)
                    type == "enca" || type == "encv" -> {
                        val childStart = off + header + if (type == "enca") 28 else 78
                        val frma = findFrma(buf, childStart, off + sizeInt)
                        if (frma.isEmpty()) error("$type without frma")
                        walk(childStart, off + sizeInt)
                        writeAscii(buf, off + 4, frma)
                        log += "$type->$frma"
                    }
                }
                off += sizeInt
            }
        }
        walk(0, buf.size)
        if (log.none { it.startsWith("enca") || it.startsWith("encv") }) {
            error("no encrypted sample entry found")
        }
    }
}
