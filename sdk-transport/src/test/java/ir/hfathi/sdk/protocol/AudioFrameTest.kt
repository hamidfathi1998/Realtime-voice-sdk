package ir.hfathi.sdk.protocol

import ir.hfathi.sdk.core.models.AudioFrame as CoreAudioFrame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class AudioFrameTest {
    @Test
    fun `protocol namespace is the same canonical PCM type without sequence state`() {
        val frame: CoreAudioFrame = AudioFrame.fromSamples(shortArrayOf(1, -1), timestampNs = 0L)
        assertEquals(CoreAudioFrame::class, AudioFrame::class)
        assertEquals(24_000, frame.sampleRate)
        assertEquals(1, frame.channels)
        assertContentEquals(byteArrayOf(1, 0, -1, -1), frame.data)
    }

    @Test
    fun `wire round trips preserve PCM metadata and caller owned sequence boundaries`() {
        for (channels in 1..2) {
            for (rate in listOf(8_000, 16_000, 24_000, 44_100, 48_000)) {
                for (timestamp in listOf(Long.MIN_VALUE, -1L, 0L, 123_456_789L, Long.MAX_VALUE)) {
                    for (sequence in listOf(0u, 1u, UInt.MAX_VALUE)) {
                        val frame = CoreAudioFrame.fromSamples(
                            shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE, -1, 256), timestamp, rate, channels
                        )
                        val wire = frame.toProtocolFrame(sequence)
                        assertEquals(FrameType.AUDIO_DATA, wire.frameType)
                        assertEquals(sequence, wire.sequenceNumber)
                        assertEquals(timestamp, wire.timestamp)
                        assertEquals(calculateChecksum(frame.data), wire.checksum)
                        assertContentEquals(frame.data, wire.payload)
                        assertEquals(frame.data.size + 21, wire.toBytes().size)
                        val decoded = ProtocolFrame.fromBytes(wire.toBytes()).getOrThrow()
                        assertEquals(frame, decoded.toAudioFrame(rate, channels))
                    }
                }
            }
        }
    }

    @Test
    fun `PCM envelope matches an independent existing wire vector`() {
        val frame = CoreAudioFrame.fromSamples(shortArrayOf(1, -1), timestampNs = 2L)
        assertContentEquals(
            byteArrayOf(
                1, 4, 3, 2, 1, 2, 0, 0, 0, 0, 0, 0, 0, 4, 0, 0, 0,
                -122, -86, -34, 0x27, 1, 0, -1, -1
            ),
            frame.toProtocolFrame(0x01020304u).toBytes()
        )
    }

    @Test
    fun `sequence ownership stays in envelopes and converters never advance a manager`() {
        val manager = SequenceManager()
        val frame = CoreAudioFrame(byteArrayOf(0, 0), 0L)
        val sequence = manager.nextSequenceNumber()
        val first = frame.toProtocolFrame(sequence)
        val repeated = frame.toProtocolFrame(sequence)
        assertEquals(sequence, first.sequenceNumber)
        assertEquals(sequence, repeated.sequenceNumber)
        assertEquals(frame, first.toAudioFrame(24_000, 1))
        assertEquals(sequence + 1u, manager.nextSequenceNumber())
    }

    @Test
    fun `old fixed sample sizes are not wire restrictions and PCM bounds still apply`() {
        for (count in listOf(1, 79, 80, 160, 320, 480, 960, 1000, CoreAudioFrame.MAX_PAYLOAD_BYTES / 2)) {
            val frame = CoreAudioFrame.fromSamples(ShortArray(count) { it.toShort() }, timestampNs = 0L)
            val decoded = ProtocolFrame.fromBytes(frame.toProtocolFrame(1u).toBytes()).getOrThrow()
            assertEquals(frame, decoded.toAudioFrame(frame.sampleRate, frame.channels))
        }
    }

    @Test
    fun `non audio envelopes and corrupt checksums are rejected`() {
        for (type in FrameType.entries.filter { it != FrameType.AUDIO_DATA }) {
            assertThrows<IllegalArgumentException> {
                ProtocolFrame(type, 1u, 0L, byteArrayOf(0, 0)).toAudioFrame(16_000, 1)
            }
        }
        val wire = CoreAudioFrame(byteArrayOf(1, 0), 0L).toProtocolFrame(1u)
        assertThrows<IllegalArgumentException> { wire.copy(checksum = wire.checksum xor 1u).toAudioFrame(16_000, 1) }
        wire.payload[0] = 2
        assertThrows<IllegalArgumentException> { wire.toAudioFrame(16_000, 1) }
    }

    @Test
    fun `invalid PCM and negotiated metadata are rejected even with valid CRC`() {
        for (payload in listOf(byteArrayOf(), byteArrayOf(1), ByteArray(CoreAudioFrame.MAX_PAYLOAD_BYTES + 2))) {
            assertThrows<IllegalArgumentException> {
                ProtocolFrame(FrameType.AUDIO_DATA, 1u, 0L, payload).toAudioFrame(16_000, 1)
            }
        }
        val wire = CoreAudioFrame(byteArrayOf(0, 0), 0L).toProtocolFrame(1u)
        assertThrows<IllegalArgumentException> { wire.toAudioFrame(0, 1) }
        assertThrows<IllegalArgumentException> { wire.toAudioFrame(16_000, 0) }
        assertThrows<IllegalArgumentException> { wire.toAudioFrame(16_000, 3) }
        assertThrows<IllegalArgumentException> { wire.toAudioFrame(16_000, 2) }
    }

    @Test
    fun `both conversion directions isolate mutable wire and caller buffers`() {
        val core = CoreAudioFrame(byteArrayOf(1, 0), 0L)
        val first = core.toProtocolFrame(1u)
        first.payload.fill(0)
        assertContentEquals(byteArrayOf(1, 0), core.data)
        val second = core.toProtocolFrame(2u)
        val decoded = second.toAudioFrame(24_000, 1)
        second.payload.fill(0)
        decoded.data.fill(0)
        assertEquals(core, decoded)
        assertContentEquals(byteArrayOf(1, 0), core.data)
    }
}
