package ir.hfathi.sdk.transport

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OkHttpConnectionFactoryTest {
    private class Events : ConnectionEvents {
        var opens = 0
        val messages = mutableListOf<ByteArray>()
        var texts = 0
        val closes = mutableListOf<String>()
        val failures = mutableListOf<Pair<Throwable, Int?>>()
        var onFailure: () -> Unit = {}

        override fun onOpen() { opens++ }
        override fun onBinaryMessage(bytes: ByteArray) { messages += bytes }
        override fun onTextMessage() { texts++ }
        override fun onClosed(reason: String) { closes += reason }
        override fun onFailure(error: Throwable, statusCode: Int?) {
            failures += error to statusCode
            onFailure()
        }
    }

    private class Harness {
        val config = WebSocketConfig("ws://localhost", useSSL = false, maxReconnectAttempts = 0)
        val request = Request.Builder().url(config.url).build()
        val socket = mockk<WebSocket>(relaxed = true)
        val dispatcher = Dispatcher()
        val pool = ConnectionPool()
        val client = mockk<OkHttpClient>()
        val events = Events()
        lateinit var callbacks: WebSocketListener
        val factory = OkHttpConnectionFactory { client }

        init {
            every { client.dispatcher } returns dispatcher
            every { client.connectionPool } returns pool
            every { client.newWebSocket(any(), any()) } answers {
                callbacks = secondArg()
                socket
            }
        }

        fun response(body: ResponseBody = mockk(relaxed = true)): Response = Response.Builder()
            .request(request).protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized").body(body).build()
    }

    @Test
    fun `binary messages are copied and text messages are reported without exposing their content`() {
        val h = Harness()
        val connection = h.factory.open(h.config, h.request, h.events)
        val bytes = byteArrayOf(0, 1, -1)
        h.callbacks.onMessage(h.socket, bytes.toByteString())
        h.callbacks.onMessage(h.socket, "sensitive text")
        assertContentEquals(bytes, h.events.messages.single())
        assertEquals(1, h.events.texts)
        connection.close()
    }

    @Test
    fun `send delegates exact binary bytes and propagates queue acceptance and failure`() {
        val h = Harness()
        val connection = h.factory.open(h.config, h.request, h.events)
        val bytes = byteArrayOf(0, 1, -1)
        every { h.socket.send(bytes.toByteString()) } returnsMany listOf(true, false)
        assertTrue(connection.send(bytes))
        assertFalse(connection.send(bytes))
        val failure = IOException("send failed")
        every { h.socket.send(bytes.toByteString()) } throws failure
        assertSame(failure, assertFailsWith<IOException> { connection.send(bytes) })
        verify(exactly = 3) { h.socket.send(bytes.toByteString()) }
        connection.close()
    }

    @Test
    fun `adapter forwards open closing acknowledgement and closed callbacks`() {
        val h = Harness()
        val connection = h.factory.open(h.config, h.request, h.events)
        h.callbacks.onOpen(h.socket, h.response())
        h.callbacks.onClosing(h.socket, 1000, "server shutdown")
        h.callbacks.onClosed(h.socket, 1000, "server shutdown")
        assertEquals(1, h.events.opens)
        assertEquals(listOf("server shutdown"), h.events.closes)
        verify(exactly = 1) { h.socket.close(1000, "server shutdown") }
        connection.close()
        connection.close()
        verify(exactly = 1) { h.socket.cancel() }
        assertTrue(h.dispatcher.executorService.isShutdown)
    }

    @Test
    fun `failure forwards null status when no response exists`() {
        val h = Harness()
        val connection = h.factory.open(h.config, h.request, h.events)
        val failure = IOException("network error")
        h.callbacks.onFailure(h.socket, failure, null)
        assertSame(failure, h.events.failures.single().first)
        assertNull(h.events.failures.single().second)
        connection.close()
    }

    @Test
    fun `handshake failure forwards HTTP status and closes the response body`() {
        val h = Harness()
        val connection = h.factory.open(h.config, h.request, h.events)
        val body = mockk<ResponseBody>(relaxed = true)
        val failure = IOException("upgrade rejected")
        h.callbacks.onFailure(h.socket, failure, h.response(body))
        assertSame(failure, h.events.failures.single().first)
        assertEquals(401, h.events.failures.single().second)
        verify(exactly = 1) { body.close() }
        connection.close()
    }

    @Test
    fun `response body closes even if the event sink throws`() {
        val h = Harness()
        val connection = h.factory.open(h.config, h.request, h.events)
        val body = mockk<ResponseBody>(relaxed = true)
        h.events.onFailure = { throw IOException("event sink failed") }
        assertFailsWith<IOException> { h.callbacks.onFailure(h.socket, IOException(), h.response(body)) }
        verify(exactly = 1) { body.close() }
        connection.close()
    }

    @Test
    fun `synchronous socket creation failure releases the owned client`() {
        val h = Harness()
        val failure = IOException("socket factory failed")
        every { h.client.newWebSocket(any(), any()) } throws failure
        assertSame(failure, assertFailsWith<IOException> { h.factory.open(h.config, h.request, h.events) })
        assertTrue(h.dispatcher.executorService.isShutdown)
    }

    @Test
    fun `socket cancellation failure still releases the client and close stays idempotent`() {
        val h = Harness()
        val connection = h.factory.open(h.config, h.request, h.events)
        every { h.socket.cancel() } throws IllegalStateException("cancel failed")
        assertFailsWith<IllegalStateException> { connection.close() }
        assertTrue(h.dispatcher.executorService.isShutdown)
        connection.close()
        verify(exactly = 1) { h.socket.cancel() }
    }
}
