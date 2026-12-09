package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.security.AccessToken
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Timeout(15)
class OkHttpFrameIoIntegrationTest {
    private lateinit var server: MockWebServer
    private lateinit var transport: OkHttpTransportManager
    private val sockets = LinkedBlockingQueue<WebSocket>()
    private val received = LinkedBlockingQueue<ByteString>()
    private val frame = ProtocolFrame(FrameType.AUDIO_DATA, UInt.MAX_VALUE, 123, byteArrayOf(0, 1, -1))

    private class Probe : TransportListener {
        val events = LinkedBlockingQueue<String>()
        val frames = LinkedBlockingQueue<ProtocolFrame>()
        val errors = LinkedBlockingQueue<ErrorFrame>()
        var onFrame: () -> Unit = {}

        override fun onConnected() { events.add("connected") }
        override fun onDisconnected(reason: String) { events.add("disconnected:$reason") }
        override fun onFrameReceived(frame: ProtocolFrame) {
            frames.add(frame)
            events.add("frame")
            onFrame()
        }
        override fun onError(error: ErrorFrame) {
            errors.add(error)
            events.add("error")
        }

        fun next(): String = assertNotNull(events.poll(5, TimeUnit.SECONDS), "Missing transport callback")
    }

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        transport = OkHttpTransportManager()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { sockets.add(webSocket) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                received.add(bytes)
                webSocket.send(bytes)
            }
        }))
    }

    @AfterEach
    fun tearDown() {
        transport.close()
        server.shutdown()
    }

    private fun connect(probe: Probe): WebSocket {
        transport.addMessageListener(probe)
        assertTrue(transport.connect(WebSocketConfig(
            server.url("/frames").toString().replaceFirst("http://", "ws://"), useSSL = false
        )).isSuccess)
        assertEquals("connected", probe.next())
        return assertNotNull(sockets.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun `local upgrade receives the injected synthetic bearer header`() {
        val probe = Probe()
        transport.addMessageListener(probe)
        val config = WebSocketConfig(server.url("/authenticated").toString().replaceFirst("http://", "ws://"),
            useSSL = false, accessToken = AccessToken("Synthetic.mockwebserver", 1000))
        assertTrue(transport.connect(config).isSuccess)
        assertEquals("connected", probe.next())
        val request = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("Bearer Synthetic.mockwebserver", request.getHeader("Authorization"))
        assertEquals("/authenticated", request.path)
    }

    @Test
    fun `MockWebServer binary round trip preserves wire bytes fields and callback order`() {
        val probe = Probe()
        assertIs<IllegalStateException>(transport.send(frame).exceptionOrNull())
        connect(probe)
        val frames = FrameType.entries.map { frame.copy(frameType = it) } +
            ProtocolFrame(FrameType.HEARTBEAT, 0u, 0, byteArrayOf())
        frames.forEach { expected ->
            assertTrue(transport.send(expected).isSuccess)
            assertContentEquals(expected.toBytes(), assertNotNull(received.poll(5, TimeUnit.SECONDS)).toByteArray())
            assertEquals("frame", probe.next())
            val actual = assertNotNull(probe.frames.poll())
            assertEquals(expected.frameType, actual.frameType)
            assertEquals(expected.sequenceNumber, actual.sequenceNumber)
            assertEquals(expected.timestamp, actual.timestamp)
            assertEquals(expected.checksum, actual.checksum)
            assertContentEquals(expected.payload, actual.payload)
        }
        assertTrue(transport.disconnect().isSuccess)
        assertEquals("disconnected:Client disconnected", probe.next())
        assertIs<IllegalStateException>(transport.send(frame).exceptionOrNull())
        assertTrue(probe.errors.isEmpty())
    }

    @Test
    fun `malformed binary and text messages emit ordered sanitized errors without closing the socket`() {
        val probe = Probe()
        val socket = connect(probe)
        val corrupt = frame.toBytes().also { it[it.lastIndex] = 2 }
        val invalid = listOf(byteArrayOf(), byteArrayOf(1, 2), corrupt, frame.toBytes() + byteArrayOf(0))
        invalid.forEach {
            assertTrue(socket.send(it.toByteString()))
            assertEquals("error", probe.next())
            assertEquals(ErrorCode.INVALID_FRAME, assertNotNull(probe.errors.poll()).errorCode)
            assertTrue(transport.isConnected())
        }
        assertTrue(socket.send("secret text must not be returned"))
        assertEquals("error", probe.next())
        val error = assertNotNull(probe.errors.poll())
        assertEquals(ErrorCode.INVALID_FRAME, error.errorCode)
        assertEquals("Invalid WebSocket protocol frame", error.message)
        assertTrue(socket.send(frame.toBytes().toByteString()))
        assertEquals("frame", probe.next())
        assertContentEquals(frame.toBytes(), assertNotNull(probe.frames.poll()).toBytes())
        assertTrue(transport.isConnected())
    }

    @Test
    fun `removed listeners receive no frame while active listeners observe ordered server messages`() {
        val removed = Probe()
        transport.addMessageListener(removed)
        val active = Probe()
        val socket = connect(active)
        assertEquals("connected", removed.next())
        transport.removeMessageListener(removed)
        repeat(3) { index ->
            assertTrue(socket.send(frame.copy(sequenceNumber = index.toUInt()).toBytes().toByteString()))
            assertEquals("frame", active.next())
            assertEquals(index.toUInt(), assertNotNull(active.frames.poll()).sequenceNumber)
        }
        transport.disconnect()
        assertEquals("disconnected:Client disconnected", active.next())
        assertTrue(removed.events.isEmpty())
        assertTrue(removed.frames.isEmpty())
        assertTrue(removed.errors.isEmpty())
    }

    @Test
    fun `disconnect inside a real frame callback suppresses later listener frames and queued input`() {
        val first = Probe()
        val later = Probe()
        first.onFrame = { transport.disconnect() }
        transport.addMessageListener(first)
        val socket = connect(later)
        assertEquals("connected", first.next())
        assertTrue(socket.send(frame.toBytes().toByteString()))
        assertEquals("frame", first.next())
        assertEquals("disconnected:Client disconnected", first.next())
        assertEquals("disconnected:Client disconnected", later.next())
        assertFalse(transport.isConnected())
        assertTrue(later.frames.isEmpty())
        assertTrue(later.errors.isEmpty())
        assertIs<IllegalStateException>(transport.send(frame).exceptionOrNull())
    }

    @Test
    fun `MockWebServer heartbeat echo remote close and bounded reconnect preserve listeners`() {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { sockets.add(webSocket) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { webSocket.send(bytes) }
        }))
        val probe = Probe()
        transport.addMessageListener(probe)
        transport.connect(WebSocketConfig(server.url("/heartbeat").toString().replaceFirst("http://", "ws://"),
            useSSL = false, maxReconnectAttempts = 1, initialBackoffMs = 1, maxBackoffMs = 1,
            heartbeatIntervalMs = 500, heartbeatTimeoutMs = 500)).getOrThrow()
        assertEquals("connected", probe.next())
        val first = assertNotNull(sockets.poll(5, TimeUnit.SECONDS))
        assertEquals("frame", probe.next())
        assertEquals(FrameType.HEARTBEAT, assertNotNull(probe.frames.poll()).frameType)
        assertTrue(first.close(1000, "controlled close"))
        assertEquals("connected", probe.next())
        assertNotNull(sockets.poll(5, TimeUnit.SECONDS))
        assertEquals("frame", probe.next())
        assertEquals(FrameType.HEARTBEAT, assertNotNull(probe.frames.poll()).frameType)
        assertTrue(transport.isConnected())
        assertTrue(probe.errors.isEmpty())
    }
}
