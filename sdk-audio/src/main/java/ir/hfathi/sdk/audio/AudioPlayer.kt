package ir.hfathi.sdk.audio

/** PCM16 playback; successful write means bounded queue acceptance, not audible output. */
interface AudioPlayer {
    fun start(): Result<Unit>
    fun pause(): Result<Unit>
    fun resume(): Result<Unit>
    fun stop(): Result<Unit>
    fun isPlaying(): Boolean
    fun write(frame: AudioFrame): Result<Unit>
    fun getMetrics(): PlaybackMetrics
    fun setVolume(volume: Float): Result<Unit>
    fun getVolume(): Float
    fun setMuted(muted: Boolean): Result<Unit>
    fun isMuted(): Boolean
}
