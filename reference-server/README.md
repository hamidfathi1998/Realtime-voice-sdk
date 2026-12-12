# RVSDK Kotlin reference server

Local audio transport testing for the Android sample, inside the same Git repository.
The two modes play a public-domain spoken fixture or return a short microphone
segment unchanged. This server supplies no ASR, AI conversation or authentication
service. Its default bind address is loopback.

The server and Android modules share origin
[`hamidfathi1998/Realtime-voice-sdk`](https://github.com/hamidfathi1998/Realtime-voice-sdk).
This page owns server configuration and wire/audio limits. Use the
[local device/demo guide](../docs/local-server.md) for debug-only CA trust, USB
forwarding/removal, starting the sample, scrcpy/OBS, troubleshooting and cleanup.
See [release notes](../docs/release-notes.md) for verified tooling and pending device checks.

The independent Gradle build pins Kotlin **2.3.21**, Ktor/Netty **3.6.2**, coroutines
**1.11.0** (Ktor dependency), and JVM **17**. It uses the root Gradle **9.2.1** wrapper
without changing the Android Kotlin/plugin versions. Tests use JUnit 5.10.2 and
JaCoCo 0.8.14. Run commands below from the Git root unless a `cd` is shown.

```sh
# JAVA_HOME must point to a JDK 17 installation.
./gradlew -p reference-server check installDist
sh reference-server/scripts/setup-local-tls.sh
cd reference-server
build/install/rvsdk-reference-server/bin/rvsdk-reference-server
```

The certificate script requires `openssl`, generates a local CA and a server
certificate with `localhost` and `127.0.0.1` SANs, and writes ignored `.local/` files
with restrictive permissions. It reuses a complete setup and refuses to overwrite
an incomplete existing key setup. The default keystore password `changeit` is only
for this locally generated test key; use `RVSDK_TLS_PASSWORD` consistently in setup
and server processes to change it. Never commit `.local/` or share its private keys.
`RVSDK_TLS_DIR` can select another setup directory; also set `RVSDK_KEYSTORE` when
running the server with that directory. Tests use isolated temporary directories.

From a second terminal, at the Git root:

```sh
curl --cacert reference-server/.local/ca.pem https://localhost:8443/health
```

For the Android connection, CA installation, USB forwarding, physical-device checks
and manual recording instructions, follow [the complete setup](../docs/local-server.md).

## Configuration

Environment variables are read at startup; there is no hidden configuration service.

| Variable | Default | Meaning |
| --- | --- | --- |
| `RVSDK_MODE` | `ECHO` | `ECHO` or `REFERENCE` |
| `RVSDK_CAPTURE_MS` | `3000` | Echo window by accepted sample count, 20–5000 ms |
| `RVSDK_DELAY_MS` | `0` | Initial response delay, 0–5000 ms |
| `RVSDK_DISCONNECT_AFTER_FRAMES` | `0` | Close after this many accepted input envelopes; 0 disables, maximum 100000 |
| `RVSDK_HOST` | `127.0.0.1` | Bind interface; LAN use needs a separately tested address/certificate |
| `RVSDK_PORT` | `8443` | TLS port, 1–65535 |
| `RVSDK_KEYSTORE` | `.local/server.p12` | PKCS12 file relative to the server process directory |
| `RVSDK_TLS_PASSWORD` | `changeit` | Password used by the local TLS setup script |

Examples from `reference-server/` after building:

```sh
RVSDK_MODE=REFERENCE build/install/rvsdk-reference-server/bin/rvsdk-reference-server
RVSDK_MODE=ECHO RVSDK_CAPTURE_MS=2000 build/install/rvsdk-reference-server/bin/rvsdk-reference-server
RVSDK_DELAY_MS=1500 build/install/rvsdk-reference-server/bin/rvsdk-reference-server
RVSDK_DISCONNECT_AFTER_FRAMES=30 build/install/rvsdk-reference-server/bin/rvsdk-reference-server
```

Stop the previous process with Ctrl+C before starting another mode. Shutdown cancels
connections and clears owned audio buffers. A failed process start does not imply
the TLS endpoint is running; check `/health` and the exit status.

## Wire and audio behavior

`/voice` accepts one SDK-local v1 envelope per binary WebSocket message. The 21-byte
little-endian header and CRC32 match the SDK. Payloads are at most 65536 bytes;
encoded messages and aggregate fragments are at most 65557 bytes. Text, invalid
CRC/length/type/PCM and unsupported client controls close the connection with a
generic reason. Rate/channel metadata is agreed out of band: **16000 Hz, mono,
signed PCM16 little endian**. No WAV header is sent.

Each direction has a separate sequence stream. First input sequence may be arbitrary;
forward gaps and UInt wrap are accepted, duplicate/stale/half-range inputs ignored.
All output envelopes share one sequence starting at 1. SDK `HEARTBEAT` payloads are
echoed with the next output sequence. Ktor WebSocket ping/pong is separate and does
not satisfy the client's SDK HEARTBEAT payload-echo policy.

Both modes wait for the first valid incoming PCM before producing audio:

- **REFERENCE:** return the [licensed speech fixture](fixtures/README.md) once.
- **ECHO:** collect exactly `captureMs * 32` PCM bytes, then return that segment once.
  The final input chunk is truncated at the window boundary. Input during playback
  and after completion is discarded, preventing an automatic feedback loop. Stop
  and start a new session to capture another segment.

Output chunks contain at most 640 PCM bytes (20 ms). Each next deadline follows the
previous queue submission by its sample duration, so late scheduling does not trigger
a catch-up burst. JVM/network/hardware timing is not hard real time. End-of-audio is
control `[1,5]` after the last chunk's duration; this does not measure physical drain.
Interrupt `[1,4]` clears captured/pending audio and ends that producer. No old turn
can restart locally, but the protocol has no turn IDs and bytes already queued on the
network may still arrive. Stop/disconnect closes the session and its buffers.

At most four sessions run concurrently. Per session, reference/capture/producer PCM
is bounded by the 160000-byte segment limit; Ktor incoming/outgoing queues are bounded
to 8/1 frames and use close-on-input-overflow / suspend-on-output-backpressure.
Oversized fragmented messages are rejected before aggregate growth beyond the limit.
The server does not persist audio or log headers, tokens, transcripts or raw errors.
`/health` reports format/mode, active sessions and frame/byte/error counters only.
Counter sizes include the 21-byte envelope. A controlled disconnect is a test fault;
the standalone transport can reconnect, while the composed sample session treats
transport failure as terminal and requires explicit Stop/Start.
Received counters count reassembled binary messages before SDK validation; sent
counters measure queue submission, not peer delivery or audible playback. Error
counters cover failures handled by the session binding, not TLS handshakes or every
engine-level close that happens before a message reaches it.

## Tests and coverage

```sh
./gradlew -p reference-server check installDist
./gradlew :sdk-transport:testDebugUnitTest :sample:testDebugUnitTest :sample:assembleDebug
```

The server suite covers literal vectors shared with Android, malformed input, bounds,
sequence wrap, exact paced PCM, cancellation/Interrupt, Ktor in-memory sessions, and
a real Netty TLS socket with the same OkHttp stack used by the SDK. Raw RFC 6455
continuation frames test the real engine's aggregate message cap. TLS hostname
verification is tested with a deliberately mismatched hostname.

The `check` gate requires a nonempty **100% line/branch** result for every production
class in `ir.hfathi.rvsdk.server.policy`, including the codec, sequence validator,
configuration limits, pacing and audio state. XML/HTML reports are under
`build/reports/jacoco/test/`. `Server.kt` is the Ktor/TLS/environment/counter binding
outside this policy gate; integration tests exercise it separately. This is not
whole-SDK coverage. Physical audio quality, microphone permissions and Wi-Fi latency
need the separate manual device procedure.
