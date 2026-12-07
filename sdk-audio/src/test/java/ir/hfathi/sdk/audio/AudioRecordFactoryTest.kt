package ir.hfathi.sdk.audio

import android.media.AudioFormat
import android.media.AudioRecord
import ir.hfathi.sdk.core.models.VoiceError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioRecordFactoryTest {
    private class Handle : AudioRecordAdapter {
        var initialized = true
        var stateFailure: Exception? = null
        var releaseFailure: Exception? = null
        val calls = mutableListOf<String>()
        override val isInitialized: Boolean get() {
            calls += "state"
            stateFailure?.let { throw it }
            return initialized
        }
        override val audioSessionId = 42
        override fun startRecording() { calls += "start" }
        override fun read(samples: ShortArray, offset: Int, size: Int): Int = 0
        override fun stop() { calls += "stop" }
        override fun release() {
            calls += "release"
            releaseFailure?.let { throw it }
        }
    }

    private class Platform : AudioRecordPlatform {
        var minimum = 2048
        var queryFailure: Exception? = null
        var createFailure: Exception? = null
        val handle = Handle()
        val calls = mutableListOf<Pair<String, RecordingConfig>>()
        override fun minimumBufferSize(config: RecordingConfig): Int {
            calls += "minimum" to config
            queryFailure?.let { throw it }
            return minimum
        }
        override fun create(config: RecordingConfig): AudioRecordAdapter {
            calls += "create" to config
            createFailure?.let { throw it }
            return handle
        }
    }

    @Test
    fun `minimum check precedes allocation and success transfers an unstarted handle`() {
        val platform = Platform()
        val config = RecordingConfig(channelConfig = AudioFormat.CHANNEL_IN_STEREO,
            enableNoiseSuppressionHint = false, enableAcousticEchoCancellationHint = false)
        val result = AudioRecordFactory(platform).create(config)
        assertSame(platform.handle, result.getOrThrow())
        assertEquals(listOf("minimum" to config, "create" to config), platform.calls)
        assertSame(config, platform.calls[0].second)
        assertSame(config, platform.calls[1].second)
        assertEquals(listOf("state"), platform.handle.calls)
    }

    @Test
    fun `minimum buffer errors zero and negative values never allocate`() {
        for (minimum in listOf(Int.MIN_VALUE, AudioRecord.ERROR, AudioRecord.ERROR_BAD_VALUE, 0)) {
            val platform = Platform().apply { this.minimum = minimum }
            val error = AudioRecordFactory(platform).create(RecordingConfig()).exceptionOrNull()!!
            assertTrue(error is VoiceError.AudioHardware)
            assertTrue(error.message!!.contains("minimum buffer size $minimum"))
            assertEquals(listOf("minimum"), platform.calls.map { it.first })
            assertTrue(platform.handle.calls.isEmpty())
        }
    }

    @Test
    fun `buffer smaller than device minimum fails without rounding or allocation`() {
        for (minimum in listOf(2049, RecordingConfig.MAX_BUFFER_SIZE_BYTES + 1, Int.MAX_VALUE)) {
            val platform = Platform().apply { this.minimum = minimum }
            val error = AudioRecordFactory(platform).create(RecordingConfig()).exceptionOrNull()!!
            assertTrue(error is IllegalArgumentException)
            assertTrue(error.message!!.contains("smaller than platform minimum $minimum"))
            assertEquals(1, platform.calls.size)
        }
        for (minimum in listOf(1, 2047, 2048)) {
            val platform = Platform().apply { this.minimum = minimum }
            assertTrue(AudioRecordFactory(platform).create(RecordingConfig()).isSuccess)
        }
    }

    @Test
    fun `query and allocation exceptions retain their cause without starting anything`() {
        val platform = Platform()
        val query = IllegalStateException("query failure")
        platform.queryFailure = query
        val queried = AudioRecordFactory(platform).create(RecordingConfig()).exceptionOrNull()!!
        assertTrue(queried is VoiceError.AudioHardware)
        assertSame(query, queried.cause)
        assertTrue(queried.message!!.contains("query"))
        assertEquals(1, platform.calls.size)
        assertTrue(platform.handle.calls.isEmpty())

        for (cause in listOf(IllegalArgumentException("unsupported source"), IllegalStateException("native failure"))) {
            val failing = Platform().apply { createFailure = cause }
            val error = AudioRecordFactory(failing).create(RecordingConfig()).exceptionOrNull()!!
            assertTrue(error is VoiceError.AudioHardware)
            assertSame(cause, error.cause)
            assertTrue(error.message!!.contains("allocate"))
            assertTrue(failing.handle.calls.isEmpty())
        }
    }

    @Test
    fun `denied permission reports host ownership without requesting permission`() {
        val cause = SecurityException("denied")
        val platform = Platform().apply { createFailure = cause }
        val error = AudioRecordFactory(platform).create(RecordingConfig()).exceptionOrNull()!!
        assertTrue(error is VoiceError.AudioHardware)
        assertSame(cause, error.cause)
        assertTrue(error.message!!.contains("RECORD_AUDIO"))
        assertTrue(error.message!!.contains("host app"))
        assertTrue(platform.handle.calls.isEmpty())
    }

    @Test
    fun `uninitialized handle is released once before failure and can be retried`() {
        val platform = Platform().apply { handle.initialized = false }
        val factory = AudioRecordFactory(platform)
        val error = factory.create(RecordingConfig()).exceptionOrNull()!!
        assertTrue(error is VoiceError.AudioHardware)
        assertTrue(error.cause is IllegalStateException)
        assertTrue(error.cause!!.message!!.contains("not initialized"))
        assertEquals(listOf("state", "release"), platform.handle.calls)
        assertEquals(0, error.suppressed.size)
        platform.handle.initialized = true
        assertSame(platform.handle, factory.create(RecordingConfig()).getOrThrow())
        assertEquals(listOf("state", "release", "state"), platform.handle.calls)
    }

    @Test
    fun `state and release failures preserve primary cause and suppressed cleanup error`() {
        val state = IllegalStateException("state getter")
        val cleanup = IllegalStateException("release")
        val platform = Platform().apply { handle.stateFailure = state; handle.releaseFailure = cleanup }
        val error = AudioRecordFactory(platform).create(RecordingConfig()).exceptionOrNull()!!
        assertSame(state, error.cause)
        assertEquals(listOf(cleanup), error.suppressed.toList())
        assertEquals(listOf("state", "release"), platform.handle.calls)
        assertFalse(platform.handle.calls.contains("start"))
    }

    @Test
    fun `uninitialized state remains primary if cleanup also fails`() {
        val platform = Platform().apply { handle.initialized = false; handle.releaseFailure = SecurityException("release") }
        val error = AudioRecordFactory(platform).create(RecordingConfig()).exceptionOrNull()!!
        assertTrue(error.cause is IllegalStateException)
        assertSame(platform.handle.releaseFailure, error.suppressed.single())
        assertEquals(listOf("state", "release"), platform.handle.calls)
    }
}
