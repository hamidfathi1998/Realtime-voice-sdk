package ir.hfathi.sdk.audio

import android.media.AudioFormat
import android.media.MediaRecorder

/**
 * Explicit PCM16 capture settings. [bufferSize] is native buffer capacity in BYTES,
 * not samples or a delivery-chunk size. Construction/copy reject invalid shapes;
 * [AudioRecordFactory] also checks device support/minimum size before allocating.
 * Effects are hints only; no effects are enabled by the platform adapter.
 */
data class RecordingConfig(
    val audioSource: Int = MediaRecorder.AudioSource.MIC,
    val sampleRate: Int = 16000,
    val channelConfig: Int = AudioFormat.CHANNEL_IN_MONO,
    val audioFormat: Int = AudioFormat.ENCODING_PCM_16BIT,
    val bufferSize: Int = 2048,
    val enableNoiseSuppressionHint: Boolean = true,
    val enableAcousticEchoCancellationHint: Boolean = true
) {
    init {
        require(sampleRate in 4_000..192_000) { "Recording sample rate must be 4000..192000 Hz" }
        require(channelConfig == AudioFormat.CHANNEL_IN_MONO || channelConfig == AudioFormat.CHANNEL_IN_STEREO) {
            "Recording requires explicit mono or stereo input channels"
        }
        require(audioFormat == AudioFormat.ENCODING_PCM_16BIT) { "Recording requires signed PCM16" }
        require(bufferSize in 1..MAX_BUFFER_SIZE_BYTES) {
            "Recording buffer must be 1..$MAX_BUFFER_SIZE_BYTES bytes"
        }
        require(bufferSize % (AudioFrame.BYTES_PER_SAMPLE * channelCount) == 0) {
            "Recording buffer must contain complete PCM channel frames"
        }
    }

    val channelCount: Int get() = if (channelConfig == AudioFormat.CHANNEL_IN_MONO) 1 else 2

    companion object {
        /** Native ring-buffer allocation cap, independent of the shared PCM chunk cap. */
        const val MAX_BUFFER_SIZE_BYTES: Int = 1_048_576
    }
}
