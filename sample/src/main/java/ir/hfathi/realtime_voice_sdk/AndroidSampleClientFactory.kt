package ir.hfathi.realtime_voice_sdk

import ir.hfathi.realtime_voice_sdk.session.SampleClientFactory
import ir.hfathi.sdk.audio.AndroidAudioPlayer
import ir.hfathi.sdk.audio.AndroidAudioRecorder
import ir.hfathi.sdk.audio.PlaybackConfig
import ir.hfathi.sdk.audio.RecordingConfig
import ir.hfathi.sdk.client.DefaultRealtimeVoiceClient
import ir.hfathi.sdk.client.SessionAudioFormat
import ir.hfathi.sdk.core.RealtimeVoiceClient
import ir.hfathi.sdk.transport.OkHttpTransportManager
import ir.hfathi.sdk.transport.WebSocketConfig

/** Native handles and sockets are opened by startSession only, after host consent/config checks. */
class AndroidSampleClientFactory : SampleClientFactory {
    override fun create(endpoint: String): RealtimeVoiceClient = DefaultRealtimeVoiceClient(
        transport = OkHttpTransportManager(),
        recorder = AndroidAudioRecorder(RecordingConfig(sampleRate = 16_000, bufferSize = 4096)),
        player = AndroidAudioPlayer(PlaybackConfig(sampleRate = 16_000, bufferSize = 4096)),
        config = WebSocketConfig(endpoint),
        format = SessionAudioFormat(sampleRate = 16_000, channels = 1)
    )
}
