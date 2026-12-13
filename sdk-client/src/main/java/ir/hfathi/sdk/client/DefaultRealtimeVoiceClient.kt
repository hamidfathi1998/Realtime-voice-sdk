package ir.hfathi.sdk.client

import ir.hfathi.sdk.audio.AudioPlayer
import ir.hfathi.sdk.audio.AudioRecorder
import ir.hfathi.sdk.audio.AudioFrameListener
import ir.hfathi.sdk.core.RealtimeVoiceClient
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.core.statemachine.SessionStateMachine
import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.protocol.SequenceManager
import ir.hfathi.sdk.protocol.toProtocolFrame
import ir.hfathi.sdk.security.TokenException
import ir.hfathi.sdk.security.TokenPolicy
import ir.hfathi.sdk.security.TokenProvider
import ir.hfathi.sdk.transport.TransportListener
import ir.hfathi.sdk.transport.TransportManager
import ir.hfathi.sdk.transport.WebSocketConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * Exclusively owns the supplied, initially stopped adapters for each session attempt.
 * Do not share them with other clients or operate them directly while owned here.
 * Adapter calls run on [dispatcher]; host permission prompts remain the host's job.
 * Callback queues are bounded; overflow fails the session instead of silently losing PCM.
 * Each start uses one socket. The client disables [WebSocketConfig.maxReconnectAttempts]
 * because a fresh connection requires a new session and fresh sequence counters.
 */
class DefaultRealtimeVoiceClient(
    private val transport: TransportManager,
    private val recorder: AudioRecorder,
    private val player: AudioPlayer,
    private val config: WebSocketConfig,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val format: SessionAudioFormat = SessionAudioFormat(),
    private val codec: SessionCodec = BinarySessionCodec(format),
    private val nanoTime: () -> Long = System::nanoTime,
    private val callbackCapacity: Int = 32,
    tokenProvider: TokenProvider? = null,
    tokenEpochTimeMs: () -> Long = System::currentTimeMillis
) : RealtimeVoiceClient {
    init {
        require(config.connectionTimeoutMs > 0) { "Connection timeout must be positive" }
        require(callbackCapacity in 1..64) { "Callback capacity must be in 1..64" }
    }

    private val machine = SessionStateMachine()
    override val state: StateFlow<SessionState> = machine.state
    override val events: SharedFlow<ClientEvent> = machine.events
    private val lifecycle = Mutex()
    private var current: Session? = null
    @Volatile private var startup: Job? = null
    private val tokens = tokenProvider?.let { TokenPolicy(it, tokenEpochTimeMs) }

    override suspend fun startSession(): Unit = withContext(dispatcher) {
        lifecycle.withLock {
            check(current == null) { "A session or unreleased resource is already owned" }
            val run = Session()
            current = run
            machine.transitionTo(SessionState.Connecting)
            startup = currentCoroutineContext().job
            var startingAudio = false
            try {
                require(config.maxReconnectAttempts >= 0) { "Invalid maximum reconnect attempts" }
                val accessToken = try {
                    if (tokens == null) config.accessToken else tokens.validToken()
                } catch (failure: TokenException) {
                    throw VoiceError.Authentication("Session token acquisition failed", failure)
                }
                val connectionConfig = config.copy(maxReconnectAttempts = 0, accessToken = accessToken)
                checkStartup(run)
                run.acquire({ transport.removeMessageListener(run) }) {
                    transport.addMessageListener(run)
                }
                run.acquire({ transport.disconnect().getOrThrow() }) {
                    transport.connect(connectionConfig).getOrThrow()
                }
                val opened = withTimeoutOrNull(config.connectionTimeoutMs) {
                    run.ready.await()
                    true
                }
                if (opened == null) throw VoiceError.Network("Session connection timed out")
                checkStartup(run)
                machine.transitionTo(SessionState.Connected)
                startingAudio = true
                run.acquire({ run.stopPlayback() }) { run.startPlayback() }
                checkStartup(run)
                run.acquire({ recorder.setAudioListener(null) }) { recorder.setAudioListener(run) }
                checkStartup(run)
                run.acquire({ recorder.stop().getOrThrow() }) { recorder.start().getOrThrow() }
                checkStartup(run)
                machine.transitionTo(SessionState.Listening)
                startRouting(run)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    val failure = release(run)
                    if (failure == null) machine.reset()
                    else {
                        cancelled.addSuppressed(failure)
                        machine.fail(VoiceError.Unknown("Session cleanup failed", failure))
                    }
                }
                throw cancelled
            } catch (failure: Exception) {
                val error = when {
                    failure is VoiceError -> failure
                    startingAudio -> VoiceError.AudioHardware("Session audio startup failed", failure)
                    else -> VoiceError.Network("Session connection failed", failure)
                }
                val cleanup = release(run)
                if (cleanup != null && cleanup !== error) error.addSuppressed(cleanup)
                machine.fail(error)
                throw error
            } finally {
                startup = null
            }
        }
    }

    private suspend fun checkStartup(run: Session) {
        currentCoroutineContext().ensureActive()
        run.checkConnection()
    }

    override suspend fun stopSession() {
        startup?.cancel(CancellationException("Session stopped during startup"))
        withContext(dispatcher) {
            lifecycle.withLock {
                withContext(NonCancellable) {
                    val run = current
                    if (run == null) {
                        machine.reset()
                        return@withContext
                    }
                    machine.transitionTo(SessionState.Disconnecting)
                    val failure = release(run)
                    if (failure != null) {
                        val error = VoiceError.Unknown("Session cleanup failed", failure)
                        machine.fail(error)
                        throw error
                    }
                    machine.reset()
                    emitDisconnected(run)
                }
            }
        }
    }

    override suspend fun sendAudio(frame: AudioFrame): Unit = withContext(dispatcher) {
        lifecycle.withLock {
            val run = activeSession()
            format.validate(frame)
            try {
                sendPcm(run, frame)
            } catch (failure: Exception) {
                val error = VoiceError.Network("Session audio transmission failed", failure)
                failRun(run, error)
                throw error
            }
        }
    }

    override suspend fun interrupt(): Unit = withContext(dispatcher) {
        lifecycle.withLock {
            val run = activeSession()
            var resettingAudio = true
            try {
                run.audioEpoch.incrementAndGet()
                run.stopPlayback()
                run.checkConnection()
                run.startPlayback()
                run.checkConnection()
                resettingAudio = false
                val frame = codec.interrupt(run.sequences.nextSequenceNumber(), nanoTime())
                run.checkConnection()
                transport.send(frame).getOrThrow()
                run.checkConnection()
                machine.transitionTo(SessionState.Listening)
                machine.emitEvent(ClientEvent.Interrupted)
            } catch (failure: Exception) {
                val error = if (run.terminal.isCompleted) run.terminal.await()
                    else if (resettingAudio) VoiceError.AudioHardware("Session playback reset failed", failure)
                    else VoiceError.Network("Session interrupt transmission failed", failure)
                failRun(run, error)
                throw error
            }
        }
    }

    private suspend fun activeSession(): Session {
        val run = checkNotNull(current) { "Session is not active" }
        check(run.active) { "Session cleanup is still pending" }
        if (run.terminal.isCompleted) {
            val error = run.terminal.await()
            failRun(run, error)
            throw error
        }
        return run
    }

    private fun sendPcm(run: Session, frame: AudioFrame) {
        transport.send(frame.toProtocolFrame(run.sequences.nextSequenceNumber())).getOrThrow()
    }

    private fun startRouting(run: Session) {
        run.scope.launch {
            try {
                while (true) {
                    val input = run.inputs.receive()
                    lifecycle.withLock {
                        currentCoroutineContext().ensureActive()
                        run.checkConnection()
                        when (input) {
                            is Input.Captured -> {
                                format.validate(input.frame)
                                try { sendPcm(run, input.frame) }
                                catch (failure: Exception) {
                                    throw VoiceError.Network("Captured audio transmission failed", failure)
                                }
                            }
                            is Input.Incoming -> incoming(run, input)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                lifecycle.withLock {
                    currentCoroutineContext().ensureActive()
                    val error = if (failure is VoiceError) failure
                        else VoiceError.Protocol("Invalid session input", failure)
                    failRun(run, error)
                }
            }
        }
    }

    private fun incoming(run: Session, input: Input.Incoming) {
        if (run.sequences.validate(input.frame.sequenceNumber).isFailure) return
        when (val message = codec.decode(input.frame)) {
            is SessionMessage.Audio -> {
                if (input.epoch != run.audioEpoch.get()) return
                try { player.write(message.frame).getOrThrow() }
                catch (failure: Exception) { throw VoiceError.AudioHardware("Server audio playback failed", failure) }
                machine.transitionTo(SessionState.Speaking)
                machine.emitEvent(ClientEvent.ServerAudioChunk(message.frame))
            }
            is SessionMessage.Transcript -> machine.emitEvent(
                ClientEvent.TranscriptReceived(message.text, message.isFinal, message.isUser)
            )
            SessionMessage.UserStarted -> {
                if (!run.userSpeaking) {
                    run.userSpeaking = true
                    machine.emitEvent(ClientEvent.UserStartedSpeaking)
                }
            }
            SessionMessage.UserStopped -> {
                if (run.userSpeaking) {
                    run.userSpeaking = false
                    machine.emitEvent(ClientEvent.UserStoppedSpeaking)
                }
            }
            SessionMessage.ServerAudioEnded -> machine.transitionTo(SessionState.Listening)
            else -> Unit // Ignored ACK, heartbeat and interrupt-echo envelopes have no public event.
        }
    }

    private fun failRun(run: Session, error: VoiceError) {
        val cleanup = release(run)
        if (cleanup != null && cleanup !== error) error.addSuppressed(cleanup)
        machine.fail(error)
        emitDisconnected(run)
    }

    private fun emitDisconnected(run: Session) {
        if (!run.disconnected) {
            run.disconnected = true
            machine.emitEvent(ClientEvent.Disconnected)
        }
    }

    private fun release(run: Session): Exception? {
        val failure = run.releaseAll()
        if (run.releases.isEmpty()) current = null
        return failure
    }

    private sealed interface Input {
        data class Captured(val frame: AudioFrame) : Input
        data class Incoming(val frame: ProtocolFrame, val epoch: Long) : Input
    }

    private inner class Session : TransportListener, AudioFrameListener {
        val ready = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val inputs = Channel<Input>(callbackCapacity)
        val terminal = CompletableDeferred<VoiceError>()
        val sequences = SequenceManager()
        val audioEpoch = AtomicLong()
        var userSpeaking = false
        var disconnected = false
        val releases = ArrayDeque<() -> Unit>()
        private var ownsPlayback = false
        @Volatile var active = true
            private set

        suspend fun checkConnection() {
            if (terminal.isCompleted) throw terminal.await()
        }

        fun startPlayback() {
            // A partially failed start also needs cleanup.
            ownsPlayback = true
            player.start().getOrThrow()
        }

        fun stopPlayback() {
            if (ownsPlayback) {
                player.stop().getOrThrow()
                ownsPlayback = false
            }
        }

        fun acquire(release: () -> Unit, action: () -> Unit) {
            // Even a throwing/failed acquisition may have allocated a native resource.
            releases.addFirst(release)
            action()
        }

        fun releaseAll(): Exception? {
            active = false
            scope.cancel()
            inputs.cancel()
            var first: Exception? = null
            val retry = ArrayDeque<() -> Unit>()
            while (releases.isNotEmpty()) {
                val release = releases.removeFirst()
                try {
                    release()
                } catch (failure: Exception) {
                    retry.addLast(release)
                    if (first == null) first = failure
                    else if (first !== failure && first.suppressed.none { it === failure }) first.addSuppressed(failure)
                }
            }
            releases.addAll(retry)
            return first
        }

        override fun onConnected() {
            if (active) ready.complete(Unit)
        }

        override fun onDisconnected(reason: String) {
            if (!active) return
            val failure = VoiceError.Network("Session connection closed")
            ready.completeExceptionally(failure)
            terminate(failure)
        }

        override fun onError(error: ErrorFrame) {
            if (!active) return
            if (error.errorCode == ErrorCode.AUTHENTICATION_FAILED) tokens?.rejected()
            val failure = when (error.errorCode) {
                ErrorCode.AUTHENTICATION_FAILED -> VoiceError.Authentication("Session authentication failed")
                ErrorCode.INVALID_FRAME, ErrorCode.CHECKSUM_MISMATCH,
                ErrorCode.UNSUPPORTED_CODEC, ErrorCode.SESSION_NOT_FOUND -> VoiceError.Protocol("Session protocol failed")
                else -> VoiceError.Network("Session connection failed")
            }
            ready.completeExceptionally(failure)
            terminate(failure)
        }

        override fun onAudioFrame(frame: AudioFrame) = offer(Input.Captured(frame))

        override fun onFrameReceived(frame: ProtocolFrame) {
            if (frame.payload.size > AudioFrame.MAX_PAYLOAD_BYTES) {
                terminate(VoiceError.Protocol("Session payload is too large"))
                return
            }
            offer(Input.Incoming(frame.copy(payload = frame.payload.copyOf()), audioEpoch.get()))
        }

        private fun offer(input: Input) {
            if (!active) return
            if (inputs.trySend(input).isFailure) {
                terminate(VoiceError.Unknown("Session callback queue capacity exceeded"))
            }
        }

        private fun terminate(error: VoiceError) {
            if (terminal.complete(error)) inputs.close(error)
        }
    }
}
