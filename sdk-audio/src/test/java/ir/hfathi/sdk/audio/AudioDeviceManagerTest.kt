package ir.hfathi.sdk.audio

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class AudioDeviceManagerTest {
    private val input = AudioDevice.Microphone(1, "Built-in microphone", 1, 16_000, 2_048)
    private val output = AudioDevice.Speaker(2, "Speaker", 0, 15, 8)

    @Test
    fun `device value objects preserve their fields`() {
        assertEquals(1, input.id)
        assertEquals("Built-in microphone", input.name)
        assertEquals(16_000, input.sampleRate)
        assertEquals(2, output.id)
        assertEquals(8, output.currentVolume)
    }

    @Test
    fun `unknown device selection returns failure`() {
        val manager = FakeAudioDeviceManager()
        assertTrue(manager.selectInputDevice(404).isFailure)
        assertTrue(manager.selectOutputDevice(404).isFailure)
    }

    @Test
    fun `discovery exposes supplied devices with no initial selection`() {
        val manager = FakeAudioDeviceManager(listOf(input), listOf(output))

        assertEquals(listOf(input), manager.getAvailableInputDevices())
        assertEquals(listOf(output), manager.getAvailableOutputDevices())
        assertNull(manager.getSelectedInputDevice())
        assertNull(manager.getSelectedOutputDevice())
    }

    @Test
    fun `selection notifies every listener and failures preserve selection`() {
        val manager = FakeAudioDeviceManager(listOf(input), listOf(output))
        val events = mutableListOf<AudioDevice?>()
        repeat(2) {
            manager.addDeviceListener(object : AudioDeviceListener {
                override fun onInputDeviceChanged(device: AudioDevice.Microphone?) {
                    events += device
                }

                override fun onOutputDeviceChanged(device: AudioDevice.Speaker?) {
                    events += device
                }
            })
        }

        assertTrue(manager.selectInputDevice(input.id).isSuccess)
        assertTrue(manager.selectOutputDevice(output.id).isSuccess)
        assertTrue(manager.selectInputDevice(404).exceptionOrNull() is IllegalArgumentException)
        assertTrue(manager.selectOutputDevice(404).exceptionOrNull() is IllegalArgumentException)

        assertEquals(input, manager.getSelectedInputDevice())
        assertEquals(output, manager.getSelectedOutputDevice())
        assertEquals(listOf(input, input, output, output), events)
    }

    @Test
    fun `empty device lists reject selection`() {
        val manager = FakeAudioDeviceManager(emptyList(), emptyList())

        assertTrue(manager.getAvailableInputDevices().isEmpty())
        assertTrue(manager.getAvailableOutputDevices().isEmpty())
        assertTrue(manager.selectInputDevice(1).isFailure)
        assertTrue(manager.selectOutputDevice(2).isFailure)
        assertNull(manager.getSelectedInputDevice())
        assertNull(manager.getSelectedOutputDevice())
    }
}
