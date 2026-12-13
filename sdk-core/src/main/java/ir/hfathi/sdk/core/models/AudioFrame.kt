package ir.hfathi.sdk.core.models

/**
 * One immutable chunk of interleaved signed PCM16, least-significant byte first.
 *
 * [sampleRate] is samples per second per channel; any positive rate is representable,
 * not necessarily supported by a hardware adapter. [channels] is one (mono) or two
 * (stereo, left then right). Payloads contain 1..[MAX_PAYLOAD_BYTES] bytes, aligned
 * to a complete channel frame (2 * channels bytes); empty audio is not a control signal.
 *
 * [timestampNs] is the first sample's monotonic timestamp in nanoseconds, not Unix
 * time. Its arbitrary origin may be negative; compare only within the same clock
 * domain. The default clock is [System.nanoTime]. Callers supply capture/playback
 * timing; constructing or converting a frame never allocates a protocol sequence.
 *
 * Input/output arrays are copied. Equality and hashing use PCM contents and all
 * metadata, so caller buffer reuse cannot change this value or its hash.
 */
class AudioFrame(
    data: ByteArray,
    val timestampNs: Long = System.nanoTime(),
    val sampleRate: Int = 24_000,
    val channels: Int = 1
) {
    private val pcm: ByteArray

    init {
        require(sampleRate > 0) { "Sample rate must be positive" }
        require(channels in 1..2) { "PCM must be mono or stereo" }
        require(data.isNotEmpty()) { "PCM payload must not be empty" }
        require(data.size <= MAX_PAYLOAD_BYTES) { "PCM payload exceeds $MAX_PAYLOAD_BYTES bytes" }
        require(data.size % (BYTES_PER_SAMPLE * channels) == 0) {
            "PCM payload must contain complete channel frames"
        }
        pcm = data.copyOf()
    }

    val data: ByteArray get() = pcm.copyOf()

    /** Number of simultaneous channel frames, not the total interleaved sample count. */
    val samplesPerChannel: Int get() = pcm.size / (BYTES_PER_SAMPLE * channels)

    fun toSamples(): ShortArray = ShortArray(pcm.size / BYTES_PER_SAMPLE) { index ->
        val offset = index * BYTES_PER_SAMPLE
        ((pcm[offset].toInt() and 0xff) or (pcm[offset + 1].toInt() shl 8)).toShort()
    }

    // Keep the core model's copy/destructuring source API, with validation and ownership.
    fun copy(
        data: ByteArray = pcm,
        timestampNs: Long = this.timestampNs,
        sampleRate: Int = this.sampleRate,
        channels: Int = this.channels
    ): AudioFrame = AudioFrame(data, timestampNs, sampleRate, channels)

    operator fun component1(): ByteArray = data
    operator fun component2(): Long = timestampNs
    operator fun component3(): Int = sampleRate
    operator fun component4(): Int = channels

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioFrame) return false
        if (!pcm.contentEquals(other.pcm)) return false
        if (timestampNs != other.timestampNs) return false
        if (sampleRate != other.sampleRate) return false
        if (channels != other.channels) return false
        return true
    }

    override fun hashCode(): Int {
        var result = pcm.contentHashCode()
        result = 31 * result + timestampNs.hashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channels
        return result
    }

    override fun toString(): String =
        "AudioFrame(data=${pcm.size} bytes, timestampNs=$timestampNs, sampleRate=$sampleRate, channels=$channels)"

    companion object {
        const val BYTES_PER_SAMPLE: Int = 2
        const val MAX_PAYLOAD_BYTES: Int = 65_536

        /** Copies interleaved samples into the canonical little-endian representation. */
        fun fromSamples(
            samples: ShortArray,
            timestampNs: Long = System.nanoTime(),
            sampleRate: Int = 24_000,
            channels: Int = 1
        ): AudioFrame {
            // Bound the input before multiplying/allocating, not after an Int overflow.
            require(samples.size <= MAX_PAYLOAD_BYTES / BYTES_PER_SAMPLE) {
                "PCM samples exceed $MAX_PAYLOAD_BYTES bytes"
            }
            val data = ByteArray(samples.size * BYTES_PER_SAMPLE)
            samples.forEachIndexed { index, sample ->
                data[index * BYTES_PER_SAMPLE] = sample.toByte()
                data[index * BYTES_PER_SAMPLE + 1] = (sample.toInt() shr 8).toByte()
            }
            return AudioFrame(data, timestampNs, sampleRate, channels)
        }
    }
}
