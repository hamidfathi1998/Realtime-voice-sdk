package ir.hfathi.sdk.audio

import android.media.AudioFormat
import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingConfigTest {
    @Test
    fun `defaults remain explicit 16kHz mono PCM16 and 2048 bytes`() {
        val config = RecordingConfig()
        assertEquals(MediaRecorder.AudioSource.MIC, config.audioSource)
        assertEquals(16_000, config.sampleRate)
        assertEquals(AudioFormat.CHANNEL_IN_MONO, config.channelConfig)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, config.audioFormat)
        assertEquals(2048, config.bufferSize)
        assertEquals(1, config.channelCount)
        assertTrue(config.enableNoiseSuppressionHint)
        assertTrue(config.enableAcousticEchoCancellationHint)
    }

    @Test
    fun `format and allocation boundaries allow complete mono and stereo frames`() {
        for (channel in listOf(AudioFormat.CHANNEL_IN_MONO, AudioFormat.CHANNEL_IN_STEREO)) {
            val count = if (channel == AudioFormat.CHANNEL_IN_MONO) 1 else 2
            for (rate in listOf(4_000, 8_000, 16_000, 24_000, 44_100, 48_000, 192_000)) {
                for (bytes in listOf(2 * count, 2048, RecordingConfig.MAX_BUFFER_SIZE_BYTES)) {
                    val config = RecordingConfig(sampleRate = rate, channelConfig = channel, bufferSize = bytes)
                    assertEquals(rate, config.sampleRate)
                    assertEquals(bytes, config.bufferSize)
                    assertEquals(count, config.channelCount)
                    assertEquals(config, config.copy())
                }
            }
        }
    }

    @Test
    fun `invalid rates channels and encoding fail clearly`() {
        for (rate in listOf(Int.MIN_VALUE, -1, 0, 3999, 192001, Int.MAX_VALUE)) {
            val error = assertThrows(IllegalArgumentException::class.java) { RecordingConfig(sampleRate = rate) }
            assertTrue(error.message!!.contains("sample rate"))
        }
        for (channels in listOf(Int.MIN_VALUE, -1, 0, AudioFormat.CHANNEL_IN_DEFAULT, AudioFormat.CHANNEL_OUT_MONO, Int.MAX_VALUE)) {
            val error = assertThrows(IllegalArgumentException::class.java) { RecordingConfig(channelConfig = channels) }
            assertTrue(error.message!!.contains("input channels"))
        }
        for (encoding in listOf(-1, 0, AudioFormat.ENCODING_PCM_8BIT, AudioFormat.ENCODING_PCM_FLOAT, Int.MAX_VALUE)) {
            val error = assertThrows(IllegalArgumentException::class.java) { RecordingConfig(audioFormat = encoding) }
            assertTrue(error.message!!.contains("PCM16"))
        }
    }

    @Test
    fun `invalid byte bounds and incomplete channel frames fail before platform calls`() {
        for (bytes in listOf(Int.MIN_VALUE, -1, 0, RecordingConfig.MAX_BUFFER_SIZE_BYTES + 1, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { RecordingConfig(bufferSize = bytes) }
        }
        for (bytes in listOf(1, 3, 2047)) {
            val error = assertThrows(IllegalArgumentException::class.java) { RecordingConfig(bufferSize = bytes) }
            assertTrue(error.message!!.contains("complete PCM channel frames"))
        }
        for (bytes in listOf(2, 6, 2050)) {
            assertThrows(IllegalArgumentException::class.java) {
                RecordingConfig(channelConfig = AudioFormat.CHANNEL_IN_STEREO, bufferSize = bytes)
            }
        }
    }

    @Test
    fun `copy revalidates rather than bypassing the constructor contract`() {
        val config = RecordingConfig()
        assertThrows(IllegalArgumentException::class.java) { config.copy(sampleRate = 0) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(channelConfig = 0) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(audioFormat = 0) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(bufferSize = 1) }
        val changed = config.copy(audioSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            enableNoiseSuppressionHint = false, enableAcousticEchoCancellationHint = false)
        val (source, rate, channel, encoding, bytes, ns, aec) = changed
        assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, source)
        assertEquals(16_000, rate)
        assertEquals(AudioFormat.CHANNEL_IN_MONO, channel)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, encoding)
        assertEquals(2048, bytes)
        assertEquals(false, ns)
        assertEquals(false, aec)
    }
}
