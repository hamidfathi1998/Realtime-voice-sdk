package ir.hfathi.sdk.client

import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.protocol.toAudioFrame
import ir.hfathi.sdk.protocol.toProtocolFrame
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRoutingTest {
    private fun TestScope.fixture(capacity: Int = 32) = SessionFixture(StandardTestDispatcher(testScheduler), capacity)
    private fun pcm(value: Short = 1) = AudioFrame.fromSamples(shortArrayOf(value), -25, 16_000, 1)
    private fun TestScope.events(client: DefaultRealtimeVoiceClient): MutableList<ClientEvent> {
        val events = mutableListOf<ClientEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { client.events.toList(events) }
        return events
    }

    @Test fun `captured and public PCM share a session sequence and restart resets it`() = runTest {
        val f = fixture()
        f.client.startSession()
        f.recorder.listener!!.onAudioFrame(pcm(7))
        runCurrent()
        f.client.sendAudio(pcm(-7))
        assertEquals(listOf(1u, 2u), f.transport.sent.map { it.sequenceNumber })
        assertEquals(listOf(pcm(7), pcm(-7)), f.transport.sent.map { it.toAudioFrame(16_000, 1) })
        val stale = f.recorder.listener!!
        f.client.stopSession()
        stale.onAudioFrame(pcm(10))
        f.client.startSession()
        stale.onAudioFrame(pcm(20))
        f.client.sendAudio(pcm(30))
        assertEquals(listOf(1u, 2u, 1u), f.transport.sent.map { it.sequenceNumber })
        f.client.stopSession()
    }

    @Test fun `incoming PCM transcripts speech and end markers preserve order without duplicates`() = runTest {
        val f = fixture()
        val events = events(f.client)
        f.client.startSession()
        val listener = f.transport.listener!!
        listener.onFrameReceived(pcm().toProtocolFrame(UInt.MAX_VALUE))
        listener.onFrameReceived(pcm().toProtocolFrame(UInt.MAX_VALUE))
        listener.onFrameReceived(control(0u, 1, byteArrayOf(0) + "par".toByteArray()))
        listener.onFrameReceived(control(1u, 1, byteArrayOf(3) + "partial".toByteArray()))
        listener.onFrameReceived(control(2u, 2))
        listener.onFrameReceived(control(3u, 2))
        listener.onFrameReceived(control(4u, 3))
        listener.onFrameReceived(control(5u, 3))
        listener.onFrameReceived(control(6u, 5))
        listener.onFrameReceived(control(7u, 4))
        listener.onFrameReceived(ProtocolFrame(FrameType.HEARTBEAT, 8u, 0, byteArrayOf()))
        runCurrent()
        assertEquals(listOf(ClientEvent.ServerAudioChunk(pcm()),
            ClientEvent.TranscriptReceived("par", false, false),
            ClientEvent.TranscriptReceived("partial", true, true),
            ClientEvent.UserStartedSpeaking, ClientEvent.UserStoppedSpeaking), events)
        assertEquals(listOf(pcm()), f.player.written)
        assertEquals(SessionState.Listening, f.client.state.value)
        f.client.stopSession()
        listener.onFrameReceived(control(9u, 1, byteArrayOf(0) + "late".toByteArray()))
        runCurrent()
        assertEquals(ClientEvent.Disconnected, events.last())
        assertEquals(6, events.size)
    }

    @Test fun `queued protocol payloads are copied before callback owners can mutate them`() = runTest {
        val f = fixture()
        val events = events(f.client)
        f.client.startSession()
        val frame = control(1u, 1, byteArrayOf(2) + "safe".toByteArray())
        f.transport.listener!!.onFrameReceived(frame)
        frame.payload.fill(0)
        runCurrent()
        assertEquals(listOf(ClientEvent.TranscriptReceived("safe", false, true)), events)
        f.client.stopSession()
    }

    @Test fun `malformed repeats never reach the codec but a fresh invalid control ends the session`() = runTest {
        val f = fixture()
        val decoded = mutableListOf<UInt>()
        val binary = BinarySessionCodec()
        val codec = object : SessionCodec by binary {
            override fun decode(frame: ProtocolFrame): SessionMessage {
                decoded += frame.sequenceNumber
                return binary.decode(frame)
            }
        }
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config,
            StandardTestDispatcher(testScheduler), codec = codec)
        val events = events(client)
        client.startSession()
        val listener = f.transport.listener!!
        listener.onFrameReceived(pcm(1).toProtocolFrame(UInt.MAX_VALUE))
        listener.onFrameReceived(ProtocolFrame(FrameType.AUDIO_DATA, UInt.MAX_VALUE, 0L, byteArrayOf(1)))
        listener.onFrameReceived(control(UInt.MAX_VALUE - 1u, 99))
        listener.onFrameReceived(control(0x7fffffffu, 99)) // Exactly half the sequence space away.
        listener.onFrameReceived(pcm(2).toProtocolFrame(0u))
        listener.onFrameReceived(pcm(3).toProtocolFrame(3u))
        runCurrent()
        assertEquals(listOf(UInt.MAX_VALUE, 0u, 3u), decoded)
        assertEquals(listOf(pcm(1), pcm(2), pcm(3)), f.player.written)
        assertEquals(f.player.written.map { ClientEvent.ServerAudioChunk(it) }, events)
        assertEquals(SessionState.Speaking, client.state.value)

        listener.onFrameReceived(control(4u, 99))
        runCurrent()
        assertTrue((client.state.value as SessionState.Failed).error is VoiceError.Protocol)
        assertEquals(ClientEvent.Disconnected, events.last())
        assertEquals(4, events.size)
        client.stopSession()
        assertEquals(1, f.calls.trace.count { it == "disconnect" })
        assertNull(f.recorder.listener)
    }

    @Test fun `interrupt flushes playback and drops audio already queued before the action`() = runTest {
        val f = fixture()
        val events = events(f.client)
        f.client.startSession()
        f.transport.listener!!.onFrameReceived(pcm().toProtocolFrame(1u))
        runCurrent()
        assertEquals(SessionState.Speaking, f.client.state.value)
        val interrupt = launch(start = CoroutineStart.UNDISPATCHED) { f.client.interrupt() }
        f.transport.listener!!.onFrameReceived(pcm(2).toProtocolFrame(2u))
        interrupt.join()
        runCurrent()
        assertEquals(listOf(pcm()), f.player.written)
        assertEquals(SessionState.Listening, f.client.state.value)
        assertEquals(ClientEvent.Interrupted, events.last())
        assertArrayEquals(byteArrayOf(1, 4), f.transport.sent.last().payload)
        assertEquals(1u, f.transport.sent.last().sequenceNumber)
        assertEquals(listOf("play.stop", "play.start", "send"), f.calls.trace.takeLast(3))
        f.client.interrupt()
        assertEquals(2, events.count { it == ClientEvent.Interrupted })
        assertEquals(2u, f.transport.sent.last().sequenceNumber)
        f.client.stopSession()
    }

    @Test fun `interrupt accepts an injected monotonic clock and codec`() = runTest {
        val f = fixture()
        val codec = BinarySessionCodec()
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config,
            StandardTestDispatcher(testScheduler), codec = codec, nanoTime = { -1234 })
        client.startSession()
        client.interrupt()
        assertEquals(-1234L, f.transport.sent.single().timestamp)
        client.stopSession()
    }

    @Test fun `wrong public PCM format is rejected without consuming a sequence or stopping capture`() = runTest {
        val f = fixture()
        f.client.startSession()
        assertTrue(runCatching { f.client.sendAudio(AudioFrame(byteArrayOf(0, 0))) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(SessionState.Listening, f.client.state.value)
        assertTrue(f.transport.sent.isEmpty())
        f.client.sendAudio(pcm())
        assertEquals(1u, f.transport.sent.single().sequenceNumber)
        f.client.stopSession()
    }

    @Test fun `send failure and cleanup errors fail the session and retain failed ownership`() = runTest {
        val f = fixture()
        val events = events(f.client)
        f.client.startSession()
        val cause = IllegalStateException("send")
        val cleanup = IllegalStateException("stop")
        f.calls.failures["send"] = cause
        f.calls.failures["record.stop"] = cleanup
        val error = runCatching { f.client.sendAudio(pcm()) }.exceptionOrNull() as VoiceError.Network
        assertSame(cause, error.cause)
        assertEquals(listOf(cleanup), error.suppressed.toList())
        assertSame(error, (f.client.state.value as SessionState.Failed).error)
        assertEquals(listOf(ClientEvent.Disconnected), events)
        f.calls.failures.clear()
        f.client.stopSession()
    }

    @Test fun `capture transmission and format failures are observable and cleanup once`() = runTest {
        for (badFormat in listOf(false, true)) {
            val f = fixture()
            f.client.startSession()
            if (!badFormat) f.calls.failures["send"] = IllegalStateException("network")
            f.recorder.listener!!.onAudioFrame(if (badFormat) AudioFrame(byteArrayOf(0, 0)) else pcm())
            runCurrent()
            val error = (f.client.state.value as SessionState.Failed).error
            assertTrue(if (badFormat) error is VoiceError.Protocol else error is VoiceError.Network)
            assertEquals(1, f.calls.trace.count { it == "record.stop" })
            f.calls.failures.clear()
            f.client.stopSession()
        }
    }

    @Test fun `malformed input oversized callbacks and failed playback never emit a successful chunk`() = runTest {
        for (kind in listOf("malformed", "oversized", "playback", "serverError")) {
            val f = fixture()
            val events = events(f.client)
            f.client.startSession()
            val frame = when (kind) {
                "malformed" -> control(1u, 99)
                "oversized" -> ProtocolFrame(FrameType.CONTROL, 1u, 0, ByteArray(65_537))
                "serverError" -> ProtocolFrame(FrameType.ERROR, 1u, 0, byteArrayOf())
                else -> {
                    f.calls.failures["play.write"] = IllegalArgumentException("track")
                    pcm().toProtocolFrame(1u)
                }
            }
            f.transport.listener!!.onFrameReceived(frame)
            runCurrent()
            val error = (f.client.state.value as SessionState.Failed).error
            assertTrue(if (kind == "playback") error is VoiceError.AudioHardware else error is VoiceError.Protocol)
            assertEquals(listOf(ClientEvent.Disconnected), events)
            f.client.stopSession()
        }
    }

    @Test fun `bounded callback queue overflow fails rather than dropping PCM silently`() = runTest {
        val f = fixture(1)
        f.client.startSession()
        val listener = f.recorder.listener!!
        listener.onAudioFrame(pcm(1))
        listener.onAudioFrame(pcm(2))
        listener.onAudioFrame(pcm(3))
        listener.onAudioFrame(pcm(4))
        runCurrent()
        assertTrue((f.client.state.value as SessionState.Failed).error is VoiceError.Unknown)
        assertTrue(f.transport.sent.isEmpty())
        listener.onAudioFrame(pcm(5))
        f.client.stopSession()
    }

    @Test fun `failed interrupt at each dependency maps its cause and cleans up`() = runTest {
        for (operation in listOf("play.stop", "play.start", "send")) {
            val f = fixture()
            f.client.startSession()
            val cause = IllegalStateException(operation)
            f.calls.failures[operation] = cause
            val error = runCatching { f.client.interrupt() }.exceptionOrNull() as VoiceError
            assertSame(cause, error.cause)
            assertTrue(if (operation.startsWith("play")) error is VoiceError.AudioHardware else error is VoiceError.Network)
            assertTrue(f.client.state.value is SessionState.Failed)
            f.calls.failures.clear()
            f.client.stopSession()
        }
    }

    @Test fun `a runtime failure shared with cleanup is not suppressed onto itself`() = runTest {
        val f = fixture()
        val shared = VoiceError.Protocol("shared")
        val codec = object : SessionCodec {
            override fun decode(frame: ProtocolFrame): SessionMessage = throw shared
            override fun interrupt(sequence: UInt, timestampNs: Long) = control(sequence, 4)
        }
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config,
            StandardTestDispatcher(testScheduler), codec = codec)
        client.startSession()
        f.calls.failures["play.stop"] = shared
        f.transport.listener!!.onFrameReceived(control(1u, 2))
        runCurrent()
        assertSame(shared, (client.state.value as SessionState.Failed).error)
        assertTrue(shared.suppressed.isEmpty())
        f.calls.failures.clear()
        client.stopSession()
    }
}
