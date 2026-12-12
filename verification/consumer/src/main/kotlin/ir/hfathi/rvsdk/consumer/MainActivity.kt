package ir.hfathi.rvsdk.consumer

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import ir.hfathi.sdk.audio.AndroidAudioPlayer
import ir.hfathi.sdk.audio.AndroidAudioRecorder
import ir.hfathi.sdk.audio.PlaybackConfig
import ir.hfathi.sdk.audio.RecordingConfig
import ir.hfathi.sdk.client.BinarySessionCodec
import ir.hfathi.sdk.client.DefaultRealtimeVoiceClient
import ir.hfathi.sdk.client.SessionAudioFormat
import ir.hfathi.sdk.core.RealtimeVoiceClient
import ir.hfathi.sdk.core.VoiceSdkCore
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.protocol.toProtocolFrame
import ir.hfathi.sdk.transport.OkHttpTransportManager
import ir.hfathi.sdk.transport.WebSocketConfig

/** Links the published public API without requesting consent, opening audio or connecting. */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val transport = OkHttpTransportManager()
        val format = SessionAudioFormat(16_000, 1)
        val client: RealtimeVoiceClient = DefaultRealtimeVoiceClient(
            transport,
            AndroidAudioRecorder(RecordingConfig(sampleRate = 16_000, bufferSize = 4096)),
            AndroidAudioPlayer(PlaybackConfig(sampleRate = 16_000, bufferSize = 4096)),
            WebSocketConfig("wss://localhost:8443/voice"), format = format
        )
        val pcm = AudioFrame.fromSamples(shortArrayOf(1, -1), 0L, 16_000, 1)
        val decoded = BinarySessionCodec(format).decode(pcm.toProtocolFrame(1u))
        val text = "SDK ${VoiceSdkCore.VERSION}: ${client.state.value}\n$decoded\nArtifact linking smoke; no audio/network session started."
        transport.close()
        setContentView(TextView(this).apply { this.text = text })
    }
}
