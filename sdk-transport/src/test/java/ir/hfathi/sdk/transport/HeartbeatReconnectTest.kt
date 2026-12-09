package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import okhttp3.Request
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HeartbeatReconnectTest {
    private class ManualScheduler : TransportScheduler {
        private data class Job(val delayMs: Long, val task: () -> Unit, var cancelled: Boolean = false)

        private val jobs = CopyOnWriteArrayList<Job>()
        val delays: List<Long> get() = jobs.filterNot { it.cancelled }.map { it.delayMs }

        override fun schedule(delayMs: Long, task: () -> Unit): ScheduledHandle {
            val job = Job(delayMs, task)
            jobs += job
            return ScheduledHandle { job.cancelled = true }
        }

        override fun shutdown() {
            jobs.forEach { it.cancelled = true }
        }

        fun runNext() {
            val job = jobs.firstOrNull { !it.cancelled } ?: error("No scheduled job")
            job.cancelled = true
            job.task()
        }
    }

    private class Connection : TransportConnection {
        val sent = mutableListOf<ProtocolFrame>()
        var accept = true
        var failure: Exception? = null
        var closes = 0

        override fun send(bytes: ByteArray): Boolean {
            sent += ProtocolFrame.fromBytes(bytes).getOrThrow()
            failure?.let { throw it }
            return accept
        }

        override fun close() {
            closes++
        }
    }

    private class Factory : ConnectionFactory {
        val events = mutableListOf<ConnectionEvents>()
        val connections = mutableListOf<Connection>()

        override fun open(config: WebSocketConfig, request: Request, events: ConnectionEvents): TransportConnection {
            this.events += events
            return Connection().also { connections += it }
        }
    }

    private class Probe : TransportListener {
        val events = mutableListOf<String>()
        val errors = mutableListOf<ErrorFrame>()

        override fun onConnected() { events += "connected" }
        override fun onDisconnected(reason: String) { events += "disconnected:$reason" }
        override fun onError(error: ErrorFrame) {
            errors += error
            events += "error:${error.errorCode}"
        }
        override fun onFrameReceived(frame: ProtocolFrame) = Unit
    }

    private fun config(
        maxAttempts: Int = 1,
        initialBackoffMs: Long = 10,
        maxBackoffMs: Long = 40,
        jitter: Double = 0.0,
        heartbeatIntervalMs: Long = 30,
        heartbeatTimeoutMs: Long = 10
    ) = WebSocketConfig(
        url = "ws://localhost/session",
        useSSL = false,
        maxReconnectAttempts = maxAttempts,
        initialBackoffMs = initialBackoffMs,
        maxBackoffMs = maxBackoffMs,
        heartbeatIntervalMs = heartbeatIntervalMs,
        heartbeatTimeoutMs = heartbeatTimeoutMs,
        reconnectJitterRatio = jitter
    )

    private class Fixture(private val config: WebSocketConfig = WebSocketConfig(
        "ws://localhost/session", useSSL = false, maxReconnectAttempts = 1,
        initialBackoffMs = 10, maxBackoffMs = 40, heartbeatIntervalMs = 30,
        heartbeatTimeoutMs = 10, reconnectJitterRatio = 0.0
    ), random: () -> Double = { 0.5 }) {
        val scheduler = ManualScheduler()
        val factory = Factory()
        val manager = OkHttpTransportManager(factory, scheduler, { 1234L }, random)
        val probe = Probe().also { manager.addMessageListener(it) }
        val currentEvents: ConnectionEvents get() = factory.events.last()
        val currentConnection: Connection get() = factory.connections.last()

        fun open() {
            assertTrue(manager.connect(config).isSuccess)
            currentEvents.onOpen()
        }
    }

    @Test
    fun `protocol heartbeat is distinct from websocket ping and a pong keeps connection alive`() {
        val f = Fixture(WebSocketConfig(
            "ws://localhost/session", useSSL = false, maxReconnectAttempts = 0,
            heartbeatIntervalMs = 30, heartbeatTimeoutMs = 10, reconnectJitterRatio = 0.0
        ))
        f.open()
        assertTrue(f.currentConnection.sent.isEmpty())
        assertEquals(listOf(30L), f.scheduler.delays)

        f.scheduler.runNext()
        val heartbeat = f.currentConnection.sent.single()
        assertEquals(FrameType.HEARTBEAT, heartbeat.frameType)
        assertEquals(1234L, heartbeat.timestamp)
        assertEquals(listOf(10L), f.scheduler.delays)

        f.currentEvents.onBinaryMessage(heartbeat.copy(sequenceNumber = 99u).toBytes())
        f.scheduler.runNext()
        assertTrue(f.manager.isConnected())
        assertEquals(2, f.currentConnection.sent.size)
        f.manager.close()
    }

    @Test
    fun `heartbeat timeout closes the attempt and schedules bounded reconnect`() {
        val f = Fixture()
        f.open()
        val old = f.currentConnection
        f.scheduler.runNext() // heartbeat
        f.scheduler.runNext() // timeout, without an echoed SDK heartbeat

        assertFalse(f.manager.isConnected())
        assertEquals(1, old.closes)
        assertEquals(listOf("connected", "error:TIMEOUT"), f.probe.events)
        assertEquals(listOf(10L), f.scheduler.delays)

        f.scheduler.runNext()
        assertEquals(2, f.factory.events.size)
        f.factory.events.last().onOpen()
        assertTrue(f.manager.isConnected())
        assertEquals(listOf("connected", "error:TIMEOUT", "connected"), f.probe.events)
        f.manager.close()
    }

    @Test
    fun `reconnect backoff is jittered, capped and terminates after the configured attempts`() {
        val f = Fixture(config(maxAttempts = 2, initialBackoffMs = 10, maxBackoffMs = 40, jitter = 0.5)) { 0.0 }
        f.open()
        f.currentEvents.onFailure(IOException("first"), null)
        assertEquals(listOf(5L), f.scheduler.delays)

        f.scheduler.runNext()
        f.currentEvents.onFailure(IOException("second"), null)
        assertEquals(listOf(10L), f.scheduler.delays)

        f.scheduler.runNext()
        f.currentEvents.onFailure(IOException("third"), null)
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("connected", "error:TRANSPORT_ERROR", "error:TRANSPORT_ERROR", "error:TRANSPORT_ERROR", "disconnected:Connection failed"), f.probe.events)
        assertEquals(3, f.factory.connections.size)
        assertEquals(ErrorCode.TRANSPORT_ERROR, f.probe.errors.last().errorCode)
        f.manager.close()
    }

    @Test
    fun `disconnect cancels reconnect and heartbeat work and clears listeners`() {
        val f = Fixture()
        f.open()
        f.currentEvents.onClosed("server shutdown")
        assertEquals(listOf(10L), f.scheduler.delays)
        assertTrue(f.manager.disconnect().isSuccess)
        assertTrue(f.scheduler.delays.isEmpty())
        assertFalse(f.manager.isConnected())

        f.scheduler.runNextOrNoop()
        assertEquals(1, f.factory.connections.size)
        assertEquals(listOf("connected", "disconnected:Client disconnected"), f.probe.events)
        f.manager.close()
    }

    @Test
    fun `reconnect and heartbeat configuration is validated before opening`() {
        val invalid = listOf(
            config(maxAttempts = -1),
            config(initialBackoffMs = 0),
            config(initialBackoffMs = 20, maxBackoffMs = 10),
            config(heartbeatIntervalMs = 0),
            config(heartbeatIntervalMs = 10, heartbeatTimeoutMs = 20),
            config(jitter = -0.1),
            config(jitter = 1.1)
        )
        invalid.forEach { candidate ->
            val scheduler = ManualScheduler()
            val factory = Factory()
            val manager = OkHttpTransportManager(factory, scheduler, { 0L }, { 0.5 })
            assertIs<IllegalArgumentException>(manager.connect(candidate).exceptionOrNull())
            assertTrue(factory.events.isEmpty())
            manager.close()
        }
    }

    private fun ManualScheduler.runNextOrNoop() {
        if (delays.isNotEmpty()) runNext()
    }
}
