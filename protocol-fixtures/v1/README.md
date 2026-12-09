# SDK-local v1 conformance vectors

`golden.txt` is consumed by both the Android transport and independent JVM server
tests. Its header describes the pipe-delimited fields. Hex is literal, little-endian
wire data with CRC32 over payload only. The audio contains PCM16 extrema, not a WAV
header; its timestamp is deliberately negative because monotonic clocks have an
arbitrary origin. The two invalid vectors must fail before exposing a message.

These vectors establish the envelope contract, not vendor compatibility, a codec
negotiation, or measured audio timing. Control payloads follow
[`docs/session-wire-format.md`](../../docs/session-wire-format.md).
