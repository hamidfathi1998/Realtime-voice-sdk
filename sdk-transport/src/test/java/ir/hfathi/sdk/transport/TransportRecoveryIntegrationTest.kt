package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Actual OkHttp framing/sockets, with heartbeat and retry deadlines driven only by virtual time. */
@Timeout(30)
class TransportRecoveryIntegrationTest {
    private class Scheduler : TransportScheduler {
        data class Work(val at: Long, val task: () -> Unit, var cancelled: Boolean = false)
        private val work = mutableListOf<Work>()
        private var now = 0L
        val delays get() = synchronized(this) { work.filterNot { it.cancelled }.map { it.at - now } }
        val callbacks get() = synchronized(this) { work.map { it.task } }

        override fun schedule(delayMs: Long, task: () -> Unit): ScheduledHandle = synchronized(this) {
            val next = Work(now + delayMs, task)
            work += next
            ScheduledHandle { synchronized(this) { next.cancelled = true } }
        }

        override fun shutdown() = synchronized(this) { work.forEach { it.cancelled = true } }

        fun advanceBy(ms: Long) {
            val target = synchronized(this) { now + ms }
            while (true) {
                val next = synchronized(this) {
                    work.filter { !it.cancelled && it.at <= target }.minByOrNull { it.at }?.also {
                        now = it.at
                        it.cancelled = true
                    }
                } ?: break
                // Never hold the scheduler lock while entering the manager from a test thread.
                next.task()
            }
            synchronized(this) { now = target }
        }
    }

    private class Probe : TransportListener {
        val events = CopyOnWriteArrayList<String>()
        val frames = LinkedBlockingQueue<ProtocolFrame>()
        val errors = LinkedBlockingQueue<ErrorFrame>()
        override fun onConnected() { events += "open" }
        override fun onDisconnected(reason: String) { events += "closed" }
        override fun onError(error: ErrorFrame) { errors.add(error); events += "error:${error.errorCode}" }
        override fun onFrameReceived(frame: ProtocolFrame) { frames.add(frame) }
    }

    private class Fixture : AutoCloseable {
        val server = MockWebServer().also { it.start() }
        val scheduler = Scheduler()
        val clients = CopyOnWriteArrayList<OkHttpClient>()
        val network = LinkedBlockingQueue<String>()
        val sockets = LinkedBlockingQueue<WebSocket>()
        val received = LinkedBlockingQueue<ByteString>()
        private val factory = OkHttpConnectionFactory {
            OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build().also { clients += it }
        }
        val manager = OkHttpTransportManager(ConnectionFactory { config, request, events ->
            factory.open(config, request, object : ConnectionEvents by events {
                override fun onOpen() { events.onOpen(); network.add("open") }
                override fun onClosed(reason: String) { events.onClosed(reason); network.add("closed") }
                override fun onFailure(error: Throwable, statusCode: Int?) {
                    events.onFailure(error, statusCode)
                    network.add("failure")
                }
            })
        }, scheduler, { 1234L }, { 0.5 })
        val probe = Probe().also { manager.addMessageListener(it) }
        val config = WebSocketConfig(server.url("/voice").toString().replace("http://", "ws://"),
            useSSL = false, maxReconnectAttempts = 2, initialBackoffMs = 10, maxBackoffMs = 20,
            heartbeatIntervalMs = 30, heartbeatTimeoutMs = 10, reconnectJitterRatio = 0.0)

        fun enqueueSocket() {
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { sockets.add(webSocket) }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) { received.add(bytes) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
            }))
        }

        fun open(): WebSocket {
            enqueueSocket()
            manager.connect(config).getOrThrow()
            assertEquals("open", network.next())
            return sockets.next()
        }

        fun assertClientReleased(index: Int) {
            val client = clients[index]
            assertTrue(client.dispatcher.executorService.isShutdown)
            assertTrue(client.dispatcher.executorService.awaitTermination(5, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (client.connectionPool.connectionCount() != 0 && System.nanoTime() < deadline) {
                client.connectionPool.evictAll()
                if (client.connectionPool.connectionCount() != 0) Thread.sleep(10)
            }
            assertEquals(0, client.connectionPool.connectionCount(), "Client retained pooled connections after close")
        }

        override fun close() {
            try {
                manager.close()
                assertTrue(scheduler.delays.isEmpty())
                clients.indices.forEach { assertClientReleased(it) }
            } finally { server.shutdown() }
        }
    }

    @Test fun `corrupt and stale heartbeat echoes cannot hide timeout and recovery never replays PCM`() {
        Fixture().use { f ->
            val firstSocket = f.open()
            f.scheduler.advanceBy(30)
            val firstProbe = ProtocolFrame.fromBytes(f.received.next().toByteArray()).getOrThrow()
            assertEquals(FrameType.HEARTBEAT, firstProbe.frameType)
            val encoded = firstProbe.toBytes()
            val malformed = listOf(encoded.copyOf(10), encoded + byteArrayOf(0),
                encoded.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            for (bytes in malformed) {
                assertTrue(firstSocket.send(bytes.toByteString()))
                assertEquals(ErrorCode.INVALID_FRAME, f.probe.errors.next().errorCode)
                assertEquals(listOf(10L), f.scheduler.delays)
            }
            assertTrue(firstSocket.send(encoded.toByteString()))
            assertContentEquals(encoded, f.probe.frames.next().toBytes())
            assertEquals(listOf(30L), f.scheduler.delays)

            f.scheduler.advanceBy(30)
            val secondProbe = ProtocolFrame.fromBytes(f.received.next().toByteArray()).getOrThrow()
            assertFalse(firstProbe.payload.contentEquals(secondProbe.payload))
            assertTrue(firstSocket.send(encoded.toByteString())) // A delayed old response is valid framing.
            f.probe.frames.next()
            f.scheduler.advanceBy(10) // It must not acknowledge the outstanding new probe.
            assertEquals(ErrorCode.TIMEOUT, f.probe.errors.next().errorCode)
            assertFalse(f.manager.isConnected())
            assertEquals(listOf(10L), f.scheduler.delays)
            f.assertClientReleased(0)

            f.enqueueSocket()
            f.scheduler.advanceBy(10)
            // Ignore the old socket's late cancellation notification, if already delivered.
            while (f.network.next() != "open") { }
            val recoveredSocket = f.sockets.next()
            assertTrue(f.received.isEmpty())
            val pcm = ProtocolFrame(FrameType.AUDIO_DATA, 100u, 456, ByteArray(640) { it.toByte() })
            f.manager.send(pcm).getOrThrow()
            assertContentEquals(pcm.toBytes(), f.received.next().toByteArray())
            assertTrue(recoveredSocket.send(pcm.toBytes().toByteString()))
            assertContentEquals(pcm.toBytes(), f.probe.frames.next().toBytes())
            f.manager.disconnect().getOrThrow()
            f.manager.disconnect().getOrThrow()
            assertEquals(2, f.probe.events.count { it == "open" })
            assertEquals(1, f.probe.events.count { it == "closed" })
            assertTrue(f.probe.errors.isEmpty())
            assertTrue(f.probe.frames.isEmpty())
            assertTrue(f.scheduler.delays.isEmpty())
        }
    }

    @Test fun `remote close exhausts bounded handshake retries once and a fresh session owns new listeners`() {
        Fixture().use { f ->
            val socket = f.open()
            repeat(2) { f.server.enqueue(MockResponse().setResponseCode(503)) }
            assertTrue(socket.close(1000, "controlled close"))
            assertEquals("closed", f.network.next())
            assertEquals(listOf(10L), f.scheduler.delays)
            f.scheduler.advanceBy(10)
            assertEquals("failure", f.network.next())
            assertEquals(listOf(20L), f.scheduler.delays)
            f.scheduler.advanceBy(20)
            assertEquals("failure", f.network.next())
            assertEquals(listOf("open", "error:TRANSPORT_ERROR", "error:TRANSPORT_ERROR", "closed"), f.probe.events)
            assertEquals(3, f.server.requestCount)
            assertFalse(f.manager.isConnected())
            assertTrue(f.scheduler.delays.isEmpty())
            f.clients.indices.forEach { f.assertClientReleased(it) }

            val fresh = Probe()
            f.manager.addMessageListener(fresh)
            f.enqueueSocket()
            f.manager.connect(f.config).getOrThrow()
            assertEquals("open", f.network.next())
            f.sockets.next()
            // Cancelled work is deliberately invoked after the new connection has opened.
            f.scheduler.callbacks.dropLast(1).forEach { it() }
            assertEquals(4, f.server.requestCount)
            assertTrue(f.manager.isConnected())
            assertEquals(listOf("open"), fresh.events)
            assertEquals(1, f.probe.events.count { it == "open" })
            f.manager.close()
            assertEquals(listOf("open", "closed"), fresh.events)
            assertEquals(1, f.probe.events.count { it == "closed" })
        }
    }

    @Test fun `explicit stop during real socket backoff cancels retries and releases the client`() {
        Fixture().use { f ->
            assertTrue(f.open().close(1000, "controlled close"))
            assertEquals("closed", f.network.next())
            val callbacks = f.scheduler.callbacks
            f.manager.disconnect().getOrThrow()
            callbacks.forEach { it() }
            f.scheduler.advanceBy(1000)
            assertEquals(1, f.server.requestCount)
            assertEquals(listOf("open", "closed"), f.probe.events)
            assertFalse(f.manager.isConnected())
            assertTrue(f.scheduler.delays.isEmpty())
        }
    }

    @Test fun `repeated explicit socket sessions do not retain old listeners sockets or heartbeat work`() {
        Fixture().use { f ->
            repeat(4) { index ->
                if (index > 0) f.manager.addMessageListener(f.probe)
                val socket = f.open()
                assertEquals(index + 1, f.probe.events.count { it == "open" })
                assertTrue(f.manager.isConnected())
                assertTrue(socket.close(1000, "cycle $index"))
                assertEquals("closed", f.network.next())
                assertEquals(listOf(10L), f.scheduler.delays)
                f.manager.disconnect().getOrThrow()
                assertTrue(f.scheduler.delays.isEmpty())
                assertFalse(f.manager.isConnected())
                assertEquals(index + 1, f.probe.events.count { it == "closed" })
            }
            assertEquals(listOf("open", "closed", "open", "closed", "open", "closed", "open", "closed"), f.probe.events)
        }
    }

    private companion object {
        fun <T : Any> LinkedBlockingQueue<T>.next(): T = assertNotNull(poll(5, TimeUnit.SECONDS), "Missing socket callback")
    }
}
