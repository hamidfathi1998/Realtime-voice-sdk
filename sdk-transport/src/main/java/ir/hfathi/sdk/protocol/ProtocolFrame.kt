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

        fun fromBytes(data: ByteArray): Result<ProtocolFrame> = TODO()
    }
}
