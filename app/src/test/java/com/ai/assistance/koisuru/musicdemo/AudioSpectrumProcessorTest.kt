package com.ai.assistance.koisuru.musicdemo

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSpectrumProcessorTest {
    @Test
    fun measuresDecodedPcmAndReturnsItUnchanged() {
        var spectrum = emptyList<Float>()
        val processor = AudioSpectrumProcessor { spectrum = it }
        val format = AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT)
        assertEquals(format, processor.configure(format))

        val input = ByteBuffer.allocateDirect(1_024 * 2).order(ByteOrder.nativeOrder())
        repeat(1_024) { index ->
            val sample = (sin(2.0 * PI * 440.0 * index / format.sampleRate) * 20_000).toInt()
            input.putShort(sample.toShort())
        }
        input.flip()
        val original = ByteArray(input.remaining())
        input.duplicate().get(original)

        processor.queueInput(input)
        input.clear()
        while (input.hasRemaining()) input.put(0)
        val output = processor.getOutput()
        val returned = ByteArray(output.remaining())
        output.get(returned)

        assertArrayEquals(original, returned)
        assertEquals(10, spectrum.size)
        assertTrue(spectrum[3] > .12f)
    }
}
