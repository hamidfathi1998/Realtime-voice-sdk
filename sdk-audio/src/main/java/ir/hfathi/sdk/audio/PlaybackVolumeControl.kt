package ir.hfathi.sdk.audio

/** Optional per-track linear amplitude, independent of Android's shared stream volume. */
interface PlaybackVolumeControl {
    /** A successful return means the platform accepted the gain; errors must throw. */
    fun setPlaybackVolume(volume: Float)
}

/** Guarded by the player lock. Desired gain survives mute and stop/restart. */
internal class PlaybackVolumeState {
    var volume = 1f
        private set
    var muted = false
        private set

    fun setVolume(value: Float, track: AudioTrackAdapter?) {
        require(value.isFinite() && value in 0f..1f) { "Playback volume must be finite and in [0,1]" }
        apply(track, value, muted)
        volume = value
    }

    fun setMuted(value: Boolean, track: AudioTrackAdapter?) {
        apply(track, volume, value)
        muted = value
    }

    fun apply(track: AudioTrackAdapter?) = apply(track, volume, muted)

    private fun apply(track: AudioTrackAdapter?, volume: Float, muted: Boolean) {
        if (track == null) return
        val gain = if (muted) 0f else volume
        val control = track as? PlaybackVolumeControl
        if (control == null) {
            check(gain == 1f) { "Track does not support playback volume controls" }
        } else control.setPlaybackVolume(gain)
    }
}
