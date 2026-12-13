# SDK-local session controls, version 1

This is an explicitly defined SDK session mapping, not a claim of compatibility with
an external voice service. Inject `SessionCodec` for a peer that uses another control
format. The existing `ControlMessage`/`ControlMessageType` models are separate and
are not encoded by this codec. No new wire frame type or handshake is invented.

The [implemented envelope specification](specification.md#binary-envelope-and-controls)
defines the 21-byte little-endian `ProtocolFrame` header and payload CRC32.
`AUDIO_DATA` carries canonical signed little-endian interleaved PCM16. Rate/channels
are agreed out of band through `SessionAudioFormat`, default 16,000 Hz mono. PCM
timestamps retain monotonic nanoseconds; sequence numbers belong to the session.
Every decoded payload is capped at 65,536 bytes and its checksum is verified.

For `CONTROL`, byte 0 is version **1**, and byte 1 is the control kind:

| Kind | Direction and payload after the first two bytes | Meaning |
| --- | --- | --- |
| 1 | Incoming: one flag byte, then strict UTF-8 text | Transcript; flag bit 0 is final, bit 1 is user. All other bits must be zero. |
| 2 | Incoming: no body | User started speaking. |
| 3 | Incoming: no body | User stopped speaking. |
| 4 | Outgoing: no body; an incoming echo is ignored | Interrupt current server speech. |
| 5 | Incoming: no body | Current server audio ended. |

Transcript total payload length is 3..16,384 bytes (at most 16,381 text bytes); empty
text is valid. Invalid UTF-8, version/kind/flags, extra control bodies, malformed PCM,
checksum or length violations fail explicitly. Binary `ERROR` maps to a sanitized
protocol failure without interpreting an undocumented error body. `HEARTBEAT` and
`ACK` are ignored by this session codec. The transport implements its separate
SDK heartbeat engine; no acknowledgment engine is provided.

All incoming envelopes share one sequence stream, including ignored ACK/heartbeat
controls. First sequence is arbitrary; duplicates, stale and ambiguous half-range
values are ignored, forward gaps and UInt wrap are accepted. The transport checks the
envelope length and CRC, and the client enforces its size cap, before filtering by
sequence. Only fresh payloads reach the session codec. A malformed fresh payload
fails the session. Outgoing audio/interrupt
share a counter starting at 1 on each session; incoming validation never changes it.

This codec has no authentication exchange, negotiated sample format, turn IDs,
reconnect, application acknowledgment, or server acceptance guarantee. Actual backend
integration must implement the agreed protocol and test it with that peer.
