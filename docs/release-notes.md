# Alpha release notes and review checklist

## 0.1.0-alpha — local artifacts

This version is available through Maven Local. No public Maven release, signed artifact
release or release tag is configured. The package root is `ir.hfathi.sdk`; Maven
coordinates are `ir.hfathi:<module>:0.1.0-alpha`. API and binary compatibility may change.

The accepted implementation through task 30 is on `main` at merge commit
[`5f82af8`](https://github.com/hamidfathi1998/Realtime-voice-sdk/commit/5f82af87e26fd563fc20b1374e5921ebd5ad7a5d).
[PR #14](https://github.com/hamidfathi1998/Realtime-voice-sdk/pull/14) merged local
publication/consumer verification with a successful
[CI run](https://github.com/hamidfathi1998/Realtime-voice-sdk/actions/runs/49023642626).
This documentation task updates usage/specification and acceptance guidance without
changing executable SDK, sample or server behavior.

The alpha includes native PCM capture/playback, device preferences, metrics, optional
native audio effects, bounded linear resampling, client resource ownership and duplex
session routing, token-provider injection, TLS WebSocket framing/heartbeat/reconnect,
a permission-aware sample and a local Kotlin fixture/echo server. Five locally published
modules include binaries, sources, Dokka API docs and transitive dependency metadata.
An independent Android consumer checks artifact resolution and R8 compatibility.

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
| Android host tests | Robolectric 4.14 with SDK-35 shadows where configured; no physical device result |

These are a reproducible baseline, not a compatibility matrix for every JDK, AGP,
Android device or native format. Gradle's bundled Kotlin version is not the SDK's
Kotlin plugin version. Wrapper/toolchain provisioning and dependency resolution need
access to their configured repositories, or a populated local cache.

## Verification evidence

The task-31 local regression against the task-30 code used `--rerun-tasks` and passed:

| JVM suite | Tests | Failures/errors/skips |
| --- | --- | --- |
| `sdk-core` | 38 | 0 |
| `sdk-security` | 12 | 0 |
| `sdk-audio` | 123 | 0 |
| `sdk-client` | 47 | 0 |
| `sdk-transport` | 167 | 0 |
| `sample` | 21 | 0 |
| `reference-server` | 19 | 0 |
| Total | 427 | 0 |

All named line/branch policy scopes passed their 100% gates. The exact scope/exclusion
definitions and report locations are in [CI and measured coverage](ci.md); this does
not mean every framework/third-party or SDK class has a 100% measurement. Android
debug builds, sample lint (0 errors, 28 warnings), instrumentation-source compilation
and the independent server `check installDist` also passed.

Documentation checks validated local file links/heading anchors, code-fence balance
and formatting. The complete `VoiceSession` example in [SDK usage](sdk-usage.md) was
compiled in the independent consumer against Maven artifacts, with generated class
files verified. ECHO/REFERENCE PCM/events and real WSS heartbeat/reconnect scripts
were also rerun successfully during this documentation task.

Task-30 acceptance additionally passed publication/inspection of all five artifacts,
R8 consumer builds with Gradle metadata and POM-only resolution, documented server
startup/verified-TLS health, ECHO/REFERENCE PCM/events and real WSS heartbeat/reconnect
checks. [Local release verification](local-release.md) and [CI commands](ci.md#commands)
give the reproduction commands; generated reports remain under the builds' `reports/`
directories and CI uploads them as `rvsdk-ci-reports`.

Physical-device instrumentation execution, native microphone/speaker quality,
Bluetooth/USB route behavior, a sustained acoustic run, measured end-to-end latency
and a recorded demo remain pending. No Android device was connected for these local
acceptance runs. MockWebServer, Robolectric, in-memory PCM and TLS engine checks do
not establish those results. Use the [manual device/evidence procedure](local-server.md#physical-device-and-recording-procedure)
and record actual model/API, commit, route, connection and observations.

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
classes: see [PCM migration](../README.md#shared-pcm-frame) and
[ADR 0001](adr/0001-sdk-package-and-module-boundaries.md).

## Review and merge plan

1. Review this documentation change against `main`: actual packages, client/token
   signatures, PCM defaults, TLS resources, daemon/toolchain pins and server options
   must match the linked source. Verify local links/anchors and compile the complete
   composition example against the locally published artifacts.
2. Require the full [CI gate](ci.md), scoped coverage and builds. Verify
   [local publication/consumer checks](local-release.md) and headless WSS separately
   from the pending manual device procedure; do not turn an unrun check into a pass.
3. Merge the documentation PR into `main` only after review and CI acceptance. This
   task prepares that PR; branch integration/final handoff tasks 32–33 remain separate.
   The current workflow starts each next task only after the preceding PR has merged.
4. Before later integration or handoff, inspect the original `RVSDK` worktree's status
   and existing history. It contains independent tracked/untracked user changes at
   this review point. Preserve them; this documentation task does not switch, stash,
   reset or merge that worktree. Reconcile older integration-card branch names with
   the current `main`/PR workflow before executing a merge plan there.
5. A public release or demo upload requires its own accepted result: actual device
   evidence, accurate release claims and reviewed artifacts. Local Maven publication
   and preparation of an MP4 do not publish either one.
