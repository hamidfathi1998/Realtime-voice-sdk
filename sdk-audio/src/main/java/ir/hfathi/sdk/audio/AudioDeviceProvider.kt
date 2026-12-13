package ir.hfathi.sdk.audio

/** Snapshot of real Android device capabilities, not a configured capture/playback stream. */
data class PlatformAudioDevice(
    val id: Int,
    val name: String,
    val isInput: Boolean,
    val isOutput: Boolean,
    val sampleRates: List<Int> = emptyList()
)

data class MusicStreamVolume(val maximum: Int, val current: Int)

/** Injectable discovery boundary. Exceptions mean unavailable APIs, not synthetic devices. */
interface AudioDeviceProvider {
    fun devices(): List<PlatformAudioDevice>
    fun musicVolume(): MusicStreamVolume
}
