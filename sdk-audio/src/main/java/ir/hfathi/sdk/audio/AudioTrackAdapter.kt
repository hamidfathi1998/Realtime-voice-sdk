package ir.hfathi.sdk.audio

/**
 * Low-level injectable boundary. The successful factory caller owns serialization,
 * native lifecycle, back-pressure and release. No player/queue is created here.
 */
interface AudioTrackAdapter {
    val isInitialized: Boolean
    val audioSessionId: Int
    fun play()
    fun pause()
    fun stop()
    fun flush()

    /** Nonblocking write: offset, size and result are scalar Short samples, not bytes. */
    fun write(samples: ShortArray, offset: Int, size: Int): Int
    fun release()
}

interface AudioTrackPlatform {
    fun minimumBufferSize(config: PlaybackConfig): Int
    fun create(config: PlaybackConfig): AudioTrackAdapter
}
