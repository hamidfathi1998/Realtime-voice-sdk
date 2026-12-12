# Implemented SDK specification

This describes the checked-in alpha implementation, including the local release from
task 30. Historical chapter designs and patch instructions are not proof of a runtime
feature. Public API names below use `ir.hfathi.sdk`; see [usage](sdk-usage.md) for
consumer setup and [release notes](release-notes.md) for remaining work.

## Components and ownership

```mermaid
flowchart TD
    Host[Android host / sample] --> Client[sdk-client]
    Client --> Core[sdk-core]
    Client --> Audio[sdk-audio]
    Client --> Transport[sdk-transport]
    Client --> Security[sdk-security]
    Audio --> Core
    Transport --> Core
    Transport --> Security
    Transport <-->|WSS binary messages| Server[Independent Kotlin reference server]
```

Core and security are Kotlin/JVM libraries; audio, transport and client are Android
libraries. Audio and transport are siblings. Client composes exclusive recorder,
player and transport ownership, serializes suspend operations and cleans up partial
acquisitions in reverse order. The server is an independent JVM build within the same
[Git repository](https://github.com/hamidfathi1998/Realtime-voice-sdk), not an Android
dependency or a separate Maven artifact. [ADR 0001](adr/0001-sdk-package-and-module-boundaries.md)
records the historical package/PCM decisions.

## PCM and native audio

| Contract | Implemented value |
| --- | --- |
| PCM representation | Signed 16-bit little-endian; mono or interleaved stereo; defensive buffer copying. |
| Core frame size | 1..65,536 bytes, aligned to `2 * channels`; therefore at least 2 bytes mono or 4 bytes stereo. |
| Metadata defaults | Core frame/playback: 24,000 Hz mono; recording/session: 16,000 Hz mono. Set all rates explicitly. |
| Sample/server format | 16,000 Hz mono PCM16; native sample buffers are 4,096 bytes. Server output chunks are at most 640 PCM bytes. |
| Timestamp | First sample in producer-local monotonic nanoseconds; no shared phone/server clock. |
| Recording | One capture worker/handle; partial channel-frame handling, synchronous short listener callbacks and metrics. Pause releases the handle; resume acquires a new one. |
| Playback | One worker, bounded FIFO (65,536 bytes by default), partial nonblocking native writes; Stop discards queued PCM and releases the handle. |

Native format support is queried at allocation; structural config validity does not
promise device support. Audio focus/permission/foreground policy belong to the host.
Device selection is an accepted stream preference, not confirmed hardware routing.
Effects are opt-in native AEC/NS/AGC, and may be unavailable. `PcmResampler` is a separate
bounded linear converter with no anti-alias filter or automatic session insertion.
[Audio contracts](../README.md#recording-configuration-and-platform-boundary) describe
worker shutdown, limits and the meaning of each metric.

## Binary envelope and controls

One WebSocket binary message contains exactly one envelope. Multi-byte fields are
little-endian; CRC32 covers the payload only.

| Header byte offset | Field | Width |
| --- | --- | --- |
| 0 | Type: AUDIO_DATA=1, CONTROL=2, HEARTBEAT=3, ACK=4, ERROR=5 | 1 byte |
| 1 | Sequence | UInt32, 4 bytes |
| 5 | Timestamp bits | Int64, 8 bytes |
| 13 | Payload length | Int32, 4 bytes; must be nonnegative and match remaining bytes |
| 17 | Payload CRC32 | UInt32, 4 bytes |
| 21 | Payload | Declared byte length |

`ProtocolFrame.fromBytes` validates type, exact length and CRC; it does not impose the
session's 65,536-byte payload cap. The session codec enforces that cap. The reference
server also limits an encoded/reassembled message to 65,557 bytes. Text messages
produce an invalid-frame transport error; the composed client treats that error as
terminal. CRC detects accidental corruption, not authentication; TLS supplies peer
certificate validation and transport encryption.

PCM carries no sample-rate/channel metadata on the wire. Both peers must agree out
of band. Audio/Interrupt share an outgoing sequence starting at 1 per session. The
session validates the peer's independent incoming stream with UInt serial arithmetic:
arbitrary first value, forward gaps/wrap accepted, duplicate/stale/half-range ignored.
The low-level transport does not perform application sequence validation.

[Version-1 session controls](session-wire-format.md) define strict UTF-8 transcripts,
user-speech start/stop, Interrupt and server-audio-ended. This is an SDK-local mapping;
generic `ControlMessage` models have no universal vendor codec. Injecting `SessionCodec`
changes incoming controls and Interrupt; it does not replace binary envelope/PCM framing
or provide arbitrary backend protocol negotiation. [Golden fixtures](../protocol-fixtures/v1/README.md)
are checked by both SDK and server tests.

## Delivery, liveness and recovery

- A successful send is local queue acceptance. There is no peer acknowledgment,
  persisted queue, replay, guaranteed delivery or generic acknowledgment engine.
- SDK HEARTBEAT uses an eight-byte opaque probe payload. Only an exact echo clears
  its timeout. OkHttp/Ktor WebSocket ping/pong is separate. Probe sequences are
  independent of outgoing application sequences; server output uses one sequence stream.
- Standalone transport defaults to a 30-second heartbeat interval, 10-second liveness
  timeout and five reconnect attempts with 1–32 second exponential backoff and 20% jitter.
  Explicit disconnect cancels work/clears listeners; final close shuts its scheduler.
- `DefaultRealtimeVoiceClient` treats transport errors/disconnection as terminal and
  stops its owned audio/transport. Transport recovery does not resume that application
  session. Use Stop then Start, as the sample does; no captured audio is replayed.
- Interrupt resets local playback and asks the peer to stop its producer. There are
  no turn IDs, so late bytes may still arrive. End-of-audio is a producer boundary,
  not proof that hardware playback drained.

See [transport details](transport-lifecycle.md) and [session lifecycle](session-lifecycle.md)
for callback ordering, cancellation, retry exhaustion and retained cleanup ownership.

## Security, observability and verification

The host optionally injects short-lived bearer acquisition/refresh. Tokens are held
in memory; no credential service or persistence is bundled. WSS is the default;
the sample allows user CAs only through its debug resource override. Release sample
trust is system CA only. Credentials, raw causes and transcripts should not enter logs;
the [redaction API](security-contracts.md) supplies fixed diagnostic projections.

Session event counters measure SDK delivery. Playback latency is an estimate of queued
frames, not acoustic round-trip latency; nullable telemetry means unavailable. The
reference server returns a licensed fixture or one bounded PCM capture and synthetic
controls. It provides no ASR, VAD, AI conversation or token validation.

The [CI gate](ci.md) measures the named production policy scopes, builds artifacts,
compiles instrumentation, tests local TLS/protocol recovery and verifies an isolated
minified Maven consumer. These results do not establish physical phone audio quality,
device execution or performance targets. Follow [manual device checks](local-server.md#physical-device-and-recording-procedure)
and record actual device/route/connection/commit evidence separately.
