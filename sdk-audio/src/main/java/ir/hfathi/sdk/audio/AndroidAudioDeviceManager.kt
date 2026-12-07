package ir.hfathi.sdk.audio

import android.content.Context
import android.media.AudioManager
import android.media.MediaRecorder
import ir.hfathi.sdk.core.models.VoiceError

/**
 * Queries actual devices on every call. IDs are transient connection-lifetime
 * identifiers, not stable hardware keys. Empty/error snapshots never invent a
 * built-in microphone or speaker. Routing/observation are a separate increment.
 */
class AndroidAudioDeviceManager(private val provider: AudioDeviceProvider) : AudioDeviceManager {
    constructor(context: Context) : this(AndroidAudioDeviceProvider(context))

    private val lock = Any()
    private var error: Throwable? = null
    val lastDiscoveryError: Throwable? get() = synchronized(lock) { error }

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

    // Explicitly unsupported until task 14; never report a fake selected route.
    override fun selectInputDevice(deviceId: Int): Result<Unit> = routingUnsupported()
    override fun selectOutputDevice(deviceId: Int): Result<Unit> = routingUnsupported()
    private fun routingUnsupported(): Result<Unit> = Result.failure(UnsupportedOperationException("Device routing is not implemented"))
    override fun getSelectedInputDevice(): AudioDevice.Microphone? = null
    override fun getSelectedOutputDevice(): AudioDevice.Speaker? = null
    override fun addDeviceListener(listener: AudioDeviceListener) {
        throw UnsupportedOperationException("Device change observation is not implemented")
    }
}
