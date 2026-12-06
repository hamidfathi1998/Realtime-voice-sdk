package ir.hfathi.sdk.audio

data class AudioFrame(
    val samples: ShortArray,
    val sampleRate: Int = 16_000,
    val timestampMs: Long = 0L
)