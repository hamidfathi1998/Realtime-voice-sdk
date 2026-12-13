package ir.hfathi.sdk.audio

import android.content.Context
import android.media.AudioManager
import android.media.AudioRouting
import android.media.MediaRecorder
import ir.hfathi.sdk.core.models.VoiceError

/**
 * Queries actual devices on every call. IDs are transient connection-lifetime
 * identifiers, not stable hardware keys. Empty/error snapshots never invent a
 * built-in microphone or speaker. Selected devices are accepted preferences for
 * caller-owned live streams, NOT confirmation of Android's actual hardware route.
 * Close the manager to clear preferences and unregister its topology observation.
 */
class AndroidAudioDeviceManager(private val provider: AudioDeviceProvider) : AudioDeviceManager, AutoCloseable {
    constructor(context: Context, input: AudioRouting? = null, output: AudioRouting? = null) :
        this(AndroidAudioDeviceProvider(context, input, output))

    private val lock = Any()
    private var error: Throwable? = null
    private val routes = provider as? AudioRouteProvider
    private var routeError: Throwable? = null
    private var selectedInput: AudioDevice.Microphone? = null
    private var selectedOutput: AudioDevice.Speaker? = null
    private val listeners = linkedSetOf<AudioDeviceListener>()
    private var observation: AutoCloseable? = null
    private var closed = false
    val lastDiscoveryError: Throwable? get() = synchronized(lock) { error }
    val lastRouteError: Throwable? get() = synchronized(lock) { routeError }

    override fun getAvailableInputDevices(): List<AudioDevice.Microphone> = discover {
        provider.devices().filter { it.isInput }.distinctBy { it.id }.map {
            AudioDevice.Microphone(it.id, it.name, MediaRecorder.AudioSource.DEFAULT,
                it.sampleRates.firstOrNull { rate -> rate > 0 } ?: 0, 0)
        }
    }

    override fun getAvailableOutputDevices(): List<AudioDevice.Speaker> = discover {
        val devices = provider.devices().filter { it.isOutput }.distinctBy { it.id }
        if (devices.isEmpty()) emptyList()
        else {
            val volume = provider.musicVolume()
            devices.map { AudioDevice.Speaker(it.id, it.name, AudioManager.STREAM_MUSIC, volume.maximum, volume.current) }
        }
    }

    private fun <T> discover(query: () -> List<T>): List<T> = synchronized(lock) {
        try {
            query().also { error = null }
        } catch (failure: Exception) {
            error = VoiceError.AudioHardware("Audio device discovery unavailable", failure)
            emptyList()
        }
    }

    override fun selectInputDevice(deviceId: Int): Result<Unit> = select(deviceId, true)
    override fun selectOutputDevice(deviceId: Int): Result<Unit> = select(deviceId, false)
    private fun routingUnsupported(): Result<Unit> = Result.failure(UnsupportedOperationException("Provider has no routing capability"))

    private fun select(id: Int, input: Boolean): Result<Unit> = synchronized(lock) {
        routeError = null
        if (closed) return Result.failure(IllegalStateException("Device manager is closed"))
        val routing = routes ?: return routingUnsupported()
        val device = if (input) getAvailableInputDevices().firstOrNull { it.id == id }
            else getAvailableOutputDevices().firstOrNull { it.id == id }
        val discoveryFailure = error
        if (discoveryFailure != null) return Result.failure(discoveryFailure)
        if (device == null) return Result.failure(IllegalArgumentException("Unknown device ID for requested direction: $id"))
        val previous = if (input) selectedInput else selectedOutput
        if (device == previous) return Result.success(Unit)
        try {
            ensureObservation()
            check(if (input) routing.preferInput(id) else routing.preferOutput(id)) {
                "Platform rejected device preference (a compatible live stream is required)"
            }
            if (input) {
                selectedInput = device as AudioDevice.Microphone
                notifyListeners { it.onInputDeviceChanged(selectedInput) }
            } else {
                selectedOutput = device as AudioDevice.Speaker
                notifyListeners { it.onOutputDeviceChanged(selectedOutput) }
            }
            Result.success(Unit)
        } catch (failure: Exception) {
            routeError = VoiceError.AudioHardware("Device selection failed", failure)
            Result.failure(routeError!!)
        }
    }

    override fun getSelectedInputDevice(): AudioDevice.Microphone? = synchronized(lock) { selectedInput }
    override fun getSelectedOutputDevice(): AudioDevice.Speaker? = synchronized(lock) { selectedOutput }

    private fun ensureObservation() {
        if (observation == null) {
            val routing = routes ?: throw UnsupportedOperationException("Provider has no routing observation")
            observation = routing.observe { refresh() }
        }
    }

    override fun addDeviceListener(listener: AudioDeviceListener) {
        synchronized(lock) {
            check(!closed) { "Device manager is closed" }
            ensureObservation()
            listeners += listener
        }
    }

    override fun removeDeviceListener(listener: AudioDeviceListener) {
        synchronized(lock) { listeners -= listener }
    }

    // Notifications are serialized with selection/removal/close. Removed listeners
    // in a reentrant callback are also skipped in the rest of the current dispatch.
    private fun notifyListeners(action: (AudioDeviceListener) -> Unit) {
        for (listener in listeners.toList()) {
            if (listener in listeners) try {
                action(listener)
            } catch (_: Exception) { /* Isolate consumers; continue notifying other listeners. */ }
        }
    }

    private fun refresh() = synchronized(lock) {
        if (closed) return
        val inputs = getAvailableInputDevices()
        if (error != null) return // A failed snapshot does not establish that a device disconnected.
        val outputs = getAvailableOutputDevices()
        if (error != null) return
        val oldInput = selectedInput
        val oldOutput = selectedOutput
        val nextInput = oldInput?.let { old -> inputs.firstOrNull { it.id == old.id } }
        val nextOutput = oldOutput?.let { old -> outputs.firstOrNull { it.id == old.id } }
        if (oldInput != null && nextInput == null) fallback(true)
        if (oldOutput != null && nextOutput == null) fallback(false)
        selectedInput = nextInput
        selectedOutput = nextOutput
        if (oldInput != nextInput) notifyListeners { it.onInputDeviceChanged(selectedInput) }
        if (oldOutput != nextOutput) notifyListeners { it.onOutputDeviceChanged(selectedOutput) }
    }

    private fun fallback(input: Boolean) {
        try {
            check(if (input) routes!!.preferInput(null) else routes!!.preferOutput(null)) {
                "Platform rejected system-default fallback"
            }
        } catch (failure: Exception) {
            cleanupFailure("Device fallback failed; actual route is unknown", failure)
        }
    }

    private fun cleanupFailure(message: String, cause: Exception) {
        val failure = VoiceError.AudioHardware(message, cause)
        val previous = routeError
        if (previous == null) routeError = failure else previous.addSuppressed(failure)
    }

    override fun close() = synchronized(lock) {
        routeError = null
        if (!closed) {
            closed = true
            listeners.clear()
            if (selectedInput != null) fallback(true)
            if (selectedOutput != null) fallback(false)
            selectedInput = null
            selectedOutput = null
        }
        try {
            observation?.close()
            observation = null
        } catch (failure: Exception) {
            cleanupFailure("Could not unregister device observation; retry close", failure)
        }
        val failure = routeError
        if (failure != null) throw failure
    }
}
