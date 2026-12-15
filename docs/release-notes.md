# Realtime Voice SDK release notes

## 0.1.0-alpha — local artifacts

Build [the five libraries locally](local-release.md) and depend on
`ir.hfathi:sdk-client:0.1.0-alpha` from an Android API 26+ app. The Kotlin package
root is `ir.hfathi.sdk`. The alpha has no public Maven publication, signed release
or release tag. API and binary compatibility may change between builds.

The [SDK guide](sdk-usage.md) covers microphone permission, native audio, token
providers and event collection. The [sample app](sample-app.md) and [Kotlin server](local-server.md)
exercise the same 16 kHz mono PCM16 format over WSS.

## Changes in this alpha

- [Session recovery](https://github.com/hamidfathi1998/Realtime-voice-sdk/pull/18) now
  uses one socket per Start. A remote close, including code 1000, ends capture and
  playback. Call Stop to finish cleanup, then Start for fresh frame counters.
  [Standalone transport](transport-lifecycle.md) still supports bounded retries.
- [Sequence validation](https://github.com/hamidfathi1998/Realtime-voice-sdk/pull/19)
  filters stale and duplicate frames before session decoding. Invalid fresh payloads
  still fail the session.
- [Interrupt handling](https://github.com/hamidfathi1998/Realtime-voice-sdk/pull/20)
  checks for disconnects during playback reset and sending. A failed release stays
  with the client so the host can retry Stop.
- [The reference server](https://github.com/hamidfathi1998/Realtime-voice-sdk/pull/22)
  handles incoming PCM at playback deadlines without cancelling the pending receive.
- [Sample accessibility](https://github.com/hamidfathi1998/Realtime-voice-sdk/pull/23)
  uses explicit heading semantics. Robolectric checks titles and body text on
  APIs 26, 27, 28 and 35.

## Tooling baseline

| Area | Checked-in or verified version |
| --- | --- |
| Wrapper | Gradle 9.2.1 for root, server and consumer commands |
| Android Gradle daemon | Java 21 requested by `gradle/gradle-daemon-jvm.properties`; separate from `JAVA_HOME` |
| JVM bytecode/toolchains | JVM library and server toolchains 17; Android Java source/target 17 |
| CLI/server launcher | JDK 17; CI configures Temurin 17; local verification used Corretto 17.0.6 |
| Android build | AGP 9.0.0, Kotlin 2.2.10; compile SDK 36.1, build-tools 36.1.0; minSdk 26, sample/consumer targetSdk 36 |
| SDK runtime dependencies | Coroutines 1.9.0, OkHttp 4.12.0 |
| Server build/runtime | Kotlin 2.3.21, Ktor/Netty 3.6.2; resolved coroutines 1.11.0 from Ktor |
| Reports/docs | Kover 0.9.1; JaCoCo 0.8.13 in Android/security, 0.8.14 in server; Dokka 2.3.1 |
| Android host tests | Robolectric 4.14 with API 35 shadows and additional heading checks on APIs 26–28 |

Gradle bundles its own Kotlin version. Use the [version catalog](../gradle/libs.versions.toml)
for Android plugin and library versions. A clean build needs access to the configured
repositories for wrapper, toolchain and dependency downloads.

## Verification evidence

The [main CI run](https://github.com/hamidfathi1998/Realtime-voice-sdk/actions/runs/49181555850)
for [commit `35220a5`](https://github.com/hamidfathi1998/Realtime-voice-sdk/commit/35220a5efe28c42479c15fdcf655d1533f6b41a3)
produced these results. Download `rvsdk-ci-reports` from that run for the test XML,
coverage counters, lint report and consumer build reports.

| JVM suite | Tests | Failures/errors/skips |
| --- | --- | --- |
| `sdk-core` | 38 | 0 |
| `sdk-security` | 12 | 0 |
| `sdk-audio` | 123 | 0 |
| `sdk-client` | 53 | 0 |
| `sdk-transport` | 167 | 0 |
| `sample` | 25 | 0 |
| `reference-server` | 19 | 0 |
| **Total** | **437** | **0** |

- All 15 [measured production scopes](ci.md#coverage-scopes) reached 100% line and
  branch coverage. The scope definitions list the excluded framework and adapter code.
- [Sample lint](sample-app.md#sample-lint-review) reported **0 errors and 24 warnings**.
  CI counted one target SDK notice, three Android Gradle plugin notices and 20
  dependency version notices.
- Android debug builds, instrumentation compilation and the server distribution passed.
  The [independent R8 consumer](local-release.md#publish-and-inspect) verified all
  five artifacts using Gradle metadata and again using POM-only resolution.
- [Local WSS checks](ci.md#commands) passed for ECHO, REFERENCE, heartbeat and
  standalone reconnect. The [client stress test](../sdk-client/src/test/java/ir/hfathi/sdk/client/SessionStressTest.kt)
  exercised 100 Start/Stop cycles and 20 interrupts with fake adapters.
- In the separate [30-minute streaming run](streaming-soak.md), 476 sessions
  returned 35,799,008 verified PCM bytes. Both servers finished with zero active
  sessions and zero errors. Audio stayed in memory throughout the run.

### Kotlin examples

A separate Android debug build compiled `EchoSession` from the [README](../README.md),
`VoiceSession` from the [SDK guide](sdk-usage.md#compose-compatible-adapters) and
both [audio examples](audio-reference.md) against the five local Maven artifacts.
The PCM example also ran on JDK 17 and verified that decoding returned the original
frame. The Android examples still need a microphone and speaker check on a phone.

## Android device checks

The debug build at `35220a5` passed six instrumentation tests on the Genymotion
Phone emulator running Android 15 (API 35). These tests ran separately from CI.

| Suite | Passed | What it exercised |
| --- | ---: | --- |
| [Sample](../sample/src/androidTest/java/ir/hfathi/realtime_voice_sdk/SampleScreenSmokeTest.kt) | 2 | Package context and disconnected UI across recreation with missing or invalid configuration |
| [Audio](../sdk-audio/src/androidTest/java/ir/hfathi/sdk/audio/DeviceDiscoverySmokeTest.kt) | 3 | Package context, unique input/output IDs and registering and removing a device listener |
| [Transport](../sdk-transport/src/androidTest/java/ir/hfathi/sdk/transport/ExampleInstrumentedTest.kt) | 1 | Package context |

The Gradle host logged a Netty `DefaultPromise$1` class loading error during gRPC
shutdown. The audio and transport XML reports had zero failures, errors or skips.
Running the same four tests directly with `AndroidJUnitRunner` passed without the
host error. To run the suites on a connected test device, use the following command.

```sh
./gradlew :sample:connectedDebugAndroidTest :sdk-audio:connectedDebugAndroidTest \
  :sdk-transport:connectedDebugAndroidTest
```

**Physical audio and demo pending.** The emulator checks did not open a microphone
or play audio. Physical capture, speaker quality, Bluetooth and USB routes, recovery
on a phone and acoustic latency still need a [device run](local-server.md#physical-device-and-recording-procedure).
No recorded demo is available.

## Known limitations and roadmap

| Current limitation | Follow-up work |
| --- | --- |
| The reference server returns fixture/loopback PCM and synthetic controls. | A real backend integration must supply ASR/VAD/AI, authentication and an agreed protocol. |
| Transport recovery does not resume the composed application's session. Errors stop owned audio/transport; the sample requires Stop/Start. | Define application-session resumption, token refresh during reconnect and peer state semantics before promising continuity. |
| Sends/`ServerAudioChunk` establish local queue acceptance, without acknowledgment or PCM replay. | Implement delivery/acknowledgment policy only with matching peer semantics; do not replay stale speech implicitly. |
| The local codec has no turn IDs or negotiated format. Interrupt cannot identify old audio arriving later. | Agree turn/cancellation and format negotiation with a real peer. |
| Recorder/player worker failures expose adapter `lastError` but have no asynchronous error callback in their contracts. | Define propagation before promising immediate session failure on every native worker error. |
| Native format/effects/routes depend on the device; audio focus and foreground permission policy belong to the host. | Run the documented physical-device matrix and implement host policy for the target app. |
| Linear sample conversion has no anti-alias filter and is not inserted automatically. | Assess a filtered converter and explicit resampling/clock policy if required. |
| Playback queue latency is an estimate; no acoustic latency/quality benchmark exists. | Measure with a shared timing/signal reference and state the method and route. |
| Tokens cache only in memory; no vendor issuer, persistence or live-session refresh is provided. | Integrate application-owned short-lived credential acquisition without bundling provider secrets. |
| Local artifact/R8 verification covers the exercised public API use, not full binary compatibility. | Review versioning, licensing, supported consumer matrix, ABI checks and signing/publication before a public release. |

`AcknowledgmentTracker`, `LatencyOptimizer` and standalone control-message models are
contracts/models rather than complete engines. API aliases do not provide old JVM
classes. See [PCM migration](audio-reference.md#shared-pcm-frame) and
[ADR 0001](adr/0001-sdk-package-and-module-boundaries.md).

## Reproduce a local release

1. Check out the revision you intend to test. Use the [CI commands](ci.md#commands)
   to build the Android modules and server and verify both WSS modes.
2. [Publish into an isolated Maven directory](local-release.md#publish-and-inspect)
   and run both consumer builds. Inspect `verification/consumer/build/reports/local-release/`
   for resolved versions, artifact checks and the minified APK result.
3. Run the [Android sample](sample-app.md) on the intended device. Record the build,
   route, connection, duration and observed behavior using the [device procedure](local-server.md#physical-device-and-recording-procedure).
