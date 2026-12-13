package ir.hfathi.realtime_voice_sdk.session

import ir.hfathi.sdk.core.RealtimeVoiceClient
import ir.hfathi.sdk.core.models.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun interface SampleClientFactory {
    /** Creates stopped adapters; it must not open audio/network before startSession. */
    fun create(endpoint: String): RealtimeVoiceClient
}

/** Confined to the owner's UI dispatcher. Scope cancellation attempts final resource cleanup. */
class SampleSessionController(private val factory: SampleClientFactory, private val scope: CoroutineScope) {
    private val mutableState = MutableStateFlow(SampleState())
    val state: StateFlow<SampleState> = mutableState.asStateFlow()
    private class OwnedSession(val client: RealtimeVoiceClient, val stateObservation: Job, val eventObservation: Job) {
        fun cancelObservations() {
            stateObservation.cancel()
            eventObservation.cancel()
        }
    }
    private var ownedSession: OwnedSession? = null
    private var action: Job? = null
    private var generation = 0L
    private var closed = false

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() }
            finally {
                closed = true
                generation++
                action?.cancel()
                ownedSession?.let { it.cancelObservations() }
                withContext(NonCancellable) {
                    try { release() }
                    catch (_: Exception) { mutableState.value = state.value.copy(failure = SampleFailure.STOP) }
                }
            }
        }
    }

    fun editEndpoint(value: String) {
        if (closed || !state.value.canEdit) return
        mutableState.value = state.value.copy(endpoint = value, failure = null)
    }

    fun permissionChanged(granted: Boolean) {
        if (closed) return
        mutableState.value = state.value.copy(permissionGranted = granted)
        if (!granted) stop()
    }

    fun start() {
        if (closed || !state.value.canStart) return
        val created = try { factory.create(state.value.endpoint.trim()) }
        catch (_: Exception) {
            mutableState.value = state.value.copy(failure = SampleFailure.PREPARE)
            return
        }
        mutableState.value = state.value.copy(hasSession = true, failure = null, events = SampleEvents())
        // Subscribe before startSession: SDK events have no replay. The ViewModel owns
        // these collectors, so recreating an Activity only renders the existing state.
        val stateObservation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            created.state.collect { mutableState.value = state.value.copy(session = it) }
        }
        val eventObservation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            created.events.collect { mutableState.value = state.value.copy(events = state.value.events.receive(it)) }
        }
        ownedSession = OwnedSession(created, stateObservation, eventObservation)
        runAction(SampleOperation.STARTING, SampleFailure.START) { created.startSession() }
    }

    fun stop() {
        if (closed || !state.value.canStop) return
        runAction(SampleOperation.STOPPING, SampleFailure.STOP) { release() }
    }

    fun interrupt() {
        if (closed) return
        val owned = ownedSession ?: return
        if (!state.value.canInterrupt) return
        runAction(SampleOperation.INTERRUPTING, SampleFailure.INTERRUPT) { owned.client.interrupt() }
    }

    private fun runAction(operation: SampleOperation, failure: SampleFailure, block: suspend () -> Unit) {
        val ticket = ++generation
        action?.cancel()
        mutableState.value = state.value.copy(operation = operation, failure = null)
        action = scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (ticket == generation) mutableState.value = state.value.copy(failure = failure)
            } finally {
                if (ticket == generation) mutableState.value = state.value.copy(operation = SampleOperation.NONE)
            }
        }
    }

    private suspend fun release() {
        val owned = ownedSession ?: return
        owned.client.stopSession()
        owned.cancelObservations()
        ownedSession = null
        mutableState.value = state.value.copy(hasSession = false, session = SessionState.Idle, failure = null)
    }
}
