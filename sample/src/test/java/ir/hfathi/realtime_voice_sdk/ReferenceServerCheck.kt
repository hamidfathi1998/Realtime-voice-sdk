package ir.hfathi.realtime_voice_sdk

import ir.hfathi.realtime_voice_sdk.session.SampleSessionController
import ir.hfathi.realtime_voice_sdk.session.SampleOperation
import ir.hfathi.sdk.audio.AudioFrameListener
import ir.hfathi.sdk.audio.AudioPlayer
import ir.hfathi.sdk.audio.AudioRecorder
import ir.hfathi.sdk.audio.PlaybackMetrics
import ir.hfathi.sdk.audio.RecordingMetrics
import ir.hfathi.sdk.client.DefaultRealtimeVoiceClient
import ir.hfathi.sdk.client.SessionAudioFormat
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.transport.OkHttpTransportManager
import ir.hfathi.sdk.transport.WebSocketConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File

/** Real SDK/OkHttp/Netty/TLS; deterministic in-memory audio, with no microphone or quality claim. */
object ReferenceServerCheck {
    @JvmStatic fun main(args: Array<String>) = runBlocking {
        require(args.size == 3) { "Expected endpoint, expected PCM file and truststore path" }
        System.setProperty("javax.net.ssl.trustStore", args[2])
        System.setProperty("javax.net.ssl.trustStorePassword", "changeit")
        val expected = File(args[1]).readBytes()
        val owner = CoroutineScope(coroutineContext + SupervisorJob())
        val player = MemoryPlayer()
        lateinit var client: DefaultRealtimeVoiceClient
        val controller = SampleSessionController({ endpoint ->
            DefaultRealtimeVoiceClient(OkHttpTransportManager(), MemoryRecorder(), player,
                WebSocketConfig(endpoint), format = SessionAudioFormat(16_000, 1)).also { client = it }
        }, owner)
        suspend fun ready() {
            withTimeout(10_000) { controller.state.first { it.session == SessionState.Listening && it.operation == SampleOperation.NONE } }
        }
        suspend fun stopped() {
            controller.stop()
            withTimeout(10_000) { controller.state.first { !it.hasSession && it.operation == SampleOperation.NONE } }
        }
        try {
            controller.editEndpoint(args[0]); controller.permissionChanged(true)
            controller.start(); ready()
            client.sendAudio(AudioFrame(ByteArray(640), 0, 16_000))
            withTimeout(10_000) { controller.state.first { it.events.audioChunks > 0 } }
            controller.interrupt()
            withTimeout(10_000) { controller.state.first { it.events.interruptions == 1L && it.operation == SampleOperation.NONE } }
            stopped()
            controller.start(); ready()
            client.sendAudio(AudioFrame(ByteArray(640), 0, 16_000))
            val result = withTimeout(10_000) {
                controller.state.first { it.events.audioBytes == expected.size.toLong() && it.session == SessionState.Listening }
            }
            check(result.events.transcripts.isEmpty()) { "Reference server must not invent ASR" }
            check(player.bytes().contentEquals(expected)) { "Received PCM differs from expected fixture" }
            check(result.events.audioChunks == (expected.size + 639L) / 640L)
            println("Verified TLS sample events: chunks=${result.events.audioChunks}, pcmBytes=${result.events.audioBytes}, transcripts=0; repeated Start/Stop and Interrupt passed; in-memory audio only")
            stopped()
        } finally {
            client.stopSession()
            owner.cancel()
        }
    }

    internal class MemoryRecorder : AudioRecorder {
        private var recording = false
        override fun start() = Result.success(Unit).also { recording = true }
        override fun stop() = Result.success(Unit).also { recording = false }
        override fun pause() = stop()
        override fun resume() = start()
        override fun isRecording() = recording
        override fun setAudioListener(listener: AudioFrameListener?) = Unit
        override fun getMetrics() = RecordingMetrics(0, 0, 0f, 0f, 0)
    }

    internal class MemoryPlayer(private val onWrite: () -> Unit = {}) : AudioPlayer {
        private val pcm = ByteArrayOutputStream()
        private var playing = false
        override fun start() = Result.success(Unit).also { synchronized(pcm) { pcm.reset() }; playing = true }
        override fun stop() = Result.success(Unit).also { playing = false }
        override fun pause() = stop()
        override fun resume() = start()
        override fun isPlaying() = playing
        override fun write(frame: AudioFrame) = runCatching {
            synchronized(pcm) {
                val data = frame.data
                check(pcm.size() + data.size <= 160_000) { "Exceeded one bounded reference segment" }
                pcm.write(data)
            }
            onWrite()
        }
        override fun getMetrics() = PlaybackMetrics(0, null, null, 0.0, 0)
        override fun setVolume(volume: Float) = Result.success(Unit)
        override fun getVolume() = 1f
        override fun setMuted(muted: Boolean) = Result.success(Unit)
        override fun isMuted() = false
        fun bytes(): ByteArray = synchronized(pcm) { pcm.toByteArray() }
        fun size(): Int = synchronized(pcm) { pcm.size() }
    }
}
