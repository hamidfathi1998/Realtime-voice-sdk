package ir.hfathi.sdk.audio

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Device-only discovery smoke test. No microphone is opened; no device count is assumed. */
class DeviceDiscoverySmokeTest {
    @Test fun enumeratedIdsAreUniqueWithinEachDirection() {
        val manager = AndroidAudioDeviceManager(InstrumentationRegistry.getInstrumentation().targetContext)
        val inputs = manager.getAvailableInputDevices()
        assertNull(manager.lastDiscoveryError)
        val outputs = manager.getAvailableOutputDevices()
        assertNull(manager.lastDiscoveryError)
        assertEquals(inputs.size, inputs.map { it.id }.distinct().size)
        assertEquals(outputs.size, outputs.map { it.id }.distinct().size)
    }

    @Test fun topologyObservationCanBeRegisteredRemovedAndClosedWithoutOpeningAudio() {
        AndroidAudioDeviceManager(InstrumentationRegistry.getInstrumentation().targetContext).use { manager ->
            val listener = object : AudioDeviceListener {
                override fun onInputDeviceChanged(device: AudioDevice.Microphone?) = Unit
                override fun onOutputDeviceChanged(device: AudioDevice.Speaker?) = Unit
            }
            manager.addDeviceListener(listener)
            manager.removeDeviceListener(listener)
        }
    }
}
