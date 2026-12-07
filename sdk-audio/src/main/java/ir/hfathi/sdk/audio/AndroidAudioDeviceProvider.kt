package ir.hfathi.sdk.audio

import android.content.Context
import android.media.AudioManager

/** minSdk 26; all enumeration APIs used here were introduced by API 23. */
internal class AndroidAudioDeviceProvider(private val audioManager: AudioManager?) : AudioDeviceProvider {
    constructor(context: Context) : this(
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    )

    private fun manager(): AudioManager = checkNotNull(audioManager) { "Android AudioManager is unavailable" }

    override fun devices(): List<PlatformAudioDevice> = manager().getDevices(AudioManager.GET_DEVICES_ALL).map {
        PlatformAudioDevice(it.id, it.productName.toString(), it.isSource, it.isSink, it.sampleRates.toList())
    }

    override fun musicVolume(): MusicStreamVolume = MusicStreamVolume(
        manager().getStreamMaxVolume(AudioManager.STREAM_MUSIC),
        manager().getStreamVolume(AudioManager.STREAM_MUSIC)
    )
}
