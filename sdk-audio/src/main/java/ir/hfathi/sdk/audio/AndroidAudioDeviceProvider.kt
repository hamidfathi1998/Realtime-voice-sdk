package ir.hfathi.sdk.audio

import android.content.Context
import android.media.AudioManager
import android.media.AudioRouting

/** minSdk 26; all enumeration APIs used here were introduced by API 23. */
internal class AndroidAudioDeviceProvider(
    private val audioManager: AudioManager?,
    private val input: AudioRouting? = null,
    private val output: AudioRouting? = null
) : AudioRouteProvider {
    constructor(context: Context, input: AudioRouting? = null, output: AudioRouting? = null) : this(
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager, input, output
    )

    private fun manager(): AudioManager = checkNotNull(audioManager) { "Android AudioManager is unavailable" }

    override fun devices(): List<PlatformAudioDevice> = manager().getDevices(AudioManager.GET_DEVICES_ALL).map {
        PlatformAudioDevice(it.id, it.productName.toString(), it.isSource, it.isSink, it.sampleRates.toList())
    }

    override fun musicVolume(): MusicStreamVolume = MusicStreamVolume(
        manager().getStreamMaxVolume(AudioManager.STREAM_MUSIC),
        manager().getStreamVolume(AudioManager.STREAM_MUSIC)
    )

    override fun preferInput(deviceId: Int?): Boolean = prefer(input, deviceId, AudioManager.GET_DEVICES_INPUTS)
    override fun preferOutput(deviceId: Int?): Boolean = prefer(output, deviceId, AudioManager.GET_DEVICES_OUTPUTS)

    private fun prefer(target: AudioRouting?, id: Int?, direction: Int): Boolean {
        if (target == null) return false // No live stream: never pretend to have changed a route.
        val device = if (id == null) null else {
            val requestedId: Int = id
            manager().getDevices(direction).firstOrNull { it.id == requestedId } ?: return false
        }
        return target.setPreferredDevice(device)
    }

    override fun observe(onChanged: () -> Unit): AutoCloseable = AndroidAudioDeviceObservation(manager(), onChanged)
}
