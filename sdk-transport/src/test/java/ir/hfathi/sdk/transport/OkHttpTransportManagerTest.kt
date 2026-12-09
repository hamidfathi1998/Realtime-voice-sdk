package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.security.AccessToken
import ir.hfathi.sdk.security.Redaction
import okhttp3.Request
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OkHttpTransportManagerTest {
    private val config = WebSocketConfig("ws://localhost/session", useSSL = false, maxReconnectAttempts = 0)

    private class FakeConnection : TransportConnection {
        var closes = 0
        var failure: Exception? = null
        var onClose: () -> Unit = {}

        override fun send(bytes: ByteArray): Boolean = true

        override fun close() {
            closes++
            onClose()
            failure?.let { throw it }
        }
    }

    private class Factory : ConnectionFactory {
        val events = mutableListOf<ConnectionEvents>()
        val connections = mutableListOf<FakeConnection>()
        val requests = mutableListOf<Request>()
        val configs = mutableListOf<WebSocketConfig>()
        var failure: Exception? = null
        var beforeReturn: (ConnectionEvents) -> Unit = {}

        override fun open(config: WebSocketConfig, request: Request, events: ConnectionEvents): TransportConnection {
            this.events += events
            requests += request
            configs += config
            failure?.let { throw it }
            val connection = FakeConnection()
            connections += connection
            beforeReturn(events)
            return connection
        }
    }

    private class Probe : TransportListener {
        val events = mutableListOf<String>()
        val errors = mutableListOf<ErrorFrame>()
        var onConnect: () -> Unit = {}

        override fun onConnected() {
            events += "connected"
            onConnect()
        }

        override fun onDisconnected(reason: String) {
            events += "disconnected:$reason"
        }

        override fun onError(error: ErrorFrame) {
            errors += error
            events += "error:${error.errorCode}"
        }

        override fun onFrameReceived(frame: ProtocolFrame) = error("Frame I/O is a separate task")
    }

    private class Fixture {
        val factory = Factory()
        val manager = OkHttpTransportManager(factory)
        val probe = Probe().also { manager.addMessageListener(it) }
    }

    @Test
    fun `bearer token reaches only the explicitly configured request and config diagnostics redact it`() {
        val f = Fixture()
        val secret = "Synthetic.transport-token"
        val secured = WebSocketConfig("wss://localhost/session?synthetic=query", accessToken = AccessToken(secret, 1000))
        assertTrue(f.manager.connect(secured).isSuccess)
        assertEquals("Bearer $secret", f.factory.requests.single().header("Authorization"))
        assertFalse(secured.toString().contains(secret))
        assertFalse(secured.toString().contains("synthetic=query"))
        assertTrue(secured.toString().contains(Redaction.REDACTED))
        f.manager.disconnect()
        assertTrue(f.manager.connect(secured.copy(accessToken = null)).isSuccess)
        assertEquals(null, f.factory.requests.last().header("Authorization"))
        f.manager.disconnect()
    }

    @Test
    fun `TLS remains default and insecure test transport requires explicit opt out`() {
        val f = Fixture()
        val local = WebSocketConfig("ws://localhost/session", accessToken = AccessToken("Synthetic.local", 1000))
        assertIs<IllegalArgumentException>(f.manager.connect(local).exceptionOrNull())
        assertTrue(f.factory.requests.isEmpty())
        assertTrue(f.manager.connect(local.copy(useSSL = false)).isSuccess)
        f.manager.disconnect()
    }

    @Test
    fun `initial state and repeated disconnect are harmless and clear listeners`() {
        val f = Fixture()
        assertFalse(f.manager.isConnected())
        assertTrue(f.manager.disconnect().isSuccess)
        assertTrue(f.manager.disconnect().isSuccess)
        assertTrue(f.manager.connect(config).isSuccess)
        f.factory.events.single().onOpen()
        assertTrue(f.manager.isConnected())
        assertTrue(f.probe.events.isEmpty())
        f.manager.disconnect()
    }

    @Test
    fun `unsupported schemes and malformed URLs fail before opening a connection`() {
        listOf("", "localhost", "http://localhost", "https://localhost", "ftp://localhost",
            "ws://", "ws://bad host", "ws://localhost:65536", "ws://localhost:-1").forEach { url ->
            val f = Fixture()
            assertIs<IllegalArgumentException>(f.manager.connect(config.copy(url = url)).exceptionOrNull())
            assertFalse(f.manager.isConnected())
            assertTrue(f.factory.events.isEmpty())
            assertTrue(f.probe.events.isEmpty())
        }
    }

    @Test
    fun `TLS cannot be silently downgraded and a validation failure preserves listeners`() {
        val f = Fixture()
        assertIs<IllegalArgumentException>(f.manager.connect(config.copy(useSSL = true)).exceptionOrNull())
        assertTrue(f.factory.events.isEmpty())
        assertTrue(f.manager.connect(config.copy(url = "wss://localhost/session", useSSL = true)).isSuccess)
        f.factory.events.single().onOpen()
        assertEquals(listOf("connected"), f.probe.events)
        assertTrue(f.factory.requests.single().url.isHttps)
        f.manager.disconnect()
    }

    @Test
    fun `explicit insecure mode also permits secure URLs and scheme names are case insensitive`() {
        listOf("wss://localhost", "WSS://localhost", "WS://localhost").forEach { url ->
            val f = Fixture()
            assertTrue(f.manager.connect(config.copy(url = url)).isSuccess)
            assertEquals(url.startsWith("wss", ignoreCase = true), f.factory.requests.single().url.isHttps)
            f.manager.disconnect()
        }
    }

    @Test
    fun `each timeout rejects nonpositive values and values beyond the OkHttp integer bound`() {
        listOf(Long.MIN_VALUE, -1L, 0L, Int.MAX_VALUE.toLong() + 1, Long.MAX_VALUE).forEach { invalid ->
            listOf(
                config.copy(connectionTimeoutMs = invalid),
                config.copy(readTimeoutMs = invalid),
                config.copy(writeTimeoutMs = invalid)
            ).forEach { candidate ->
                val f = Fixture()
                assertIs<IllegalArgumentException>(f.manager.connect(candidate).exceptionOrNull())
                assertTrue(f.factory.events.isEmpty())
            }
        }
    }

    @Test
    fun `minimum and maximum valid timeouts reach the connection factory unchanged`() {
        listOf(1L, Int.MAX_VALUE.toLong()).forEach { value ->
            val f = Fixture()
            val candidate = config.copy(connectionTimeoutMs = value, readTimeoutMs = value, writeTimeoutMs = value)
            assertTrue(f.manager.connect(candidate).isSuccess)
            assertEquals(candidate, f.factory.configs.single())
            f.manager.disconnect()
        }
    }

    @Test
    fun `connect accepts a handshake but only onOpen makes the transport connected`() {
        val f = Fixture()
        assertTrue(f.manager.connect(config).isSuccess)
        assertFalse(f.manager.isConnected())
        assertTrue(f.probe.events.isEmpty())
        f.factory.events.single().onOpen()
        assertTrue(f.manager.isConnected())
        assertEquals(listOf("connected"), f.probe.events)
        assertTrue(f.manager.disconnect().isSuccess)
        assertFalse(f.manager.isConnected())
        assertEquals(1, f.factory.connections.single().closes)
        assertEquals(listOf("connected", "disconnected:Client disconnected"), f.probe.events)
    }

    @Test
    fun `connect while connecting or connected cannot create another socket`() {
        val f = Fixture()
        f.manager.connect(config)
        assertIs<IllegalStateException>(f.manager.connect(config).exceptionOrNull())
        f.factory.events.single().onOpen()
        assertIs<IllegalStateException>(f.manager.connect(config).exceptionOrNull())
        assertEquals(1, f.factory.events.size)
        f.manager.disconnect()
    }

    @Test
    fun `duplicate open and duplicate listener registration notify only once`() {
        val f = Fixture()
        f.manager.addMessageListener(f.probe)
        f.manager.connect(config)
        repeat(2) { f.factory.events.single().onOpen() }
        assertEquals(listOf("connected"), f.probe.events)
        f.manager.disconnect()
    }

    @Test
    fun `disconnect during handshake releases once and ignores all late callbacks`() {
        val f = Fixture()
        f.manager.connect(config)
        val old = f.factory.events.single()
        assertTrue(f.manager.disconnect().isSuccess)
        old.onOpen()
        old.onClosed("late close")
        old.onFailure(IOException("late failure"), null)
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("disconnected:Client disconnected"), f.probe.events)
        assertEquals(1, f.factory.connections.single().closes)
        assertTrue(f.manager.disconnect().isSuccess)
        assertEquals(1, f.factory.connections.single().closes)
    }

    @Test
    fun `late events from an old attempt cannot terminate a newer connection`() {
        val f = Fixture()
        f.manager.connect(config)
        val old = f.factory.events.single()
        f.manager.disconnect()
        val next = Probe().also { f.manager.addMessageListener(it) }
        f.manager.connect(config)
        f.factory.events.last().onOpen()
        old.onOpen()
        old.onFailure(SocketTimeoutException("old timeout"), 503)
        old.onClosed("old close")
        assertTrue(f.manager.isConnected())
        assertEquals(listOf("connected"), next.events)
        assertEquals(0, f.factory.connections.last().closes)
        f.manager.disconnect()
        assertEquals(listOf(1, 1), f.factory.connections.map { it.closes })
    }

    @Test
    fun `remote close releases resources clears listeners and emits one terminal event`() {
        val f = Fixture()
        f.manager.connect(config)
        val events = f.factory.events.single()
        events.onOpen()
        events.onClosed("server shutdown")
        events.onClosed("duplicate")
        events.onFailure(IOException("late"), null)
        f.manager.disconnect()
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("connected", "disconnected:server shutdown"), f.probe.events)
        assertEquals(1, f.factory.connections.single().closes)
        f.manager.connect(config)
        f.factory.events.last().onOpen()
        assertEquals(2, f.probe.events.size)
        f.manager.disconnect()
    }

    @Test
    fun `network failure before open emits a sanitized error then disconnects`() {
        val f = Fixture()
        f.manager.connect(config)
        f.factory.events.single().onFailure(IOException("secret=do-not-log"), null)
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("error:TRANSPORT_ERROR", "disconnected:Connection failed"), f.probe.events)
        assertEquals("WebSocket connection failed", f.probe.errors.single().message)
        assertEquals(1, f.factory.connections.single().closes)
    }

    @Test
    fun `timeout after open maps to timeout and releases the active connection`() {
        val f = Fixture()
        f.manager.connect(config)
        f.factory.events.single().onOpen()
        f.factory.events.single().onFailure(SocketTimeoutException(), null)
        assertEquals(ErrorCode.TIMEOUT, f.probe.errors.single().errorCode)
        assertEquals("WebSocket connection timed out", f.probe.errors.single().message)
        assertFalse(f.manager.isConnected())
        assertEquals(1, f.factory.connections.single().closes)
    }

    @Test
    fun `authentication statuses map to authentication errors and other statuses map to transport`() {
        listOf(401, 403, 500).forEach { status ->
            val f = Fixture()
            f.manager.connect(config)
            f.factory.events.single().onFailure(IOException(), status)
            val expected = if (status == 500) ErrorCode.TRANSPORT_ERROR else ErrorCode.AUTHENTICATION_FAILED
            assertEquals(expected, f.probe.errors.single().errorCode)
            if (status != 500) assertEquals("WebSocket authentication failed", f.probe.errors.single().message)
        }
    }

    @Test
    fun `an authentication response takes precedence over an accompanying I O timeout`() {
        val f = Fixture()
        f.manager.connect(config)
        f.factory.events.single().onFailure(SocketTimeoutException(), 401)
        assertEquals(ErrorCode.AUTHENTICATION_FAILED, f.probe.errors.single().errorCode)
    }

    @Test
    fun `synchronous factory failure returns its cause and permits a later attempt`() {
        val f = Fixture()
        val failure = IOException("factory failed")
        f.factory.failure = failure
        assertSame(failure, f.manager.connect(config).exceptionOrNull())
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("error:TRANSPORT_ERROR", "disconnected:Connection failed"), f.probe.events)
        f.factory.failure = null
        assertTrue(f.manager.connect(config).isSuccess)
        f.factory.events.last().onOpen()
        assertTrue(f.manager.isConnected())
        f.manager.disconnect()
    }

    @Test
    fun `synchronous open callback is safe before a connection is returned`() {
        val f = Fixture()
        f.factory.beforeReturn = { it.onOpen() }
        assertTrue(f.manager.connect(config).isSuccess)
        assertTrue(f.manager.isConnected())
        f.manager.disconnect()
        assertEquals(1, f.factory.connections.single().closes)
    }

    @Test
    fun `synchronous terminal callbacks release a connection returned afterwards`() {
        listOf(false, true).forEach { fail ->
            val f = Fixture()
            f.factory.beforeReturn = {
                if (fail) it.onFailure(IOException(), null) else it.onClosed("early close")
            }
            assertTrue(f.manager.connect(config).isSuccess)
            assertFalse(f.manager.isConnected())
            assertEquals(1, f.factory.connections.single().closes)
            assertEquals(1, f.probe.events.count { it.startsWith("disconnected:") })
        }
    }

    @Test
    fun `reentrant disconnect during open prevents later open callbacks and releases pending connection`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        f.probe.onConnect = { f.manager.disconnect() }
        f.factory.beforeReturn = { it.onOpen() }
        assertTrue(f.manager.connect(config).isSuccess)
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("disconnected:Client disconnected"), other.events)
        assertEquals(1, f.factory.connections.single().closes)
    }

    @Test
    fun `listeners may remove themselves and other listeners while an open event is dispatched`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        f.probe.onConnect = {
            f.manager.removeMessageListener(f.probe)
            f.manager.removeMessageListener(other)
        }
        f.manager.connect(config)
        f.factory.events.single().onOpen()
        assertEquals(listOf("connected"), f.probe.events)
        assertTrue(other.events.isEmpty())
        f.manager.disconnect()
        assertEquals(listOf("connected"), f.probe.events)
    }

    @Test
    fun `exceptions from host callbacks do not prevent other listeners or cleanup`() {
        val f = Fixture()
        f.manager.removeMessageListener(f.probe)
        f.manager.addMessageListener(object : TransportListener {
            override fun onConnected() = error("host open failure")
            override fun onDisconnected(reason: String) = error("host close failure")
            override fun onError(error: ErrorFrame) = error("host error failure")
            override fun onFrameReceived(frame: ProtocolFrame) = Unit
        })
        f.manager.addMessageListener(f.probe)
        f.manager.connect(config)
        f.factory.events.single().onOpen()
        f.factory.events.single().onFailure(IOException(), null)
        assertEquals(listOf("connected", "error:TRANSPORT_ERROR", "disconnected:Connection failed"), f.probe.events)
        assertEquals(1, f.factory.connections.single().closes)
    }

    @Test
    fun `cleanup failure is reported but does not retain state or notify twice`() {
        val f = Fixture()
        f.manager.connect(config)
        val failure = IllegalStateException("cleanup failure")
        f.factory.connections.single().failure = failure
        assertSame(failure, f.manager.disconnect().exceptionOrNull())
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("error:TRANSPORT_ERROR", "disconnected:Client disconnected"), f.probe.events)
        assertTrue(f.manager.disconnect().isSuccess)
        assertEquals(1, f.factory.connections.single().closes)
    }

    @Test
    fun `an original network error takes precedence over a cleanup error`() {
        val f = Fixture()
        f.manager.connect(config)
        f.factory.connections.single().failure = IllegalStateException("cleanup failure")
        f.factory.events.single().onFailure(IOException(), 401)
        assertEquals(ErrorCode.AUTHENTICATION_FAILED, f.probe.errors.single().errorCode)
        assertFalse(f.manager.isConnected())
        assertTrue(f.manager.disconnect().isSuccess)
    }

    @Test
    fun `failure closing a synchronously discarded connection returns without duplicate events`() {
        val f = Fixture()
        val failure = IllegalStateException("discard failure")
        f.factory.beforeReturn = {
            f.factory.connections.single().failure = failure
            it.onClosed("early close")
        }
        assertSame(failure, f.manager.connect(config).exceptionOrNull())
        assertFalse(f.manager.isConnected())
        assertEquals(listOf("disconnected:early close"), f.probe.events)
        assertEquals(1, f.factory.connections.single().closes)
    }

    @Test
    fun `callbacks emitted synchronously by cleanup are ignored`() {
        val f = Fixture()
        f.manager.connect(config)
        f.factory.connections.single().onClose = { f.factory.events.single().onClosed("cancel callback") }
        assertTrue(f.manager.disconnect().isSuccess)
        assertEquals(listOf("disconnected:Client disconnected"), f.probe.events)
    }

}
