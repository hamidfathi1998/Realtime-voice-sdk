package ir.hfathi.sdk.audio

sealed class AudioDevice {
    /**
     * Discovery: id lasts only for the current connection, source is the DEFAULT
     * recording preset (not device type), sampleRate is one advertised positive
     * capability or 0 if unknown/dynamic, bufferSize is 0 (not discoverable per device).
     * AudioRecordFactory must still validate the requested recording configuration.
     */
    data class Microphone(
        val id: Int,
        val name: String,
        val source: Int,
        val sampleRate: Int,
        val bufferSize: Int
    ) : AudioDevice()

    /** Volumes describe Android's shared STREAM_MUSIC, not a per-device gain/mute control. */
    data class Speaker(
        val id: Int,
        val name: String,
        val streamType: Int,
        val maxVolume: Int,
        val currentVolume: Int
    ) : AudioDevice()
}
