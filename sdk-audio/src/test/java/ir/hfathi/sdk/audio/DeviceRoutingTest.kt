package ir.hfathi.sdk.audio

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DeviceRoutingTest {
    private class Routes : AudioRouteProvider {
        var snapshot = listOf(PlatformAudioDevice(1, "mic", true, false, listOf(16_000)),
            PlatformAudioDevice(2, "speaker", false, true), PlatformAudioDevice(3, "duplex", true, true))
        var queryFailure: Exception? = null
        var volumeFailure: Exception? = null
        var inputFailure: Exception? = null
        var outputFailure: Exception? = null
        var observeFailure: Exception? = null
        var closeFailure: Exception? = null
        var acceptInput = true
        var acceptOutput = true
        var observeCount = 0
        var closeCount = 0
        var changed: (() -> Unit)? = null
        val preferences = mutableListOf<Pair<String, Int?>>()
        override fun devices(): List<PlatformAudioDevice> { queryFailure?.let { throw it }; return snapshot }
        override fun musicVolume(): MusicStreamVolume {
            volumeFailure?.let { throw it }; return MusicStreamVolume(15, 7)
        }
        override fun preferInput(deviceId: Int?): Boolean {
            preferences += "input" to deviceId
            inputFailure?.let { throw it }; return acceptInput
        }
        override fun preferOutput(deviceId: Int?): Boolean {
            preferences += "output" to deviceId
            outputFailure?.let { throw it }; return acceptOutput
        }
        override fun observe(onChanged: () -> Unit): AutoCloseable {
            observeCount++
            observeFailure?.let { throw it }
            changed = onChanged
            onChanged() // Registration may reentrantly report the initial snapshot.
            return AutoCloseable { closeCount++; closeFailure?.let { throw it } }
        }
        fun change() = changed!!.invoke()
    }
    private class Listener(
        val input: (AudioDevice.Microphone?) -> Unit = {},
        val output: (AudioDevice.Speaker?) -> Unit = {}
    ) : AudioDeviceListener {
        override fun onInputDeviceChanged(device: AudioDevice.Microphone?) = input(device)
        override fun onOutputDeviceChanged(device: AudioDevice.Speaker?) = output(device)
    }

    @Test fun `valid preferences duplicate listeners repeated selection unknown IDs and close`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        val events = mutableListOf<String>()
        val listener = Listener({ events += "in:${it?.id}" }, { events += "out:${it?.id}" })
        manager.addDeviceListener(listener)
        manager.addDeviceListener(listener)
        manager.selectInputDevice(3).getOrThrow()
        manager.selectOutputDevice(3).getOrThrow()
        assertEquals(3, manager.getSelectedInputDevice()!!.id)
        assertEquals(3, manager.getSelectedOutputDevice()!!.id)
        manager.selectInputDevice(3).getOrThrow()
        manager.selectOutputDevice(3).getOrThrow()
        assertEquals(listOf("in:3", "out:3"), events)
        assertEquals(listOf("input" to 3, "output" to 3), routes.preferences)
        assertEquals(1, routes.observeCount)
        assertTrue(manager.selectInputDevice(2).exceptionOrNull() is IllegalArgumentException)
        assertTrue(manager.selectOutputDevice(1).exceptionOrNull() is IllegalArgumentException)
        assertTrue(manager.selectInputDevice(404).isFailure)
        assertTrue(manager.selectOutputDevice(404).isFailure)
        assertEquals(3, manager.getSelectedInputDevice()!!.id)
        assertNull(manager.lastRouteError)
        manager.removeDeviceListener(listener)
        manager.removeDeviceListener(listener)
        manager.selectInputDevice(1).getOrThrow()
        assertEquals(2, events.size)
        manager.close()
        assertEquals(listOf("input" to null, "output" to null), routes.preferences.takeLast(2))
        assertNull(manager.getSelectedInputDevice()); assertNull(manager.getSelectedOutputDevice())
        assertTrue(manager.selectInputDevice(1).exceptionOrNull() is IllegalStateException)
        assertTrue(manager.selectOutputDevice(2).isFailure)
        assertThrows(IllegalStateException::class.java) { manager.addDeviceListener(listener) }
        manager.removeDeviceListener(listener)
        routes.change() // Even a stale/misbehaving provider cannot notify after close.
        manager.close()
        assertEquals(1, routes.closeCount)
        AndroidAudioDeviceManager(DeviceDiscoveryTest.Provider()).close() // No observation/resources.
    }

    @Test fun `rejected throwing and unavailable selections preserve earlier accepted preferences`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        manager.selectInputDevice(1).getOrThrow()
        manager.selectOutputDevice(2).getOrThrow()
        routes.acceptInput = false
        assertTrue(manager.selectInputDevice(3).isFailure)
        assertTrue(manager.lastRouteError!!.cause is IllegalStateException)
        routes.acceptOutput = false
        assertTrue(manager.selectOutputDevice(3).isFailure)
        val denied = SecurityException("preference denied")
        routes.inputFailure = denied
        assertSame(denied, manager.selectInputDevice(3).exceptionOrNull()!!.cause)
        routes.outputFailure = denied
        assertSame(denied, manager.selectOutputDevice(3).exceptionOrNull()!!.cause)
        routes.queryFailure = denied
        assertTrue(manager.selectInputDevice(3).isFailure)
        assertTrue(manager.selectOutputDevice(3).isFailure)
        routes.queryFailure = null
        routes.volumeFailure = denied
        assertTrue(manager.selectOutputDevice(3).isFailure)
        assertEquals(1, manager.getSelectedInputDevice()!!.id)
        assertEquals(2, manager.getSelectedOutputDevice()!!.id)
        routes.inputFailure = null; routes.outputFailure = null; routes.volumeFailure = null
        routes.acceptInput = true; routes.acceptOutput = true
        manager.close()
    }

    @Test fun `observer registration failure can be retried without storing a listener or selection`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        val failure = SecurityException("register")
        routes.observeFailure = failure
        assertSame(failure, manager.selectInputDevice(1).exceptionOrNull()!!.cause)
        assertNull(manager.getSelectedInputDevice())
        assertThrows(SecurityException::class.java) { manager.addDeviceListener(Listener()) }
        routes.observeFailure = null
        manager.selectOutputDevice(2).getOrThrow()
        assertNull(manager.lastRouteError)
        manager.close()
    }

    @Test fun `topology refresh keeps valid selections updates metadata and falls back on unplug`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        val inputs = mutableListOf<AudioDevice.Microphone?>()
        val outputs = mutableListOf<AudioDevice.Speaker?>()
        manager.addDeviceListener(Listener({ inputs += it }, { outputs += it }))
        manager.selectInputDevice(3).getOrThrow()
        manager.selectOutputDevice(3).getOrThrow()
        routes.change()
        assertEquals(1, inputs.size); assertEquals(1, outputs.size)
        routes.snapshot = routes.snapshot.map { if (it.id == 3) it.copy(name = "new product name") else it }
        routes.change()
        assertEquals("new product name", manager.getSelectedInputDevice()!!.name)
        assertEquals(2, inputs.size); assertEquals(2, outputs.size)
        assertEquals(2, routes.preferences.size) // Metadata changes do not silently reselect hardware.
        routes.snapshot = emptyList()
        routes.change()
        assertNull(inputs.last()); assertNull(outputs.last())
        assertNull(manager.getSelectedInputDevice()); assertNull(manager.getSelectedOutputDevice())
        assertEquals(listOf("input" to null, "output" to null), routes.preferences.takeLast(2))
        routes.change()
        assertEquals(3, inputs.size); assertEquals(3, outputs.size)
        manager.close()
    }

    @Test fun `failed snapshots retain preferences and rejected fallback is reported without invented route`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        manager.selectInputDevice(1).getOrThrow()
        manager.selectOutputDevice(2).getOrThrow()
        routes.queryFailure = IllegalStateException("discovery")
        routes.change()
        assertNotNull(manager.getSelectedInputDevice())
        routes.queryFailure = null
        routes.volumeFailure = IllegalStateException("volume query")
        routes.change()
        assertNotNull(manager.getSelectedOutputDevice())
        routes.volumeFailure = null
        routes.acceptInput = false; routes.acceptOutput = false
        routes.snapshot = emptyList()
        routes.change()
        assertNull(manager.getSelectedInputDevice()); assertNull(manager.getSelectedOutputDevice())
        assertTrue(manager.lastRouteError!!.message!!.contains("fallback"))
        assertEquals(1, manager.lastRouteError!!.suppressed.size)
        manager.close()
    }

    @Test fun `each direction can disconnect independently and listener exceptions are isolated`() {
        for (input in listOf(true, false)) {
            val routes = Routes()
            val manager = AndroidAudioDeviceManager(routes)
            val events = mutableListOf<AudioDevice?>()
            manager.addDeviceListener(Listener({ throw IllegalStateException("consumer") },
                { throw IllegalStateException("consumer") }))
            manager.addDeviceListener(Listener({ events += it }, { events += it }))
            if (input) manager.selectInputDevice(1).getOrThrow() else manager.selectOutputDevice(2).getOrThrow()
            routes.snapshot = emptyList()
            routes.change()
            assertEquals(2, events.size)
            assertNull(events.last())
            manager.close()
        }
    }

    @Test fun `reentrant removal skips a listener still in the current dispatch snapshot`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        val calls = mutableListOf<String>()
        val second = Listener({ calls += "second" })
        manager.addDeviceListener(Listener({ calls += "first"; manager.removeDeviceListener(second) }))
        manager.addDeviceListener(second)
        manager.selectInputDevice(1).getOrThrow()
        assertEquals(listOf("first"), calls)
        manager.close()
    }

    @Test fun `in-flight listener removal is a barrier and later topology callbacks cannot reach it`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        val entered = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val removing = CountDownLatch(1)
        val removed = CountDownLatch(1)
        val listener = Listener({ entered.countDown(); leave.await() })
        manager.addDeviceListener(listener)
        val selector = Thread { manager.selectInputDevice(1).getOrThrow() }.apply { start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val remover = Thread { removing.countDown(); manager.removeDeviceListener(listener); removed.countDown() }.apply { start() }
        try {
            assertTrue(removing.await(5, TimeUnit.SECONDS))
            assertFalse(removed.await(20, TimeUnit.MILLISECONDS))
        } finally { leave.countDown() }
        selector.join(5_000); remover.join(5_000)
        assertTrue(removed.await(5, TimeUnit.SECONDS))
        routes.snapshot = emptyList(); routes.change()
        manager.close()
    }

    @Test fun `close aggregates fallback and unregister failures and permits unregister retry`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        manager.selectInputDevice(1).getOrThrow()
        manager.selectOutputDevice(2).getOrThrow()
        routes.inputFailure = IllegalStateException("input fallback")
        routes.outputFailure = IllegalStateException("output fallback")
        val unregister = IllegalStateException("unregister")
        routes.closeFailure = unregister
        val failure = assertThrows(Exception::class.java) { manager.close() }
        assertEquals("input fallback", failure.cause!!.message)
        assertEquals(2, failure.suppressed.size)
        assertSame(unregister, failure.suppressed.last().cause)
        assertSame(failure, manager.lastRouteError)
        routes.change()
        routes.closeFailure = null
        manager.close()
        assertNull(manager.lastRouteError)
        assertEquals(2, routes.closeCount)
        manager.close()
        assertEquals(2, routes.closeCount)
    }

    @Test fun `unregister error alone is exposed and reentrant close suppresses remaining directions`() {
        val routes = Routes()
        val manager = AndroidAudioDeviceManager(routes)
        manager.addDeviceListener(Listener())
        routes.closeFailure = IllegalStateException("unregister only")
        assertThrows(Exception::class.java) { manager.close() }
        assertEquals("unregister only", manager.lastRouteError!!.cause!!.message)
        routes.closeFailure = null
        manager.close()

        val otherRoutes = Routes()
        val other = AndroidAudioDeviceManager(otherRoutes)
        other.selectInputDevice(1).getOrThrow(); other.selectOutputDevice(2).getOrThrow()
        other.addDeviceListener(Listener({ other.close() }, { fail("No callback after reentrant close") }))
        otherRoutes.snapshot = emptyList(); otherRoutes.change()
        other.close()
    }
}
