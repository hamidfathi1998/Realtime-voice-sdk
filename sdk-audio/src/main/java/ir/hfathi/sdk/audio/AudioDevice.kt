package ir.hfathi.sdk.audio

sealed class AudioDevice {
    data class Microphone(
        val id: Int,
        val name: String,
        val source: Int,
        val sampleRate: Int,
        val bufferSize: Int
    ) : AudioDevice()

    data class Speaker(
        val id: Int,
        val name: String,
        val streamType: Int,
        val maxVolume: Int,
        val currentVolume: Int
    ) : AudioDevice()
}