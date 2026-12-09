package ir.hfathi.realtime_voice_sdk.session

import ir.hfathi.sdk.core.RealtimeVoiceClient
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SampleSessionControllerTest {
    private class Client : RealtimeVoiceClient {
        override val state = MutableStateFlow<SessionState>(SessionState.Idle)
        override val events = MutableSharedFlow<ClientEvent>()
        var starts = 0
        var stops = 0
        var interrupts = 0
        var start: suspend () -> Unit = { state.value = SessionState.Listening }
        var stop: suspend () -> Unit = { state.value = SessionState.Idle }
        var interruptAction: suspend () -> Unit = { state.value = SessionState.Listening }
        override suspend fun startSession() { starts++; start() }
        override suspend fun stopSession() { stops++; stop() }
        override suspend fun interrupt() { interrupts++; interruptAction() }
        override suspend fun sendAudio(frame: AudioFrame) = Unit
    }

    private class Fixture(scope: CoroutineScope) {
        val clients = mutableListOf<Client>()
        val addresses = mutableListOf<String>()
        var prepare: () -> Client = { Client() }
        val controller = SampleSessionController({ address ->
            addresses += address
            prepare().also { clients += it }
        }, scope)
        val state get() = controller.state.value
        fun ready() {
            controller.editEndpoint("  wss://server.example/voice  ")
            controller.permissionChanged(true)
        }
    }

    @Test fun `only credential-free TLS server addresses are ready`() {
        for (value in listOf("", " \n ")) assertEquals(EndpointStatus.MISSING, endpointStatus(value))
        for (value in listOf("not a uri", "https://server.example", "ws://server.example", "wss:opaque",
            "wss:///voice", "wss://Synthetic:user@server.example", "wss://server.example?token=Synthetic",
            "wss://server.example#fragment", "wss://server.example:0", "wss://server.example:65536")) {
            assertEquals(value, EndpointStatus.INVALID, endpointStatus(value))
        }
        for (value in listOf("wss://server.example", " wss://server.example/voice ",
            "wss://server.example:1/voice", "wss://server.example:65535", "wss://[::1]:443/voice")) {
            assertEquals(value, EndpointStatus.READY, endpointStatus(value))
        }
    }

    @Test fun `permission and address gate every initial action without constructing a client`() = runTest {
        val f = Fixture(backgroundScope)
        assertEquals(EndpointStatus.MISSING, f.state.configuration)
        assertEquals(SampleStatus.IDLE, f.state.status)
        assertTrue(f.state.canEdit)
        assertTrue(f.state.canRequestPermission)
        assertFalse(f.state.canStart)
        assertFalse(f.state.canStop)
        assertFalse(f.state.canInterrupt)
        f.controller.start(); f.controller.stop(); f.controller.interrupt()
        f.controller.permissionChanged(true)
        assertFalse(f.state.canRequestPermission)
        assertFalse(f.state.canStart)
        f.controller.start()
        f.controller.editEndpoint("ws://server.example")
        assertFalse(f.state.canStart)
        f.controller.start()
        f.controller.editEndpoint("wss://server.example")
        f.controller.permissionChanged(false)
        assertTrue(f.state.canRequestPermission)
        assertFalse(f.state.canStart)
        f.controller.start()
        runCurrent()
        assertTrue(f.clients.isEmpty())
        assertTrue(f.addresses.isEmpty())
        assertEquals(SampleStatus.IDLE, f.state.status)
    }

    @Test fun `finishing a stop keeps configuration locked until the operation completes`() {
        val releasing = SampleState(
            endpoint = "wss://server.example",
            permissionGranted = true,
            operation = SampleOperation.STOPPING
        )
        assertFalse(releasing.canEdit)
        assertFalse(releasing.canStart)
        assertFalse(releasing.canRequestPermission)
        assertFalse(releasing.canStop)
        assertFalse(releasing.canInterrupt)
        assertTrue(releasing.copy(operation = SampleOperation.NONE).canStart)
    }

    @Test fun `loading follows SDK state and serializes repeated controls without pretending to connect`() = runTest {
        val f = Fixture(backgroundScope)
        val opened = CompletableDeferred<Unit>()
        val interrupt = CompletableDeferred<Unit>()
        val client = Client().also {
            it.start = { it.state.value = SessionState.Connecting; opened.await(); it.state.value = SessionState.Listening }
            it.interruptAction = { interrupt.await(); it.state.value = SessionState.Listening }
        }
        f.prepare = { client }
        f.ready()
        f.controller.start()
        assertEquals(SampleOperation.STARTING, f.state.operation)
        assertEquals(SampleStatus.IDLE, f.state.status)
        assertFalse(f.state.canEdit)
        assertFalse(f.state.canRequestPermission)
        assertFalse(f.state.canStart)
        assertTrue(f.state.canStop)
        assertFalse(f.state.canInterrupt)
        f.controller.editEndpoint("wss://other.example")
        assertEquals("  wss://server.example/voice  ", f.state.endpoint)
        f.controller.start(); f.controller.interrupt()
        runCurrent()
        assertEquals(1, client.starts)
        assertEquals(SampleStatus.CONNECTING, f.state.status)
        assertEquals(listOf("wss://server.example/voice"), f.addresses)
        client.state.value = SessionState.Connected
        runCurrent()
        assertEquals(SampleStatus.CONNECTED, f.state.status)
        assertFalse(f.state.canInterrupt)
        opened.complete(Unit)
        runCurrent()
        assertEquals(SampleOperation.NONE, f.state.operation)
        assertEquals(SampleStatus.LISTENING, f.state.status)
        assertTrue(f.state.canInterrupt)
        client.state.value = SessionState.Speaking
        runCurrent()
        assertEquals(SampleStatus.SPEAKING, f.state.status)
        assertTrue(f.state.canInterrupt)
        f.controller.interrupt(); f.controller.interrupt()
        runCurrent()
        assertEquals(1, client.interrupts)
        assertEquals(SampleOperation.INTERRUPTING, f.state.operation)
        assertFalse(f.state.canInterrupt)
        assertTrue(f.state.canStop)
        interrupt.complete(Unit)
        runCurrent()
        assertEquals(SampleOperation.NONE, f.state.operation)
        assertEquals(SampleStatus.LISTENING, f.state.status)
        f.controller.stop()
        runCurrent()
        assertEquals(1, client.stops)
        assertEquals(SampleStatus.IDLE, f.state.status)
        assertTrue(f.state.canStart)
        assertFalse(f.state.hasSession)
        client.state.value = SessionState.Speaking
        runCurrent()
        assertEquals(SampleStatus.IDLE, f.state.status)
    }

    @Test fun `stop cancels a pending start and a queued start without acquiring twice`() = runTest {
        val f = Fixture(backgroundScope)
        var cancelled = false
        f.prepare = { Client().also { it.start = { try { awaitCancellation() } finally { cancelled = true } } } }
        f.ready()
        f.controller.start()
        runCurrent()
        f.controller.stop(); f.controller.stop()
        assertEquals(SampleOperation.STOPPING, f.state.operation)
        assertFalse(f.state.canStop)
        runCurrent()
        assertTrue(cancelled)
        assertEquals(1, f.clients.single().stops)
        assertTrue(f.state.canStart)
        assertNull(f.state.failure)
        f.controller.start()
        f.controller.stop() // Stop before the second start's scheduled coroutine runs.
        runCurrent()
        assertEquals(0, f.clients.last().starts)
        assertEquals(1, f.clients.last().stops)
        assertFalse(f.state.hasSession)
    }

    @Test fun `preparation failures are safe and retryable without fake ownership`() = runTest {
        val f = Fixture(backgroundScope)
        f.ready()
        f.prepare = { throw IllegalStateException("Synthetic.sensitive-preparation") }
        f.controller.start()
        assertEquals(SampleFailure.PREPARE, f.state.failure)
        assertTrue(f.state.canStart)
        assertFalse(f.state.hasSession)
        assertFalse(f.state.toString().contains("Synthetic"))
        assertFalse(f.state.toString().contains("server.example"))
        f.controller.editEndpoint("wss://new.example")
        assertNull(f.state.failure)
        f.prepare = { Client() }
        f.controller.start()
        runCurrent()
        assertEquals(SampleStatus.LISTENING, f.state.status)
        f.controller.stop()
        runCurrent()
    }

    @Test fun `failed start and failed stop retain ownership until cleanup succeeds`() = runTest {
        val f = Fixture(backgroundScope)
        val original = VoiceError.Network("Synthetic.private-server-reason")
        val client = Client().also { it.start = { it.state.value = SessionState.Failed(original); throw original } }
        f.prepare = { client }
        f.ready(); f.controller.start()
        runCurrent()
        assertEquals(SampleStatus.FAILED, f.state.status)
        assertEquals(SampleFailure.START, f.state.failure)
        assertFalse(f.state.canStart)
        assertFalse(f.state.canInterrupt)
        assertTrue(f.state.canStop)
        assertFalse(f.state.toString().contains("Synthetic"))
        client.stop = { throw IllegalStateException("Synthetic.cleanup") }
        f.controller.stop()
        runCurrent()
        assertEquals(SampleFailure.STOP, f.state.failure)
        assertTrue(f.state.hasSession)
        assertFalse(f.state.canStart)
        assertTrue(f.state.canStop)
        client.stop = { client.state.value = SessionState.Idle }
        f.controller.stop()
        runCurrent()
        assertNull(f.state.failure)
        assertTrue(f.state.canStart)
        assertEquals(SampleStatus.IDLE, f.state.status)
    }

    @Test fun `interrupt failure and runtime disconnect remain observable and stoppable`() = runTest {
        val f = Fixture(backgroundScope)
        f.ready(); f.controller.start()
        runCurrent()
        val client = f.clients.single()
        client.interruptAction = { throw IllegalStateException("Synthetic.interrupt") }
        f.controller.interrupt()
        runCurrent()
        assertEquals(SampleFailure.INTERRUPT, f.state.failure)
        client.state.value = SessionState.Disconnecting
        runCurrent()
        assertEquals(SampleStatus.DISCONNECTING, f.state.status)
        assertFalse(f.state.canInterrupt)
        client.state.value = SessionState.Failed(VoiceError.Network("Synthetic.closed"))
        runCurrent()
        assertEquals(SampleStatus.FAILED, f.state.status)
        f.controller.stop()
        runCurrent()
        assertNull(f.state.failure)
        assertFalse(f.state.hasSession)
    }

    @Test fun `revoked permission stops capture ownership and prevents another start`() = runTest {
        val f = Fixture(backgroundScope)
        f.ready(); f.controller.start()
        runCurrent()
        f.controller.permissionChanged(false)
        runCurrent()
        assertEquals(1, f.clients.single().stops)
        assertFalse(f.state.canStart)
        assertTrue(f.state.canRequestPermission)
        f.controller.permissionChanged(true)
        assertTrue(f.state.canStart)
    }

    @Test fun `late completion from a cancelled operation cannot replace stop progress or failure`() = runTest {
        val f = Fixture(backgroundScope)
        val old = CompletableDeferred<Unit>()
        val stopping = CompletableDeferred<Unit>()
        val client = Client().also {
            it.start = { withContext(NonCancellable) { old.await(); throw IllegalStateException("old start") } }
            it.stop = { stopping.await() }
        }
        f.prepare = { client }
        f.ready(); f.controller.start()
        runCurrent()
        f.controller.stop()
        runCurrent()
        old.complete(Unit)
        runCurrent()
        assertEquals(SampleOperation.STOPPING, f.state.operation)
        assertNull(f.state.failure)
        stopping.complete(Unit)
        runCurrent()
        assertTrue(f.state.canStart)
        assertNull(f.state.failure)
    }

    @Test fun `owner cancellation releases active resources and ignores calls after disposal`() = runTest {
        val f = Fixture(backgroundScope)
        f.ready(); f.controller.start()
        runCurrent()
        backgroundScope.cancel()
        runCurrent()
        assertEquals(1, f.clients.single().stops)
        assertFalse(f.state.hasSession)
        val finalState = f.state
        f.controller.editEndpoint("wss://late.example")
        f.controller.permissionChanged(false)
        f.controller.start(); f.controller.stop(); f.controller.interrupt()
        runCurrent()
        assertEquals(finalState, f.state)
        assertEquals(1, f.clients.size)
    }

    @Test fun `events emitted synchronously during start are observed once and survive renderer reattachment`() = runTest {
        val f = Fixture(backgroundScope)
        val client = Client().also {
            it.start = {
                it.events.emit(ClientEvent.TranscriptReceived("synthetic partial", false, true))
                it.events.emit(ClientEvent.TranscriptReceived("synthetic final", true, true))
                it.state.value = SessionState.Listening
            }
        }
        f.prepare = { client }
        f.ready(); f.controller.start(); f.controller.start()
        runCurrent()
        assertEquals(1, client.starts)
        assertEquals(1, client.events.subscriptionCount.value)
        assertEquals(1, client.state.subscriptionCount.value)
        assertEquals(2L, f.state.events.received)
        assertEquals(listOf(SampleTranscript("synthetic final", true, true)), f.state.events.transcripts)
        val rendering = backgroundScope.launch { f.controller.state.collect() }
        runCurrent(); rendering.cancel()
        val recreated = backgroundScope.launch { f.controller.state.collect() }
        runCurrent()
        assertEquals(2L, f.state.events.received)
        assertEquals(1, client.events.subscriptionCount.value)
        client.events.emit(ClientEvent.ServerAudioChunk(AudioFrame(ByteArray(640), 0, 16_000)))
        runCurrent()
        assertEquals(1L, f.state.events.audioChunks)
        assertEquals(640L, f.state.events.audioBytes)
        recreated.cancel()
        f.controller.stop(); runCurrent()
        assertEquals(0, client.events.subscriptionCount.value)
        assertEquals(0, client.state.subscriptionCount.value)
        client.events.emit(ClientEvent.Disconnected)
        runCurrent()
        assertEquals(0L, f.state.events.disconnects)
        assertEquals(3L, f.state.events.received)
        f.controller.start(); runCurrent()
        assertEquals(2L, f.state.events.received) // A new session starts a new display history.
        assertEquals(1, client.events.subscriptionCount.value)
    }

    @Test fun `runtime errors disconnects and repeated sessions release all event collectors`() = runTest {
        val f = Fixture(backgroundScope)
        f.ready()
        repeat(3) {
            f.controller.start(); runCurrent()
            val client = f.clients.last()
            client.events.emit(ClientEvent.Disconnected)
            client.state.value = SessionState.Failed(VoiceError.Network("Synthetic private cause"))
            runCurrent()
            assertEquals(1L, f.state.events.disconnects)
            assertEquals(SampleAdvice.NETWORK, f.state.advice)
            assertTrue(f.state.canStop)
            f.controller.stop(); f.controller.stop(); runCurrent()
            assertEquals(1, client.stops)
            assertEquals(0, client.events.subscriptionCount.value)
            assertEquals(0, client.state.subscriptionCount.value)
            assertEquals(SampleAdvice.NONE, f.state.advice)
        }
        f.controller.start(); runCurrent()
        val active = f.clients.last()
        backgroundScope.cancel(); runCurrent()
        assertEquals(0, active.events.subscriptionCount.value)
        assertEquals(0, active.state.subscriptionCount.value)
        assertEquals(1, active.stops)
    }

    @Test fun `owner cancellation without a client is harmless and cleanup failure remains explicit`() = runTest {
        val emptyScope = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.SupervisorJob())
        val empty = Fixture(emptyScope)
        emptyScope.cancel()
        runCurrent()
        assertFalse(empty.state.hasSession)
        val f = Fixture(backgroundScope)
        f.ready(); f.controller.start()
        runCurrent()
        f.clients.single().stop = { throw IllegalStateException("Synthetic.cleanup") }
        backgroundScope.cancel()
        runCurrent()
        assertEquals(SampleFailure.STOP, f.state.failure)
        assertTrue(f.state.hasSession)
    }
}
