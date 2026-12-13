package ir.hfathi.sdk.audio

import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor

/** Real Android availability/allocation only; session ownership stays with the caller. */
class AndroidAudioEffectProvider : AudioEffectProvider {
    override fun isAvailable(type: AudioEffectType): Boolean = when (type) {
        AudioEffectType.ACOUSTIC_ECHO_CANCELLATION -> AcousticEchoCanceler.isAvailable()
        AudioEffectType.NOISE_SUPPRESSION -> NoiseSuppressor.isAvailable()
        AudioEffectType.AUTOMATIC_GAIN_CONTROL -> AutomaticGainControl.isAvailable()
    }

    override fun create(type: AudioEffectType, audioSessionId: Int): AudioEffectAdapter? {
        val effect = when (type) {
            AudioEffectType.ACOUSTIC_ECHO_CANCELLATION -> AcousticEchoCanceler.create(audioSessionId)
            AudioEffectType.NOISE_SUPPRESSION -> NoiseSuppressor.create(audioSessionId)
            AudioEffectType.AUTOMATIC_GAIN_CONTROL -> AutomaticGainControl.create(audioSessionId)
        }
        return effect?.let { AndroidAudioEffectAdapter(it) }
    }
}

internal class AndroidAudioEffectAdapter(private val effect: AudioEffect) : AudioEffectAdapter {
    override fun enable() {
        check(effect.setEnabled(true) == AudioEffect.SUCCESS) { "Native effect activation failed" }
        check(effect.enabled) { "Native effect did not remain enabled" }
    }
    override fun release() = effect.release()
}
