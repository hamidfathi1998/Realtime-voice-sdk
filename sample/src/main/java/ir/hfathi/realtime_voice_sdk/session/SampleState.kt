package ir.hfathi.realtime_voice_sdk.session

import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import java.net.URI

enum class EndpointStatus { MISSING, INVALID, READY }
enum class SampleOperation { NONE, STARTING, STOPPING, INTERRUPTING }
enum class SampleFailure { PREPARE, START, STOP, INTERRUPT }
enum class SampleStatus { IDLE, CONNECTING, CONNECTED, LISTENING, SPEAKING, DISCONNECTING, FAILED }
enum class SampleAdvice { NONE, NETWORK, AUTHENTICATION, AUDIO, PROTOCOL, UNKNOWN }

/** This sample accepts TLS endpoints only, with no credentials/query/fragment or stored secrets. */
fun endpointStatus(text: String): EndpointStatus {
    val value = text.trim()
    if (value.isEmpty()) return EndpointStatus.MISSING
    val uri = try { URI(value) } catch (_: Exception) { return EndpointStatus.INVALID }
    return if (uri.scheme == "wss" && uri.host != null && uri.rawUserInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535))
        EndpointStatus.READY else EndpointStatus.INVALID
}

data class SampleState(
    val endpoint: String = "",
    val permissionGranted: Boolean = false,
    val session: SessionState = SessionState.Idle,
    val operation: SampleOperation = SampleOperation.NONE,
    val hasSession: Boolean = false,
    val failure: SampleFailure? = null,
    val events: SampleEvents = SampleEvents()
) {
    val advice: SampleAdvice get() {
        val current = session
        if (current !is SessionState.Failed) return SampleAdvice.NONE
        return when (current.error) {
            is VoiceError.Network -> SampleAdvice.NETWORK
            is VoiceError.Authentication -> SampleAdvice.AUTHENTICATION
            is VoiceError.AudioHardware -> SampleAdvice.AUDIO
            is VoiceError.Protocol -> SampleAdvice.PROTOCOL
            is VoiceError.Unknown -> SampleAdvice.UNKNOWN
        }
    }
    val configuration: EndpointStatus get() = endpointStatus(endpoint)
    val canEdit: Boolean get() = !hasSession && operation == SampleOperation.NONE
    val canRequestPermission: Boolean get() = canEdit && !permissionGranted
    val canStart: Boolean get() = canEdit && permissionGranted && configuration == EndpointStatus.READY
    val canStop: Boolean get() = hasSession && operation != SampleOperation.STOPPING
    val canInterrupt: Boolean get() = hasSession && operation == SampleOperation.NONE &&
        (session == SessionState.Listening || session == SessionState.Speaking)
    val status: SampleStatus get() = when (session) {
        SessionState.Idle -> SampleStatus.IDLE
        SessionState.Connecting -> SampleStatus.CONNECTING
        SessionState.Connected -> SampleStatus.CONNECTED
        SessionState.Listening -> SampleStatus.LISTENING
        SessionState.Speaking -> SampleStatus.SPEAKING
        SessionState.Disconnecting -> SampleStatus.DISCONNECTING
        is SessionState.Failed -> SampleStatus.FAILED
    }

    override fun toString(): String = "SampleState(status=$status, permissionGranted=$permissionGranted, operation=$operation)"
}
