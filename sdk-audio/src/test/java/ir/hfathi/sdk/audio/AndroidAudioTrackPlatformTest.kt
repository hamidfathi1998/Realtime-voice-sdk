package ir.hfathi.sdk.audio

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [PlaybackAudioTrackShadow::class])
class AndroidAudioTrackPlatformTest {
    @Before fun reset() = PlaybackAudioTrackShadow.reset()

    @Test fun `default Android factory checks exact format creates MUSIC streaming output but never plays`() {
        val config = PlaybackConfig(48_000, AudioFormat.CHANNEL_OUT_STEREO, bufferSize = 4096)
        val handle = AudioTrackFactory().create(config).getOrThrow()
        assertEquals(listOf(48_000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT),
            PlaybackAudioTrackShadow.minimumArguments)
        assertEquals(listOf(AudioManager.STREAM_MUSIC, 48_000, AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT, 4096, AudioTrack.MODE_STREAM), PlaybackAudioTrackShadow.constructorArguments)
        assertEquals(listOf("minimum", "create", "state"), PlaybackAudioTrackShadow.calls)
        assertEquals(18, handle.audioSessionId)
        assertTrue(handle.isInitialized)
        PlaybackAudioTrackShadow.state = AudioTrack.STATE_UNINITIALIZED
        assertFalse(handle.isInitialized)
        handle.release()
    }

    @Test fun `adapter delegates lifecycle and nonblocking partial empty negative write results unchanged`() {
        val handle = AudioTrackFactory().create(PlaybackConfig()).getOrThrow()
        val samples = shortArrayOf(99, Short.MIN_VALUE, Short.MAX_VALUE, 99)
        handle.play()
        for (result in listOf(0, 1, 2, AudioTrack.ERROR, AudioTrack.ERROR_BAD_VALUE,
            AudioTrack.ERROR_INVALID_OPERATION, AudioTrack.ERROR_DEAD_OBJECT)) {
            PlaybackAudioTrackShadow.writeResult = result
            assertEquals(result, handle.write(samples, 1, 2))
            assertSame(samples, PlaybackAudioTrackShadow.writeSamples)
            assertEquals(listOf(1, 2, AudioTrack.WRITE_NON_BLOCKING), PlaybackAudioTrackShadow.writeArguments)
        }
        assertArrayEquals(shortArrayOf(99, Short.MIN_VALUE, Short.MAX_VALUE, 99), samples)
        handle.pause(); handle.play(); handle.stop(); handle.flush(); handle.release()
        assertEquals(2, PlaybackAudioTrackShadow.calls.count { it == "play" })
        assertEquals(1, PlaybackAudioTrackShadow.calls.count { it == "pause" })
        assertEquals(1, PlaybackAudioTrackShadow.calls.count { it == "stop" })
        assertEquals(1, PlaybackAudioTrackShadow.calls.count { it == "flush" })
        assertEquals(1, PlaybackAudioTrackShadow.calls.count { it == "release" })
    }

    @Test fun `low-level operation exceptions propagate to the future player owner`() {
        val handle = AudioTrackFactory().create(PlaybackConfig()).getOrThrow()
        val failure = IllegalStateException("native operation")
        PlaybackAudioTrackShadow.operationFailure = failure
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.play() })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.pause() })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.stop() })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.flush() })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.write(ShortArray(2), 0, 2) })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.release() })
    }

    @Test fun `native unsupported query constructor and initialization failures reach factory`() {
        val query = IllegalStateException("minimum query")
        PlaybackAudioTrackShadow.queryFailure = query
        assertSame(query, AudioTrackFactory().create(PlaybackConfig()).exceptionOrNull()!!.cause)
        PlaybackAudioTrackShadow.queryFailure = null
        PlaybackAudioTrackShadow.minimum = AudioTrack.ERROR_BAD_VALUE
        assertTrue(AudioTrackFactory().create(PlaybackConfig()).isFailure)
        assertTrue(PlaybackAudioTrackShadow.constructorArguments.isEmpty())
        PlaybackAudioTrackShadow.minimum = 2048
        val allocation = IllegalArgumentException("native allocation")
        PlaybackAudioTrackShadow.constructorFailure = allocation
        assertSame(allocation, AudioTrackFactory().create(PlaybackConfig()).exceptionOrNull()!!.cause)
        PlaybackAudioTrackShadow.constructorFailure = null
        PlaybackAudioTrackShadow.state = AudioTrack.STATE_UNINITIALIZED
        assertTrue(AudioTrackFactory().create(PlaybackConfig()).isFailure)
        assertEquals(1, PlaybackAudioTrackShadow.calls.count { it == "release" })
    }

    @Test fun `native gain delegates exactly and negative platform status remains a failure`() {
        val handle = AudioTrackFactory().create(PlaybackConfig()).getOrThrow()
        val control = handle as PlaybackVolumeControl
        control.setPlaybackVolume(0f); assertEquals(0f, PlaybackAudioTrackShadow.volume)
        control.setPlaybackVolume(0.5f); assertEquals(0.5f, PlaybackAudioTrackShadow.volume)
        PlaybackAudioTrackShadow.volumeResult = AudioTrack.ERROR_INVALID_OPERATION
        assertThrows(IllegalStateException::class.java) { control.setPlaybackVolume(1f) }
        handle.release()
    }
}

@Implements(AudioTrack::class)
class PlaybackAudioTrackShadow {
    @Implementation fun __constructor__(stream: Int, rate: Int, channels: Int, format: Int, bytes: Int, mode: Int) {
        calls += "create"
        constructorFailure?.let { throw it }
        constructorArguments = listOf(stream, rate, channels, format, bytes, mode)
    }
    @Implementation fun getState(): Int { calls += "state"; return state }
    @Implementation fun getAudioSessionId(): Int = 18
    @Implementation fun getPlaybackHeadPosition(): Int { telemetryFailure?.let { throw it }; return headPosition }
    @Implementation fun getUnderrunCount(): Int = underruns
    @Implementation fun setVolume(volume: Float): Int {
        PlaybackAudioTrackShadow.volume = volume
        return volumeResult
    }
    @Implementation fun play() { calls += "play"; operationFailure?.let { throw it } }
    @Implementation fun pause() { calls += "pause"; operationFailure?.let { throw it } }
    @Implementation fun stop() { calls += "stop"; operationFailure?.let { throw it } }
    @Implementation fun flush() { calls += "flush"; operationFailure?.let { throw it } }
    @Implementation fun release() { calls += "release"; operationFailure?.let { throw it } }
    @Implementation fun write(samples: ShortArray, offset: Int, size: Int, mode: Int): Int {
        calls += "write"; operationFailure?.let { throw it }
        writeSamples = samples; writeArguments = listOf(offset, size, mode)
        return writeResult
    }
    companion object {
        var minimum = 2048
        var state = AudioTrack.STATE_INITIALIZED
        var writeResult = 0
        var headPosition = 0
        var underruns = 0
        var telemetryFailure: Exception? = null
        var volume = 1f
        var volumeResult = AudioTrack.SUCCESS
        var queryFailure: Exception? = null
        var constructorFailure: Exception? = null
        var operationFailure: Exception? = null
        var minimumArguments = emptyList<Int>()
        var constructorArguments = emptyList<Int>()
        var writeSamples: ShortArray? = null
        var writeArguments = emptyList<Int>()
        val calls = mutableListOf<String>()
        @JvmStatic @Implementation fun getMinBufferSize(rate: Int, channels: Int, format: Int): Int {
            calls += "minimum"; queryFailure?.let { throw it }
            minimumArguments = listOf(rate, channels, format); return minimum
        }
        fun reset() {
            minimum = 2048; state = AudioTrack.STATE_INITIALIZED; writeResult = 0
            headPosition = 0; underruns = 0; telemetryFailure = null
            volume = 1f; volumeResult = AudioTrack.SUCCESS
            queryFailure = null; constructorFailure = null; operationFailure = null
            minimumArguments = emptyList(); constructorArguments = emptyList()
            writeSamples = null; writeArguments = emptyList(); calls.clear()
        }
    }
}
