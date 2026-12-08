package ir.hfathi.sdk.client

import ir.hfathi.sdk.audio.AudioPlayer
import ir.hfathi.sdk.audio.AudioRecorder
import ir.hfathi.sdk.core.RealtimeVoiceClient
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.core.statemachine.SessionStateMachine
import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.transport.TransportListener
import ir.hfathi.sdk.transport.TransportManager
import ir.hfathi.sdk.transport.WebSocketConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Exclusively owns the supplied, initially stopped adapters for each session attempt.
 * Do not share them with other clients or operate them directly while owned here.
 * Adapter calls run on [dispatcher]; host permission prompts remain the host's job.
 * Task 20 composes lifecycle only; PCM/event routing is added separately in task 21.
 */
class DefaultRealtimeVoiceClient(
    private val transport: TransportManager,
    private val recorder: AudioRecorder,
    private val player: AudioPlayer,
    private val config: WebSocketConfig,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) : RealtimeVoiceClient {
    init {
        require(config.connectionTimeoutMs > 0) { "Connection timeout must be positive" }
    }

    private val machine = SessionStateMachine()
    override val state: StateFlow<SessionState> = machine.state
    override val events: SharedFlow<ClientEvent> = machine.events
    private val lifecycle = Mutex()
    private var current: Session? = null

    override suspend fun startSession(): Unit = withContext(dispatcher) {
        lifecycle.withLock {
            check(current == null) { "A session or unreleased resource is already owned" }
            val run = Session()
            current = run
            machine.transitionTo(SessionState.Connecting)
            var startingAudio = false
            try {
                run.acquire({ transport.removeMessageListener(run) }) {
                    transport.addMessageListener(run)
                }
                run.acquire({ transport.disconnect().getOrThrow() }) {
                    transport.connect(config).getOrThrow()
                }
                val opened = withTimeoutOrNull(config.connectionTimeoutMs) {
                    run.ready.await()
                    true
                }
                if (opened == null) throw VoiceError.Network("Session connection timed out")
                currentCoroutineContext().ensureActive()
                machine.transitionTo(SessionState.Connected)
                startingAudio = true
                run.acquire({ player.stop().getOrThrow() }) { player.start().getOrThrow() }
                currentCoroutineContext().ensureActive()
                run.acquire({ recorder.stop().getOrThrow() }) { recorder.start().getOrThrow() }
                currentCoroutineContext().ensureActive()
                machine.transitionTo(SessionState.Listening)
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
            }
        }
    }

    override suspend fun stopSession(): Unit = withContext(dispatcher) {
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
                machine.emitEvent(ClientEvent.Disconnected)
            }
        }
    }

    override suspend fun sendAudio(frame: AudioFrame) {
        throw UnsupportedOperationException("Session PCM routing requires task 21")
    }

    override suspend fun interrupt() {
        throw UnsupportedOperationException("Session interruption requires task 21")
    }

    private fun release(run: Session): Exception? {
        val failure = run.releaseAll()
        if (run.releases.isEmpty()) current = null
        return failure
    }

    private class Session : TransportListener {
        val ready = CompletableDeferred<Unit>()
        val releases = ArrayDeque<() -> Unit>()
        @Volatile private var active = true

        fun acquire(release: () -> Unit, action: () -> Unit) {
            // Even a throwing/failed acquisition may have allocated a native resource.
            releases.addFirst(release)
            action()
        }

        fun releaseAll(): Exception? {
            active = false
            var first: Exception? = null
            val retry = ArrayDeque<() -> Unit>()
            while (releases.isNotEmpty()) {
                val release = releases.removeFirst()
                try {
                    release()
                } catch (failure: Exception) {
                    retry.addLast(release)
                    if (first == null) first = failure
                    else if (first !== failure) first.addSuppressed(failure)
                }
            }
            releases.addAll(retry)
            return first
        }

        override fun onConnected() {
            if (active) ready.complete(Unit)
        }

        override fun onDisconnected(reason: String) {
            if (active) ready.completeExceptionally(VoiceError.Network("Session connection closed"))
        }

        override fun onError(error: ErrorFrame) {
            if (!active) return
            val failure = when (error.errorCode) {
                ErrorCode.AUTHENTICATION_FAILED -> VoiceError.Authentication("Session authentication failed")
                else -> VoiceError.Network("Session connection failed")
            }
            ready.completeExceptionally(failure)
        }

        override fun onFrameReceived(frame: ProtocolFrame) = Unit
    }
}
