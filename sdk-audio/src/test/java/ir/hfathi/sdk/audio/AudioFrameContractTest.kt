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
    fun `audio namespace aliases the canonical frame and converts signed samples`() {
        val samples = shortArrayOf(Short.MIN_VALUE, 0, Short.MAX_VALUE)
        val frame: CoreAudioFrame = AudioFrame.fromSamples(samples, timestampNs = 0L)

        assertEquals(CoreAudioFrame::class.java, AudioFrame::class.java)
        assertArrayEquals(samples, frame.toSamples())
        assertEquals(24_000, frame.sampleRate)
        assertEquals(0L, frame.timestampNs)
    }

    @Test
    fun `audio frame uses nanoseconds explicit capture rate and shared value semantics`() {
        val frame = AudioFrame.fromSamples(shortArrayOf(1, -1), 123_000_000L, 48_000, 2)
        val copy = frame.copy(timestampNs = 456_000_000L)

        assertArrayEquals(shortArrayOf(1, -1), frame.toSamples())
        assertEquals(123_000_000L, frame.timestampNs)
        assertEquals(48_000, copy.sampleRate)
        assertEquals(2, copy.channels)
        assertEquals(456_000_000L, copy.timestampNs)
        assertEquals(frame, CoreAudioFrame(frame.data, frame.timestampNs, 48_000, 2))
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
