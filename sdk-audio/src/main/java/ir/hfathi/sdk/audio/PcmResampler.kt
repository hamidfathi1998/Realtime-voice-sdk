package ir.hfathi.sdk.audio

import kotlin.math.roundToInt

/**
 * Bounded, deterministic PCM16 linear interpolation with exact rational phase.
 * Interleaved mono/stereo chunks must contain complete channel frames. The last
 * frame is retained until the next chunk; flush holds it through the final input
 * frame period and resets the stream. No anti-alias filter or studio-quality claim.
 * Instances are caller-confined; this helper is not automatically wired to I/O.
 */
class PcmResampler(val inputRate: Int, val outputRate: Int, val channels: Int = 1) {
    init {
        require(inputRate in SUPPORTED_RATES) { "Unsupported input sample rate" }
        require(outputRate in SUPPORTED_RATES) { "Unsupported output sample rate" }
        require(channels == 1 || channels == 2) { "PCM resampling requires mono or stereo" }
    }

    // Relative to the next chunk's first input frame; kept bounded after every call.
    private var phase = 0L
    private var hasInput = false
    private val previous = ShortArray(channels)

    fun process(samples: ShortArray): ShortArray {
        require(samples.size <= MAX_INPUT_SAMPLES) { "Input chunk exceeds $MAX_INPUT_SAMPLES scalar samples" }
        require(samples.size % channels == 0) { "Input chunk ends in a partial channel frame" }
        if (samples.isEmpty()) return ShortArray(0)
        val frames = samples.size / channels
        val limit = (frames - 1).toLong() * outputRate
        val outputFrames = if (phase < limit) ((limit - phase - 1) / inputRate + 1).toInt() else 0
        val output = ShortArray(outputFrames * channels)
        for (frame in 0 until outputFrames) {
            val left = Math.floorDiv(phase, outputRate.toLong()).toInt()
            val fraction = Math.floorMod(phase, outputRate.toLong()).toDouble() / outputRate
            for (channel in 0 until channels) {
                val a = if (left < 0) previous[channel].toInt() else samples[left * channels + channel].toInt()
                val b = samples[(left + 1) * channels + channel].toInt()
                output[frame * channels + channel] = (a + (b - a) * fraction).roundToInt().toShort()
            }
            phase += inputRate
        }
        samples.copyInto(previous, 0, samples.size - channels)
        phase -= frames.toLong() * outputRate
        hasInput = true
        return output
    }

    fun flush(): ShortArray {
        if (!hasInput) return ShortArray(0)
        val frames = if (phase < 0) ((-phase - 1) / inputRate + 1).toInt() else 0
        val output = ShortArray(frames * channels)
        for (frame in 0 until frames) previous.copyInto(output, frame * channels)
        reset()
        return output
    }

    fun reset() {
        phase = 0
        hasInput = false
        previous.fill(0)
    }

    companion object {
        const val MAX_INPUT_SAMPLES = 32_768
        private val SUPPORTED_RATES = setOf(8_000, 16_000, 24_000, 32_000, 44_100, 48_000)
    }
}
