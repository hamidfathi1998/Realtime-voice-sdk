package ir.hfathi.sdk.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ProtocolFrame(
    val frameType: FrameType,
    val sequenceNumber: UInt,
    val timestamp: Long,
    val payload: ByteArray,
    val checksum: UInt = calculateChecksum(payload)
) {
    /** Encodes the 21-byte little-endian header, stored checksum, and payload into a new array. */
    fun toBytes(): ByteArray = ByteBuffer
        .allocate(Math.addExact(HEADER_SIZE, payload.size))
        .order(ByteOrder.LITTLE_ENDIAN)
        .put(frameType.id)
        .putInt(sequenceNumber.toInt())
        .putLong(timestamp)
        .putInt(payload.size)
        .putInt(checksum.toInt())
        .put(payload)
        .array()

    companion object {
        private const val HEADER_SIZE = 21

        /** Decodes exactly one frame; malformed headers, lengths, or CRC32 return a failure. */
        fun fromBytes(data: ByteArray): Result<ProtocolFrame> {
            if (data.size < HEADER_SIZE) {
                return Result.failure(IllegalArgumentException("Frame is shorter than the 21-byte header"))
            }

            val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val typeId = buffer.get()
            val frameType = FrameType.entries.firstOrNull { it.id == typeId }
                ?: return Result.failure(IllegalArgumentException("Unknown frame type: $typeId"))
            val sequenceNumber = buffer.int.toUInt()
            val timestamp = buffer.long
            val payloadLength = buffer.int
            val checksum = buffer.int.toUInt()

            if (payloadLength < 0) {
                return Result.failure(IllegalArgumentException("Payload length must be non-negative"))
            }
            // Compare before allocating; do not add an untrusted length to HEADER_SIZE.
            if (payloadLength != buffer.remaining()) {
                return Result.failure(IllegalArgumentException("Payload length does not match remaining bytes"))
            }

            val payload = ByteArray(payloadLength)
            buffer.get(payload)
            if (calculateChecksum(payload) != checksum) {
                return Result.failure(IllegalArgumentException("Payload checksum mismatch"))
            }

            return Result.success(ProtocolFrame(frameType, sequenceNumber, timestamp, payload, checksum))
        }
    }
}
