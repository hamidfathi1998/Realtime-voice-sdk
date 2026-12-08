package ir.hfathi.sdk.core

import ir.hfathi.sdk.core.models.AudioFrame
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class AudioFrameTest {
    @Test
    fun `PCM16 golden vector is signed little endian in both directions`() {
        val samples = shortArrayOf(Short.MIN_VALUE, -257, -1, 0, 1, 256, Short.MAX_VALUE)
        val bytes = byteArrayOf(0, -128, -1, -2, -1, -1, 0, 0, 1, 0, 0, 1, -1, 127)
        val frame = AudioFrame.fromSamples(samples, timestampNs = 123L, sampleRate = 16_000)

        assertContentEquals(bytes, frame.data)
        assertContentEquals(samples, AudioFrame(bytes, 123L, 16_000).toSamples())
        assertEquals(123L, frame.timestampNs)
        assertEquals(16_000, frame.sampleRate)
        assertEquals(samples.size, frame.samplesPerChannel)
        assertEquals(2, AudioFrame.BYTES_PER_SAMPLE)
    }

    @Test
    fun `every signed 16 bit sample round trips without loss`() {
        for (start in listOf(Short.MIN_VALUE.toInt(), 0)) {
            val samples = ShortArray(32_768) { (start + it).toShort() }
            val frame = AudioFrame.fromSamples(samples, timestampNs = 0L)
            assertEquals(AudioFrame.MAX_PAYLOAD_BYTES, frame.data.size)
            assertContentEquals(samples, frame.toSamples())
        }
    }

    @Test
    fun `stereo interleaving metadata and core destructuring are preserved`() {
        val frame = AudioFrame.fromSamples(shortArrayOf(1, 2, 3, 4), -123L, 48_000, 2)
        val (data, timestamp, rate, channels) = frame

        assertContentEquals(byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0), data)
        assertEquals(-123L, timestamp)
        assertEquals(48_000, rate)
        assertEquals(2, channels)
        assertEquals(2, frame.samplesPerChannel)
        data[0] = 99
        assertEquals(1, frame.toSamples()[0].toInt())
        assertEquals(
            "AudioFrame(data=8 bytes, timestampNs=-123, sampleRate=48000, channels=2)",
            frame.toString()
        )
    }

    @Test
    fun `default metadata uses the monotonic clock and 24kHz mono`() {
        val before = System.nanoTime()
        val bytes = AudioFrame(byteArrayOf(0, 0))
        val samples = AudioFrame.fromSamples(shortArrayOf(0))
        val after = System.nanoTime()
        for (frame in listOf(bytes, samples)) {
            assertTrue(frame.timestampNs - before >= 0)
            assertTrue(after - frame.timestampNs >= 0)
            assertEquals(24_000, frame.sampleRate)
            assertEquals(1, frame.channels)
        }
    }

    @Test
    fun `caller mutations cannot change PCM equality or hash`() {
        val input = byteArrayOf(1, 0, -1, -1)
        val frame = AudioFrame(input, 0L)
        val equal = AudioFrame(input.copyOf(), 0L)
        val hash = frame.hashCode()
        val values = hashSetOf(frame)
        input.fill(0)
        frame.data.fill(0)
        frame.toSamples().fill(0)

        assertEquals(equal, frame)
        assertEquals(hash, frame.hashCode())
        assertTrue(equal in values)
        assertNotSame(frame.data, frame.data)
        val samples = shortArrayOf(1, -1)
        val converted = AudioFrame.fromSamples(samples, timestampNs = 0L)
        samples.fill(0)
        assertEquals(equal, converted)
    }

    @Test
    fun `copy validates overrides and preserves independent ownership`() {
        val frame = AudioFrame(byteArrayOf(1, 0, 2, 0), Long.MIN_VALUE, 1, 2)
        val same = frame.copy()
        assertEquals(frame, same)
        assertNotSame(frame, same)
        val bytes = byteArrayOf(3, 0)
        val changed = frame.copy(bytes, Long.MAX_VALUE, Int.MAX_VALUE, 1)
        bytes.fill(0)
        assertContentEquals(byteArrayOf(3, 0), changed.data)
        assertEquals(Long.MAX_VALUE, changed.timestampNs)
        assertEquals(Int.MAX_VALUE, changed.sampleRate)
        assertEquals(1, changed.channels)
        assertFailsWith<IllegalArgumentException> { frame.copy(data = byteArrayOf(1, 0)) }
        assertFailsWith<IllegalArgumentException> { frame.copy(sampleRate = 0) }
    }

    @Test
    fun `invalid rates and channel counts fail before PCM interpretation`() {
        for (rate in listOf(Int.MIN_VALUE, -1, 0)) {
            assertFailsWith<IllegalArgumentException> { AudioFrame(byteArrayOf(0, 0), sampleRate = rate) }
            assertFailsWith<IllegalArgumentException> {
                AudioFrame.fromSamples(shortArrayOf(0), sampleRate = rate)
            }
        }
        for (channels in listOf(Int.MIN_VALUE, -1, 0, 3, Int.MAX_VALUE)) {
            assertFailsWith<IllegalArgumentException> { AudioFrame(byteArrayOf(0, 0), channels = channels) }
            assertFailsWith<IllegalArgumentException> {
                AudioFrame.fromSamples(shortArrayOf(0), channels = channels)
            }
        }
    }

    @Test
    fun `payload rejects empty incomplete channel frames and oversize buffers`() {
        for (channels in 1..2) {
            for (size in listOf(0, 1, 3, AudioFrame.MAX_PAYLOAD_BYTES + 1, AudioFrame.MAX_PAYLOAD_BYTES + 4)) {
                assertFailsWith<IllegalArgumentException> { AudioFrame(ByteArray(size), channels = channels) }
            }
            assertFailsWith<IllegalArgumentException> {
                AudioFrame.fromSamples(shortArrayOf(), channels = channels)
            }
            assertFailsWith<IllegalArgumentException> {
                AudioFrame.fromSamples(ShortArray(AudioFrame.MAX_PAYLOAD_BYTES / 2 + 1), channels = channels)
            }
        }
        assertFailsWith<IllegalArgumentException> { AudioFrame(byteArrayOf(0, 0), channels = 2) }
        assertFailsWith<IllegalArgumentException> { AudioFrame.fromSamples(shortArrayOf(0), channels = 2) }
    }

    @Test
    fun `minimum and maximum payloads work at any positive representable rate`() {
        for (channels in 1..2) {
            for (rate in listOf(1, 8_000, 16_000, 24_000, 44_100, 48_000, Int.MAX_VALUE)) {
                for (size in listOf(2 * channels, AudioFrame.MAX_PAYLOAD_BYTES)) {
                    val frame = AudioFrame(ByteArray(size), timestampNs = Long.MIN_VALUE, sampleRate = rate, channels = channels)
                    assertEquals(size / (2 * channels), frame.samplesPerChannel)
                    assertEquals(frame, AudioFrame.fromSamples(frame.toSamples(), frame.timestampNs, rate, channels))
                }
            }
        }
    }
}
