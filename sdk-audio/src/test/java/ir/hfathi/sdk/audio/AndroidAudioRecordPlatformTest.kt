package ir.hfathi.sdk.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import ir.hfathi.sdk.core.models.VoiceError
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** Exercises the real SDK adapter against a deterministic Android shadow, NOT a microphone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [RecordingAudioRecordShadow::class])
class AndroidAudioRecordPlatformTest {
    @Before
    fun reset() = RecordingAudioRecordShadow.reset()

    @Test
    fun `default factory queries and constructs with exact Android arguments without starting`() {
        val config = RecordingConfig(audioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate = 48_000, channelConfig = AudioFormat.CHANNEL_IN_STEREO, bufferSize = 4096)
        val handle = AudioRecordFactory().create(config).getOrThrow()
        assertEquals(listOf(48_000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT),
            RecordingAudioRecordShadow.minimumArguments)
        assertEquals(listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, 48_000,
            AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT, 4096),
            RecordingAudioRecordShadow.constructorArguments)
        assertEquals(listOf("minimum", "create", "state"), RecordingAudioRecordShadow.calls)
        assertEquals(42, handle.audioSessionId)
        assertTrue(handle.isInitialized)
        RecordingAudioRecordShadow.state = AudioRecord.STATE_UNINITIALIZED
        assertFalse(handle.isInitialized)
        handle.release()
    }

    @Test
    fun `adapter forwards blocking reads offsets counts and raw results without a loop`() {
        val handle = AudioRecordFactory().create(RecordingConfig()).getOrThrow()
        val samples = ShortArray(6) { 99 }
        handle.startRecording()
        RecordingAudioRecordShadow.readResult = 2
        assertEquals(2, handle.read(samples, 1, 4))
        assertSame(samples, RecordingAudioRecordShadow.readBuffer)
        assertEquals(listOf(1, 4, AudioRecord.READ_BLOCKING), RecordingAudioRecordShadow.readArguments)
        assertArrayEquals(shortArrayOf(99, Short.MIN_VALUE, Short.MAX_VALUE, 99, 99, 99), samples)
        for (result in listOf(0, 1, AudioRecord.ERROR, AudioRecord.ERROR_BAD_VALUE,
            AudioRecord.ERROR_INVALID_OPERATION, AudioRecord.ERROR_DEAD_OBJECT)) {
            RecordingAudioRecordShadow.readResult = result
            assertEquals(result, handle.read(samples, 0, 4))
        }
        handle.stop()
        handle.release()
        assertEquals("release", RecordingAudioRecordShadow.calls.last())
        assertEquals(1, RecordingAudioRecordShadow.calls.count { it == "start" })
        assertEquals(1, RecordingAudioRecordShadow.calls.count { it == "stop" })
        assertEquals(1, RecordingAudioRecordShadow.calls.count { it == "release" })
    }

    @Test
    fun `adapter exceptions pass to the owner for lifecycle handling`() {
        val handle = AudioRecordFactory().create(RecordingConfig()).getOrThrow()
        val failure = IllegalStateException("native operation")
        RecordingAudioRecordShadow.operationFailure = failure
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.startRecording() })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.read(ShortArray(2), 0, 2) })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.stop() })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { handle.release() })
    }

    @Test
    fun `Android minimum and constructor failures reach the factory with original causes`() {
        val query = IllegalStateException("minimum query")
        RecordingAudioRecordShadow.queryFailure = query
        assertSame(query, AudioRecordFactory().create(RecordingConfig()).exceptionOrNull()!!.cause)
        RecordingAudioRecordShadow.queryFailure = null
        RecordingAudioRecordShadow.minimum = AudioRecord.ERROR_BAD_VALUE
        assertTrue(AudioRecordFactory().create(RecordingConfig()).isFailure)
        assertEquals(emptyList<Int>(), RecordingAudioRecordShadow.constructorArguments)

        RecordingAudioRecordShadow.minimum = 2048
        for (cause in listOf(SecurityException("denied"), IllegalArgumentException("source"))) {
            RecordingAudioRecordShadow.constructorFailure = cause
            val error = AudioRecordFactory().create(RecordingConfig()).exceptionOrNull()!!
            assertTrue(error is VoiceError.AudioHardware)
            assertSame(cause, error.cause)
        }
    }

    @Test
    fun `real adapter uninitialized state triggers factory release without capture`() {
        RecordingAudioRecordShadow.state = AudioRecord.STATE_UNINITIALIZED
        assertTrue(AudioRecordFactory().create(RecordingConfig()).isFailure)
        assertEquals(listOf("minimum", "create", "state", "release"), RecordingAudioRecordShadow.calls)
    }
}

/** Test-only platform replacement; no real permission/hardware support is implied. */
@Implements(AudioRecord::class)
class RecordingAudioRecordShadow {
    @Implementation
    fun __constructor__(source: Int, rate: Int, channels: Int, format: Int, bytes: Int) {
        calls += "create"
        constructorFailure?.let { throw it }
        constructorArguments = listOf(source, rate, channels, format, bytes)
    }

    @Implementation
    fun getState(): Int {
        calls += "state"
        return state
    }

    @Implementation
    fun getAudioSessionId(): Int = 42

    @Implementation
    fun startRecording() {
        calls += "start"
        operationFailure?.let { throw it }
    }

    @Implementation
    fun read(samples: ShortArray, offset: Int, size: Int, mode: Int): Int {
        calls += "read"
        operationFailure?.let { throw it }
        readBuffer = samples
        readArguments = listOf(offset, size, mode)
        if (readResult == 2) {
            samples[offset] = Short.MIN_VALUE
            samples[offset + 1] = Short.MAX_VALUE
        }
        return readResult
    }

    @Implementation
    fun stop() {
        calls += "stop"
        operationFailure?.let { throw it }
    }

    @Implementation
    fun release() {
        calls += "release"
        operationFailure?.let { throw it }
    }

    companion object {
        var minimum = 2048
        var state = AudioRecord.STATE_INITIALIZED
        var readResult = 0
        var queryFailure: Exception? = null
        var constructorFailure: Exception? = null
        var operationFailure: Exception? = null
        var minimumArguments = emptyList<Int>()
        var constructorArguments = emptyList<Int>()
        var readArguments = emptyList<Int>()
        var readBuffer: ShortArray? = null
        val calls = mutableListOf<String>()

        @JvmStatic
        @Implementation
        fun getMinBufferSize(rate: Int, channels: Int, format: Int): Int {
            calls += "minimum"
            queryFailure?.let { throw it }
            minimumArguments = listOf(rate, channels, format)
            return minimum
        }

        fun reset() {
            minimum = 2048
            state = AudioRecord.STATE_INITIALIZED
            readResult = 0
            queryFailure = null
            constructorFailure = null
            operationFailure = null
            minimumArguments = emptyList()
            constructorArguments = emptyList()
            readArguments = emptyList()
            readBuffer = null
            calls.clear()
        }
    }
}
