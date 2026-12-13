package ir.hfathi.sdk.client

import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.protocol.toProtocolFrame
import java.nio.charset.CharacterCodingException
import org.junit.Assert.*
import org.junit.Test

internal fun control(sequence: UInt, type: Int, body: ByteArray = byteArrayOf()) =
    ProtocolFrame(FrameType.CONTROL, sequence, 0, byteArrayOf(1, type.toByte()) + body)

class SessionCodecTest {
    @Test fun `canonical PCM uses explicit peer format and preserves metadata`() {
        val codec = BinarySessionCodec(SessionAudioFormat(48_000, 2))
        val pcm = AudioFrame.fromSamples(shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE), -55, 48_000, 2)
        assertEquals(pcm, (codec.decode(pcm.toProtocolFrame(UInt.MAX_VALUE)) as SessionMessage.Audio).frame)
        val format = SessionAudioFormat()
        assertEquals(16_000, format.sampleRate)
        assertEquals(1, format.channels)
        format.validate(AudioFrame(byteArrayOf(0, 0), 0, 16_000, 1))
        assertThrows(IllegalArgumentException::class.java) { format.validate(pcm) }
        assertThrows(IllegalArgumentException::class.java) {
            format.validate(AudioFrame(byteArrayOf(0, 0, 0, 0), 0, 16_000, 2))
        }
        for (rate in listOf(3_999, 192_001)) assertThrows(IllegalArgumentException::class.java) { SessionAudioFormat(rate) }
        for (channels in listOf(0, 3)) assertThrows(IllegalArgumentException::class.java) { SessionAudioFormat(channels = channels) }
        SessionAudioFormat(4_000, 1)
        SessionAudioFormat(192_000, 2)
    }

    @Test fun `transcripts preserve Unicode empty text and every flag combination`() {
        val codec = BinarySessionCodec()
        for (flags in 0..3) for (text in listOf("", "سلام 🌍", "a".repeat(16_381))) {
            val message = codec.decode(control(1u, 1, byteArrayOf(flags.toByte()) + text.toByteArray()))
                as SessionMessage.Transcript
            assertEquals(text, message.text)
            assertEquals(flags and 1 != 0, message.isFinal)
            assertEquals(flags and 2 != 0, message.isUser)
        }
    }

    @Test fun `supported controls and interrupt echo have explicit meanings`() {
        val codec = BinarySessionCodec()
        for ((type, message) in mapOf(2 to SessionMessage.UserStarted, 3 to SessionMessage.UserStopped,
            4 to SessionMessage.Ignored, 5 to SessionMessage.ServerAudioEnded)) {
            assertSame(message, codec.decode(control(1u, type)))
            assertThrows(IllegalArgumentException::class.java) { codec.decode(control(2u, type, byteArrayOf(0))) }
        }
        for (type in listOf(FrameType.ACK, FrameType.HEARTBEAT)) {
            assertSame(SessionMessage.Ignored, codec.decode(ProtocolFrame(type, 1u, 0, byteArrayOf())))
        }
        val interrupt = codec.interrupt(UInt.MAX_VALUE, Long.MIN_VALUE)
        assertEquals(FrameType.CONTROL, interrupt.frameType)
        assertEquals(UInt.MAX_VALUE, interrupt.sequenceNumber)
        assertEquals(Long.MIN_VALUE, interrupt.timestamp)
        assertArrayEquals(byteArrayOf(1, 4), interrupt.payload)
        assertSame(SessionMessage.Ignored, codec.decode(interrupt))
        assertThrows(VoiceError.Protocol::class.java) { codec.decode(ProtocolFrame(FrameType.ERROR, 1u, 0, byteArrayOf())) }
    }

    @Test fun `invalid envelope control and UTF8 fail without invented events`() {
        val codec = BinarySessionCodec()
        val malformed = listOf(
            byteArrayOf(), byteArrayOf(1), byteArrayOf(2, 1), byteArrayOf(1, 99),
            byteArrayOf(1, 1), byteArrayOf(1, 1, 4), byteArrayOf(1, 1, -1),
            byteArrayOf(1, 1, 0) + ByteArray(16_382), ByteArray(AudioFrame.MAX_PAYLOAD_BYTES + 1)
        )
        for (payload in malformed) assertThrows(IllegalArgumentException::class.java) {
            codec.decode(ProtocolFrame(FrameType.CONTROL, 1u, 0, payload))
        }
        assertThrows(IllegalArgumentException::class.java) {
            codec.decode(control(1u, 2).copy(checksum = 0u))
        }
        assertThrows(CharacterCodingException::class.java) {
            codec.decode(control(1u, 1, byteArrayOf(0, 0xc3.toByte(), 0x28)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            codec.decode(ProtocolFrame(FrameType.AUDIO_DATA, 1u, 0, byteArrayOf(1)))
        }
    }
}
