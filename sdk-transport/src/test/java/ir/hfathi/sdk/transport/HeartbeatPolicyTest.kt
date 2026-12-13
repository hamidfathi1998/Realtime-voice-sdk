package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import okhttp3.Request
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*

class HeartbeatPolicyTest {
    private class Scheduler : TransportScheduler {
        data class Job(val at: Long, val task: () -> Unit, var cancelled: Boolean = false)
        var now = 0L
        var failure: Exception? = null
        var shutdowns = 0
        val jobs = mutableListOf<Job>()
        val delays get() = jobs.filterNot { it.cancelled }.map { it.at - now }
        override fun schedule(delayMs: Long, task: () -> Unit): ScheduledHandle {
            failure?.let { throw it }
            val job = Job(now + delayMs, task)
            jobs += job
            return ScheduledHandle { job.cancelled = true }
        }
        override fun shutdown() { shutdowns++; jobs.forEach { it.cancelled = true } }
        fun advanceBy(ms: Long) {
            val target = now + ms
            while (true) {
                val next = jobs.filter { !it.cancelled && it.at <= target }.minByOrNull { it.at } ?: break
                now = next.at
                next.cancelled = true
                next.task()
            }
            now = target
        }
    }

    private class Connection : TransportConnection {
        val sent = mutableListOf<ProtocolFrame>()
        var accept = true
        var sendFailure: Exception? = null
        var closeFailure: Exception? = null
        var sending: (ProtocolFrame) -> Unit = {}
        var closing: () -> Unit = {}
        var closes = 0
        override fun send(bytes: ByteArray): Boolean {
            val frame = ProtocolFrame.fromBytes(bytes).getOrThrow()
            sent += frame
            sending(frame)
            sendFailure?.let { throw it }
            return accept
        }
        override fun close() { closes++; closing(); closeFailure?.let { throw it } }
    }

    private class Factory : ConnectionFactory {
        val events = mutableListOf<ConnectionEvents>()
        val connections = mutableListOf<Connection>()
        var failure: Exception? = null
        override fun open(config: WebSocketConfig, request: Request, events: ConnectionEvents): TransportConnection {
            this.events += events
            failure?.let { throw it }
            return Connection().also { connections += it }
        }
    }

    private class Probe : TransportListener {
        val events = mutableListOf<String>()
        val frames = mutableListOf<ProtocolFrame>()
        var failed: () -> Unit = {}
        override fun onConnected() { events += "open" }
        override fun onDisconnected(reason: String) { events += "closed" }
        override fun onError(error: ErrorFrame) { events += "error:${error.errorCode}"; failed() }
        override fun onFrameReceived(frame: ProtocolFrame) { frames += frame }
    }

    private class Fixture(random: () -> Double = { 0.5 }, clock: () -> Long = { 1234L }) {
        val factory = Factory()
        val scheduler = Scheduler()
        val manager = OkHttpTransportManager(factory, scheduler, clock, random)
        val probe = Probe().also { manager.addMessageListener(it) }
        val events get() = factory.events.last()
        val connection get() = factory.connections.last()
        val config = WebSocketConfig("ws://localhost/voice", useSSL = false,
            maxReconnectAttempts = 2, initialBackoffMs = 10, maxBackoffMs = 20,
            heartbeatIntervalMs = 30, heartbeatTimeoutMs = 10, reconnectJitterRatio = 0.0)
        fun open(config: WebSocketConfig = this.config) {
            manager.connect(config).getOrThrow()
            events.onOpen()
        }
        fun echo(frame: ProtocolFrame = connection.sent.last()) {
            events.onBinaryMessage(frame.copy(sequenceNumber = 200u, timestamp = 9999L).toBytes())
        }
    }

    @Test fun `default interval is thirty seconds and heartbeat starts only after open`() {
        val f = Fixture()
        f.manager.connect(f.config.copy(heartbeatIntervalMs = WebSocketConfig("wss://localhost").heartbeatIntervalMs)).getOrThrow()
        assertTrue(f.scheduler.delays.isEmpty())
        f.events.onOpen()
        f.scheduler.advanceBy(29_999)
        assertTrue(f.connection.sent.isEmpty())
        f.scheduler.advanceBy(1)
        val frame = f.connection.sent.single()
        assertEquals(FrameType.HEARTBEAT, frame.frameType)
        assertEquals(1234L, frame.timestamp)
        assertEquals(8, frame.payload.size)
        assertEquals(listOf(10L), f.scheduler.delays)
        f.manager.close()
    }

    @Test fun `only the outstanding probe echo cancels timeout and old cancelled work is inert`() {
        val f = Fixture(); f.open()
        val oldHeartbeat = f.scheduler.jobs.single().task
        f.scheduler.advanceBy(30)
        val first = f.connection.sent.single()
        val oldTimeout = f.scheduler.jobs.last().task
        f.events.onBinaryMessage(ProtocolFrame(FrameType.HEARTBEAT, 1u, 0L, byteArrayOf(7)).toBytes())
        assertEquals(listOf(10L), f.scheduler.delays)
        f.echo(first)
        assertEquals(listOf(30L), f.scheduler.delays)
        oldHeartbeat(); oldTimeout()
        assertEquals(1, f.connection.sent.size)
        f.scheduler.advanceBy(30)
        assertFalse(first.payload.contentEquals(f.connection.sent.last().payload))
        f.echo(first) // A delayed previous echo cannot acknowledge the second probe.
        f.scheduler.advanceBy(10)
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("open", "error:TIMEOUT"), f.probe.events)
        f.manager.close()
        oldTimeout()
    }

    @Test fun `synchronous probe echo and disconnect inside send never leave timeout work`() {
        for (ack in listOf(true, false)) {
            val f = Fixture(); f.open()
            f.connection.sending = { if (ack) f.echo(it) else f.manager.disconnect() }
            f.scheduler.advanceBy(30)
            assertEquals(if (ack) listOf(30L) else emptyList(), f.scheduler.delays)
            assertEquals(ack, f.manager.isConnected())
            f.manager.close()
        }
    }

    @Test fun `heartbeat send rejection exception and failed clock release exactly once`() {
        for (mode in 0..2) {
            val f = Fixture(clock = { if (mode == 2) error("clock unavailable") else 1L })
            f.open(f.config.copy(maxReconnectAttempts = 0))
            if (mode == 0) f.connection.accept = false
            if (mode == 1) f.connection.sendFailure = IOException("synthetic secret")
            f.scheduler.advanceBy(30)
            assertEquals(listOf("open", "error:TRANSPORT_ERROR", "closed"), f.probe.events)
            assertEquals(1, f.connection.closes)
            assertTrue(f.scheduler.delays.isEmpty())
            f.manager.close()
        }
    }

    @Test fun `schedule failures at initial heartbeat timeout and acknowledged heartbeat terminate cleanly`() {
        for (stage in 0..2) {
            val f = Fixture()
            if (stage == 0) f.scheduler.failure = IOException("schedule failed")
            f.open(f.config.copy(maxReconnectAttempts = 0))
            if (stage == 1) {
                f.scheduler.failure = IOException("timeout schedule failed")
                f.scheduler.advanceBy(30)
            }
            if (stage == 2) {
                f.scheduler.advanceBy(30)
                f.scheduler.failure = IOException("next heartbeat schedule failed")
                f.echo()
            }
            assertFalse(f.manager.isConnected())
            assertEquals(listOf("open", "error:TRANSPORT_ERROR", "closed"), f.probe.events)
            assertEquals(1, f.connection.closes)
            assertTrue(f.scheduler.delays.isEmpty())
            f.manager.close()
        }
    }

    @Test fun `retry exhaustion remains terminal and successful recovery resets the retry budget`() {
        val f = Fixture(); f.open(f.config.copy(maxReconnectAttempts = 1))
        f.events.onFailure(IOException(), null)
        assertIs<IllegalStateException>(f.manager.connect(f.config).exceptionOrNull())
        assertIs<IllegalStateException>(f.manager.send(ProtocolFrame(FrameType.ACK, 0u, 0L, byteArrayOf())).exceptionOrNull())
        f.scheduler.advanceBy(9)
        assertEquals(1, f.factory.connections.size)
        f.scheduler.advanceBy(1)
        f.events.onOpen()
        f.events.onFailure(IOException(), null)
        f.scheduler.advanceBy(10)
        f.events.onFailure(IOException(), null)
        assertEquals(3, f.factory.connections.size)
        assertEquals(1, f.probe.events.count { it == "closed" })
        assertTrue(f.scheduler.delays.isEmpty())
        assertTrue(f.factory.connections.all { it.closes == 1 })
        f.manager.close()
    }

    @Test fun `duplicate old retry callbacks and old socket events cannot create or kill newer attempts`() {
        val f = Fixture(); f.open()
        val oldEvents = f.events
        val cancelledHeartbeat = f.scheduler.jobs.single().task
        oldEvents.onClosed("server close")
        val retry = f.scheduler.jobs.last().task
        f.scheduler.advanceBy(10)
        f.events.onFailure(IOException(), null)
        retry()
        assertEquals(2, f.factory.events.size)
        f.scheduler.advanceBy(20)
        f.events.onOpen()
        cancelledHeartbeat()
        oldEvents.onOpen(); oldEvents.onClosed("stale"); oldEvents.onFailure(IOException(), null)
        oldEvents.onBinaryMessage(ProtocolFrame(FrameType.HEARTBEAT, 0u, 0L, ByteArray(8)).toBytes())
        assertTrue(f.manager.isConnected())
        assertEquals(3, f.factory.events.size)
        f.manager.disconnect()
        retry()
        assertEquals(3, f.factory.events.size)
        f.manager.close()
    }

    @Test fun `disconnect cancels waiting heartbeat timeout retry and a later explicit session is independent`() {
        for (stage in 0..2) {
            val f = Fixture(); f.open()
            if (stage == 1) f.scheduler.advanceBy(30)
            if (stage == 2) f.events.onFailure(IOException(), null)
            val callbacks = f.scheduler.jobs.map { it.task }
            f.manager.disconnect().getOrThrow()
            val events = f.probe.events.toList()
            callbacks.forEach { it() }
            f.scheduler.advanceBy(1000)
            assertEquals(1, f.factory.connections.size)
            assertEquals(events, f.probe.events)
            f.manager.connect(f.config).getOrThrow(); f.events.onOpen()
            callbacks.forEach { it() }
            assertTrue(f.manager.isConnected())
            assertEquals(events, f.probe.events) // Explicit disconnect cleared the old listener.
            f.manager.close(); f.manager.close()
            assertEquals(1, f.scheduler.shutdowns)
            f.manager.addMessageListener(f.probe)
            assertIs<IllegalStateException>(f.manager.connect(f.config).exceptionOrNull())
        }
    }

    @Test fun `jitter bounds exponential cap and huge retry numbers cannot overflow`() {
        for (random in listOf(0.0, 0.5, 1.0)) {
            val f = Fixture(random = { random })
            f.open(f.config.copy(maxReconnectAttempts = 65, reconnectJitterRatio = 0.5))
            repeat(65) { index ->
                f.events.onFailure(IOException(), null)
                val base = if (index == 0) 10L else 20L
                val lower = base * 0.5
                val upper = minOf(base * 1.5, 20.0)
                val expected = kotlin.math.round(lower + (upper - lower) * random).toLong()
                assertEquals(listOf(expected), f.scheduler.delays)
                f.scheduler.advanceBy(expected)
            }
            f.events.onFailure(IOException(), null)
            assertEquals(66, f.factory.connections.size)
            assertEquals(1, f.probe.events.count { it == "closed" })
            f.manager.close()
        }
        val f = Fixture(random = { 1.0 })
        f.open(f.config.copy(initialBackoffMs = Long.MAX_VALUE, maxBackoffMs = Long.MAX_VALUE))
        f.events.onFailure(IOException(), null)
        assertEquals(listOf(Long.MAX_VALUE), f.scheduler.delays)
        f.manager.close()
    }

    @Test fun `invalid retry policy and randomness fail without leaking scheduled work`() {
        val f = Fixture()
        val invalid = listOf(
            f.config.copy(heartbeatTimeoutMs = 0), f.config.copy(reconnectJitterRatio = Double.NaN),
            f.config.copy(reconnectJitterRatio = Double.POSITIVE_INFINITY)
        )
        invalid.forEach { assertIs<IllegalArgumentException>(f.manager.connect(it).exceptionOrNull()) }
        assertTrue(f.factory.events.isEmpty()); f.manager.close()
        for (sample in listOf(-0.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            val run = Fixture(random = { sample }); run.open()
            run.events.onFailure(IOException(), null)
            assertEquals("closed", run.probe.events.last())
            assertTrue(run.scheduler.delays.isEmpty()); run.manager.close()
        }
        val lower = Fixture(random = { 0.0 }); lower.open(lower.config.copy(initialBackoffMs = 1, reconnectJitterRatio = 1.0))
        lower.events.onClosed("remote"); assertEquals(listOf(1L), lower.scheduler.delays); lower.manager.close()
    }

    @Test fun `failed factory is accepted when retry is owned but scheduler rejection is terminal`() {
        val f = Fixture(); f.factory.failure = IOException("initial factory")
        assertTrue(f.manager.connect(f.config).isSuccess)
        assertFalse(f.manager.isConnected())
        f.factory.failure = null; f.scheduler.advanceBy(10); f.events.onOpen()
        assertTrue(f.manager.isConnected()); f.manager.close()

        val failed = Fixture(); failed.open(); failed.scheduler.failure = IOException("scheduler")
        failed.events.onFailure(IOException(), null)
        assertEquals("closed", failed.probe.events.last())
        assertTrue(failed.scheduler.delays.isEmpty()); failed.manager.close()
    }

    @Test fun `reentrant error or cleanup can stop retry or replace the session`() {
        val f = Fixture(); f.open(); f.probe.failed = { f.manager.disconnect() }
        f.events.onFailure(IOException(), null)
        assertTrue(f.scheduler.delays.isEmpty()); f.manager.close()

        val cleanup = Fixture(); cleanup.open()
        cleanup.connection.closing = { cleanup.manager.disconnect() }
        cleanup.events.onClosed("remote")
        assertTrue(cleanup.scheduler.delays.isEmpty()); cleanup.manager.close()

        val throws = Fixture(); throws.open(); throws.connection.closeFailure = IOException("close")
        throws.events.onClosed("remote")
        assertEquals(listOf("open", "error:TRANSPORT_ERROR"), throws.probe.events)
        throws.manager.close()

        val reentrant = Fixture(random = { throw IOException("random source failed") })
        reentrant.open(); reentrant.events.onClosed("remote")
        assertEquals("closed", reentrant.probe.events.last()); reentrant.manager.close()

        lateinit var replaced: Fixture
        replaced = Fixture(random = { replaced.manager.disconnect(); throw IOException("cancelled random") })
        replaced.open(); replaced.events.onClosed("remote")
        assertEquals(listOf("open", "closed"), replaced.probe.events)
        replaced.manager.close()
    }

    @Test fun `default scheduler constructor retries with real jitter and releases its worker`() {
        val retried = CountDownLatch(1)
        var attempts = 0
        lateinit var first: ConnectionEvents
        val manager = OkHttpTransportManager(ConnectionFactory { _, _, events ->
            if (++attempts == 1) first = events else retried.countDown()
            Connection()
        })
        try {
            manager.connect(WebSocketConfig("ws://localhost", useSSL = false,
                maxReconnectAttempts = 1, initialBackoffMs = 1, maxBackoffMs = 1)).getOrThrow()
            first.onClosed("remote")
            assertTrue(retried.await(5, TimeUnit.SECONDS))
            assertEquals(2, attempts)
        } finally { manager.close() }
    }

    @Test fun `real executor schedules on a daemon worker and shutdown cancels pending work`() {
        val scheduler = ExecutorTransportScheduler()
        val ran = CountDownLatch(1)
        var daemon = false
        val cancelled = scheduler.schedule(60_000) { error("Cancelled task ran") }
        cancelled.cancel()
        scheduler.schedule(1) { daemon = Thread.currentThread().isDaemon; ran.countDown() }
        assertTrue(ran.await(5, TimeUnit.SECONDS)); assertTrue(daemon)
        scheduler.shutdown()
        assertFails { scheduler.schedule(1) {} }
    }

    @Test fun `failure during frame dispatch suppresses remaining callbacks from that socket while retrying`() {
        val f = Fixture(); f.open()
        val later = Probe()
        val first = object : TransportListener {
            override fun onConnected() = Unit
            override fun onDisconnected(reason: String) = Unit
            override fun onError(error: ErrorFrame) = Unit
            override fun onFrameReceived(frame: ProtocolFrame) {
                f.connection.accept = false
                assertTrue(f.manager.send(frame).isFailure)
            }
        }
        f.manager.addMessageListener(first); f.manager.addMessageListener(later)
        f.events.onBinaryMessage(ProtocolFrame(FrameType.ACK, 0u, 0L, byteArrayOf()).toBytes())
        assertTrue(later.frames.isEmpty())
        assertEquals(listOf("error:TRANSPORT_ERROR"), later.events)
        assertEquals(listOf(10L), f.scheduler.delays)
        f.manager.close()
    }
}
