package ir.hfathi.sdk.protocol

/**
 * Wrap PCM bytes without altering the wire layout or consuming a sequence number.
 * The caller owns outbound sequencing (e.g. via [SequenceManager]); the wire
 * timestamp carries [AudioFrame.timestampNs] unchanged, in nanoseconds for PCM.
 * Rate/channels are not encoded in the existing header and must be agreed separately.
 */
fun AudioFrame.toProtocolFrame(sequenceNumber: UInt): ProtocolFrame = ProtocolFrame(
    frameType = FrameType.AUDIO_DATA,
    sequenceNumber = sequenceNumber,
    timestamp = timestampNs,
    payload = data
)

/**
 * Interpret an AUDIO_DATA envelope using explicitly negotiated PCM metadata. No implicit
 * resampling, clock-unit conversion, sequence validation or session routing occurs.
 * Invalid type/CRC/PCM fails with [IllegalArgumentException], without changing input.
 */
fun ProtocolFrame.toAudioFrame(sampleRate: Int, channels: Int): AudioFrame {
    require(frameType == FrameType.AUDIO_DATA) { "Only AUDIO_DATA envelopes contain PCM" }
    require(checksum == calculateChecksum(payload)) { "Payload checksum mismatch" }
    return AudioFrame(payload, timestampNs = timestamp, sampleRate = sampleRate, channels = channels)
}
