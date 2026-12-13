package ir.hfathi.sdk.audio

import ir.hfathi.sdk.core.models.VoiceError

/** Returns an initialized but unstarted stream, or releases a failed allocation once. */
class AudioTrackFactory(private val platform: AudioTrackPlatform = AndroidAudioTrackPlatform()) {
    fun create(config: PlaybackConfig): Result<AudioTrackAdapter> {
        val minimum = try {
            platform.minimumBufferSize(config)
        } catch (failure: Exception) {
            return Result.failure(VoiceError.AudioHardware("Could not query playback buffer size", failure))
        }
        if (minimum <= 0) {
            return Result.failure(VoiceError.AudioHardware("Unsupported playback format: minimum buffer size $minimum"))
        }
        if (config.bufferSize < minimum) {
            return Result.failure(IllegalArgumentException(
                "Playback buffer ${config.bufferSize} bytes is smaller than platform minimum $minimum"
            ))
        }
        val track = try {
            platform.create(config)
        } catch (failure: Exception) {
            return Result.failure(VoiceError.AudioHardware("Could not allocate AudioTrack", failure))
        }
        val cause = try {
            if (track.isInitialized) return Result.success(track)
            IllegalStateException("AudioTrack is not initialized")
        } catch (failure: Exception) {
            failure
        }
        val failure = VoiceError.AudioHardware("AudioTrack initialization failed", cause)
        try {
            track.release()
        } catch (cleanup: Exception) {
            failure.addSuppressed(cleanup)
        }
        return Result.failure(failure)
    }
}
