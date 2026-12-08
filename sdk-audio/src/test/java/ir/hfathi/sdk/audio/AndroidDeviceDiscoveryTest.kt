package ir.hfathi.sdk.audio

import android.content.Context
import android.content.ContextWrapper
import android.media.AudioDeviceInfo
import android.media.AudioDeviceCallback
import android.media.AudioManager
import android.os.Handler
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

/** Executes real SDK Android calls against test-only shadows, not real audio hardware. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE,
    shadows = [DiscoveryAudioManagerShadow::class, DiscoveryAudioDeviceShadow::class])
class AndroidDeviceDiscoveryTest {
    @Before fun reset() {
        DiscoveryAudioManagerShadow.devices = emptyArray()
        DiscoveryAudioManagerShadow.flags = -1
        DiscoveryAudioManagerShadow.streams.clear()
        DiscoveryAudioManagerShadow.failure = null
        DiscoveryAudioManagerShadow.resetRouting()
    }

    internal fun device(id: Int, name: String, input: Boolean, output: Boolean): AudioDeviceInfo =
        Shadow.newInstanceOf(AudioDeviceInfo::class.java).also {
            val shadow = Shadow.extract<DiscoveryAudioDeviceShadow>(it)
            shadow.id = id; shadow.name = name; shadow.input = input; shadow.output = output
        }

    @Test fun `context constructor enumerates actual API descriptors and music stream values`() {
        DiscoveryAudioManagerShadow.devices = arrayOf(device(7, "USB microphone", true, false),
            device(9, "USB speaker", false, true))
        val manager = AndroidAudioDeviceManager(RuntimeEnvironment.getApplication())
        val input = manager.getAvailableInputDevices().single()
        assertEquals(7, input.id); assertEquals("USB microphone", input.name)
        assertEquals(48_000, input.sampleRate)
        val output = manager.getAvailableOutputDevices().single()
        assertEquals(9, output.id); assertEquals(12, output.maxVolume); assertEquals(4, output.currentVolume)
        assertEquals(AudioManager.GET_DEVICES_ALL, DiscoveryAudioManagerShadow.flags)
        assertEquals(listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_MUSIC), DiscoveryAudioManagerShadow.streams)
        assertNull(manager.lastDiscoveryError)
    }

    @Test fun `missing service and framework exceptions never become fake built-in devices`() {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = null
        }
        val missingService = AndroidAudioDeviceManager(context)
        assertTrue(missingService.getAvailableInputDevices().isEmpty())
        assertTrue(missingService.lastDiscoveryError!!.cause is IllegalStateException)
        val absent = AndroidAudioDeviceManager(AndroidAudioDeviceProvider(null as AudioManager?))
        assertTrue(absent.getAvailableInputDevices().isEmpty())
        assertTrue(absent.lastDiscoveryError!!.cause is IllegalStateException)
        val manager = AndroidAudioDeviceManager(RuntimeEnvironment.getApplication())
        val native = SecurityException("Android API denied")
        DiscoveryAudioManagerShadow.failure = native
        assertTrue(manager.getAvailableOutputDevices().isEmpty())
        assertSame(native, manager.lastDiscoveryError!!.cause)
    }
}

@Implements(AudioManager::class)
class DiscoveryAudioManagerShadow {
    @Implementation fun getDevices(flags: Int): Array<AudioDeviceInfo> {
        Companion.flags = flags
        failure?.let { throw it }
        return when (flags) {
            AudioManager.GET_DEVICES_INPUTS -> devices.filter { it.isSource }.toTypedArray()
            AudioManager.GET_DEVICES_OUTPUTS -> devices.filter { it.isSink }.toTypedArray()
            else -> devices
        }
    }
    @Implementation fun getStreamMaxVolume(stream: Int): Int { streams += stream; return 12 }
    @Implementation fun getStreamVolume(stream: Int): Int { streams += stream; return 4 }
    @Implementation fun registerAudioDeviceCallback(callback: AudioDeviceCallback, handler: Handler?) {
        registrations++
        lastCallback = callback
        registrationFailure?.let { throw it }
    }
    @Implementation fun unregisterAudioDeviceCallback(callback: AudioDeviceCallback) {
        unregistrations++
        unregistrationFailure?.let { throw it }
    }
    companion object {
        var devices = emptyArray<AudioDeviceInfo>()
        var flags = -1
        var failure: Exception? = null
        val streams = mutableListOf<Int>()
        var registrations = 0
        var unregistrations = 0
        var lastCallback: AudioDeviceCallback? = null
        var registrationFailure: Exception? = null
        var unregistrationFailure: Exception? = null
        fun resetRouting() {
            registrations = 0; unregistrations = 0; lastCallback = null
            registrationFailure = null; unregistrationFailure = null
        }
    }
}

@Implements(AudioDeviceInfo::class)
class DiscoveryAudioDeviceShadow {
    @JvmField var id = 0
    @JvmField var name = ""
    var input = false
    var output = false
    @Implementation fun getId() = id
    @Implementation fun getProductName(): CharSequence = name
    @Implementation fun isSource() = input
    @Implementation fun isSink() = output
    @Implementation fun getSampleRates() = intArrayOf(48_000, 16_000)
}
