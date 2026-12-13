package ir.hfathi.sdk.client

import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionLifecycleTest {
    private fun TestScope.fixture() = SessionFixture(StandardTestDispatcher(testScheduler))
    private suspend inline fun <reified T : Throwable> failure(block: () -> Unit): T {
        try { block() } catch (error: Throwable) {
            assertTrue("Expected ${T::class}, got $error", error is T)
            return error as T
        }
        error("Expected ${T::class}")
    }

    @Test fun `starts only after open and releases in reverse ownership order once`() = runTest {
        val f = fixture()
        val states = mutableListOf<SessionState>()
        val events = mutableListOf<ClientEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.client.state.toList(states) }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.client.events.toList(events) }
        f.transport.open = {}
        val start = launch { f.client.startSession() }
        runCurrent()
        assertEquals(SessionState.Connecting, f.client.state.value)
        assertEquals(listOf("addListener", "connect"), f.calls.trace)
        f.transport.listener!!.onFrameReceived(ProtocolFrame(FrameType.HEARTBEAT, 0u, 0, byteArrayOf()))
        f.transport.listener!!.onConnected()
        start.join()
        assertEquals(SessionState.Listening, f.client.state.value)
        val old = f.transport.listener!!
        failure<IllegalStateException> { f.client.startSession() }
        f.client.stopSession()
        f.client.stopSession()
        assertEquals(listOf("addListener", "connect", "play.start", "record.addListener", "record.start",
            "record.stop", "record.removeListener", "play.stop", "disconnect", "removeListener"), f.calls.trace)
        assertEquals(listOf(SessionState.Idle, SessionState.Connecting, SessionState.Connected,
            SessionState.Listening, SessionState.Disconnecting, SessionState.Idle), states)
        assertEquals(listOf(ClientEvent.Disconnected), events)
        old.onConnected()
        old.onDisconnected("late")
        old.onError(ErrorFrame(ErrorCode.AUTHENTICATION_FAILED, "late"))
        assertEquals(SessionState.Idle, f.client.state.value)
        f.transport.open = { it.onConnected() }
        f.client.startSession()
        f.client.stopSession()
        assertEquals(2, f.calls.trace.count { it == "record.stop" })
    }

    @Test fun `returned and thrown startup failures release every attempted dependency`() = runTest {
        val releases = mapOf(
            "addListener" to listOf("removeListener"),
            "connect" to listOf("disconnect", "removeListener"),
            "play.start" to listOf("play.stop", "disconnect", "removeListener"),
            "record.addListener" to listOf("record.removeListener", "play.stop", "disconnect", "removeListener"),
            "record.start" to listOf("record.stop", "record.removeListener", "play.stop", "disconnect", "removeListener")
        )
        for ((operation, expected) in releases) for (throws in listOf(false, true)) {
            val f = fixture()
            val cause = IllegalArgumentException(operation)
            f.calls.failures[operation] = cause
            if (throws) f.calls.throwing += operation
            val error = failure<VoiceError> { f.client.startSession() }
            assertSame(cause, error.cause)
            assertTrue(if (operation.startsWith("record.") || operation == "play.start")
                error is VoiceError.AudioHardware else error is VoiceError.Network)
            assertEquals(expected, f.calls.trace.takeLast(expected.size))
            assertSame(error, (f.client.state.value as SessionState.Failed).error)
            f.calls.failures.clear()
            f.client.startSession()
            f.client.stopSession()
        }
    }

    @Test fun `disabling reconnect still rejects a negative retry budget before opening resources`() = runTest {
        val f = fixture()
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player,
            f.config.copy(maxReconnectAttempts = -1), StandardTestDispatcher(testScheduler))
        val error = failure<VoiceError.Network> { client.startSession() }
        assertTrue(error.cause is IllegalArgumentException)
        assertTrue(client.state.value is SessionState.Failed)
        assertTrue(f.calls.trace.isEmpty())
    }

    @Test fun `handshake auth error disconnect and timeout have truthful states`() = runTest {
        for (code in listOf(ErrorCode.AUTHENTICATION_FAILED, ErrorCode.TRANSPORT_ERROR)) {
            val f = fixture()
            f.transport.open = { it.onError(ErrorFrame(code, "untrusted server text")) }
            val error = failure<VoiceError> { f.client.startSession() }
            assertTrue(if (code == ErrorCode.AUTHENTICATION_FAILED) error is VoiceError.Authentication else error is VoiceError.Network)
            assertFalse(error.message.contains("untrusted"))
            f.client.stopSession()
            assertEquals(SessionState.Idle, f.client.state.value)
        }
        val f = fixture()
        f.transport.open = { it.onDisconnected("server text") }
        failure<VoiceError.Network> { f.client.startSession() }
        f.transport.open = {}
        val start = backgroundScope.async { runCatching { f.client.startSession() } }
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(start.await().exceptionOrNull() is VoiceError.Network)
        assertEquals(2, f.calls.trace.count { it == "disconnect" })
    }

    @Test fun `startup preserves an explicit voice error and suppresses cleanup failures`() = runTest {
        val f = fixture()
        val original = VoiceError.Authentication("denied")
        f.calls.failures["connect"] = original
        val cleanup = IllegalStateException("cleanup")
        f.calls.failures["disconnect"] = cleanup
        assertSame(original, failure<VoiceError.Authentication> { f.client.startSession() })
        assertEquals(listOf(cleanup), original.suppressed.toList())
        failure<IllegalStateException> { f.client.startSession() }
        f.calls.failures.clear()
        f.client.stopSession()
        assertEquals(2, f.calls.trace.count { it == "disconnect" })
        assertEquals(1, f.calls.trace.count { it == "removeListener" })
    }

    @Test fun `a shared exception is never added as its own suppressed cause`() = runTest {
        val f = fixture()
        val shared = VoiceError.Network("shared")
        f.calls.failures["connect"] = shared
        f.calls.failures["disconnect"] = shared
        assertSame(shared, failure<VoiceError.Network> { f.client.startSession() })
        assertTrue(shared.suppressed.isEmpty())
        f.calls.failures.clear()
        f.client.stopSession()
    }

    @Test fun `shutdown attempts all cleanup and retries only unreleased resources`() = runTest {
        val f = fixture()
        f.client.startSession()
        val first = IllegalStateException("record")
        val second = IllegalArgumentException("player")
        f.calls.failures["record.stop"] = first
        f.calls.failures["play.stop"] = second
        f.calls.failures["disconnect"] = first
        f.calls.failures["removeListener"] = IllegalStateException("listener")
        val error = failure<VoiceError.Unknown> { f.client.stopSession() }
        assertSame(first, error.cause)
        assertEquals(2, first.suppressed.size)
        assertSame(second, first.suppressed[0])
        assertEquals(listOf("record.stop", "record.removeListener", "play.stop", "disconnect", "removeListener"),
            f.calls.trace.takeLast(5))
        assertTrue(f.client.state.value is SessionState.Failed)
        f.calls.failures.clear()
        f.client.stopSession()
        assertEquals(SessionState.Idle, f.client.state.value)
        assertEquals(2, f.calls.trace.count { it == "record.stop" })
        f.client.stopSession()
        assertEquals(2, f.calls.trace.count { it == "record.stop" })
    }

    @Test fun `cancelling a pending handshake cleans up without cancelling the client`() = runTest {
        val f = fixture()
        f.transport.open = {}
        val start = launch { f.client.startSession() }
        runCurrent()
        start.cancel()
        start.join()
        assertTrue(start.isCancelled)
        assertEquals(SessionState.Idle, f.client.state.value)
        assertEquals(listOf("addListener", "connect", "disconnect", "removeListener"), f.calls.trace)
        f.transport.open = { it.onConnected() }
        f.client.startSession()
        f.client.stopSession()
    }

    @Test fun `cancellation cleanup errors remain owned and can be retried`() = runTest {
        val f = fixture()
        f.transport.open = {}
        val cleanup = IllegalStateException("cannot close")
        f.calls.failures["disconnect"] = cleanup
        var cancelled: CancellationException? = null
        val start = launch {
            try { f.client.startSession() } catch (error: CancellationException) { cancelled = error; throw error }
        }
        runCurrent()
        start.cancel()
        start.join()
        assertTrue(start.isCancelled)
        assertNotNull(cancelled)
        assertSame(cleanup, (f.client.state.value as SessionState.Failed).error.cause)
        f.calls.failures.clear()
        f.client.stopSession()
    }

    @Test fun `routing rejects calls while idle or cleanup is pending`() = runTest {
        val f = fixture()
        failure<IllegalStateException> { f.client.sendAudio(AudioFrame(byteArrayOf(0, 0))) }
        failure<IllegalStateException> { f.client.interrupt() }
        f.client.startSession()
        f.calls.failures["record.stop"] = IllegalStateException("still owned")
        failure<VoiceError.Unknown> { f.client.stopSession() }
        failure<IllegalStateException> { f.client.interrupt() }
        f.calls.failures.clear()
        f.client.stopSession()
    }

    @Test fun `constructor validates timeout and supports the default IO dispatcher`() = runTest {
        val f = fixture()
        failure<IllegalArgumentException> {
            DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config.copy(connectionTimeoutMs = 0))
        }
        val client = DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config)
        assertEquals(SessionState.Idle, client.state.value)
        for (capacity in listOf(0, 65)) failure<IllegalArgumentException> {
            DefaultRealtimeVoiceClient(f.transport, f.recorder, f.player, f.config, callbackCapacity = capacity)
        }
    }
}
