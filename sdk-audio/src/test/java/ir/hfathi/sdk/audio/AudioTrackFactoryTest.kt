package ir.hfathi.sdk.audio

import android.media.AudioTrack
import ir.hfathi.sdk.core.models.VoiceError
import org.junit.Assert.*
import org.junit.Test

class AudioTrackFactoryTest {
    private class Handle : AudioTrackAdapter {
        var initialized = true
        var stateFailure: Exception? = null
        var releaseFailure: Exception? = null
        val calls = mutableListOf<String>()
        override val isInitialized: Boolean get() {
            calls += "state"; stateFailure?.let { throw it }; return initialized
        }
        override val audioSessionId = 9
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun stop() { calls += "stop" }
        override fun flush() { calls += "flush" }
        override fun write(samples: ShortArray, offset: Int, size: Int) = 0
        override fun release() { calls += "release"; releaseFailure?.let { throw it } }
    }
    private class Platform : AudioTrackPlatform {
        var minimum = 2048
        var queryFailure: Exception? = null
        var allocationFailure: Exception? = null
        val handle = Handle()
        val calls = mutableListOf<Pair<String, PlaybackConfig>>()
        override fun minimumBufferSize(config: PlaybackConfig): Int {
            calls += "minimum" to config; queryFailure?.let { throw it }; return minimum
        }
        override fun create(config: PlaybackConfig): AudioTrackAdapter {
            calls += "create" to config; allocationFailure?.let { throw it }; return handle
        }
    }

    @Test fun `minimum check precedes allocation and success transfers initialized unstarted ownership`() {
        val platform = Platform()
        val config = PlaybackConfig()
        assertSame(platform.handle, AudioTrackFactory(platform).create(config).getOrThrow())
        assertEquals(listOf("minimum" to config, "create" to config), platform.calls)
        assertSame(config, platform.calls[1].second)
        assertEquals(listOf("state"), platform.handle.calls)
    }

    @Test fun `zero negative and native minimum errors never allocate`() {
        for (minimum in listOf(Int.MIN_VALUE, AudioTrack.ERROR, AudioTrack.ERROR_BAD_VALUE, 0)) {
            val platform = Platform().apply { this.minimum = minimum }
            val error = AudioTrackFactory(platform).create(PlaybackConfig()).exceptionOrNull()!!
            assertTrue(error is VoiceError.AudioHardware)
            assertTrue(error.message!!.contains("minimum buffer size $minimum"))
            assertEquals(listOf("minimum"), platform.calls.map { it.first })
            assertTrue(platform.handle.calls.isEmpty())
        }
    }

    @Test fun `undersized buffer fails before allocation without silent rounding`() {
        for (minimum in listOf(2049, PlaybackConfig.MAX_BUFFER_SIZE_BYTES + 1, Int.MAX_VALUE)) {
            val platform = Platform().apply { this.minimum = minimum }
            val failure = AudioTrackFactory(platform).create(PlaybackConfig()).exceptionOrNull()!!
            assertTrue(failure is IllegalArgumentException)
            assertTrue(failure.message!!.contains("smaller than platform minimum"))
            assertEquals(1, platform.calls.size)
        }
        for (minimum in listOf(1, 2047, 2048)) {
            val platform = Platform().apply { this.minimum = minimum }
            assertTrue(AudioTrackFactory(platform).create(PlaybackConfig()).isSuccess)
        }
    }

    @Test fun `query and allocation exceptions retain their exact cause without lifecycle calls`() {
        val platform = Platform()
        val query = IllegalStateException("query")
        platform.queryFailure = query
        assertSame(query, AudioTrackFactory(platform).create(PlaybackConfig()).exceptionOrNull()!!.cause)
        assertEquals(1, platform.calls.size)
        assertTrue(platform.handle.calls.isEmpty())
        for (cause in listOf(SecurityException("audio policy"), IllegalArgumentException("unsupported"))) {
            val failing = Platform().apply { allocationFailure = cause }
            val failure = AudioTrackFactory(failing).create(PlaybackConfig()).exceptionOrNull()!!
            assertTrue(failure is VoiceError.AudioHardware)
            assertSame(cause, failure.cause)
            assertTrue(failing.handle.calls.isEmpty())
        }
    }

    @Test fun `uninitialized allocation releases once can retry and never plays audio`() {
        val platform = Platform().apply { handle.initialized = false }
        val factory = AudioTrackFactory(platform)
        val failure = factory.create(PlaybackConfig()).exceptionOrNull()!!
        assertTrue(failure.cause is IllegalStateException)
        assertEquals(listOf("state", "release"), platform.handle.calls)
        assertEquals(0, failure.suppressed.size)
        platform.handle.initialized = true
        assertSame(platform.handle, factory.create(PlaybackConfig()).getOrThrow())
        assertEquals(listOf("state", "release", "state"), platform.handle.calls)
    }

    @Test fun `state getter failure and cleanup failure preserve primary plus suppressed errors`() {
        val state = IllegalStateException("state getter")
        val cleanup = IllegalStateException("release")
        val platform = Platform().apply { handle.stateFailure = state; handle.releaseFailure = cleanup }
        val failure = AudioTrackFactory(platform).create(PlaybackConfig()).exceptionOrNull()!!
        assertSame(state, failure.cause)
        assertEquals(listOf(cleanup), failure.suppressed.toList())
        assertEquals(listOf("state", "release"), platform.handle.calls)
    }

    @Test fun `uninitialized status remains primary when release also fails`() {
        val platform = Platform().apply { handle.initialized = false; handle.releaseFailure = SecurityException("release") }
        val failure = AudioTrackFactory(platform).create(PlaybackConfig()).exceptionOrNull()!!
        assertTrue(failure.cause is IllegalStateException)
        assertSame(platform.handle.releaseFailure, failure.suppressed.single())
    }
}
