# ADR 0001: SDK package and module boundaries

- **Date:** 2026-12-06
- **Status:** Proposed for review; documentation-only, no package/API migration.
- **Review baseline:** task-7 tree `68312b9450c59f3d8e9f4a97cabf34fc182c2ec3`,
  after the task-6 and task-7 patches in order. Temporary patch application for review
  is not scheduled integration, a release, or a future commit SHA.

## Context and evidence

Task 8 names three competing SDK namespaces. Compare them against package/import
declarations, Gradle configuration and sample consumers, not chapter numbering:

| Name | Evidence in this snapshot | Decision |
| --- | --- | --- |
| `ir.hfathi.sdk.*` | Actual library declarations and sample imports. | Keep as the canonical SDK root. |
| `ir.hfathi.realtime.*` | Older chapter namespace cited by task 8; no matching checked-in declarations or reachable Git-history diff. | Historical prose, not a supported import/compatibility package. |
| `com.voice.sdk` | Specification namespace cited by task 8; no matching checked-in package or reachable Git-history diff. | Design reference, not an implemented SDK root or Maven coordinate. |
| `ir.hfathi.realtime_voice_sdk` | Actual sample namespace, application ID and instrumentation assertion. | Keep the app identity separate; it is not `ir.hfathi.realtime.*`. |

The full older chapter text/specification is not checked in or attached to task 8.
This is a comparison of the board's namespace references with actual repository
evidence, not a claimed API-by-API review of unavailable documents. The repository
supplies no historical published-artifact evidence, compatibility guarantee, bridge
package or type alias.

## Decision and boundaries

Retain existing fully qualified library names under **`ir.hfathi.sdk`**. Moving to
either prose namespace would break current Kotlin/Java imports and JVM class names
without an established compatibility benefit. This choice preserves today's names;
it does not promise that the alpha API is otherwise stable.

| Module | Ownership and dependency policy |
| --- | --- |
| [`:sdk-core`](../../sdk-core/build.gradle.kts) | Platform-neutral `ir.hfathi.sdk.core`, `ir.hfathi.sdk.core.models`, `ir.hfathi.sdk.core.statemachine`: host contract, state/events/errors, state machine. Exposes coroutines via `api`; no Android or adapter dependencies. |
| [`:sdk-audio`](../../sdk-audio/build.gradle.kts) | Android `ir.hfathi.sdk.audio`: device/PCM/recorder contracts and eventual hardware adapters. Currently `implementation(project(":sdk-core"))`; no transport dependency. |
| [`:sdk-transport`](../../sdk-transport/build.gradle.kts) | Android `ir.hfathi.sdk.transport` and `ir.hfathi.sdk.protocol`: socket lifecycle/listeners and wire models/framing. Currently `implementation(project(":sdk-core"))`; no audio dependency or separate protocol artifact. |
| [`:sample`](../../sample/build.gradle.kts) | Android app consuming all three modules, not a library API or orchestration implementation. Keep its existing application ID. |

Compose audio and transport through a future orchestration layer rather than making
core depend on Android adapters or coupling the adapters to one another. No new
module, dependency edge or implementation is added by this decision. Internal
connection seams in `OkHttpConnectionFactory.kt` are not host-facing API.

## Compatibility and migration implications

1. New SDK documentation/examples should use the actual canonical types, e.g.
   `ir.hfathi.sdk.core.RealtimeVoiceClient`, `ir.hfathi.sdk.transport.TransportManager`
   and `ir.hfathi.sdk.protocol.ProtocolFrame`. Do not mechanically replace a root in
   historical snippets and assume constructors, behavior or models match.
2. Do not mass-rename source directories, JVM names, Android namespaces/application
   IDs or reflection/serialization references. Package names, Android app identity,
   publication coordinates and wire format are separate compatibility surfaces.
   No Maven publication coordinates/consumer migration bridge are configured here.
3. The three `AudioFrame` types are **not interchangeable**:

   | Fully qualified type | Current representation |
   | --- | --- |
   | `ir.hfathi.sdk.core.models.AudioFrame` | `ByteArray data`, default 24,000 Hz/one channel, `timestampNs`; content-based byte-array equality. |
   | `ir.hfathi.sdk.audio.AudioFrame` | `ShortArray samples`, default 16,000 Hz, `timestampMs`; a separate model. |
   | `ir.hfathi.sdk.protocol.AudioFrame` | `ShortArray samples`, default 16,000 Hz, required `timestamp` and `sequenceNumber`; accepts 80/160/320/960 samples. Timestamp units are not declared by this model. |

   [`AudioFrameListener`](../../sdk-audio/src/main/java/ir/hfathi/sdk/audio/AudioFrameListener.kt)
   already imports the core frame. PCM shape, time units, sample rate and conversion
   policy require the later unification review; no alias/conversion is introduced here.
   Core `VoiceError` and protocol `ErrorFrame` likewise have no automatic session-level mapping.
4. Public audio signatures expose core types despite an `implementation` dependency.
   Hosts using those types should depend explicitly on `:sdk-core`. Before publishing,
   audit API/implementation exposure and consumer compilation in a separate task;
   this documentation does not silently change the dependency graph.
5. If real consumers of historical packages are identified later, inventory their
   versions/signatures and assess explicit deprecated wrappers plus Kotlin/Java ABI
   tests before migration. Kotlin type aliases alone do not supply old JVM classes.
   No such compatibility layer or package relocation exists in this patch.

## Implemented versus planned

The [README status](../../README.md#implemented-versus-planned) is the snapshot's
capability summary; [transport notes](../transport-lifecycle.md) define tasks 6–7.
The core state machine, strict binary/CRC framing, standalone sequence manager and
concrete WebSocket lifecycle/frame I/O exist. Sending queues bytes; it does not run a
voice session, encode control payloads or validate sequence order automatically.

Client/recorder/device/acknowledgment/latency interfaces and message models are not
completed production engines. Android capture/playback, PCM unification, orchestration,
authentication/refresh, heartbeat and reconnect remain planned. The sample and
`isReady` anchors are scaffolding, not evidence of those capabilities. This ADR
does not implement any of them or change production behavior.
