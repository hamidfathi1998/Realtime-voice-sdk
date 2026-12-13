package ir.hfathi.sdk.client

import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.VoiceError
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.protocol.calculateChecksum
import ir.hfathi.sdk.protocol.toAudioFrame
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Out-of-band PCM16 format shared by the recorder, player and peer. No implicit resampling. */
data class SessionAudioFormat(val sampleRate: Int = 16_000, val channels: Int = 1) {
    init {
        require(sampleRate in 4_000..192_000) { "Invalid session sample rate" }
        require(channels in 1..2) { "Session audio must be mono or stereo" }
    }

    fun validate(frame: AudioFrame) {
        require(frame.sampleRate == sampleRate) { "PCM rate differs from session format" }
        require(frame.channels == channels) { "PCM channels differ from session format" }
    }
}

sealed interface SessionMessage {
    data class Audio(val frame: AudioFrame) : SessionMessage
    data class Transcript(val text: String, val isFinal: Boolean, val isUser: Boolean) : SessionMessage
    data object UserStarted : SessionMessage
    data object UserStopped : SessionMessage
    data object ServerAudioEnded : SessionMessage
    data object Ignored : SessionMessage
}

/** Inject another codec for a backend with a different control-payload protocol. */
interface SessionCodec {
    fun decode(frame: ProtocolFrame): SessionMessage
    fun interrupt(sequence: UInt, timestampNs: Long): ProtocolFrame
}

/**
 * SDK-local version-1 control format, specified in docs/session-wire-format.md.
 * It is not a vendor protocol or an automatic backend negotiation.
 */
class BinarySessionCodec(private val format: SessionAudioFormat = SessionAudioFormat()) : SessionCodec {
    override fun decode(frame: ProtocolFrame): SessionMessage {
        require(frame.payload.size <= AudioFrame.MAX_PAYLOAD_BYTES) { "Session payload is too large" }
        require(calculateChecksum(frame.payload) == frame.checksum) { "Session checksum mismatch" }
        return when (frame.frameType) {
            FrameType.AUDIO_DATA -> SessionMessage.Audio(frame.toAudioFrame(format.sampleRate, format.channels))
            FrameType.CONTROL -> control(frame.payload)
            FrameType.HEARTBEAT, FrameType.ACK -> SessionMessage.Ignored
            FrameType.ERROR -> throw VoiceError.Protocol("Server reported a protocol error")
        }
    }

    private fun control(payload: ByteArray): SessionMessage {
        require(payload.size >= 2) { "Truncated session control" }
        require(payload[0] == 1.toByte()) { "Unsupported session control version" }
        return when (payload[1].toInt()) {
            1 -> {
                require(payload.size in 3..16_384) { "Invalid transcript length" }
                val flags = payload[2].toInt() and 0xff
                require(flags and 0xfc == 0) { "Unknown transcript flags" }
                val text = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(payload, 3, payload.size - 3)).toString()
                SessionMessage.Transcript(text, flags and 1 != 0, flags and 2 != 0)
            }
            2 -> emptyControl(payload, SessionMessage.UserStarted)
            3 -> emptyControl(payload, SessionMessage.UserStopped)
            4 -> emptyControl(payload, SessionMessage.Ignored) // An interrupt echo is not another user action.
            5 -> emptyControl(payload, SessionMessage.ServerAudioEnded)
            else -> throw IllegalArgumentException("Unknown session control type")
        }
    }

    private fun emptyControl(payload: ByteArray, message: SessionMessage): SessionMessage {
        require(payload.size == 2) { "Unexpected session control body" }
        return message
    }

    override fun interrupt(sequence: UInt, timestampNs: Long): ProtocolFrame =
        ProtocolFrame(FrameType.CONTROL, sequence, timestampNs, byteArrayOf(1, 4))
}
