package ir.hfathi.sdk.audio

import ir.hfathi.sdk.core.models.VoiceError

/**
 * Validates platform support before allocation; never starts recording or requests
 * permissions. Success transfers ownership to the caller. Failed initialization
 * releases the allocated handle once, preserving both primary and cleanup errors.
 */
class AudioRecordFactory(
    private val platform: AudioRecordPlatform = AndroidAudioRecordPlatform()
) {
    fun create(config: RecordingConfig): Result<AudioRecordAdapter> {
        val minimum = try {
            platform.minimumBufferSize(config)
        } catch (error: Exception) {
            return Result.failure(VoiceError.AudioHardware("Could not query recording buffer size", error))
        }
        if (minimum <= 0) {
            return Result.failure(VoiceError.AudioHardware("Unsupported recording format: minimum buffer size $minimum"))
        }
        if (config.bufferSize < minimum) {
            return Result.failure(IllegalArgumentException(
                "Recording buffer ${config.bufferSize} bytes is smaller than platform minimum $minimum"
            ))
        }

        val record = try {
            platform.create(config)
        } catch (error: SecurityException) {
            return Result.failure(VoiceError.AudioHardware(
                "RECORD_AUDIO permission is required; the host app owns permission requests", error
            ))
        } catch (error: Exception) {
            return Result.failure(VoiceError.AudioHardware("Could not allocate AudioRecord", error))
        }

        val cause = try {
            if (record.isInitialized) return Result.success(record)
            IllegalStateException("AudioRecord is not initialized")
        } catch (error: Exception) {
            error
        }
        val failure = VoiceError.AudioHardware("AudioRecord initialization failed", cause)
        try {
            record.release()
        } catch (cleanup: Exception) {
            failure.addSuppressed(cleanup)
        }
        return Result.failure(failure)
    }
}
