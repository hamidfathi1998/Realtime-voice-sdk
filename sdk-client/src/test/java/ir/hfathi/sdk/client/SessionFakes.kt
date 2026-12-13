package ir.hfathi.sdk.client

import ir.hfathi.sdk.audio.AudioFrameListener
import ir.hfathi.sdk.audio.AudioPlayer
import ir.hfathi.sdk.audio.AudioRecorder
import ir.hfathi.sdk.audio.PlaybackMetrics
import ir.hfathi.sdk.audio.RecordingMetrics
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.transport.TransportListener
import ir.hfathi.sdk.transport.TransportManager
import ir.hfathi.sdk.transport.WebSocketConfig
import kotlinx.coroutines.CoroutineDispatcher

internal class Calls {
    val trace = mutableListOf<String>()
    val failures = mutableMapOf<String, Exception>()
    val throwing = mutableSetOf<String>()
    val onNextCall = mutableMapOf<String, () -> Unit>()
    fun invoke(name: String): Result<Unit> {
        trace += name
        onNextCall.remove(name)?.invoke()
        val failure = failures[name] ?: return Result.success(Unit)
        if (name in throwing) throw failure
        return Result.failure(failure)
    }
}

internal class FakeTransport(private val calls: Calls) : TransportManager {
    var listener: TransportListener? = null
    val listeners = mutableListOf<TransportListener>()
    var open: (TransportListener) -> Unit = { it.onConnected() }
    val sent = mutableListOf<ProtocolFrame>()
    val configs = mutableListOf<WebSocketConfig>()
    var connected = false
    override fun connect(config: WebSocketConfig): Result<Unit> {
        configs += config
        val result = calls.invoke("connect")
        if (result.isSuccess) {
            connected = true
            open(listener!!)
        }
        return result
    }
    override fun disconnect(): Result<Unit> {
        val result = calls.invoke("disconnect")
        if (result.isSuccess) {
            connected = false
            listener?.onDisconnected("Client disconnected")
        }
        return result
    }
    override fun addMessageListener(listener: TransportListener) {
        this.listener = listener
        listeners += listener
        calls.invoke("addListener").getOrThrow()
    }
    override fun removeMessageListener(listener: TransportListener) {
        calls.invoke("removeListener").getOrThrow()
        if (this.listener === listener) this.listener = null
    }
    override fun isConnected(): Boolean = connected
    override fun send(frame: ProtocolFrame): Result<Unit> {
        val result = calls.invoke("send")
        if (result.isSuccess) sent += frame
        return result
    }
}

internal class FakeRecorder(private val calls: Calls) : AudioRecorder {
    var listener: AudioFrameListener? = null
    var startAction: () -> Unit = {}
    var listenerAction: () -> Unit = {}
    override fun start(): Result<Unit> {
        startAction()
        return calls.invoke("record.start")
    }
    override fun stop() = calls.invoke("record.stop")
    override fun pause() = calls.invoke("record.pause")
    override fun resume() = calls.invoke("record.resume")
    override fun isRecording() = true
    override fun setAudioListener(listener: AudioFrameListener?) {
        calls.invoke(if (listener == null) "record.removeListener" else "record.addListener").getOrThrow()
        this.listener = listener
        if (listener != null) listenerAction()
    }
    override fun getMetrics() = RecordingMetrics(0, 0, 0f, 0f, 0)
}

internal class FakePlayer(private val calls: Calls) : AudioPlayer {
    val written = mutableListOf<AudioFrame>()
    var startAction: () -> Unit = {}
    override fun start(): Result<Unit> {
        startAction()
        return calls.invoke("play.start")
    }
    override fun stop() = calls.invoke("play.stop")
    override fun pause() = calls.invoke("play.pause")
    override fun resume() = calls.invoke("play.resume")
    override fun isPlaying() = true
    override fun write(frame: AudioFrame): Result<Unit> {
        val result = calls.invoke("play.write")
        if (result.isSuccess) written += frame
        return result
    }
    override fun getMetrics() = PlaybackMetrics(0, null, null, 0.0, 0)
    override fun setVolume(volume: Float) = Result.success(Unit)
    override fun getVolume() = 1f
    override fun setMuted(muted: Boolean) = Result.success(Unit)
    override fun isMuted() = false
}

internal class SessionFixture(dispatcher: CoroutineDispatcher, callbackCapacity: Int = 32) {
    val calls = Calls()
    val transport = FakeTransport(calls)
    val recorder = FakeRecorder(calls)
    val player = FakePlayer(calls)
    val config = WebSocketConfig("wss://example.invalid/voice", connectionTimeoutMs = 100)
    val client = DefaultRealtimeVoiceClient(transport, recorder, player, config, dispatcher,
        callbackCapacity = callbackCapacity)
}
