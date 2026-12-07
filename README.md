# Realtime Voice SDK

Kotlin/Android SDK under development. The canonical library package root is
`ir.hfathi.sdk`; this is not yet a complete, production-wired voice client.
See [ADR 0001: SDK packages and module boundaries](docs/adr/0001-sdk-package-and-module-boundaries.md)
for the compatibility decision and migration limits.

## Packages and modules

| Gradle module | Packages | Current boundary |
| --- | --- | --- |
| [`:sdk-core`](sdk-core/build.gradle.kts) | `ir.hfathi.sdk.core`, `ir.hfathi.sdk.core.models`, `ir.hfathi.sdk.core.statemachine` | Kotlin/JVM contracts, session models and state machine; no Android/audio/transport dependency. |
| [`:sdk-audio`](sdk-audio/build.gradle.kts) | `ir.hfathi.sdk.audio` | Android library with audio/device contracts and models; depends on core. |
| [`:sdk-transport`](sdk-transport/build.gradle.kts) | `ir.hfathi.sdk.transport`, `ir.hfathi.sdk.protocol` | Android library owning both WebSocket transport and wire framing; depends on core, not audio. |
| [`:sample`](sample/build.gradle.kts) | `ir.hfathi.realtime_voice_sdk` | Android scaffold app depending on all three libraries; its application ID is not an SDK package. |

There is no separate protocol module. Audio and transport are sibling adapters, not
dependencies of core or of each other. Their project dependencies on core currently
use `implementation`; core exposes coroutines with `api` because flows are public
contracts. Consumers using core types should depend on core explicitly.

## Implemented versus planned

This describes the exact Chapter 3 task-7 baseline reviewed by ADR 0001. Tasks 6 and
7 may be delivered as external patches: patch readiness alone does not mean those
changes have been integrated or released. Apply prerequisite patches before these docs.

- **Implemented:** core session state machine and models; `ProtocolFrame` binary
  encoding/strict decoding with CRC32; standalone `SequenceManager` ordering checks;
  and, after tasks 6–7, `OkHttpTransportManager` connection lifecycle, binary frame
  I/O and listener handling. See [transport behavior](docs/transport-lifecycle.md).
  Send success means queue acceptance, not peer delivery. Sequence validation is
  not automatically invoked by the transport.
- **Contracts/models, not complete runtime implementations:** `RealtimeVoiceClient`,
  `AudioRecorder`, `AudioDeviceManager`, `AcknowledgmentTracker`, `LatencyOptimizer`
  and control-message models. No production session orchestrator, Android capture/
  playback backend, control-payload codec or acknowledgment engine is provided.
- **Planned:** PCM-model unification, device routing, recording/playback, resampling,
  session composition, token/refresh handling, heartbeat and bounded reconnect.
  Reconnect-related configuration fields and a `HEARTBEAT` frame type do not imply
  that scheduling/recovery is implemented.
- **Known API inconsistency:** core, audio and protocol each declare a different
  `AudioFrame`. `AudioFrameListener` uses the core model; there is no automatic
  conversion between the three. The ADR records their incompatible shapes/units.
- **Sample:** displays scaffold/linkage status, not an end-to-end voice session.
  `AudioModule.isReady` and `TransportModule.isReady` only query the core anchor;
  they do not prove hardware availability, recording, or a connected WebSocket.

## Verification

Run from the repository root using the checked-in Gradle wrapper and the toolchains/
Android SDK configured by the Gradle files. Unit/contract/local WebSocket checks:

```bash
./gradlew :sdk-core:test :sdk-core:koverXmlReport :sdk-core:koverVerify \
  :sdk-audio:testDebugUnitTest :sdk-transport:testDebugUnitTest \
  :sample:testDebugUnitTest --rerun-tasks --console=plain
```

Compile instrumentation sources and build the Android artifacts:

```bash
./gradlew :sdk-audio:compileDebugAndroidTestKotlin \
  :sdk-transport:compileDebugAndroidTestKotlin :sample:compileDebugAndroidTestKotlin \
  :sdk-audio:assembleDebug :sdk-transport:assembleDebug :sample:assembleDebug \
  --rerun-tasks --console=plain
```

These include the existing [CI](.github/workflows/ci.yml) test/build checks.
Instrumentation-source compilation is **not** execution on a device. Task 8 changes
documentation only, so new-code line/branch coverage is **not applicable**; the
existing core Kover gate remains unchanged. No whole-SDK coverage or device-test
result is implied.

## Session State Machine (Chapter 2)

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Connecting
    Connecting --> Connected
    Connecting --> Disconnecting
    Connecting --> Failed
    Connected --> Listening
    Connected --> Speaking
    Connected --> Disconnecting
    Connected --> Failed
    Listening --> Speaking
    Listening --> Connected
    Listening --> Disconnecting
    Listening --> Failed
    Speaking --> Listening
    Speaking --> Connected
    Speaking --> Disconnecting
    Speaking --> Failed
    Disconnecting --> Idle
    Disconnecting --> Failed
    Failed --> Idle
    Failed --> Connecting
```

**Design notes**
- `kotlinx-coroutines-core` is exposed as `api` because `StateFlow`/`SharedFlow` are part of the public contract.
- Events use a hot `SharedFlow` without replay: events emitted with no collector are dropped (covered by tests).
- `fail()` and `reset()` intentionally bypass the transition table.
- This Chapter 2 section describes the core contract/state machine, not a concrete
  voice-session client. The broader snapshot's implementation status is listed above.
