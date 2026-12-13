package ir.hfathi.sdk.audio

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import java.util.concurrent.atomic.AtomicBoolean

/** Does not own any AudioRecord/AudioTrack. Main-looper Android device subscription only. */
internal class AndroidAudioDeviceObservation(
    private val manager: AudioManager,
    onChanged: () -> Unit
) : AutoCloseable {
    private val active = AtomicBoolean(true)
    private var registered = true
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (active.get()) onChanged()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (active.get()) onChanged()
        }
    }

    init {
        try {
            manager.registerAudioDeviceCallback(callback, null)
        } catch (failure: Exception) {
            active.set(false)
            try {
                manager.unregisterAudioDeviceCallback(callback)
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    override fun close() = synchronized(this) {
        active.set(false)
        if (registered) {
            // Retain registration on failure so close can be retried, but suppress callbacks now.
            manager.unregisterAudioDeviceCallback(callback)
            registered = false
        }
    }
}
