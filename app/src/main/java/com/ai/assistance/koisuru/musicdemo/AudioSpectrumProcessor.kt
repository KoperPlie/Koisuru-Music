package com.ai.assistance.koisuru.musicdemo

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Reads the decoded PCM stream for the player visualization and passes every sample unchanged. */
internal class AudioSpectrumProcessor(
    private val publishSpectrum: (List<Float>) -> Unit,
) : AudioProcessor {
    private var inputFormat = AudioFormat.NOT_SET
    private var bytesPerSample = 0
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var reusableOutputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false
    private var previousBands = FloatArray(BAND_COUNT)
    private var previousBass = 0f
    private var lastBeatAt = 0L
    private var lastPublishedAt = 0L

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
        val sampleBytes = bytesPerSample(inputAudioFormat.encoding)
        if (inputAudioFormat.sampleRate <= 0 || inputAudioFormat.channelCount <= 0 || sampleBytes == 0) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        inputFormat = inputAudioFormat
        bytesPerSample = sampleBytes
        return inputAudioFormat
    }

    override fun isActive(): Boolean = inputFormat != AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val start = inputBuffer.position()
        val end = inputBuffer.limit()
        analyze(inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN), start, end)
        val byteCount = inputBuffer.remaining()
        if (reusableOutputBuffer.capacity() < byteCount) {
            reusableOutputBuffer = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
        }
        reusableOutputBuffer.clear()
        reusableOutputBuffer.put(inputBuffer)
        reusableOutputBuffer.flip()
        outputBuffer = reusableOutputBuffer
    }

    override fun getOutput(): ByteBuffer {
        val output = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return output
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun isEnded(): Boolean = inputEnded && !outputBuffer.hasRemaining()

    override fun flush() {
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        reusableOutputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
        previousBands.fill(.12f)
        previousBass = .12f
        lastBeatAt = 0L
        lastPublishedAt = 0L
    }

    override fun reset() {
        flush()
        inputFormat = AudioFormat.NOT_SET
        bytesPerSample = 0
        previousBands.fill(.12f)
        publishSpectrum(IDLE_SPECTRUM)
    }

    private fun analyze(buffer: ByteBuffer, start: Int, end: Int) {
        val channels = inputFormat.channelCount
        val frameBytes = channels * bytesPerSample
        val frameCount = (end - start) / frameBytes
        val windowSize = minOf(frameCount, FFT_WINDOW_SIZE)
        if (windowSize < 64) return

        val firstFrame = frameCount - windowSize
        val samples = DoubleArray(windowSize)
        repeat(windowSize) { windowIndex ->
            val frameStart = start + (firstFrame + windowIndex) * frameBytes
            var mixed = 0.0
            repeat(channels) { channel ->
                mixed += readSample(buffer, frameStart + channel * bytesPerSample)
            }
            samples[windowIndex] = mixed / channels
        }

        val bands = FloatArray(BAND_COUNT) { bandIndex ->
            val bin = (CENTER_FREQUENCIES[bandIndex] * windowSize / inputFormat.sampleRate)
                .roundToInt().coerceIn(1, windowSize / 2 - 1)
            val coefficient = 2.0 * cos(2.0 * PI * bin / windowSize)
            var previous = 0.0
            var previousPrevious = 0.0
            samples.forEach { sample ->
                val current = sample + coefficient * previous - previousPrevious
                previousPrevious = previous
                previous = current
            }
            val power = (previous * previous + previousPrevious * previousPrevious -
                coefficient * previous * previousPrevious).coerceAtLeast(0.0)
            val amplitude = 2.0 * sqrt(power) / windowSize
            (sqrt(amplitude) * 1.45).toFloat().coerceIn(.08f, 1f)
        }

        val now = System.nanoTime()
        if (now - lastPublishedAt < MIN_PUBLISH_INTERVAL_NANOS) return
        lastPublishedAt = now
        bands.indices.forEach { index ->
            val smoothing = if (bands[index] > previousBands[index]) .72f else .30f
            previousBands[index] += (bands[index] - previousBands[index]) * smoothing
        }
        val bass = (previousBands[0] * .62f + previousBands[1] * .38f).coerceIn(.08f, 1f)
        val beat = bass > .40f && bass > previousBass * 1.16f && now - lastBeatAt > BEAT_REFRACTORY_NANOS
        if (beat) lastBeatAt = now
        previousBass = bass
        val beatPulse = if (beat) 1f else (previousBands[0] * .55f + previousBands[1] * .45f).coerceIn(.08f, .55f)
        publishSpectrum(previousBands.toList() + beatPulse)
    }

    private fun readSample(buffer: ByteBuffer, offset: Int): Double = when (inputFormat.encoding) {
        C.ENCODING_PCM_8BIT -> ((buffer.get(offset).toInt() and 0xff) - 128) / 128.0
        C.ENCODING_PCM_16BIT -> buffer.getShort(offset) / 32768.0
        C.ENCODING_PCM_24BIT -> {
            val value = (buffer.get(offset).toInt() and 0xff) or
                ((buffer.get(offset + 1).toInt() and 0xff) shl 8) or
                (buffer.get(offset + 2).toInt() shl 16)
            (if (value and 0x800000 != 0) value or -0x1000000 else value) / 8388608.0
        }
        C.ENCODING_PCM_32BIT -> buffer.getInt(offset) / 2147483648.0
        C.ENCODING_PCM_FLOAT -> buffer.getFloat(offset).toDouble().coerceIn(-1.0, 1.0)
        else -> 0.0
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

    private companion object {
        const val BAND_COUNT = 9
        const val FFT_WINDOW_SIZE = 1024
        const val MIN_PUBLISH_INTERVAL_NANOS = 35_000_000L
        const val BEAT_REFRACTORY_NANOS = 180_000_000L
        val CENTER_FREQUENCIES = doubleArrayOf(55.0, 110.0, 220.0, 440.0, 880.0, 1_760.0, 3_520.0, 7_040.0, 11_000.0)
        val IDLE_SPECTRUM = List(10) { .12f }
    }
}
