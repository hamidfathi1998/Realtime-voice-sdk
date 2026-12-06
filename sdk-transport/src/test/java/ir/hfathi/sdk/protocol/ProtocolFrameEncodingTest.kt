package ir.hfathi.sdk.protocol

import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

class ProtocolFrameEncodingTest {
    @Test
    fun `every frame type uses the exact documented header layout`() {
        val payload = byteArrayOf(0x80.toByte(), 0xFF.toByte(), 0)
        val expectedTail = byteArrayOf(
            0xEF.toByte(), 0xCD.toByte(), 0xAB.toByte(), 0x89.toByte(),
            8, 7, 6, 5, 4, 3, 2, 1,
            3, 0, 0, 0,
            0x98.toByte(), 0xBA.toByte(), 0xDC.toByte(), 0xFE.toByte(),
            0x80.toByte(), 0xFF.toByte(), 0
        )

        FrameType.entries.forEach { type ->
            val frame = ProtocolFrame(type, 0x89ABCDEFu, 0x0102030405060708L, payload, 0xFEDCBA98u)

            assertEquals(type, frame.frameType)
            assertEquals(0x89ABCDEFu, frame.sequenceNumber)
            assertEquals(0x0102030405060708L, frame.timestamp)
            assertContentEquals(payload, frame.payload)
            assertEquals(0xFEDCBA98u, frame.checksum)
            assertContentEquals(byteArrayOf(type.id) + expectedTail, frame.toBytes())
        }
    }

    @Test
    fun `default CRC32 matches the standard check vector in little endian`() {
        val payload = "123456789".toByteArray(Charsets.US_ASCII)
        val bytes = ProtocolFrame(FrameType.AUDIO_DATA, 1u, 0L, payload).toBytes()

        assertContentEquals(
            byteArrayOf(0x26, 0x39, 0xF4.toByte(), 0xCB.toByte()),
            bytes.copyOfRange(17, 21)
        )
        assertContentEquals(payload, bytes.copyOfRange(21, bytes.size))
    }

    @Test
    fun `empty payload encodes only the header with zero length and checksum`() {
        assertContentEquals(
            byteArrayOf(3) + ByteArray(20),
            ProtocolFrame(FrameType.HEARTBEAT, 0u, 0L, ByteArray(0)).toBytes()
        )
    }

    @Test
    fun `unsigned sequence and signed timestamp boundaries retain every bit`() {
        listOf(0u, UInt.MAX_VALUE).forEach { sequence ->
            listOf(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE).forEach { timestamp ->
                val frame = ProtocolFrame(FrameType.ACK, sequence, timestamp, ByteArray(0), UInt.MAX_VALUE)
                val buffer = ByteBuffer.wrap(frame.toBytes()).order(ByteOrder.LITTLE_ENDIAN)

                assertEquals(21, buffer.remaining())
                assertEquals(FrameType.ACK.id, buffer.get())
                assertEquals(sequence, buffer.int.toUInt())
                assertEquals(timestamp, buffer.long)
                assertEquals(0, buffer.int)
                assertEquals(UInt.MAX_VALUE, buffer.int.toUInt())
                assertEquals(0, buffer.remaining())
            }
        }
    }

    @Test
    fun `encoding copies the payload and returns independent buffers`() {
        val payload = byteArrayOf(10, 20, 30)
        val frame = ProtocolFrame(FrameType.CONTROL, 1u, 0L, payload)
        val first = frame.toBytes()
        val second = frame.toBytes()

        assertEquals(24, first.size)
        assertNotSame(first, second)
        assertContentEquals(first, second)
        first[21] = 99
        assertEquals(10, payload[0].toInt())
        assertEquals(10, second[21].toInt())
        payload[1] = 99
        assertEquals(20, second[22].toInt())
    }
}
