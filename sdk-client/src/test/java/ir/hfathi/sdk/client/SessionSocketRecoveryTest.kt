package ir.hfathi.sdk.client

import app.cash.turbine.test
import ir.hfathi.sdk.audio.AudioFrameListener
import ir.hfathi.sdk.audio.AudioPlayer
import ir.hfathi.sdk.audio.AudioRecorder
import ir.hfathi.sdk.audio.PlaybackMetrics
import ir.hfathi.sdk.audio.RecordingMetrics
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.protocol.toProtocolFrame
import ir.hfathi.sdk.transport.OkHttpTransportManager
import ir.hfathi.sdk.transport.TransportListener
import ir.hfathi.sdk.transport.TransportManager
import ir.hfathi.sdk.transport.WebSocketConfig
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Public session composition over actual OkHttp framing and a local WebSocket, with fake audio. */
class SessionSocketRecoveryTest {
    private class Recorder : AudioRecorder {
        @Volatile var listener: AudioFrameListener? = null
        @Volatile private var recording = false
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        override fun start() = Result.success(Unit).also { starts.incrementAndGet(); recording = true }
        override fun stop() = Result.success(Unit).also { stops.incrementAndGet(); recording = false }
        override fun pause() = stop()
        override fun resume() = start()
        override fun isRecording() = recording
        override fun setAudioListener(listener: AudioFrameListener?) { this.listener = listener }
        override fun getMetrics() = RecordingMetrics(0, 0, 0f, 0f, 0)
    }

    private class Player : AudioPlayer {
        @Volatile private var playing = false
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        val frames = LinkedBlockingQueue<AudioFrame>()
        override fun start() = Result.success(Unit).also { starts.incrementAndGet(); playing = true }
        override fun stop() = Result.success(Unit).also { stops.incrementAndGet(); playing = false }
        override fun pause() = stop()
        override fun resume() = start()
        override fun isPlaying() = playing
        override fun write(frame: AudioFrame) = Result.success(Unit).also { check(playing); frames.add(frame) }
        override fun getMetrics() = PlaybackMetrics(0, null, null, 0.0, 0)
        override fun setVolume(volume: Float) = Result.success(Unit)
        override fun getVolume() = 1f
        override fun setMuted(muted: Boolean) = Result.success(Unit)
        override fun isMuted() = false
    }

    private class ObservedTransport(val manager: OkHttpTransportManager) : TransportManager by manager {
        val listeners = ConcurrentHashMap.newKeySet<TransportListener>()
        override fun addMessageListener(listener: TransportListener) {
            listeners.add(listener)
            manager.addMessageListener(listener)
        }
        override fun removeMessageListener(listener: TransportListener) {
            manager.removeMessageListener(listener)
            listeners.remove(listener)
        }
    }

    private class Fixture : AutoCloseable {
        val server = MockWebServer().also { it.start() }
        val sockets = LinkedBlockingQueue<WebSocket>()
        val received = LinkedBlockingQueue<ProtocolFrame>()
        val transport = ObservedTransport(OkHttpTransportManager())
        val recorder = Recorder()
        val player = Player()
        val client = DefaultRealtimeVoiceClient(transport, recorder, player,
            WebSocketConfig(server.url("/voice").toString().replace("http://", "ws://"), useSSL = false),
            format = SessionAudioFormat(16_000, 1))

        fun enqueueSocket() {
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { sockets.add(webSocket) }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    received.add(ProtocolFrame.fromBytes(bytes.toByteArray()).getOrThrow())
                }
            }))
        }

        fun assertReleased(sessions: Int) {
            assertNull(recorder.listener)
            assertFalse(recorder.isRecording())
            assertFalse(player.isPlaying())
            assertFalse(transport.isConnected())
            assertTrue(transport.listeners.isEmpty())
            assertEquals(sessions, recorder.stops.get())
            assertEquals(sessions, player.stops.get())
        }

        override fun close() {
            try { runBlocking { client.stopSession() } }
            finally { transport.manager.close(); server.shutdown() }
        }
    }

    @Test(timeout = 30_000) fun `malformed wire and invalid PCM terminate once and manual restart has fresh sequences`() = runBlocking {
        val invalid = listOf(byteArrayOf(1, 2),
            ProtocolFrame(FrameType.AUDIO_DATA, 1u, 0L, byteArrayOf(1)).toBytes(),
            pcm().toProtocolFrame(1u).toBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
        for (bytes in invalid) {
            Fixture().use { f ->
                f.client.events.test {
                    f.enqueueSocket()
                    f.client.startSession()
                    val oldCapture = f.recorder.listener!!
                    assertTrue(f.sockets.next().send(bytes.toByteString()))
                    assertEquals(ClientEvent.Disconnected, awaitItem())
                    assertTrue((f.client.state.value as SessionState.Failed).error is VoiceError.Protocol)
                    f.assertReleased(1)
                    assertTrue(f.player.frames.isEmpty())

                    f.enqueueSocket()
                    f.client.startSession()
                    val recovered = f.sockets.next()
                    oldCapture.onAudioFrame(pcm()) // A released capture callback cannot enter the new session.
                    f.client.sendAudio(pcm())
                    val outgoing = f.received.next()
                    assertEquals(1u, outgoing.sequenceNumber)
                    assertArrayEquals(pcm().data, outgoing.payload)
                    assertTrue(recovered.send(pcm().toProtocolFrame(1u).toBytes().toByteString()))
                    assertTrue(awaitItem() is ClientEvent.ServerAudioChunk)
                    assertArrayEquals(pcm().data, f.player.frames.next().data)
                    f.client.stopSession()
                    f.client.stopSession()
                    assertEquals(ClientEvent.Disconnected, awaitItem())
                    f.assertReleased(2)
                    assertEquals(2, f.server.requestCount)
                    assertTrue(f.received.isEmpty())
                    expectNoEvents()
                }
            }
        }
    }

    @Test(timeout = 20_000) fun `normal close during capture releases audio until explicit restart with fresh sequences`() = runBlocking {
        Fixture().use { f ->
            f.client.events.test {
                f.enqueueSocket()
                f.enqueueSocket() // A silent reconnect would succeed and hide the close from the client.
                f.client.startSession()
                val socket = f.sockets.next()
                val audio = pcm().toProtocolFrame(1u).toBytes().toByteString()
                assertTrue(socket.send(audio))
                assertTrue(socket.send(audio)) // Same sequence is deliberately duplicated.
                assertTrue(socket.send(ProtocolFrame(FrameType.CONTROL, 2u, 0L, byteArrayOf(1, 5)).toBytes().toByteString()))
                assertTrue(awaitItem() is ClientEvent.ServerAudioChunk)
                withTimeout(5000) { f.client.state.first { it == SessionState.Listening } }
                assertEquals(pcm(), f.player.frames.next())
                assertTrue(f.player.frames.isEmpty())
                f.recorder.listener!!.onAudioFrame(pcm())
                assertEquals(1u, f.received.next().sequenceNumber)
                assertTrue(socket.close(1000, "Synthetic.private-close-reason"))
                assertEquals(ClientEvent.Disconnected, awaitItem())
                val error = (f.client.state.value as SessionState.Failed).error
                assertTrue(error is VoiceError.Network)
                assertFalse(error.message.contains("Synthetic"))
                f.assertReleased(1)
                assertEquals(1, f.server.requestCount)
                f.client.stopSession()
                assertEquals(SessionState.Idle, f.client.state.value)

                f.client.startSession()
                val restarted = f.sockets.next()
                assertEquals(2, f.server.requestCount)
                f.recorder.listener!!.onAudioFrame(pcm())
                assertEquals(1u, f.received.next().sequenceNumber)
                assertTrue(restarted.send(audio))
                assertEquals(ClientEvent.ServerAudioChunk(pcm()), awaitItem())
                assertEquals(pcm(), f.player.frames.next())
                f.client.stopSession()
                assertEquals(ClientEvent.Disconnected, awaitItem())
                f.assertReleased(2)
                expectNoEvents()
            }
        }
    }

    @Test(timeout = 20_000) fun `stopping a real pending handshake cancels acquisition before audio starts`() = runBlocking {
        Fixture().use { f ->
            f.server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
            f.client.events.test {
                val start = async { runCatching { f.client.startSession() } }
                withTimeout(5000) { f.client.state.first { it == SessionState.Connecting } }
                assertNotNull(f.server.takeRequest(5, TimeUnit.SECONDS))
                f.client.stopSession()
                start.join()
                assertEquals(SessionState.Idle, f.client.state.value)
                assertEquals(0, f.recorder.starts.get())
                assertEquals(0, f.player.starts.get())
                f.assertReleased(0)
                expectNoEvents()
            }
        }
    }

    @Test(timeout = 20_000) fun `repeated real socket session start stop releases each audio owner and listener exactly once`() = runBlocking {
        Fixture().use { f ->
            f.client.events.test {
                repeat(4) { index ->
                    f.enqueueSocket()
                    f.client.startSession()
                    f.sockets.next()
                    assertEquals(SessionState.Listening, f.client.state.value)
                    assertEquals(index + 1, f.recorder.starts.get())
                    assertEquals(index + 1, f.player.starts.get())
                    f.client.stopSession()
                    assertEquals(ClientEvent.Disconnected, awaitItem())
                    f.assertReleased(index + 1)
                    assertEquals(index + 1, f.server.requestCount)
                }
                expectNoEvents()
            }
        }
    }

    private companion object {
        fun pcm() = AudioFrame.fromSamples(shortArrayOf(1, -2, 300, -400), 123L, 16_000, 1)
        fun <T : Any> LinkedBlockingQueue<T>.next(): T = checkNotNull(poll(5, TimeUnit.SECONDS)) { "Missing socket/audio event" }
    }
}
