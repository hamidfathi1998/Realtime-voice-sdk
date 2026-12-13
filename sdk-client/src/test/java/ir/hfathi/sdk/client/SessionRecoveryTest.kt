package ir.hfathi.sdk.client

import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.toProtocolFrame
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRecoveryTest {
    private fun TestScope.fixture() = SessionFixture(StandardTestDispatcher(testScheduler))
    private fun pcm() = AudioFrame.fromSamples(shortArrayOf(1, 2), 0, 16_000, 1)
    private fun TestScope.events(f: SessionFixture): MutableList<ClientEvent> {
        val events = mutableListOf<ClientEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.client.events.toList(events) }
        return events
    }

    @Test fun `stop cancels pending connect without advancing virtual time or starting audio`() = runTest {
        val f = fixture()
        val events = events(f)
        f.transport.open = {}
        val start = launch { f.client.startSession() }
        runCurrent()
        assertEquals(SessionState.Connecting, f.client.state.value)
        f.client.stopSession()
        start.join()
        assertTrue(start.isCancelled)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(SessionState.Idle, f.client.state.value)
        assertEquals(listOf("addListener", "connect", "disconnect", "removeListener"), f.calls.trace)
        assertTrue(events.isEmpty())
        f.transport.open = { it.onConnected() }
        f.client.startSession()
        f.client.stopSession()
    }

    @Test fun `cancellation during player or recorder startup cleans attempted resources once`() = runTest {
        for (duringCapture in listOf(false, true)) {
            val f = fixture()
            lateinit var start: Job
            val action = {
                start.cancel()
                f.recorder.listener?.onAudioFrame(pcm())
                Unit
            }
            if (duringCapture) f.recorder.startAction = action else f.player.startAction = action
            start = launch { f.client.startSession() }
            start.join()
            assertTrue(start.isCancelled)
            assertEquals(SessionState.Idle, f.client.state.value)
            assertEquals(1, f.calls.trace.count { it == "play.stop" })
            assertEquals(if (duringCapture) 1 else 0, f.calls.trace.count { it == "record.stop" })
            assertTrue(f.transport.sent.isEmpty())
            assertNull(f.recorder.listener)
            assertNull(f.transport.listener)
        }
    }

    @Test fun `connection loss at every startup boundary never becomes a listening session`() = runTest {
        for (boundary in listOf("handshake", "player", "listener", "recorder")) {
            val f = fixture()
            val fail = { f.transport.listener!!.onDisconnected("untrusted reason") }
            when (boundary) {
                "handshake" -> f.transport.open = { it.onConnected(); it.onDisconnected("lost") }
                "player" -> f.player.startAction = fail
                "listener" -> f.recorder.listenerAction = fail
                else -> f.recorder.startAction = fail
            }
            assertTrue(runCatching { f.client.startSession() }.exceptionOrNull() is VoiceError.Network)
            assertTrue(f.client.state.value is SessionState.Failed)
            assertEquals(if (boundary == "handshake") 0 else 1, f.calls.trace.count { it == "play.stop" })
            assertEquals(if (boundary == "recorder") 1 else 0, f.calls.trace.count { it == "record.stop" })
            assertNull(f.transport.listener)
            assertNull(f.recorder.listener)
            f.client.stopSession()
        }
    }

    @Test fun `runtime transport loss is terminal once and stale callbacks cannot affect recovery`() = runTest {
        val f = fixture()
        val events = events(f)
        f.client.startSession()
        val old = f.transport.listener!!
        val audio = f.recorder.listener!!
        old.onDisconnected("remote closed")
        old.onError(ErrorFrame(ErrorCode.TRANSPORT_ERROR, "late duplicate"))
        runCurrent()
        assertTrue((f.client.state.value as SessionState.Failed).error is VoiceError.Network)
        assertEquals(listOf(ClientEvent.Disconnected), events)
        assertEquals(1, f.calls.trace.count { it == "record.stop" })
        f.client.startSession()
        old.onConnected()
        old.onDisconnected("old")
        old.onError(ErrorFrame(ErrorCode.AUTHENTICATION_FAILED, "old"))
        old.onFrameReceived(pcm().toProtocolFrame(1u))
        audio.onAudioFrame(pcm())
        runCurrent()
        assertEquals(SessionState.Listening, f.client.state.value)
        assertTrue(f.transport.sent.isEmpty())
        f.client.stopSession()
        assertEquals(listOf(ClientEvent.Disconnected, ClientEvent.Disconnected), events)
    }

    @Test fun `transport errors map every category without leaking server messages`() = runTest {
        for (code in ErrorCode.entries) {
            val f = fixture()
            f.client.startSession()
            f.transport.listener!!.onError(ErrorFrame(code, "synthetic-sensitive-payload"))
            runCurrent()
            val error = (f.client.state.value as SessionState.Failed).error
            when (code) {
                ErrorCode.AUTHENTICATION_FAILED -> assertTrue(error is VoiceError.Authentication)
                ErrorCode.INVALID_FRAME, ErrorCode.CHECKSUM_MISMATCH, ErrorCode.UNSUPPORTED_CODEC,
                ErrorCode.SESSION_NOT_FOUND -> assertTrue(error is VoiceError.Protocol)
                else -> assertTrue(error is VoiceError.Network)
            }
            assertFalse(error.message.contains("synthetic-sensitive"))
            assertEquals(1, f.calls.trace.count { it == "disconnect" })
            f.client.stopSession()
        }
    }

    @Test fun `an already queued transport failure prevents a new public write`() = runTest {
        val f = fixture()
        val events = events(f)
        f.client.startSession()
        val send = async(start = CoroutineStart.UNDISPATCHED) { runCatching { f.client.sendAudio(pcm()) } }
        f.transport.listener!!.onDisconnected("lost before write executes")
        val error = send.await().exceptionOrNull()
        assertTrue(error is VoiceError.Network)
        runCurrent()
        assertTrue(f.transport.sent.isEmpty())
        assertEquals(listOf(ClientEvent.Disconnected), events)
        assertEquals(1, f.calls.trace.count { it == "record.stop" })
        f.client.stopSession()
    }

    @Test fun `retrying failed cleanup neither duplicates disconnect events nor suppressed errors`() = runTest {
        val f = fixture()
        val events = events(f)
        f.client.startSession()
        val first = IllegalStateException("recorder stop")
        val second = IllegalArgumentException("player stop")
        f.calls.failures["record.stop"] = first
        f.calls.failures["play.stop"] = second
        f.transport.listener!!.onDisconnected("lost")
        runCurrent()
        assertEquals(1, first.suppressed.size)
        repeat(2) {
            assertTrue(runCatching { f.client.stopSession() }.exceptionOrNull() is VoiceError.Unknown)
            assertEquals(listOf(second), first.suppressed.toList())
        }
        f.calls.failures.clear()
        f.client.stopSession()
        f.client.stopSession()
        assertEquals(listOf(ClientEvent.Disconnected), events)
        assertEquals(1, f.calls.trace.count { it == "disconnect" })
        assertEquals(SessionState.Idle, f.client.state.value)
    }

    @Test fun `loss before or during interrupt stops at the failed boundary and emits no success`() = runTest {
        for (boundary in listOf("queued", "play.stop", "play.start", "encode", "send")) {
            val f = fixture()
            val close = { f.transport.listener!!.onDisconnected("closed") }
            val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config,
                StandardTestDispatcher(testScheduler), nanoTime = {
                    if (boundary == "encode") close()
                    0L
                })
            val events = mutableListOf<ClientEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { client.events.toList(events) }
            client.startSession()
            val old = f.transport.listener!!
            val action = async(start = CoroutineStart.UNDISPATCHED) { runCatching { client.interrupt() } }
            if (boundary == "queued") close() else f.calls.onNextCall[boundary] = close
            val error = action.await().exceptionOrNull()
            runCurrent()
            assertTrue(boundary, error is VoiceError.Network)
            assertSame(error, (client.state.value as SessionState.Failed).error)
            assertEquals(listOf(ClientEvent.Disconnected), events)
            val starts = if (boundary == "queued" || boundary == "play.stop") 1 else 2
            assertEquals(starts, f.calls.trace.count { it == "play.start" })
            assertEquals(starts, f.calls.trace.count { it == "play.stop" })
            assertEquals(if (boundary == "send") 1 else 0, f.transport.sent.size)
            assertNull(f.recorder.listener)
            assertNull(f.transport.listener)
            client.startSession()
            old.onFrameReceived(pcm().toProtocolFrame(1u))
            runCurrent()
            assertTrue(f.player.written.isEmpty())
            client.stopSession()
        }
    }

    @Test fun `loss after interrupt success preserves event order and retries only failed releases`() = runTest {
        val cleanup = listOf("record.stop", "record.removeListener", "play.stop", "disconnect", "removeListener")
        for (failed in cleanup) {
            val f = fixture()
            val events = events(f)
            f.client.startSession()
            f.client.interrupt()
            val cause = IllegalStateException(failed)
            f.calls.failures[failed] = cause
            f.transport.listener!!.onDisconnected("closed after interrupt")
            runCurrent()
            val error = (f.client.state.value as SessionState.Failed).error
            assertTrue(error is VoiceError.Network)
            assertEquals(listOf(cause), error.suppressed.toList())
            assertEquals(cleanup, f.calls.trace.takeLast(5))
            assertTrue(runCatching { f.client.startSession() }.exceptionOrNull() is IllegalStateException)
            f.calls.failures.clear()
            val before = f.calls.trace.size
            List(2) { launch { f.client.stopSession() } }.joinAll()
            assertEquals(listOf(failed), f.calls.trace.drop(before))
            assertEquals(listOf(ClientEvent.Interrupted, ClientEvent.Disconnected), events)
            assertEquals(SessionState.Idle, f.client.state.value)
            assertNull(f.recorder.listener)
            assertNull(f.transport.listener)
            f.client.startSession()
            f.client.stopSession()
        }
    }

    @Test fun `concurrent starts interrupts and stops serialize ownership over repeated sessions`() = runTest {
        val f = fixture()
        val events = events(f)
        repeat(20) {
            val first = async { runCatching { f.client.startSession() } }
            val second = async { runCatching { f.client.startSession() } }
            runCurrent()
            assertTrue(first.await().isSuccess)
            assertTrue(second.await().exceptionOrNull() is IllegalStateException)
            val interrupt = launch { f.client.interrupt() }
            val stops = List(3) { launch { f.client.stopSession() } }
            (stops + interrupt).joinAll()
            assertEquals(SessionState.Idle, f.client.state.value)
            assertNull(f.recorder.listener)
            assertNull(f.transport.listener)
        }
        assertEquals(20, events.count { it == ClientEvent.Disconnected })
        assertEquals(20, events.count { it == ClientEvent.Interrupted })
        assertEquals(20, f.calls.trace.count { it == "record.start" })
        assertEquals(20, f.calls.trace.count { it == "record.stop" })
        assertEquals(40, f.calls.trace.count { it == "play.stop" })
    }

    @Test fun `thrown runtime dependency failures retain causes and do not leak listeners`() = runTest {
        for (operation in listOf("send", "play.write")) {
            val f = fixture()
            f.client.startSession()
            val cause = IllegalStateException(operation)
            f.calls.failures[operation] = cause
            f.calls.throwing += operation
            if (operation == "send") f.recorder.listener!!.onAudioFrame(pcm())
            else f.transport.listener!!.onFrameReceived(pcm().toProtocolFrame(1u))
            runCurrent()
            assertSame(cause, (f.client.state.value as SessionState.Failed).error.cause)
            assertNull(f.recorder.listener)
            assertNull(f.transport.listener)
            assertEquals(1, f.calls.trace.count { it == "record.stop" })
            f.calls.failures.clear()
            f.client.startSession()
            f.client.stopSession()
        }
    }

    @Test fun `immediate dispatcher and synchronous callbacks preserve lifecycle ownership`() = runTest {
        val f = SessionFixture(UnconfinedTestDispatcher(testScheduler))
        val events = events(f)
        f.client.startSession()
        f.client.sendAudio(pcm())
        f.client.interrupt()
        f.client.stopSession()
        f.client.stopSession()
        assertEquals(SessionState.Idle, f.client.state.value)
        assertEquals(listOf(ClientEvent.Interrupted, ClientEvent.Disconnected), events)
        assertNull(f.recorder.listener)
        assertNull(f.transport.listener)
        assertEquals(1, f.calls.trace.count { it == "record.stop" })
    }
}
