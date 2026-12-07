package ir.hfathi.sdk.audio

/**
 * Snapshot of the latest start attempt, retained through pause/stop and accumulated
 * across resume. Samples are interleaved scalar PCM16 values (including an eventual
 * incomplete stereo tail). Amplitudes are mean absolute/peak magnitudes normalized
 * by 32768. Duration counts COMPLETE captured channel frames, excludes pause/wall
 * time and includes chunks dropped because no listener was present or it threw.
 * A dropped frame is one such chunk, or one incomplete tail discarded at release.
 * Stale reads completing after cancellation contribute nothing.
 */
data class RecordingMetrics(
    val totalSamplesRead: Long,
    val droppedFrames: Int,
    val averageAmplitude: Float,
    val peakAmplitude: Float,
    val recordingDurationMs: Long
)
