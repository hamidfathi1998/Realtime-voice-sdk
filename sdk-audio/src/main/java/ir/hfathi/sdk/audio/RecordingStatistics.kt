package ir.hfathi.sdk.audio

import kotlin.math.abs

/** Guarded by the recorder's lock; scalar state only, no retained PCM or listeners. */
internal class RecordingStatistics(private val sampleRate: Int) {
    private var samples = 0L
    private var channelFrames = 0L
    private var dropped = 0
    private var absoluteSum = 0.0
    private var peak = 0

    fun reset() {
        samples = 0
        channelFrames = 0
        dropped = 0
        absoluteSum = 0.0
        peak = 0
    }

    fun read(data: ShortArray, offset: Int, count: Int) {
        for (index in offset until offset + count) {
            val amplitude = abs(data[index].toInt()) // Short.MIN_VALUE is 32768, not a negative overflow.
            absoluteSum += amplitude
            peak = maxOf(peak, amplitude)
        }
        samples += count
    }

    fun complete(frames: Int) { channelFrames += frames }
    fun drop() { dropped++ }

    fun snapshot(): RecordingMetrics = RecordingMetrics(
        samples,
        dropped,
        if (samples == 0L) 0f else (absoluteSum / samples / 32768.0).toFloat(),
        peak / 32768f,
        channelFrames / sampleRate * 1_000 + channelFrames % sampleRate * 1_000 / sampleRate
    )
}
