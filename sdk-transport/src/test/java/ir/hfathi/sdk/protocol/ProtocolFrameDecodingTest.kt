package ir.hfathi.sdk.protocol

import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProtocolFrameDecodingTest {
    private fun encodedFrame(payload: ByteArray = byteArrayOf(1, 2, 3)): ByteArray =
        ProtocolFrame(FrameType.AUDIO_DATA, 42u, 123L, payload).toBytes()

    private fun withLength(bytes: ByteArray, length: Int): ByteArray = bytes.copyOf().also {
        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(13, length)
    }

    private fun assertMalformed(bytes: ByteArray) {
        val result = ProtocolFrame.fromBytes(bytes)

        assertTrue(result.isFailure)
        assertIs<IllegalArgumentException>(result.exceptionOrNull())
    }

    @Test
    fun `every incomplete header returns a Result failure`() {
        for (size in 0 until 21) {
            assertMalformed(ByteArray(size))
        }
    }

    @Test
    fun `unknown frame type including unsigned high bytes is rejected`() {
        listOf(0, 6, 127, 128, 255).forEach { id ->
            assertMalformed(encodedFrame().also { it[0] = id.toByte() })
        }
    }

    @Test
    fun `negative and unrepresentable unsigned payload lengths are rejected`() {
        listOf(-1, Int.MIN_VALUE).forEach { length ->
            assertMalformed(withLength(encodedFrame(), length))
        }
    }

    @Test
    fun `oversized lengths fail without allocating their declared payload`() {
        listOf(4, Int.MAX_VALUE - 20, Int.MAX_VALUE).forEach { length ->
            assertMalformed(withLength(encodedFrame(), length))
        }
    }

    @Test
    fun `truncated payload and trailing bytes are both rejected`() {
        val bytes = encodedFrame()

        assertMalformed(bytes.copyOf(21))
        assertMalformed(bytes.copyOf(bytes.size - 1))
        assertMalformed(bytes + byteArrayOf(0))
        assertMalformed(withLength(bytes, 0))
        assertMalformed(encodedFrame(ByteArray(0)) + byteArrayOf(0))
    }

    @Test
    fun `payload tampering and header checksum tampering are rejected`() {
        assertMalformed(encodedFrame().also { it[21] = (it[21].toInt() xor 1).toByte() })
        assertMalformed(encodedFrame().also { it[17] = (it[17].toInt() xor 1).toByte() })
        assertMalformed(encodedFrame(ByteArray(0)).also { it[17] = 1 })
    }

    @Test
    fun `decoder accepts a golden wire vector independent of the encoder`() {
        val bytes = byteArrayOf(
            1,
            0xEF.toByte(), 0xCD.toByte(), 0xAB.toByte(), 0x89.toByte(),
            8, 7, 6, 5, 4, 3, 2, 1,
            9, 0, 0, 0,
            0x26, 0x39, 0xF4.toByte(), 0xCB.toByte()
        ) + "123456789".toByteArray(Charsets.US_ASCII)

        val frame = ProtocolFrame.fromBytes(bytes).getOrThrow()

        assertEquals(FrameType.AUDIO_DATA, frame.frameType)
        assertEquals(0x89ABCDEFu, frame.sequenceNumber)
        assertEquals(0x0102030405060708L, frame.timestamp)
        assertEquals(0xCBF43926u, frame.checksum)
        assertContentEquals("123456789".toByteArray(Charsets.US_ASCII), frame.payload)
    }

    @Test
    fun `every frame type round trips empty and binary payloads at numeric boundaries`() {
        FrameType.entries.forEach { type ->
            listOf(0u, UInt.MAX_VALUE).forEach { sequence ->
                listOf(Long.MIN_VALUE, 0L, Long.MAX_VALUE).forEach { timestamp ->
                    listOf(ByteArray(0), byteArrayOf(0, -1, -128, 127)).forEach { payload ->
                        val original = ProtocolFrame(type, sequence, timestamp, payload)
                        val decoded = ProtocolFrame.fromBytes(original.toBytes()).getOrThrow()

                        assertEquals(type, decoded.frameType)
                        assertEquals(sequence, decoded.sequenceNumber)
                        assertEquals(timestamp, decoded.timestamp)
                        assertEquals(original.checksum, decoded.checksum)
                        assertContentEquals(payload, decoded.payload)
                    }
                }
            }
        }
    }

    @Test
    fun `decoded payload is independent of the input array`() {
        val bytes = encodedFrame()
        val decoded = ProtocolFrame.fromBytes(bytes).getOrThrow()

        bytes[21] = 99
        assertContentEquals(byteArrayOf(1, 2, 3), decoded.payload)
        decoded.payload[1] = 99
        assertEquals(2, bytes[22].toInt())
    }

    @Test
    fun `arbitrary small input never leaks buffer or allocation exceptions`() {
        val random = Random(42)
        repeat(1_000) {
            val bytes = random.nextBytes(random.nextInt(81))
            val result = ProtocolFrame.fromBytes(bytes)

            if (result.isSuccess) {
                assertContentEquals(bytes, result.getOrThrow().toBytes())
            } else {
                assertIs<IllegalArgumentException>(result.exceptionOrNull())
            }
        }
    }
}
