package ir.hfathi.sdk.audio

/**
 * Written samples are native-accepted scalar PCM16 values, not audible samples.
 * Duration is complete channel frames / sample rate, excluding pauses/wall time.
 * Latency estimates queued software/native audio, not speaker/acoustic latency.
 * Unsupported/failed native telemetry is null, never a fabricated zero.
 */
data class PlaybackMetrics(
    val totalSamplesWritten: Long,
    val underruns: Int?,
    val estimatedLatencyMs: Double?,
    val averageWriteJitterMs: Double,
    val playbackDurationMs: Long
)
