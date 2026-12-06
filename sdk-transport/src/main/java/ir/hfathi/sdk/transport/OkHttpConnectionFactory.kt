package ir.hfathi.sdk.transport

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal interface TransportConnection : AutoCloseable {
    fun send(bytes: ByteArray): Boolean
}

internal interface ConnectionEvents {
    fun onOpen()
    fun onBinaryMessage(bytes: ByteArray)
    fun onTextMessage()
    fun onClosed(reason: String)
    fun onFailure(error: Throwable, statusCode: Int?)
}

internal fun interface ConnectionFactory {
    fun open(config: WebSocketConfig, request: Request, events: ConnectionEvents): TransportConnection
}

/** Each connection owns its client, dispatcher, and pool; no host application's client is shut down. */
internal class OkHttpConnectionFactory(
    private val clientFactory: (WebSocketConfig) -> OkHttpClient = ::createWebSocketClient
) : ConnectionFactory {
    override fun open(
        config: WebSocketConfig,
        request: Request,
        events: ConnectionEvents
    ): TransportConnection {
        val client = clientFactory(config)
        val callbacks = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                events.onOpen()
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                events.onBinaryMessage(bytes.toByteArray())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                events.onTextMessage()
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                events.onClosed(reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                try {
                    events.onFailure(t, response?.code)
                } finally {
                    response?.close()
                }
            }
        }

        val socket = try {
            client.newWebSocket(request, callbacks)
        } catch (error: Exception) {
            releaseClient(client)
            throw error
        }
        return OkHttpConnection(socket, client)
    }
}

private fun createWebSocketClient(config: WebSocketConfig): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(config.connectionTimeoutMs, TimeUnit.MILLISECONDS)
    .readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
    .writeTimeout(config.writeTimeoutMs, TimeUnit.MILLISECONDS)
    .build()

private class OkHttpConnection(
    private val socket: WebSocket,
    private val client: OkHttpClient
) : TransportConnection {
    private val closed = AtomicBoolean(false)

    override fun send(bytes: ByteArray): Boolean = socket.send(bytes.toByteString())

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try {
                socket.cancel()
            } finally {
                releaseClient(client)
            }
        }
    }
}

private fun releaseClient(client: OkHttpClient) {
    client.dispatcher.cancelAll()
    client.dispatcher.executorService.shutdown()
    client.connectionPool.evictAll()
}
