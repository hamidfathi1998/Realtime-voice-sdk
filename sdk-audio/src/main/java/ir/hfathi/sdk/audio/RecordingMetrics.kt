package ir.hfathi.sdk.audio

data class RecordingMetrics(
    val totalSamplesRead: Long,
    val droppedFrames: Int,
    val averageAmplitude: Float,
    val peakAmplitude: Float,
    val recordingDurationMs: Long
)