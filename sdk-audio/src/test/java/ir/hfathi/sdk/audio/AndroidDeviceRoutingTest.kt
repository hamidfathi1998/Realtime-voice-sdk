package ir.hfathi.sdk.audio

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.os.Handler
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE,
    shadows = [DiscoveryAudioManagerShadow::class, DiscoveryAudioDeviceShadow::class])
class AndroidDeviceRoutingTest {
    private class Target : AudioRouting {
        val preferences = mutableListOf<AudioDeviceInfo?>()
        var accepts = true
        override fun setPreferredDevice(deviceInfo: AudioDeviceInfo?): Boolean { preferences += deviceInfo; return accepts }
        override fun getPreferredDevice(): AudioDeviceInfo? = preferences.lastOrNull()
        override fun getRoutedDevice(): AudioDeviceInfo? = null // Accepted preference does not prove an actual route.
        override fun addOnRoutingChangedListener(listener: AudioRouting.OnRoutingChangedListener, handler: Handler?) = Unit
        override fun removeOnRoutingChangedListener(listener: AudioRouting.OnRoutingChangedListener) = Unit
    }
    @Before fun reset() {
        DiscoveryAudioManagerShadow.resetRouting()
        DiscoveryAudioManagerShadow.failure = null
        DiscoveryAudioManagerShadow.streams.clear()
        DiscoveryAudioManagerShadow.devices = emptyArray()
    }

    @Test fun `real Android boundary selects direction-specific descriptors and unplugs to system default`() {
        val input = AndroidDeviceDiscoveryTest().device(7, "USB mic", true, false)
        val other = AndroidDeviceDiscoveryTest().device(8, "Other mic", true, false)
        val output = AndroidDeviceDiscoveryTest().device(9, "USB speaker", false, true)
        DiscoveryAudioManagerShadow.devices = arrayOf(other, input, output)
        val inputTarget = Target()
        val outputTarget = Target()
        val context = RuntimeEnvironment.getApplication()
        val manager = AndroidAudioDeviceManager(context, inputTarget, outputTarget)
        manager.selectInputDevice(7).getOrThrow()
        manager.selectOutputDevice(9).getOrThrow()
        assertSame(input, inputTarget.preferences.single())
        assertSame(output, outputTarget.preferences.single())
        assertEquals(1, DiscoveryAudioManagerShadow.registrations)
        val callback = DiscoveryAudioManagerShadow.lastCallback!!
        DiscoveryAudioManagerShadow.devices = arrayOf(output)
        callback.onAudioDevicesRemoved(arrayOf(input, other))
        assertNull(manager.getSelectedInputDevice())
        assertEquals(9, manager.getSelectedOutputDevice()!!.id)
        assertNull(inputTarget.preferences.last())
        callback.onAudioDevicesAdded(emptyArray())
        manager.close()
        assertNull(outputTarget.preferences.last())
        assertEquals(1, DiscoveryAudioManagerShadow.unregistrations)
        callback.onAudioDevicesAdded(arrayOf(input))
        callback.onAudioDevicesRemoved(arrayOf(output))
        manager.close()
        assertEquals(1, DiscoveryAudioManagerShadow.unregistrations)
    }

    @Test fun `missing live streams unknown IDs wrong directions and native refusal fail truthfully`() {
        val context = RuntimeEnvironment.getApplication()
        val input = AndroidDeviceDiscoveryTest().device(7, "mic", true, false)
        val output = AndroidDeviceDiscoveryTest().device(9, "speaker", false, true)
        DiscoveryAudioManagerShadow.devices = arrayOf(input, output)
        val absent = AndroidAudioDeviceProvider(context)
        assertFalse(absent.preferInput(7)); assertFalse(absent.preferOutput(9))
        val target = Target()
        val provider = AndroidAudioDeviceProvider(context, target, target)
        assertFalse(provider.preferInput(404))
        assertFalse(provider.preferOutput(404))
        assertFalse(provider.preferInput(9))
        assertFalse(provider.preferOutput(7))
        assertTrue(target.preferences.isEmpty())
        target.accepts = false
        assertFalse(provider.preferInput(7))
        assertFalse(provider.preferOutput(9))
        target.accepts = true
        assertTrue(provider.preferInput(null)); assertTrue(provider.preferOutput(null))
        assertNull(target.preferences.last())
    }

    @Test fun `subscription suppresses stale callbacks and retries failed unregister idempotently`() {
        val provider = AndroidAudioDeviceProvider(RuntimeEnvironment.getApplication())
        var changes = 0
        val subscription = provider.observe { changes++ }
        val callback = DiscoveryAudioManagerShadow.lastCallback!!
        callback.onAudioDevicesAdded(emptyArray()); callback.onAudioDevicesRemoved(emptyArray())
        assertEquals(2, changes)
        val failure = IllegalStateException("unregister")
        DiscoveryAudioManagerShadow.unregistrationFailure = failure
        assertSame(failure, assertThrows(IllegalStateException::class.java) { subscription.close() })
        callback.onAudioDevicesAdded(emptyArray()); callback.onAudioDevicesRemoved(emptyArray())
        assertEquals(2, changes)
        DiscoveryAudioManagerShadow.unregistrationFailure = null
        subscription.close(); subscription.close()
        assertEquals(2, DiscoveryAudioManagerShadow.unregistrations)
    }

    @Test fun `partially failed registration cleans up and preserves suppressed cleanup errors`() {
        val provider = AndroidAudioDeviceProvider(RuntimeEnvironment.getApplication())
        for (cleanupFails in listOf(false, true)) {
            val failure = SecurityException("register")
            val cleanup = IllegalStateException("cleanup")
            DiscoveryAudioManagerShadow.registrationFailure = failure
            DiscoveryAudioManagerShadow.unregistrationFailure = if (cleanupFails) cleanup else null
            val reported = assertThrows(SecurityException::class.java) { provider.observe { fail("inactive") } }
            assertSame(failure, reported)
            assertEquals(if (cleanupFails) listOf(cleanup) else emptyList<Throwable>(), reported.suppressed.toList())
            val callback = DiscoveryAudioManagerShadow.lastCallback!!
            callback.onAudioDevicesAdded(emptyArray()); callback.onAudioDevicesRemoved(emptyArray())
        }
        assertEquals(2, DiscoveryAudioManagerShadow.unregistrations)
    }
}
