package ir.hfathi.sdk.audio

import android.media.AudioManager
import android.media.MediaRecorder
import org.junit.Assert.*
import org.junit.Test

class DeviceDiscoveryTest {
    internal class Provider : AudioDeviceProvider {
        var snapshot = emptyList<PlatformAudioDevice>()
        var failure: Exception? = null
        var volumeFailure: Exception? = null
        var volumeQueries = 0
        override fun devices(): List<PlatformAudioDevice> { failure?.let { throw it }; return snapshot }
        override fun musicVolume(): MusicStreamVolume {
            volumeQueries++
            volumeFailure?.let { throw it }
            return MusicStreamVolume(15, 7)
        }
    }

    @Test fun `empty snapshot does not manufacture devices or request volume`() {
        val provider = Provider()
        val manager = AndroidAudioDeviceManager(provider)
        assertTrue(manager.getAvailableInputDevices().isEmpty())
        assertTrue(manager.getAvailableOutputDevices().isEmpty())
        assertEquals(0, provider.volumeQueries)
        assertNull(manager.lastDiscoveryError)
        assertNull(manager.getSelectedInputDevice())
        assertNull(manager.getSelectedOutputDevice())
        assertTrue(manager.selectInputDevice(1).exceptionOrNull() is UnsupportedOperationException)
        assertTrue(manager.selectOutputDevice(1).isFailure)
        assertThrows(UnsupportedOperationException::class.java) {
            manager.addDeviceListener(object : AudioDeviceListener {
                override fun onInputDeviceChanged(device: AudioDevice.Microphone?) = Unit
                override fun onOutputDeviceChanged(device: AudioDevice.Speaker?) = Unit
            })
        }
    }

    @Test fun `input output duplex filtering duplicate IDs and advertised metadata are truthful`() {
        val provider = Provider().apply { snapshot = listOf(
            PlatformAudioDevice(1, "USB input", true, false, listOf(0, -1, 48_000, 16_000)),
            PlatformAudioDevice(2, "Headphones", false, true),
            PlatformAudioDevice(3, "Duplex", true, true),
            PlatformAudioDevice(4, "Not an audio endpoint", false, false),
            PlatformAudioDevice(1, "Duplicate input", true, false),
            PlatformAudioDevice(2, "Duplicate output", false, true)
        ) }
        val manager = AndroidAudioDeviceManager(provider)
        val inputs = manager.getAvailableInputDevices()
        assertEquals(listOf(1, 3), inputs.map { it.id })
        assertEquals(listOf("USB input", "Duplex"), inputs.map { it.name })
        assertEquals(48_000, inputs[0].sampleRate)
        assertEquals(0, inputs[1].sampleRate)
        inputs.forEach { assertEquals(MediaRecorder.AudioSource.DEFAULT, it.source); assertEquals(0, it.bufferSize) }
        val outputs = manager.getAvailableOutputDevices()
        assertEquals(listOf(2, 3), outputs.map { it.id })
        outputs.forEach {
            assertEquals(AudioManager.STREAM_MUSIC, it.streamType)
            assertEquals(15, it.maxVolume); assertEquals(7, it.currentVolume)
        }
        assertEquals(1, provider.volumeQueries)
        provider.snapshot = emptyList()
        assertTrue(manager.getAvailableInputDevices().isEmpty()) // No stale cached devices.
        assertTrue(manager.getAvailableOutputDevices().isEmpty())
    }

    @Test fun `API and permission failures retain cause expose empty snapshot and recover`() {
        val provider = Provider()
        val manager = AndroidAudioDeviceManager(provider)
        val denied = SecurityException("unavailable")
        provider.failure = denied
        assertTrue(manager.getAvailableInputDevices().isEmpty())
        assertSame(denied, manager.lastDiscoveryError!!.cause)
        assertTrue(manager.getAvailableOutputDevices().isEmpty())
        provider.failure = null
        provider.snapshot = listOf(PlatformAudioDevice(1, "speaker", false, true))
        val volume = IllegalStateException("volume API")
        provider.volumeFailure = volume
        assertTrue(manager.getAvailableOutputDevices().isEmpty())
        assertSame(volume, manager.lastDiscoveryError!!.cause)
        provider.volumeFailure = null
        assertEquals(1, manager.getAvailableOutputDevices().size)
        assertNull(manager.lastDiscoveryError)
    }
}
