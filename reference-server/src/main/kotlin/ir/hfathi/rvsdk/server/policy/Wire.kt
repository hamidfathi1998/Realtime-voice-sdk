package ir.hfathi.rvsdk.server.policy

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class Message(val type: Int, val sequence: UInt, val timestamp: Long, val payload: ByteArray)

/** SDK-local v1 envelope. Format agreement remains 16 kHz, mono, PCM16 little endian. */
object Wire {
    const val HEADER = 21
    const val MAX_PAYLOAD = 65_536
    const val MAX_MESSAGE = HEADER + MAX_PAYLOAD

    fun decode(bytes: ByteArray): Message {
        require(bytes.size in HEADER..MAX_MESSAGE) { "Invalid envelope size" }
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = input.get().toInt()
        require(type in 1..5) { "Invalid envelope type" }
        val sequence = input.int.toUInt()
        val timestamp = input.long
        val length = input.int
        val checksum = input.int.toUInt()
        require(length == input.remaining()) { "Invalid payload length" }
        val payload = ByteArray(length)
        input.get(payload)
        require(crc(payload) == checksum) { "Invalid payload checksum" }
        return Message(type, sequence, timestamp, payload)
    }

    fun encode(message: Message): ByteArray {
        require(message.type in 1..5) { "Invalid envelope type" }
        require(message.payload.size <= MAX_PAYLOAD) { "Payload too large" }
        return ByteBuffer.allocate(HEADER + message.payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(message.type.toByte()).putInt(message.sequence.toInt()).putLong(message.timestamp)
            .putInt(message.payload.size).putInt(crc(message.payload).toInt()).put(message.payload).array()
    }

    private fun crc(bytes: ByteArray): UInt = CRC32().apply { update(bytes) }.value.toUInt()
}

/** First arbitrary sequence, forward gaps and UInt wrap accepted; duplicates/stale ignored. */
class PeerSequence {
    private var previous: UInt? = null
    fun accept(next: UInt): Boolean {
        val last = previous
        if (last != null) {
            val delta = next - last
            if (delta == 0u || delta >= 0x80000000u) return false
        }
        previous = next
        return true
    }
}
