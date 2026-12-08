package ir.hfathi.sdk.audio

import android.media.AudioFormat

/** Signed PCM16 streaming output. Buffer capacity is BYTES, not scalar samples. */
data class PlaybackConfig(
    val sampleRate: Int = 24_000,
    val channelConfig: Int = AudioFormat.CHANNEL_OUT_MONO,
    val audioFormat: Int = AudioFormat.ENCODING_PCM_16BIT,
    val bufferSize: Int = 2048
) {
    init {
        require(sampleRate in 4_000..192_000) { "Playback sample rate must be 4000..192000 Hz" }
        require(channelConfig == AudioFormat.CHANNEL_OUT_MONO || channelConfig == AudioFormat.CHANNEL_OUT_STEREO) {
            "Playback requires explicit mono or stereo output channels"
        }
        require(audioFormat == AudioFormat.ENCODING_PCM_16BIT) { "Playback requires signed PCM16" }
        require(bufferSize in 1..MAX_BUFFER_SIZE_BYTES) { "Playback buffer must be 1..$MAX_BUFFER_SIZE_BYTES bytes" }
        require(bufferSize % (AudioFrame.BYTES_PER_SAMPLE * channelCount) == 0) {
            "Playback buffer must contain complete PCM channel frames"
        }
    }

    val channelCount: Int get() = if (channelConfig == AudioFormat.CHANNEL_OUT_MONO) 1 else 2

    companion object {
        const val MAX_BUFFER_SIZE_BYTES: Int = 1_048_576
    }
}
