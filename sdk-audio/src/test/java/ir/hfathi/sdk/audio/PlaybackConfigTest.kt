package ir.hfathi.sdk.audio

import android.media.AudioFormat
import org.junit.Assert.*
import org.junit.Test

class PlaybackConfigTest {
    @Test fun `defaults are explicit 24kHz mono PCM16 2048 bytes`() {
        val config = PlaybackConfig()
        assertEquals(24_000, config.sampleRate)
        assertEquals(AudioFormat.CHANNEL_OUT_MONO, config.channelConfig)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, config.audioFormat)
        assertEquals(2048, config.bufferSize)
        assertEquals(1, config.channelCount)
    }

    @Test fun `complete mono stereo and allocation rate boundaries are accepted and copied`() {
        for (channels in listOf(AudioFormat.CHANNEL_OUT_MONO, AudioFormat.CHANNEL_OUT_STEREO)) {
            val count = if (channels == AudioFormat.CHANNEL_OUT_MONO) 1 else 2
            for (rate in listOf(4_000, 8_000, 16_000, 24_000, 44_100, 48_000, 192_000)) {
                for (bytes in listOf(count * 2, 2048, PlaybackConfig.MAX_BUFFER_SIZE_BYTES)) {
                    val config = PlaybackConfig(rate, channels, bufferSize = bytes)
                    assertEquals(count, config.channelCount)
                    assertEquals(config, config.copy())
                    val (r, c, f, b) = config
                    assertEquals(rate, r); assertEquals(channels, c)
                    assertEquals(AudioFormat.ENCODING_PCM_16BIT, f); assertEquals(bytes, b)
                }
            }
        }
    }

    @Test fun `invalid rates channel masks encodings and buffer bounds fail clearly`() {
        for (rate in listOf(Int.MIN_VALUE, -1, 0, 3999, 192001, Int.MAX_VALUE)) {
            assertTrue(assertThrows(IllegalArgumentException::class.java) {
                PlaybackConfig(sampleRate = rate)
            }.message!!.contains("sample rate"))
        }
        for (channel in listOf(Int.MIN_VALUE, -1, 0, AudioFormat.CHANNEL_OUT_DEFAULT,
            AudioFormat.CHANNEL_IN_MONO, Int.MAX_VALUE)) {
            assertTrue(assertThrows(IllegalArgumentException::class.java) {
                PlaybackConfig(channelConfig = channel)
            }.message!!.contains("output channels"))
        }
        for (format in listOf(-1, 0, AudioFormat.ENCODING_PCM_8BIT, AudioFormat.ENCODING_PCM_FLOAT, Int.MAX_VALUE)) {
            assertTrue(assertThrows(IllegalArgumentException::class.java) {
                PlaybackConfig(audioFormat = format)
            }.message!!.contains("PCM16"))
        }
        for (bytes in listOf(Int.MIN_VALUE, -1, 0, PlaybackConfig.MAX_BUFFER_SIZE_BYTES + 1, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { PlaybackConfig(bufferSize = bytes) }
        }
        for (bytes in listOf(1, 3, 2047)) {
            assertTrue(assertThrows(IllegalArgumentException::class.java) {
                PlaybackConfig(bufferSize = bytes)
            }.message!!.contains("complete PCM"))
        }
        for (bytes in listOf(2, 6, 2050)) {
            assertThrows(IllegalArgumentException::class.java) {
                PlaybackConfig(channelConfig = AudioFormat.CHANNEL_OUT_STEREO, bufferSize = bytes)
            }
        }
    }

    @Test fun `copy revalidates every setting`() {
        val config = PlaybackConfig()
        assertThrows(IllegalArgumentException::class.java) { config.copy(sampleRate = 0) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(channelConfig = 0) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(audioFormat = 0) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(bufferSize = 1) }
    }
}
