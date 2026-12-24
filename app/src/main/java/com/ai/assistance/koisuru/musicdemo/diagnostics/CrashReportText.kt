package com.ai.assistance.koisuru.musicdemo.diagnostics

import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale

/** The same bounded exception formatting used by Koisuru's startup diagnostics. */
internal object CrashReportText {
    private val secret = Regex("(?i)((?:authorization|cookie|set-cookie|api[_-]?key|access[_-]?token|refresh[_-]?token|password|secret|skey|p_skey|pt_key|music_key)\\s*[\\\"']?\\s*[:=]\\s*[\\\"']?)[^\\r\\n\\\"'}]+")
    private val querySecret = Regex("(?i)([?&](?:key|token|code|api[_-]?key|access[_-]?token|skey|p_skey|pt_key|music_key)=)[^&\\s\\\"'<>]+")

    fun redact(text: String): String = text
        .replace(secret) { "${it.groupValues[1]}[已隐藏]" }
        .replace(querySecret) { "${it.groupValues[1]}[已隐藏]" }

    fun time(timestamp: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.ROOT).format(Date(timestamp))

    fun read(file: File, maxBytes: Int): String = runCatching {
        if (!file.isFile) return@runCatching ""
        RandomAccessFile(file, "r").use { input ->
            input.seek((input.length() - maxBytes).coerceAtLeast(0))
            val bytes = ByteArray((input.length() - input.filePointer).toInt())
            input.readFully(bytes)
            redact(String(bytes, Charsets.UTF_8))
        }
    }.getOrDefault("")

    fun throwable(error: Throwable): String = buildString {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        var count = 0
        while (current != null && count++ < 8 && seen.add(current)) {
            val cause = current
            append(if (count == 1) "" else "Caused by: ")
            append(cause.javaClass.name).append(": ").append(cause.message.orEmpty().take(4_096)).append('\n')
            cause.stackTrace.take(128).forEach { append("    at ").append(it).append('\n') }
            cause.suppressed.take(4).forEach { suppressed ->
                append("Suppressed: ").append(suppressed.javaClass.name).append(": ")
                    .append(suppressed.message.orEmpty().take(1_024)).append('\n')
                suppressed.stackTrace.take(16).forEach { append("    at ").append(it).append('\n') }
            }
            current = cause.cause
        }
    }.take(80_000).let(::redact)
}
