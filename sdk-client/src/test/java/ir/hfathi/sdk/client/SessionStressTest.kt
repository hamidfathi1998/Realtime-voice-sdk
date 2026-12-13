package ir.hfathi.sdk.client

import ir.hfathi.sdk.audio.AudioFrameListener
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.toAudioFrame
import ir.hfathi.sdk.protocol.toProtocolFrame
import ir.hfathi.sdk.transport.TransportListener
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionStressTest {
    @Test fun `100 duplex cycles isolate owners and counters across restarts and interrupts`() = runTest {
        val f = SessionFixture(StandardTestDispatcher(testScheduler))
        val events = mutableListOf<ClientEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.client.events.toList(events) }
        var oldCapture: AudioFrameListener? = null
        var oldSocket: TransportListener? = null
        repeat(100) { cycle ->
            val pcm = AudioFrame.fromSamples(shortArrayOf(cycle.toShort()), cycle.toLong(), 16_000, 1)
            val stale = AudioFrame.fromSamples(shortArrayOf(-1), 0, 16_000, 1)
            f.client.startSession()
            assertEquals(SessionState.Listening, f.client.state.value)
            val capture = checkNotNull(f.recorder.listener)
            val socket = checkNotNull(f.transport.listener)
            oldCapture?.onAudioFrame(stale)
            oldSocket?.onFrameReceived(stale.toProtocolFrame(1u))
            oldSocket?.onDisconnected("previous run")
            capture.onAudioFrame(pcm)
            socket.onFrameReceived(pcm.toProtocolFrame(1u))
            runCurrent()
            assertEquals(SessionState.Speaking, f.client.state.value)
            assertEquals(pcm, f.player.written.single())
            assertEquals(pcm, f.transport.sent.single().toAudioFrame(16_000, 1))
            assertEquals(1u, f.transport.sent.single().sequenceNumber)

            val interrupted = cycle % 5 == 0
            val expected = mutableListOf<ClientEvent>(ClientEvent.ServerAudioChunk(pcm))
            if (interrupted) {
                f.client.interrupt()
                expected += ClientEvent.Interrupted
                assertEquals(FrameType.CONTROL, f.transport.sent.last().frameType)
                assertEquals(2u, f.transport.sent.last().sequenceNumber)
                assertEquals(SessionState.Listening, f.client.state.value)
            }
            f.client.stopSession()
            f.client.stopSession()
            capture.onAudioFrame(stale)
            socket.onFrameReceived(stale.toProtocolFrame(2u))
            runCurrent()
            expected += ClientEvent.Disconnected
            assertEquals("cycle $cycle", expected, events)
            assertEquals(SessionState.Idle, f.client.state.value)
            assertFalse(f.transport.isConnected())
            assertNull(f.recorder.listener)
            assertNull(f.transport.listener)
            val counts = f.calls.trace.groupingBy { it }.eachCount()
            for (operation in listOf("record.start", "record.stop", "record.addListener", "record.removeListener",
                "addListener", "connect", "disconnect", "removeListener", "play.write")) {
                assertEquals("$operation in cycle $cycle", 1, counts[operation])
            }
            for (operation in listOf("play.start", "play.stop", "send")) {
                assertEquals("$operation in cycle $cycle", if (interrupted) 2 else 1, counts[operation])
            }
            oldCapture = capture
            oldSocket = socket
            events.clear()
            f.player.written.clear()
            f.transport.sent.clear()
            f.transport.listeners.clear()
            f.transport.configs.clear()
            f.calls.trace.clear()
        }
    }
}
