package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.ProtocolFrame
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale

/**
 * Binary-frame transport. A successful [connect] accepts an asynchronous handshake;
 * only [TransportListener.onConnected] establishes a connection. Register listeners before connecting.
 *
 * Disconnect cancels the owned socket/client immediately rather than waiting for a close handshake.
 * Every terminal attempt releases resources and listeners, emitting an error when appropriate,
 * followed by one disconnected event. Register listeners again before reconnecting.
 * Callbacks are serialized and may re-enter this manager; they must not block waiting on another thread.
 * Listener exceptions are isolated. Callbacks from older attempts cannot affect a newer connection.
 *
 * [send] succeeds when OkHttp accepts an encoded frame into its queue, not when the peer receives it.
 * Malformed binary messages and text messages emit a sanitized, nonterminal INVALID_FRAME error.
 * Heartbeat scheduling and automatic reconnection are not implemented here.
 */
class OkHttpTransportManager internal constructor(
    private val connectionFactory: ConnectionFactory
) : TransportManager {
    constructor() : this(OkHttpConnectionFactory())

    private val lock = Any()
    private val listeners = linkedSetOf<TransportListener>()
    private var current: Attempt? = null
    private var latestAttempt: Attempt? = null

    override fun connect(config: WebSocketConfig): Result<Unit> = synchronized(lock) {
        if (current != null) {
            return@synchronized Result.failure(IllegalStateException("A connection attempt is already active"))
        }
        val request = try {
            validatedRequest(config)
        } catch (error: IllegalArgumentException) {
            return@synchronized Result.failure(error)
        }

        val attempt = Attempt()
        current = attempt
        latestAttempt = attempt
        try {
            val connection = connectionFactory.open(config, request, attempt)
            if (current === attempt) {
                attempt.connection = connection
                if (attempt.openPending) attempt.onOpen()
            } else {
                // A synchronous callback may have already terminated or replaced this attempt.
                connection.close()
            }
            Result.success(Unit)
        } catch (error: Exception) {
            finish(attempt, "Connection failed", connectionError(error, null))
            Result.failure(error)
        }
    }

    override fun disconnect(): Result<Unit> = synchronized(lock) {
        val attempt = current
        if (attempt == null) {
            listeners.clear()
            Result.success(Unit)
        } else {
            finish(attempt, "Client disconnected")
        }
    }

    override fun isConnected(): Boolean = synchronized(lock) { current?.opened == true }

    override fun addMessageListener(listener: TransportListener) {
        synchronized(lock) { listeners.add(listener) }
    }

    override fun removeMessageListener(listener: TransportListener) {
        synchronized(lock) { listeners.remove(listener) }
    }

    override fun send(frame: ProtocolFrame): Result<Unit> = synchronized(lock) {
        val attempt = current ?: return@synchronized Result.failure(
            IllegalStateException("WebSocket is not connected")
        )
        val connection = attempt.connection
        if (connection == null || !attempt.opened) {
            return@synchronized Result.failure(IllegalStateException("WebSocket is not connected"))
        }
        try {
            if (!connection.send(frame.toBytes())) throw IOException("WebSocket rejected frame")
            Result.success(Unit)
        } catch (error: Exception) {
            finish(attempt, "Frame transmission failed", connectionError(error, null))
            Result.failure(error)
        }
    }

    private fun dispatch(attempt: Attempt, event: (TransportListener) -> Unit) {
        for (listener in listeners.toList()) {
            if (current !== attempt) break
            if (listener in listeners) notifyListener(listener, event)
        }
    }

    private inner class Attempt : ConnectionEvents {
        var connection: TransportConnection? = null
        var opened = false
            private set
        var openPending = false
            private set

        override fun onOpen() {
            synchronized(lock) {
                if (current !== this || opened) return
                // An injected factory may open synchronously, before returning its connection.
                if (connection == null) {
                    openPending = true
                    return
                }
                opened = true
                dispatch(this) { it.onConnected() }
            }
        }

        override fun onBinaryMessage(bytes: ByteArray) {
            synchronized(lock) {
                if (current !== this || !opened) return
                val frame = ProtocolFrame.fromBytes(bytes).getOrNull()
                if (frame == null) {
                    invalidMessage()
                } else {
                    dispatch(this) { it.onFrameReceived(frame) }
                }
            }
        }

        override fun onTextMessage() {
            synchronized(lock) {
                if (current !== this || !opened) return
                invalidMessage()
            }
        }

        private fun invalidMessage() {
            val error = ErrorFrame(ErrorCode.INVALID_FRAME, "Invalid WebSocket protocol frame")
            dispatch(this) { it.onError(error) }
        }

        override fun onClosed(reason: String) {
            finish(this, reason)
        }

        override fun onFailure(error: Throwable, statusCode: Int?) {
            finish(this, "Connection failed", connectionError(error, statusCode))
        }
    }

    private fun finish(attempt: Attempt, reason: String, error: ErrorFrame? = null): Result<Unit> =
        synchronized(lock) {
            if (current !== attempt) return@synchronized Result.success(Unit)
            current = null
            val targets = listeners.toList()
            listeners.clear()
            val cleanup = try {
                attempt.connection?.close()
                attempt.connection = null
                Result.success(Unit)
            } catch (failure: Exception) {
                attempt.connection = null
                Result.failure(failure)
            }
            val failure = error ?: cleanup.exceptionOrNull()?.let { connectionError(it, null) }
            if (failure != null) {
                for (listener in targets) {
                    if (latestAttempt !== attempt) break
                    notifyListener(listener) { it.onError(failure) }
                }
            }
            for (listener in targets) {
                if (latestAttempt !== attempt) break
                notifyListener(listener) { it.onDisconnected(reason) }
            }
            cleanup
        }

    private fun notifyListener(listener: TransportListener, event: (TransportListener) -> Unit) {
        try {
            event(listener)
        } catch (_: Exception) {
            // One host callback must not prevent other callbacks or resource cleanup.
        }
    }

    private fun validatedRequest(config: WebSocketConfig): Request {
        val scheme = config.url.substringBefore(':').lowercase(Locale.ROOT)
        require(scheme == "ws" || scheme == "wss") { "Only ws:// and wss:// URLs are supported" }
        require(!config.useSSL || scheme == "wss") { "TLS requires a wss:// URL" }
        require(config.connectionTimeoutMs in 1L..Int.MAX_VALUE.toLong()) { "Invalid connection timeout" }
        require(config.readTimeoutMs in 1L..Int.MAX_VALUE.toLong()) { "Invalid read timeout" }
        require(config.writeTimeoutMs in 1L..Int.MAX_VALUE.toLong()) { "Invalid write timeout" }
        val request = Request.Builder().url(config.url)
        config.accessToken?.let { request.header("Authorization", it.authorizationHeader()) }
        return request.build()
    }

    private fun connectionError(error: Throwable, statusCode: Int?): ErrorFrame {
        val code = when (statusCode) {
            401, 403 -> ErrorCode.AUTHENTICATION_FAILED
            else -> if (error is InterruptedIOException) ErrorCode.TIMEOUT else ErrorCode.TRANSPORT_ERROR
        }
        val message = when (code) {
            ErrorCode.AUTHENTICATION_FAILED -> "WebSocket authentication failed"
            ErrorCode.TIMEOUT -> "WebSocket connection timed out"
            else -> "WebSocket connection failed"
        }
        return ErrorFrame(code, message)
    }
}
