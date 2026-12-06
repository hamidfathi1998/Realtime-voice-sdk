package ir.hfathi.sdk.audio

import android.media.AudioFormat
import android.media.MediaRecorder
import ir.hfathi.sdk.core.models.AudioFrame as CoreAudioFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFrameContractTest {
    @Test
    fun `audio frame retains samples and default metadata`() {
        val samples = shortArrayOf(Short.MIN_VALUE, 0, Short.MAX_VALUE)
        val frame = AudioFrame(samples)

        assertSame(samples, frame.samples)
        assertEquals(16_000, frame.sampleRate)
        assertEquals(0L, frame.timestampMs)
    }

    @Test
    fun `audio frame retains explicit metadata and supports copying`() {
        val frame = AudioFrame(shortArrayOf(1, -1), 48_000, 123L)
        val copy = frame.copy(timestampMs = 456L)
        val (samples, rate, timestamp) = frame

        assertArrayEquals(shortArrayOf(1, -1), samples)
        assertEquals(48_000, rate)
        assertEquals(123L, timestamp)
        assertSame(frame.samples, copy.samples)
        assertEquals(48_000, copy.sampleRate)
        assertEquals(456L, copy.timestampMs)
    }

    @Test
    fun `listener receives the original core frame`() {
        val frame = CoreAudioFrame(byteArrayOf(1, 0), timestampNs = 123L)
        var received: CoreAudioFrame? = null
        val listener = AudioFrameListener { received = it }

        listener.onAudioFrame(frame)

        assertSame(frame, received)
    }

    @Test
    fun `recording defaults describe mono PCM16 microphone input`() {
        val config = RecordingConfig()

        assertEquals(MediaRecorder.AudioSource.MIC, config.audioSource)
        assertEquals(16_000, config.sampleRate)
        assertEquals(AudioFormat.CHANNEL_IN_MONO, config.channelConfig)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, config.audioFormat)
        assertEquals(2_048, config.bufferSize)
        assertTrue(config.enableNoiseSuppressionHint)
        assertTrue(config.enableAcousticEchoCancellationHint)
    }
}
