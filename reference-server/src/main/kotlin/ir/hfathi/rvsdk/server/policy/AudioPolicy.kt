package ir.hfathi.rvsdk.server.policy

enum class Mode { ECHO, REFERENCE }

class AudioOptions(
    val mode: Mode = Mode.ECHO,
    val captureMs: Int = 3_000,
    val delayMs: Int = 0,
    val disconnectAfterFrames: Int = 0
) {
    init {
        require(captureMs in 20..5_000) { "Capture must be 20..5000 ms" }
        require(delayMs in 0..5_000) { "Delay must be 0..5000 ms" }
        require(disconnectAfterFrames in 0..100_000) { "Invalid disconnect frame limit" }
    }
    val captureBytes: Int = captureMs * 32
}

/** One bounded producer. Each next deadline follows actual emission by its PCM duration. */
class PcmPacer(pcm: ByteArray, now: Long, delayMs: Int) {
    private val bytes = pcm.copyOf()
    private var offset = 0
    private var next = now + delayMs * 1_000_000L
    init {
        require(pcm.isNotEmpty() && pcm.size <= 160_000 && pcm.size % 2 == 0)
        require(delayMs in 0..5_000)
    }
    fun delayNanos(now: Long): Long = (next - now).coerceAtLeast(0)
    fun take(now: Long): ByteArray? {
        if (delayNanos(now) > 0) return null
        if (offset == bytes.size) return null
        val end = minOf(offset + 640, bytes.size)
        val chunk = bytes.copyOfRange(offset, end)
        bytes.fill(0, offset, end)
        offset = end
        next = now + chunk.size * 31_250L
        return chunk
    }
    fun close() { bytes.fill(0) }
}

/** Single-owner state, independent of Ktor, sockets and coroutine scheduling. */
class AudioPolicy(
    private val options: AudioOptions,
    referencePcm: ByteArray,
    initialSequence: UInt = 1u
) {
    private val reference = referencePcm.copyOf()
    private val capture = ByteArray(options.captureBytes)
    private val peer = PeerSequence()
    private var sequence = initialSequence
    private var captured = 0
    private var done = false
    private var closed = false
    private var pacer: PcmPacer? = null
    private var frames = 0
    init { require(reference.isNotEmpty() && reference.size <= 160_000 && reference.size % 2 == 0) }

    val shouldDisconnect: Boolean
        get() = options.disconnectAfterFrames > 0 && frames >= options.disconnectAfterFrames

    fun receive(message: Message, now: Long): Message? {
        check(!closed) { "Session is closed" }
        when (message.type) {
            1 -> require(message.payload.isNotEmpty() && message.payload.size % 2 == 0 && message.payload.size <= Wire.MAX_PAYLOAD) { "Invalid PCM16" }
            2 -> require(message.payload.contentEquals(byteArrayOf(1, 4))) { "Invalid interrupt" }
            // Transport probes have their own sequence; echo the opaque ID without
            // advancing the application's PCM/control sequence or disconnect counter.
            3 -> return outgoing(3, message.payload.copyOf(), now)
            4 -> Unit
            else -> throw IllegalArgumentException("Unexpected client envelope")
        }
        if (!peer.accept(message.sequence)) return null
        frames++
        when (message.type) {
            2 -> {
                cancelAudio()
                return outgoing(2, byteArrayOf(1, 5), now)
            }
            1 -> if (!done && pacer == null) {
                if (options.mode == Mode.REFERENCE) {
                    start(reference, now)
                } else {
                    val length = minOf(message.payload.size, capture.size - captured)
                    message.payload.copyInto(capture, captured, 0, length)
                    captured += length
                    if (captured == capture.size) {
                        start(capture, now)
                        capture.fill(0)
                        captured = 0
                    }
                }
            }
        }
        return null
    }

    fun delayNanos(now: Long): Long? = pacer?.delayNanos(now)

    fun tick(now: Long): Message? {
        val producer = pacer ?: return null
        if (producer.delayNanos(now) > 0) return null
        val chunk = producer.take(now)
        if (chunk != null) return outgoing(1, chunk, now)
        cancelAudio()
        return outgoing(2, byteArrayOf(1, 5), now)
    }

    private fun start(pcm: ByteArray, now: Long) {
        pacer = PcmPacer(pcm, now, options.delayMs)
    }

    private fun cancelAudio() {
        pacer?.close()
        pacer = null
        capture.fill(0)
        captured = 0
        done = true
    }

    private fun outgoing(type: Int, bytes: ByteArray, now: Long): Message = Message(type, sequence++, now, bytes)

    fun close() {
        cancelAudio()
        reference.fill(0)
        closed = true
    }
}
