package ir.hfathi.sdk.audio

/** Optional native capability; positions are unsigned 32-bit channel-frame counters. */
interface PlaybackTelemetryProvider {
    fun playbackTelemetry(): PlaybackTelemetry
}

data class PlaybackTelemetry(val playbackHeadPosition: Long, val underruns: Int)
