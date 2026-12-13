package ir.hfathi.sdk.audio

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

class PcmResamplerTest {
    private val rates = listOf(8_000, 16_000, 24_000, 32_000, 44_100, 48_000)
    private fun resample(input: ShortArray, from: Int, to: Int, channels: Int, chunkFrames: Int): ShortArray {
        val resampler = PcmResampler(from, to, channels)
        val output = ArrayList<Short>()
        var offset = 0
        while (offset < input.size) {
            val end = minOf(input.size, offset + chunkFrames * channels)
            output += resampler.process(input.copyOfRange(offset, end)).toList()
            assertTrue(resampler.process(shortArrayOf()).isEmpty())
            offset = end
        }
        output += resampler.flush().toList()
        assertTrue(resampler.flush().isEmpty())
        return output.toShortArray()
    }

    @Test fun `all documented ratios preserve constant values channel order and exact output duration`() {
        for (from in rates) for (to in rates) for (channels in 1..2) {
            val input = ShortArray(113 * channels) { if (it % channels == 0) 1234 else -2345 }
            val output = resample(input, from, to, channels, 7)
            assertEquals(ceil(113.0 * to / from).toInt() * channels, output.size)
            output.forEachIndexed { index, sample ->
                assertEquals(if (index % channels == 0) 1234.toShort() else (-2345).toShort(), sample)
            }
        }
    }

    @Test fun `chunked and whole sine ramps match bit for bit even with single input frames`() {
        for (from in rates) for (to in rates) for (channels in 1..2) {
            val input = ShortArray(127 * channels) { index ->
                (sin(2 * PI * 300 * (index / channels).toDouble() / from) * 16_000).roundToInt().toShort()
            }
            val whole = resample(input, from, to, channels, 127)
            for (chunk in listOf(1, 3, 23)) {
                assertArrayEquals("$from->$to channels=$channels chunk=$chunk", whole,
                    resample(input, from, to, channels, chunk))
            }
        }
    }

    @Test fun `known upsample vector uses linear interpolation and defined held tail`() {
        assertArrayEquals(shortArrayOf(0, 500, 1000, 0, -1000, -1000),
            resample(shortArrayOf(0, 1000, -1000), 24_000, 48_000, 1, 1))
        assertArrayEquals(shortArrayOf(0, 2, 4),
            resample(shortArrayOf(0, 1, 2, 3, 4, 5), 48_000, 24_000, 1, 2))
    }

    @Test fun `downsampling a low frequency sine has bounded quantization error`() {
        val input = ShortArray(1000) { (sin(2 * PI * 300 * it / 48_000) * 16_000).roundToInt().toShort() }
        val output = resample(input, 48_000, 24_000, 1, 19)
        output.forEachIndexed { index, sample ->
            val expected = sin(2 * PI * 300 * index / 24_000) * 16_000
            assertTrue(abs(sample - expected) <= 1.0)
        }
    }

    @Test fun `signed extreme PCM values interpolate without overflow or wraparound`() {
        val output = resample(shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE), 24_000, 48_000, 1, 1)
        assertArrayEquals(shortArrayOf(Short.MIN_VALUE, 0, Short.MAX_VALUE, Short.MAX_VALUE), output)
        assertArrayEquals(shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE),
            resample(shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE), 48_000, 48_000, 1, 1))
    }

    @Test fun `empty single sample flush and reset have independent stream ownership`() {
        val r = PcmResampler(8_000, 48_000)
        assertTrue(r.process(shortArrayOf()).isEmpty()); assertTrue(r.flush().isEmpty())
        val input = shortArrayOf(42)
        assertTrue(r.process(input).isEmpty())
        input[0] = 900 // Retained tail owns its memory.
        assertArrayEquals(ShortArray(6) { 42 }, r.flush())
        assertTrue(r.flush().isEmpty())
        r.process(shortArrayOf(11)); r.reset()
        assertTrue(r.flush().isEmpty())
        r.process(shortArrayOf(-7))
        assertArrayEquals(ShortArray(6) { -7 }, r.flush())
        val defaults = PcmResampler(48_000, 8_000)
        assertEquals(48_000, defaults.inputRate); assertEquals(8_000, defaults.outputRate)
        assertEquals(1, defaults.channels)
        defaults.process(shortArrayOf(123))
        assertArrayEquals(shortArrayOf(123), defaults.flush())
    }

    @Test fun `unsupported rates channels partial stereo and oversized chunks fail before stream mutation`() {
        for (rate in listOf(-1, 0, 4_000, 192_000)) {
            assertThrows(IllegalArgumentException::class.java) { PcmResampler(rate, 24_000) }
            assertThrows(IllegalArgumentException::class.java) { PcmResampler(24_000, rate) }
        }
        for (channels in listOf(0, 3)) {
            assertThrows(IllegalArgumentException::class.java) { PcmResampler(24_000, 24_000, channels) }
        }
        val r = PcmResampler(24_000, 48_000, 2)
        r.process(shortArrayOf(4, 5))
        assertThrows(IllegalArgumentException::class.java) { r.process(shortArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { r.process(ShortArray(32_770)) }
        assertArrayEquals(shortArrayOf(4, 5, 4, 5), r.flush())
    }

    @Test fun `largest supported expansion has a fixed allocation bound`() {
        val output = resample(ShortArray(PcmResampler.MAX_INPUT_SAMPLES) { Short.MAX_VALUE },
            8_000, 48_000, 1, PcmResampler.MAX_INPUT_SAMPLES)
        assertEquals(PcmResampler.MAX_INPUT_SAMPLES * 6, output.size)
        assertTrue(output.all { it == Short.MAX_VALUE })
    }
}
