package ir.hfathi.sdk.audio

import android.media.AudioManager
import android.media.AudioTrack

/** Direct Android calls only. No AudioPlayer state machine, queue or performance claim. */
internal class AndroidAudioTrackPlatform : AudioTrackPlatform {
    override fun minimumBufferSize(config: PlaybackConfig): Int = AudioTrack.getMinBufferSize(
        config.sampleRate, config.channelConfig, config.audioFormat
    )

    // The stable stream constructor is available across minSdk 26+, with explicit MUSIC/STREAM policy.
    @Suppress("DEPRECATION")
    override fun create(config: PlaybackConfig): AudioTrackAdapter = AndroidAudioTrackAdapter(
        AudioTrack(AudioManager.STREAM_MUSIC, config.sampleRate, config.channelConfig,
            config.audioFormat, config.bufferSize, AudioTrack.MODE_STREAM)
    )
}

internal class AndroidAudioTrackAdapter(private val track: AudioTrack) : AudioTrackAdapter,
    PlaybackTelemetryProvider, PlaybackVolumeControl {
    override val isInitialized: Boolean get() = track.state == AudioTrack.STATE_INITIALIZED
    override val audioSessionId: Int get() = track.audioSessionId
    override fun play() = track.play()
    override fun pause() = track.pause()
    override fun stop() = track.stop()
    override fun flush() = track.flush()
    override fun write(samples: ShortArray, offset: Int, size: Int): Int =
        track.write(samples, offset, size, AudioTrack.WRITE_NON_BLOCKING)
    override fun release() = track.release()
    override fun playbackTelemetry(): PlaybackTelemetry = PlaybackTelemetry(
        track.playbackHeadPosition.toLong() and 0xffff_ffffL, track.underrunCount
    )
    override fun setPlaybackVolume(volume: Float) {
        check(track.setVolume(volume) == AudioTrack.SUCCESS) { "Native playback volume change failed" }
    }
}
