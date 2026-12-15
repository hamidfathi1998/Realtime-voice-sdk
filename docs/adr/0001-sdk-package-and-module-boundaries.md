# ADR 0001: SDK package and module boundaries

- **Date:** 2026-12-06
- **Status:** Accepted historical decision, with implementation follow-ups below.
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
| [`:sdk-audio`](../../sdk-audio/build.gradle.kts) | Android `ir.hfathi.sdk.audio`: device/PCM/recorder contracts and eventual hardware adapters. Core dependency is now `api` (task-9 follow-up); no transport dependency. |
| [`:sdk-transport`](../../sdk-transport/build.gradle.kts) | Android `ir.hfathi.sdk.transport` and `ir.hfathi.sdk.protocol`: socket lifecycle/listeners and wire models/framing. Core dependency is now `api` (task-9 follow-up); no audio dependency or separate protocol artifact. |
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
    No Maven publication coordinates/consumer migration bridge were configured at
    task 8; current local coordinates are recorded in the task-30 follow-up below.
3. At the task-8 review baseline, the three `AudioFrame` types were **not interchangeable**:

   | Fully qualified type | Current representation |
   | --- | --- |
   | `ir.hfathi.sdk.core.models.AudioFrame` | `ByteArray data`, default 24,000 Hz/one channel, `timestampNs`; content-based byte-array equality. |
   | `ir.hfathi.sdk.audio.AudioFrame` | `ShortArray samples`, default 16,000 Hz, `timestampMs`; a separate model. |
   | `ir.hfathi.sdk.protocol.AudioFrame` | `ShortArray samples`, default 16,000 Hz, required `timestamp` and `sequenceNumber`; accepts 80/160/320/960 samples. Timestamp units are not declared by this model. |

   [`AudioFrameListener`](../../sdk-audio/src/main/java/ir/hfathi/sdk/audio/AudioFrameListener.kt)
   already imported the core frame. Task 8 deferred PCM shape/time/conversion policy;
   task 9 now unifies it as described below. The table records the historical mismatch.
   Core `VoiceError` and protocol `ErrorFrame` likewise have no automatic session-level mapping.
4. At task 8, public audio signatures exposed core through an `implementation`
   dependency. Task 9 explicitly changes both adapters' core edge to `api` for the
   shared public model. Publication/consumer-release verification remains separate.
5. If real consumers of historical packages are identified later, inventory their
   versions/signatures and assess explicit deprecated wrappers plus Kotlin/Java ABI
   tests before migration. Kotlin type aliases alone do not supply old JVM classes.
   No bridge for those historical package roots or package relocation is introduced.

## Implemented versus planned at task 8

The [release notes](../release-notes.md) summarize current capabilities.
The [transport notes](../transport-lifecycle.md) describe the work in tasks 6–7.
The core state machine, strict binary/CRC framing, standalone sequence manager and
concrete WebSocket lifecycle/frame I/O exist. Sending queues bytes; it does not run a
voice session, encode control payloads or validate sequence order automatically.

Client/recorder/device/acknowledgment/latency interfaces and message models are not
completed production engines. Android capture/playback, PCM unification, orchestration,
authentication/refresh, heartbeat and reconnect remain planned. The sample and
`isReady` anchors are scaffolding, not evidence of those capabilities. This ADR
did not implement any of them or change production behavior. PCM unification is now
implemented by the following incremental task-9 decision. Later follow-ups and the
[current implementation specification](../specification.md) supersede the remaining
task-8 status statements; this section preserves the decision's historical context.

## Task-9 follow-up: one shared PCM value

Keep `ir.hfathi.sdk.core.models.AudioFrame` as the single platform-neutral PCM
runtime type. The audio/protocol names are Kotlin import aliases, not additional
models or old JVM compatibility classes. Core stays Kotlin/JVM-only; no dependency
from core to either adapter, or between adapters, is added. The adapters expose core
with `api` because their public PCM signatures need it.

The [shared PCM contract](../audio-reference.md#shared-pcm-frame) defines signed PCM16
little-endian, positive representable sample rate, mono/stereo interleaving, monotonic
nanoseconds, defensive buffer ownership, nonempty/aligned payloads capped at 65,536
bytes, and content-based equality/hash. It retains the core 24 kHz mono defaults;
capture at another rate must supply it explicitly. Generic PCM no longer has the
old protocol-only fixed-sample-count rule. This is not hardware support validation.

Sequence ownership remains in `ProtocolFrame`/connection orchestration, not in PCM.
Explicit envelope conversions preserve the existing wire header and CRC32, mapping
PCM timestamp bits to nanoseconds. They require agreed rate/channels out of band;
no metadata is silently inferred from bytes, and no sequence manager is advanced by
conversion. Peer negotiation and actual session routing remain later work.

Compatibility is intentionally limited: valid core constructor/copy/destructuring
source calls remain usable, but invalid PCM, mutable-array identity, data-class
reflection, old audio/protocol constructors/properties and their JVM class names
are not preserved. Prefer canonical imports and the [PCM migration instructions](../audio-reference.md#shared-pcm-frame).
There is no claim of binary compatibility or an automatic conversion of legacy
timestamps with unknown units/clock origins. No mass package rename, audio engine,
resampling, recorder/player or session implementation is part of task 9.

## Task-20 follow-up: composition above the adapters

`:sdk-client` now owns `ir.hfathi.sdk.client.DefaultRealtimeVoiceClient`. It exposes
core/audio/transport through `api` because its constructor and host contract use
their public types. This supplies the orchestration boundary anticipated above:
core remains Kotlin/JVM-only and audio/transport remain siblings. No existing package
or sample application ID was renamed. At task 20 the sample did not yet consume this
module; the current sample does, as recorded below.
See [session lifecycle](../session-lifecycle.md) for the incremental runtime contract.

## Task-23 follow-up: platform-neutral security policy

`:sdk-security` adds `ir.hfathi.sdk.security` with token/refresh contracts, in-memory
expiry policy and safe diagnostic projections. It depends on coroutines, not core
or Android. Transport exposes it for its optional credential config and client for
its provider injection. Core stays independent; audio and transport remain siblings.
The host supplies a trusted credential source; no vendor token service or persistent
secret store is introduced. See [security contracts](../security-contracts.md).

## Tasks 24–30 follow-up: sample, server and local artifacts

The sample now composes `sdk-client` with native audio and transport. The independent
`reference-server/` supplies the agreed local WSS/PCM peer without becoming an Android
dependency. Transport implements SDK heartbeat and bounded reconnect; application
session resumption remains separate. Source, scripts and docs share the existing
`hamidfathi1998/Realtime-voice-sdk` repository.

All five libraries publish locally as `ir.hfathi:<module>:0.1.0-alpha`, with sources,
API docs and dependency metadata. Package roots remain `ir.hfathi.sdk`; the Maven group
is not a package relocation. A separate minified consumer verifies Gradle and POM
resolution. There is no public Maven release or promised alpha API/ABI stability.
See [usage](../sdk-usage.md) and [local release verification](../local-release.md).
