package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Binary-frame transport with an SDK heartbeat and bounded reconnect policy.
 *
 * [FrameType.HEARTBEAT] is an SDK protocol message. It is sent as a binary
 * frame with an eight-byte probe ID; only its matching echo is a response. OkHttp's WebSocket
 * ping/pong is an independent RFC 6455 engine mechanism; it is not exposed as
 * an SDK frame and does not satisfy this protocol heartbeat.
 *
 * A successful [connect] accepts an asynchronous handshake; only
 * [TransportListener.onConnected] establishes a connection. Listeners remain
 * registered while a session is backing off between bounded reconnect attempts.
 * Disconnect cancels all scheduled work, closes the active socket and clears
 * listeners. Callbacks are serialized and may re-enter this manager; they must
 * not block waiting on another thread.
 */
class OkHttpTransportManager internal constructor(
    private val connectionFactory: ConnectionFactory,
    private val scheduler: TransportScheduler,
    private val clock: () -> Long,
    private val random: () -> Double
) : TransportManager, AutoCloseable {
    internal constructor(connectionFactory: ConnectionFactory) : this(
        connectionFactory,
        ExecutorTransportScheduler(),
        System::nanoTime,
        { ThreadLocalRandom.current().nextDouble() }
    )

    constructor() : this(
        OkHttpConnectionFactory(),
        ExecutorTransportScheduler(),
        System::nanoTime,
        { ThreadLocalRandom.current().nextDouble() }
    )

    private val lock = Any()
    private val listeners = linkedSetOf<TransportListener>()
    private var session: Session? = null
    private var sessionGeneration = 0L
    private var closed = false

    override fun connect(config: WebSocketConfig): Result<Unit> = synchronized(lock) {
        if (closed) return@synchronized Result.failure(IllegalStateException("Transport is closed"))
        if (session != null) {
            return@synchronized Result.failure(IllegalStateException("A connection session is already active"))
        }
        try {
            validateReconnectConfig(config)
            validatedRequest(config)
        } catch (error: IllegalArgumentException) {
            return@synchronized Result.failure(error)
        }

        val newSession = Session(config)
        session = newSession
        sessionGeneration++
        startAttempt(newSession)
    }

    override fun disconnect(): Result<Unit> = synchronized(lock) {
        val current = session ?: run {
            listeners.clear()
            return@synchronized Result.success(Unit)
        }
        terminateSession(current, "Client disconnected", null)
    }

    override fun isConnected(): Boolean = synchronized(lock) {
        session?.attempt?.opened == true
    }

    override fun addMessageListener(listener: TransportListener) {
        synchronized(lock) { if (!closed) listeners.add(listener) }
    }

    override fun removeMessageListener(listener: TransportListener) {
        synchronized(lock) { listeners.remove(listener) }
    }

    override fun send(frame: ProtocolFrame): Result<Unit> = synchronized(lock) {
        val current = session ?: return@synchronized Result.failure(
            IllegalStateException("WebSocket is not connected")
        )
        val attempt = current.attempt?.takeIf { it.opened }
            ?: return@synchronized Result.failure(IllegalStateException("WebSocket is not connected"))
        val connection = attempt.connection!!
        try {
            if (!connection.send(frame.toBytes())) throw IOException("WebSocket rejected frame")
            Result.success(Unit)
        } catch (error: Exception) {
            failAttempt(current, attempt, "Frame transmission failed", connectionError(error, null))
            Result.failure(error)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            disconnect()
            scheduler.shutdown()
        }
    }

    private fun startAttempt(owner: Session): Result<Unit> {
        val attempt = Attempt(owner)
        owner.attempt = attempt
        return try {
            val connection = connectionFactory.open(owner.config, validatedRequest(owner.config), attempt)
            if (isCurrent(owner, attempt)) {
                attempt.connection = connection
                if (attempt.openPending) attempt.onOpen()
            } else {
                connection.close()
            }
            Result.success(Unit)
        } catch (error: Exception) {
            failAttempt(owner, attempt, "Connection failed", connectionError(error, null))
            // An accepted retry remains owned even if the initial factory threw.
            if (session === owner) Result.success(Unit) else Result.failure(error)
        }
    }

    private fun dispatch(owner: Session, attempt: Attempt?, event: (TransportListener) -> Unit) {
        for (listener in listeners.toList()) {
            if (!isCurrent(owner, attempt)) break
            if (listener in listeners) notifyListener(listener, event)
        }
    }

    private fun dispatchTerminal(
        generation: Long,
        targets: List<TransportListener>,
        event: (TransportListener) -> Unit
    ) {
        for (listener in targets) {
            if (sessionGeneration != generation) break
            notifyListener(listener, event)
        }
    }

    private fun notifyListener(listener: TransportListener, event: (TransportListener) -> Unit) {
        try {
            event(listener)
        } catch (_: Exception) {
            // One host callback must not prevent other callbacks or cleanup.
        }
    }

    private fun isCurrent(owner: Session, attempt: Attempt?): Boolean =
        session === owner && owner.attempt === attempt

    private fun failAttempt(owner: Session, attempt: Attempt, reason: String, error: ErrorFrame) {
        finishAttempt(owner, attempt, reason, error)
    }

    private fun closeAttempt(attempt: Attempt): Exception? {
        val connection = attempt.connection ?: return null
        attempt.connection = null
        return try {
            connection.close()
            null
        } catch (failure: Exception) {
            failure
        }
    }

    private fun finishAttempt(owner: Session, attempt: Attempt, reason: String, error: ErrorFrame? = null) {
        if (!isCurrent(owner, attempt)) return
        if (owner.retryAttempts >= owner.config.maxReconnectAttempts) {
            terminateSession(owner, reason, error)
            return
        }
        owner.attempt = null
        cancelHeartbeat(owner)
        val cleanup = closeAttempt(attempt)
        if (session !== owner) return
        val reported = error ?: cleanup?.let { connectionError(it, null) }
        if (reported != null) dispatch(owner, null) { it.onError(reported) }
        if (session === owner) scheduleReconnect(owner)
    }

    private fun scheduleReconnect(owner: Session) {
        val work = Work()
        owner.reconnect = work
        try {
            val delay = backoffDelay(owner.config, ++owner.retryAttempts)
            work.handle = scheduler.schedule(delay) {
                synchronized(lock) {
                    if (session !== owner || owner.reconnect !== work) return@synchronized
                    owner.reconnect = null
                    startAttempt(owner)
                }
            }
        } catch (failure: Exception) {
            terminateSession(owner, "Reconnect scheduling failed", connectionError(failure, null))
        }
    }

    private fun terminateSession(owner: Session, reason: String, error: ErrorFrame?): Result<Unit> {
        if (session !== owner) return Result.success(Unit)
        owner.reconnect?.cancel()
        owner.reconnect = null
        cancelHeartbeat(owner)
        val attempt = owner.attempt
        owner.attempt = null
        val targets = listeners.toList()
        listeners.clear()
        session = null
        val generation = sessionGeneration
        val cleanupFailure = attempt?.let { closeAttempt(it) }
        val finalError = error ?: cleanupFailure?.let { connectionError(it, null) }
        if (finalError != null) dispatchTerminal(generation, targets) { it.onError(finalError) }
        dispatchTerminal(generation, targets) { it.onDisconnected(reason) }
        return cleanupFailure?.let { Result.failure(it) } ?: Result.success(Unit)
    }

    private fun scheduleHeartbeat(owner: Session, attempt: Attempt, connection: TransportConnection) {
        val work = Work()
        owner.heartbeat = work
        try {
            work.handle = scheduler.schedule(owner.config.heartbeatIntervalMs) {
                synchronized(lock) {
                    if (!isCurrent(owner, attempt) || owner.heartbeat !== work) return@synchronized
                    owner.heartbeat = null
                    try {
                        val id = owner.nextHeartbeat++
                        val probe = ByteBuffer.allocate(java.lang.Long.BYTES).putLong(id).array()
                        owner.pendingHeartbeat = probe
                        val heartbeat = ProtocolFrame(FrameType.HEARTBEAT, id.toUInt(), clock(), probe)
                        if (!connection.send(heartbeat.toBytes())) throw IOException("WebSocket rejected heartbeat")
                        // An injected connection may acknowledge or disconnect inside send().
                        if (isCurrent(owner, attempt) && owner.pendingHeartbeat === probe) {
                            scheduleHeartbeatTimeout(owner, attempt)
                        }
                    } catch (failure: Exception) {
                        failAttempt(owner, attempt, "Heartbeat failed", connectionError(failure, null))
                    }
                }
            }
        } catch (failure: Exception) {
            failAttempt(owner, attempt, "Heartbeat scheduling failed", connectionError(failure, null))
        }
    }

    private fun scheduleHeartbeatTimeout(owner: Session, attempt: Attempt) {
        val work = Work()
        owner.heartbeatTimeout = work
        work.handle = scheduler.schedule(owner.config.heartbeatTimeoutMs) {
            synchronized(lock) {
                if (isCurrent(owner, attempt) && owner.heartbeatTimeout === work) {
                    failAttempt(owner, attempt, "Heartbeat timed out", connectionError(SocketTimeoutException(), null))
                }
            }
        }
    }

    private fun cancelHeartbeat(owner: Session) {
        owner.heartbeat?.cancel()
        owner.heartbeat = null
        owner.heartbeatTimeout?.cancel()
        owner.heartbeatTimeout = null
        owner.pendingHeartbeat = null
    }

    private fun backoffDelay(config: WebSocketConfig, retryNumber: Int): Long {
        val exponent = (retryNumber - 1).coerceAtMost(62)
        val raw = config.initialBackoffMs.toDouble() * (1L shl exponent).toDouble()
        val base = min(config.maxBackoffMs.toDouble(), raw)
        val jitter = base * config.reconnectJitterRatio
        val lower = (base - jitter).coerceAtLeast(1.0)
        val upper = (base + jitter).coerceAtMost(config.maxBackoffMs.toDouble())
        val sample = random()
        require(sample in 0.0..1.0) { "Reconnect randomness must be between zero and one" }
        return (lower + (upper - lower) * sample).roundToLong()
            .coerceIn(1L, config.maxBackoffMs)
    }

    private fun validateReconnectConfig(config: WebSocketConfig) {
        require(config.maxReconnectAttempts >= 0) { "Invalid maximum reconnect attempts" }
        require(config.initialBackoffMs > 0) { "Invalid initial reconnect backoff" }
        require(config.maxBackoffMs >= config.initialBackoffMs) { "Maximum reconnect backoff must not be smaller than initial backoff" }
        require(config.heartbeatIntervalMs > 0) { "Invalid heartbeat interval" }
        require(config.heartbeatTimeoutMs > 0) { "Invalid heartbeat timeout" }
        require(config.heartbeatTimeoutMs <= config.heartbeatIntervalMs) {
            "Heartbeat timeout must not exceed heartbeat interval"
        }
        require(config.reconnectJitterRatio in 0.0..1.0) { "Reconnect jitter ratio must be between 0 and 1" }
    }

    private inner class Attempt(private val owner: Session) : ConnectionEvents {
        var connection: TransportConnection? = null
        var opened = false
            private set
        var openPending = false
            private set

        override fun onOpen() {
            synchronized(lock) {
                if (!isCurrent(owner, this) || opened) return
                val socket = connection
                if (socket == null) {
                    openPending = true
                    return
                }
                opened = true
                owner.retryAttempts = 0
                dispatch(owner, this) { it.onConnected() }
                if (isCurrent(owner, this)) scheduleHeartbeat(owner, this, socket)
            }
        }

        override fun onBinaryMessage(bytes: ByteArray) {
            synchronized(lock) {
                if (!isCurrent(owner, this) || !opened) return
                val frame = ProtocolFrame.fromBytes(bytes).getOrNull()
                if (frame == null) {
                    invalidMessage(owner)
                } else {
                    if (frame.frameType == FrameType.HEARTBEAT) {
                        val pending = owner.pendingHeartbeat
                        if (pending != null && frame.payload.contentEquals(pending)) {
                            owner.pendingHeartbeat = null
                            owner.heartbeatTimeout?.cancel()
                            owner.heartbeatTimeout = null
                            scheduleHeartbeat(owner, this, connection!!)
                        }
                    }
                    dispatch(owner, this) { it.onFrameReceived(frame) }
                }
            }
        }

        override fun onTextMessage() {
            synchronized(lock) {
                if (!isCurrent(owner, this) || !opened) return
                invalidMessage(owner)
            }
        }

        private fun invalidMessage(owner: Session) {
            val error = ErrorFrame(ErrorCode.INVALID_FRAME, "Invalid WebSocket protocol frame")
            dispatch(owner, this) { it.onError(error) }
        }

        override fun onClosed(reason: String) {
            synchronized(lock) { finishAttempt(owner, this, reason) }
        }

        override fun onFailure(error: Throwable, statusCode: Int?) {
            synchronized(lock) { failAttempt(owner, this, "Connection failed", connectionError(error, statusCode)) }
        }
    }

    private inner class Session(val config: WebSocketConfig) {
        var attempt: Attempt? = null
        var reconnect: Work? = null
        var heartbeat: Work? = null
        var heartbeatTimeout: Work? = null
        var pendingHeartbeat: ByteArray? = null
        var retryAttempts = 0
        var nextHeartbeat = 0L
    }

    private class Work {
        var handle: ScheduledHandle? = null
        fun cancel() { handle?.cancel() }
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
