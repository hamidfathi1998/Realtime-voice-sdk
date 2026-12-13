package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.ProtocolFrame
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Timeout(15)
class OkHttpTransportIntegrationTest {
    private lateinit var server: MockWebServer
    private lateinit var transport: OkHttpTransportManager
    private val serverSockets = LinkedBlockingQueue<WebSocket>()

    private class Probe : TransportListener {
        val events = LinkedBlockingQueue<String>()
        val errors = LinkedBlockingQueue<ErrorFrame>()

        override fun onConnected() { events.add("connected") }
        override fun onDisconnected(reason: String) { events.add("disconnected:$reason") }
        override fun onError(error: ErrorFrame) {
            errors.add(error)
            events.add("error")
        }
        override fun onFrameReceived(frame: ProtocolFrame) = Unit

        fun next(): String = assertNotNull(events.poll(5, TimeUnit.SECONDS), "Missing transport callback")
    }

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        transport = OkHttpTransportManager()
    }

    @AfterEach
    fun tearDown() {
        transport.disconnect()
        server.shutdown()
    }

    private fun config() = WebSocketConfig(
        server.url("/session").toString().replaceFirst("http://", "ws://"),
        useSSL = false,
        connectionTimeoutMs = 1_000,
        readTimeoutMs = 1_000,
        writeTimeoutMs = 1_000,
        maxReconnectAttempts = 0
    )

    private fun enqueueUpgrade() {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                serverSockets.add(webSocket)
            }
        }))
    }

    @Test
    fun `real WebSocket upgrade establishes connection then disconnect releases it`() {
        enqueueUpgrade()
        val probe = Probe().also { transport.addMessageListener(it) }
        assertTrue(transport.connect(config()).isSuccess)
        assertEquals("connected", probe.next())
        assertTrue(transport.isConnected())
        assertEquals("/session", assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)).path)
        assertTrue(transport.disconnect().isSuccess)
        assertFalse(transport.isConnected())
        assertEquals("disconnected:Client disconnected", probe.next())
        assertTrue(transport.disconnect().isSuccess)
        assertTrue(probe.errors.isEmpty())
    }

    @Test
    fun `HTTP authentication rejection is asynchronous and maps to authentication failure`() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        val probe = Probe().also { transport.addMessageListener(it) }
        assertTrue(transport.connect(config()).isSuccess)
        assertEquals("error", probe.next())
        assertEquals(ErrorCode.AUTHENTICATION_FAILED, assertNotNull(probe.errors.poll()).errorCode)
        assertEquals("disconnected:Connection failed", probe.next())
        assertFalse(transport.isConnected())
    }

    @Test
    fun `non upgrade server error maps to transport failure`() {
        server.enqueue(MockResponse().setResponseCode(503).setBody("unavailable"))
        val probe = Probe().also { transport.addMessageListener(it) }
        assertTrue(transport.connect(config()).isSuccess)
        assertEquals("error", probe.next())
        assertEquals(ErrorCode.TRANSPORT_ERROR, assertNotNull(probe.errors.poll()).errorCode)
        assertEquals("disconnected:Connection failed", probe.next())
        assertFalse(transport.isConnected())
    }

    @Test
    fun `unanswered handshake times out and releases connecting state`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val probe = Probe().also { transport.addMessageListener(it) }
        assertTrue(transport.connect(config().copy(readTimeoutMs = 100)).isSuccess)
        assertEquals("error", probe.next())
        assertEquals(ErrorCode.TIMEOUT, assertNotNull(probe.errors.poll()).errorCode)
        assertEquals("disconnected:Connection failed", probe.next())
        assertFalse(transport.isConnected())
    }

    @Test
    fun `remote close handshake emits the server reason and clears connection state`() {
        enqueueUpgrade()
        val probe = Probe().also { transport.addMessageListener(it) }
        transport.connect(config())
        assertEquals("connected", probe.next())
        assertTrue(assertNotNull(serverSockets.poll(5, TimeUnit.SECONDS)).close(1000, "server shutdown"))
        assertEquals("disconnected:server shutdown", probe.next())
        assertFalse(transport.isConnected())
        assertTrue(probe.errors.isEmpty())
    }

    @Test
    fun `repeated connect disconnect cycles use fresh listeners and clients`() {
        repeat(3) {
            enqueueUpgrade()
            val probe = Probe().also { transport.addMessageListener(it) }
            assertTrue(transport.connect(config()).isSuccess)
            assertEquals("connected", probe.next())
            assertTrue(transport.disconnect().isSuccess)
            assertEquals("disconnected:Client disconnected", probe.next())
            assertFalse(transport.isConnected())
            assertTrue(probe.errors.isEmpty())
        }
    }

    @Test
    fun `disconnect cancels an outstanding handshake without reporting its late cancellation as an error`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val probe = Probe().also { transport.addMessageListener(it) }
        assertTrue(transport.connect(config().copy(readTimeoutMs = 5_000)).isSuccess)
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertFalse(transport.isConnected())
        assertTrue(transport.disconnect().isSuccess)
        assertEquals("disconnected:Client disconnected", probe.next())
        assertTrue(probe.errors.isEmpty())
    }
}
