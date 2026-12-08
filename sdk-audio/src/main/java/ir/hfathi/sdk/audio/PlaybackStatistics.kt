package ir.hfathi.sdk.audio

import kotlin.math.abs

/** Scalar state guarded by the player lock; owns no native handle or retained PCM. */
internal class PlaybackStatistics(private val sampleRate: Int, private val channels: Int) {
    private var samples = 0L
    private var previousWriteNs: Long? = null
    private var previousSamples = 0
    private var jitterSumMs = 0.0
    private var jitterCount = 0L
    private var previousHead: Long? = null
    private var wrapFrames = 0L
    private var underruns: Int? = null
    private var latencyMs: Double? = null

    fun reset() {
        samples = 0
        resetTiming()
        previousSamples = 0
        jitterSumMs = 0.0
        jitterCount = 0
        previousHead = null
        wrapFrames = 0
        unavailable()
    }

    fun resetTiming() { previousWriteNs = null }

    fun written(count: Int, nowNs: Long) {
        val previous = previousWriteNs
        if (previous != null) {
            val expectedMs = previousSamples.toDouble() / channels / sampleRate * 1_000
            jitterSumMs += abs((nowNs - previous) / 1_000_000.0 - expectedMs)
            jitterCount++
        }
        previousWriteNs = nowNs
        previousSamples = count
        samples += count
    }

    fun observe(telemetry: PlaybackTelemetry, queuedSamples: Int) {
        val head = telemetry.playbackHeadPosition
        require(head in 0..0xffff_ffffL) { "Invalid native playback head position" }
        require(telemetry.underruns >= 0) { "Invalid native underrun count" }
        val previous = previousHead
        if (previous != null && head < previous) wrapFrames += 0x1_0000_0000L
        previousHead = head
        underruns = telemetry.underruns
        val nativePending = maxOf(0L, samples / channels - wrapFrames - head)
        latencyMs = (nativePending + queuedSamples.toDouble() / channels) / sampleRate * 1_000
    }

    fun unavailable() { underruns = null; latencyMs = null }

    fun snapshot(): PlaybackMetrics {
        val frames = samples / channels
        return PlaybackMetrics(samples, underruns, latencyMs,
            if (jitterCount == 0L) 0.0 else jitterSumMs / jitterCount,
            frames / sampleRate * 1_000 + frames % sampleRate * 1_000 / sampleRate)
    }
}
