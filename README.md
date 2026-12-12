# Realtime Voice SDK

<p align="left">
 <a><img src="docs/Android_voice_SDK_architecture_d…_e6c5eb1c.jpg"></a>
</p>
Kotlin/Android SDK under development. The canonical library package root is
`ir.hfathi.sdk`; this is not yet a complete, production-wired voice client.
See [ADR 0001: SDK packages and module boundaries](docs/adr/0001-sdk-package-and-module-boundaries.md)
for the compatibility decision and migration limits.

## Packages and modules

| Gradle module | Packages | Current boundary |
| --- | --- | --- |
| [`:sdk-core`](sdk-core/build.gradle.kts) | `ir.hfathi.sdk.core`, `ir.hfathi.sdk.core.models`, `ir.hfathi.sdk.core.statemachine` | Kotlin/JVM contracts, session models and state machine; no Android/audio/transport dependency. |
| [`:sdk-audio`](sdk-audio/build.gradle.kts) | `ir.hfathi.sdk.audio` | Android library with audio/device contracts and models; depends on core. |
| [`:sdk-transport`](sdk-transport/build.gradle.kts) | `ir.hfathi.sdk.transport`, `ir.hfathi.sdk.protocol` | Android library owning WebSocket transport and wire framing; depends on core/security, not audio. |
| [`:sdk-client`](sdk-client/build.gradle.kts) | `ir.hfathi.sdk.client` | Android composition over core, audio, transport and security; owns lifecycle, bounded duplex PCM routing and session events. |
| [`:sdk-security`](sdk-security/build.gradle.kts) | `ir.hfathi.sdk.security` | Kotlin/JVM token/refresh contracts, in-memory expiry policy and diagnostic redaction; no Android or adapter dependency. |
| [`:sample`](sample/build.gradle.kts) | `ir.hfathi.realtime_voice_sdk` | Permission-aware Android session controls using the client and native adapters; its application ID is not an SDK package. |

There is no separate protocol module. Audio and transport are sibling adapters, not
dependencies of core or of each other. Both expose their core dependency with `api`
because their public signatures use the shared PCM model; core similarly exposes
coroutines because flows are public contracts. Core remains pure Kotlin/JVM.

## Implemented versus planned

This describes task 26 on top of the ordered task-6 through task-25 patch chain. Patch
readiness alone does not mean changes have been integrated or released. Apply
prerequisite patches in order before this incremental change.

- **Implemented:** core session state machine and models; `ProtocolFrame` binary
  encoding/strict decoding with CRC32; standalone `SequenceManager` ordering checks;
  and, after tasks 6–7, `OkHttpTransportManager` connection lifecycle, binary frame
  I/O and listener handling. See [transport behavior](docs/transport-lifecycle.md).
  Send success means queue acceptance, not peer delivery. Sequence validation is
  not automatically invoked by the transport. Task 9 adds one immutable PCM model
  in core, signed PCM16 conversions and explicit PCM/wire-envelope conversion.
  Task 10 adds validated recording settings and an injectable, low-level Android
  `AudioRecord` adapter/factory; it does not add a capture loop or recorder engine.
  Task 11 adds the `AndroidAudioRecorder` lifecycle and bounded capture worker.
  Task 12 adds canonical PCM-frame delivery, listener removal and recording metrics.
  Task 13 adds Android input/output device discovery through an injectable provider.
  Task 14 adds live-stream device preferences, change observation and unplug fallback.
  Task 15 adds validated playback settings and a low-level injectable AudioTrack factory.
  Task 16 adds a bounded FIFO playback worker and deterministic player lifecycle.
  Tasks 17–19 add native playback telemetry, bounded streaming resampling and
  volume/mute plus opt-in native effect ownership. Task 20 adds session lifecycle composition.
  Task 21 adds bounded duplex PCM routing, sequence ownership, transcript/speech events
  and playback interruption using an explicit, injectable session codec.
  Task 22 adds startup cancellation, runtime transport-loss cleanup and concurrent-call recovery.
  Task 23 adds injectable token/refresh policy, bearer headers, safe diagnostic projections
  and measured security-boundary coverage. See [security contracts](docs/security-contracts.md).
  Task 27 adds an injectable SDK HEARTBEAT scheduler and bounded reconnect with jitter;
  WebSocket ping/pong remains an independent OkHttp mechanism.
- **Contracts/models, not complete runtime implementations:**
  `AcknowledgmentTracker`, `LatencyOptimizer` and control-message
  models. The standalone control-message model has no generic codec; the client has
  a documented SDK-local session-control codec, not a vendor backend protocol.
  No acknowledgment engine is provided.
- **Planned:** vendor credential service and application-session resumption. The
  transport heartbeat/reconnect policy does not replay audio or acknowledge delivery.
- **PCM migration:** audio/protocol `AudioFrame` imports now alias the core type,
  not separate runtime models. Old constructors/properties and JVM classes are not
  retained; see the shared contract below and ADR 0001's task-9 follow-up.
- **Sample:** validates a TLS server address, requests microphone consent and exposes
  Start/Stop/Interrupt using `DefaultRealtimeVoiceClient`. Status follows the SDK;
  no connection is simulated. Run the bundled reference server separately for local checks.
  Task 26 adds bounded partial/final transcript display, SDK event/audio counters,
  error-specific recovery advice and single-owner subscriptions across recreation.
  See [sample setup and lifecycle](docs/sample-app.md). Fixture controls are synthetic;
  the reference server does not generate transcripts. `AudioModule.isReady` and `TransportModule.isReady` are
  linkage anchors, not runtime connection or hardware checks.

## Local reference server

The independent [Kotlin/Ktor reference server](reference-server/README.md) lives in
this repository beside the Android modules. It supports paced reference speech and
bounded microphone echo over the SDK-local binary WSS protocol. Follow
[local TLS, USB setup and manual device checks](docs/local-server.md). Its existence
does not imply ASR/AI conversation, measured physical audio quality or client reconnect.

## Shared PCM frame

The canonical type is `ir.hfathi.sdk.core.models.AudioFrame`. Audio listeners, client
events and transport conversions use that same value:

- Signed 16-bit **little-endian** PCM, two bytes per sample. Stereo is interleaved
  left/right. `toSamples()` / `AudioFrame.fromSamples(...)` are lossless, not codecs,
  resamplers, channel mixers or platform audio engines.
- Positive `sampleRate` in samples/second/channel; `channels` is 1 or 2. Core defaults
  remain **24,000 Hz, mono**. These are representable metadata, not hardware support
  promises. Recording defaults are still 16,000 Hz: adapters must pass the actual
  configured capture/playback rate explicitly, not rely on the core default.
- Nonempty payload, at most **65,536 bytes**, aligned to `2 * channels`. Thus mono
  has at least two bytes and stereo at least four. The old protocol-only
  80/160/320/960-sample restriction is removed; this bound is for one PCM value,
  not a new limit on all `ProtocolFrame` messages. Split larger PCM chunks upstream.
  `samplesPerChannel` counts complete channel frames, not interleaved samples.
- `timestampNs` marks the first sample in **monotonic nanoseconds**. The default is
  `System.nanoTime()`, whose arbitrary origin may be negative. Compare timestamps
  only in the same clock domain; zero/negative values are not missing-value markers.
  This is neither wall-clock time nor an automatic milliseconds conversion.
- Construction, `data`, `toSamples()`, `copy()` and destructuring isolate mutable
  buffers. Equality/hash include byte contents, timestamp, rate and channels.
- PCM owns **no sequence number**. The caller supplies a sequence when wrapping an
  `AUDIO_DATA` envelope, normally from its connection's `SequenceManager`.
  `toProtocolFrame(sequenceNumber)` preserves timestamp bits as nanoseconds for
  this PCM mapping, copies PCM and computes CRC32 without changing the 21-byte wire
  header. `toAudioFrame(sampleRate, channels)` requires explicit out-of-band metadata
  and validates type, checksum and PCM bounds. It does not validate sequence order.
  The header does not encode rate/channels; peers must agree on format and timestamp
  units. Other frame types' timestamp interpretation is unchanged.

```kotlin
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.protocol.SequenceManager
import ir.hfathi.sdk.protocol.toAudioFrame
import ir.hfathi.sdk.protocol.toProtocolFrame

val sequences = SequenceManager() // owned by the connection, not by each PCM chunk
val pcm = AudioFrame.fromSamples(shortArrayOf(1, -1), timestampNs = 0L,
    sampleRate = 16_000, channels = 1)
val wire = pcm.toProtocolFrame(sequences.nextSequenceNumber()).toBytes()
val received = ProtocolFrame.fromBytes(wire).getOrThrow().toAudioFrame(16_000, 1)
check(pcm == received)
```

Migration: prefer the canonical core import. `ir.hfathi.sdk.audio.AudioFrame` and
`ir.hfathi.sdk.protocol.AudioFrame` are Kotlin type aliases only, **not** old Java/JVM
binary compatibility classes. Migrate `samples` constructors to `fromSamples`, and
use `data` / `toSamples()` instead of `samples`. Legacy audio `timestampMs` needs an
explicit, overflow-checked unit/clock-domain conversion by the caller; legacy
protocol `timestamp` had no declared unit, so do not assume it was milliseconds.
Move protocol `sequenceNumber` to the envelope. Empty/odd/partial-channel/oversize
chunks that were previously accepted by some models now fail validation. The core
constructor order, `copy` and four destructuring components remain source-compatible
for valid PCM; array identity/mutation and data-class reflection are not preserved.

## Recording configuration and platform boundary

`RecordingConfig` construction and `copy` throw `IllegalArgumentException` for an
invalid shape: rate outside **4,000..192,000 Hz**, channels other than explicit
`CHANNEL_IN_MONO` / `CHANNEL_IN_STEREO`, non-PCM16 encoding, or a nonpositive,
over-**1,048,576-byte**, or incomplete-channel-frame buffer. `channelCount` is 1 or 2.
Defaults remain 16,000 Hz mono PCM16, 2,048 bytes. These bounds express this adapter's
contract, not a promise that a device supports every rate/source.

`AudioRecordFactory` accepts an `AudioRecordPlatform` fake or defaults to the Android
implementation. `create(config)` checks `AudioRecord.getMinBufferSize` before any
native allocation. Nonpositive results mean unsupported format; query/allocation
exceptions become failed `Result`s with `VoiceError.AudioHardware` and original
causes. A requested buffer below the device minimum fails with
`IllegalArgumentException`, without rounding or allocation. Source IDs are forwarded
unchanged; Android may reject an unavailable/privileged source during construction.
Even a positive minimum is not a guarantee that a microphone can initialize.

The **host app** must declare `android.permission.RECORD_AUDIO` in its manifest,
obtain runtime consent, and handle revocation. The SDK does not prompt, grant or
check via an Activity. A constructor `SecurityException` becomes an explicit
permission-related hardware failure retaining its cause; later adapter exceptions
propagate to the owner. No permission or real hardware behavior is established by
the JVM tests.

Creation never starts capture. Success transfers an initialized `AudioRecordAdapter`
to the caller; failed initialization attempts release once, with any cleanup failure
suppressed on the reported hardware error. The successful owner must serialize
calls, handle failures, and stop/release the handle. Its low-level start/blocking
read/stop/release methods delegate to Android; partial/zero reads and negative error
codes are preserved. Read offsets/counts are **Short samples**, while config buffer
capacity is **bytes**. The native buffer cap is separate from `AudioFrame`'s
65,536-byte per-chunk cap; no frames, timestamps or sequences are produced here.

`AndroidAudioRecorder(config, factory)` now implements the `AudioRecorder` lifecycle:

- `start` requires idle; `pause` requires recording; `resume` requires paused.
  Repeated/invalid transitions fail with `IllegalStateException`. `stop` is idempotent
  and resets paused to idle. A successful stop/close is restartable, not a terminal
  disposal of the recorder object.
- Exactly one worker/handle exists at a time. Pause stops, joins and releases the
  current capture; resume allocates a **new** handle/thread. It is not gapless capture.
  Blocking reads use a reusable array capped at 65,536 PCM bytes, independent of the
  native ring buffer. Zero reads yield; invalid counts/native errors end the run.
- Stop cancels before unblocking reads; the worker releases the handle once, including
  asynchronous read failures. Native start/stop/release failures retain causes and
  suppressed cleanup errors. `lastError` exposes asynchronous failure and resets on
  the next start/resume attempt. Host permission revocation is not silently retried.
- Shutdown waits at most one second. If a broken platform read ignores stop and
  interruption, shutdown fails and retains the handle until that read exits; no new
  capture may start meanwhile. It never force-releases an in-use handle. Interrupted
  callers retain their interrupt flag. Capture-thread reentrant shutdown does not
  self-join; release follows when that callback/read returns.

Captured PCM now reaches the sole `AudioFrameListener` synchronously on the capture
thread, with no dispatch queue. `setAudioListener(null)` removes it; setting another
replaces it, and assigning the same listener does not register duplicates. Stop/close
and asynchronous run failure clear it; pause preserves it for resume. Removal/stop
are callback barriers: an external caller waits for an in-flight callback to finish,
then no later callback to that listener may begin. Listeners must be short and
nonblocking; the one-second **worker join** bound cannot bound arbitrary consumer
code holding the callback lock or an uncooperative native `stop` call. Reentrant
stop/removal/metric inspection on the capture thread is supported.

Each positive read delivers all available complete mono/stereo channel frames, up
to 65,536 bytes, as an immutable little-endian PCM16 `AudioFrame`. Partial stereo
reads retain one sample across reads, including zero reads; a terminal unpaired
sample is discarded, never paired with a new recording after pause/restart. Stale
reads returning after cancellation produce neither frames nor statistics. Timestamps
use a monotonic start/resume anchor plus the chunk's per-channel sample offset;
they are not hardware timestamps, Unix time, or measured input latency. Sequence
numbers remain transport/session responsibilities.

`getMetrics()` returns a synchronized immutable snapshot. Every valid `start` attempt
resets it, `resume` accumulates, and stop/pause/error retain it for inspection:

- `totalSamplesRead`: accepted interleaved Short values, including a terminal partial
  stereo sample; not bytes or per-channel sample count.
- `averageAmplitude` / `peakAmplitude`: mean absolute / peak PCM magnitude divided
  by 32768, in [0,1]; `Short.MIN_VALUE` correctly gives 1. Silence/empty history is 0.
- `recordingDurationMs`: complete captured channel frames / sample rate, floored to
  milliseconds; excludes pauses/wall time and includes undelivered complete chunks.
- `droppedFrames`: one per complete chunk with no listener or whose listener throws
  an `Exception`, plus one per incomplete tail discarded at release. Consumer
  exceptions do not kill capture. This does **not** measure native-driver overruns,
  network loss or exact real-time deadlines. A slow listener applies back-pressure.

This is not yet an end-to-end streaming/session engine. Effect hints do not enable
AEC/noise suppression.
JVM fake and Robolectric SDK-35 shadow tests
exercise the platform boundary without opening a microphone; device tests must be
run separately for real permissions, formats and hardware behavior.

## Playback configuration and platform boundary

`PlaybackConfig` defaults to **24,000 Hz, explicit mono output, signed PCM16,
2,048 bytes**. Construction/copy rejects rates outside 4,000..192,000 Hz, non-mono/
stereo output masks, other encodings, and nonpositive, over-1,048,576-byte or incomplete
channel-frame buffers. `channelCount` is 1 or 2; native buffer capacity is independent
of the shared PCM model's 65,536-byte per-chunk cap.

`AudioTrackFactory(platform)` accepts an injected `AudioTrackPlatform`, or defaults to
Android. It queries `AudioTrack.getMinBufferSize` before allocation; nonpositive values
mean unsupported format, and a requested buffer below the platform minimum fails
without rounding/allocation. Device/native support is not implied by structurally
valid settings or a positive minimum. Query/allocation/initialization errors return
failed `Result`s with hardware errors retaining causes. Uninitialized or state-query
failing allocations release once; release errors are suppressed on the primary error.

Success transfers an initialized, **unstarted** `AudioTrackAdapter` to the caller,
which owns serialization and eventual release. The Android boundary uses the stable
`STREAM_MUSIC` / `MODE_STREAM` constructor available across minSdk 26+, not an
unverified low-latency/direct/offload configuration. It does not open a microphone,
request audio focus, negotiate a route or promise hardware latency. Playback audio
focus and application policy remain the host's responsibility.

Low-level play/pause/stop/flush/release delegate directly; later operation exceptions
propagate to the owner. Writes are explicitly **nonblocking**, with offsets, counts
and results measured in scalar Short samples, not bytes. Partial/zero writes and
negative Android codes are preserved. The adapter does not retry, queue, copy queued
audio or resample; a positive write means native acceptance,
not audible playback. Optional native telemetry supplies playback-head/underrun readings. JVM fakes and SDK-35 Robolectric
shadows do not establish real speaker output, device support or focus/routing behavior.

`AndroidAudioPlayer(config, factory, bufferCapacityBytes)` implements `AudioPlayer`.
The owned PCM16 FIFO defaults to 65,536 bytes, is bounded to at most 1,048,576 bytes,
and includes an in-flight partially written chunk in its occupancy. `write(frame)`
accepts a whole immutable frame or fails without accepting it. A full queue applies
explicit back-pressure: retry later or supply smaller frames; there is no silent
eviction, unbounded queue, or blocking producer. Format must match configured rate
and mono/stereo channels. Queue acceptance does not establish native/audible playback.

One worker retries partial/zero nonblocking native writes in order; zero writes wait
rather than spin. An empty queue parks the worker. Pause preserves queued PCM and
the native handle; resume continues its exact offset. Writes are rejected before
start, while paused, during shutdown and after stop. Stop discards queued PCM, then
stops, flushes and releases the native handle exactly once. Failed writes/transitions
also clean up, retaining primary/suppressed errors in `lastError`. Restart allocates
a new handle. Concurrent calls are serialized. The one-second worker join deadline
does not bound a broken supposedly nonblocking adapter holding the native-call lock;
timeout/interruption never authorizes unsafe concurrent release/restart. Reentrant
worker-thread stop avoids self-join. The host still owns focus and routing policy.

`:sdk-audio:playerLifecycleCoverage` requires nonempty 100% line/branch coverage of
all `AndroidAudioPlayer` executable classes. Reports are under
`sdk-audio/build/reports/player-lifecycle-coverage/`. Fake-track tests do not establish
real speaker output or real-time deadlines.

`AudioPlayer.getMetrics()` returns an immutable snapshot under the player lock. Each
valid start attempt resets counters (including one that fails initialization);
pause/resume accumulate written samples and omit the pause gap from write jitter.
Stop/error retain counters and the last pre-release telemetry for inspection. Native
telemetry is queried on snapshots and before release, never after releasing the track.

- `totalSamplesWritten` counts positive native-accepted scalar PCM16 values, including
  partial writes; queue acceptance and zero/failed/stale writes do not count.
- `playbackDurationMs` is complete written channel frames / rate, floored to milliseconds;
  it measures accepted PCM duration, excluding pauses and wall time, not audible duration.
- `averageWriteJitterMs` is mean absolute deviation of successive positive write intervals
  from the preceding write's PCM duration, using a monotonic clock. Empty history is 0.
- `underruns` is Android's actual per-track underrun counter. `estimatedLatencyMs` estimates
  pending native frames plus software-queued frames / rate. It is a buffering estimate,
  not measured speaker/acoustic latency. The unsigned 32-bit playback-head counter is
  unwrapped between observations; queries must be frequent enough not to miss a full wrap.

Adapters can implement optional `PlaybackTelemetryProvider`. Missing or failed telemetry
produces null underruns/latency rather than invented zeros. `lastTelemetryError` retains
query/invalid-counter failures separately from playback errors; a later successful query
clears it. Telemetry failure does not stop audio. External `AudioPlayer` implementations
must now implement `getMetrics`. `:sdk-audio:playbackMetricsCoverage` gates all executable
metrics/statistics/telemetry classes; the existing lifecycle and platform gates cover
their changed integration. Reports are in `sdk-audio/build/reports/playback-metrics-coverage/`.

## Per-track volume, mute and optional recording effects

`AudioPlayer.setVolume` accepts finite linear gain in [0,1]; invalid values fail without
changing the requested state. `setMuted(true)` applies zero native gain while retaining
the desired volume, so unmute restores it. Gain/mute survive pause and stop/restart and
are applied before starting each new native track. Muting preserves PCM data, queue
ordering and sample statistics. These are per-track controls, independent of Android's
shared music volume. Native failures leave the last accepted desired state intact;
changes during shutdown fail. External `AudioPlayer` implementations now supply the
four volume/mute methods. An adapter can implement `PlaybackVolumeControl`; unsupported
adapters accept only the default unity gain and explicitly reject changed gain/mute.

`AndroidAudioEffectProvider` queries actual AEC, noise-suppression and automatic-gain
availability and creates Android session effects. `AudioEffects(sessionId, provider)`
requires a positive live recording-session ID, reports availability as a `Result`, and
owns explicitly enabled effects until disable/close. Unsupported, null allocation,
activation status and disabled-after-enable failures remain failures. Activation failures
release partial allocations; close tries every owned release once and retains cleanup
causes. Successful enable reports native acceptance, not measured acoustic quality or
a guarantee that another client cannot later change effect control. There is no software
pass-through posing as AEC/NS/AGC. No effect is enabled by default or just by config hints.

For managed capture ownership, pass the opt-in platform through the existing factory:

```kotlin
val factory = AudioRecordFactory(EffectAudioRecordPlatform(
    setOf(AudioEffectType.ACOUSTIC_ECHO_CANCELLATION, AudioEffectType.NOISE_SUPPRESSION)
))
val recorder = AndroidAudioRecorder(factory = factory)
```

The decorator starts requested effects on the actual native session before recording,
fails capture when a required effect cannot start, and releases partial/complete effect
sets with that recording handle. Pause/resume allocate a new native session and new
effects. The ordinary factory remains unchanged. Low-level platform adapters, including
the decorator, are caller-serialized; the recorder owns this serialization and cleanup.
Standalone `AudioEffects` callers must close effects before releasing their native
recording session. Availability errors are not reported as fabricated false values.

`:sdk-audio:audioControlsCoverage` gates all effect/provider/decorator/volume-state logic;
the existing playback gates cover their changed player/Android integration. Tests use
fakes and SDK-35 Robolectric shadows; no real AEC quality, speaker mute or device effect
support is claimed. Reports are in `sdk-audio/build/reports/audio-controls-coverage/`.

## Streaming PCM sample-rate conversion

`PcmResampler(inputRate, outputRate, channels = 1)` accepts signed PCM16 interleaved
mono/stereo arrays at 8,000, 16,000, 24,000, 32,000, 44,100 and 48,000 Hz in either
direction. Other rates/channel counts fail explicitly. `process` accepts empty chunks
or complete channel frames, up to 32,768 scalar samples per call; validation precedes
state changes. Returned arrays are caller-owned. One copied channel frame and a bounded
integer phase are retained, so chunked and whole input produce bit-identical output.

Conversion uses linear interpolation with rational phase, rounding to nearest PCM16
value without overflowing signed endpoints. It holds back one input frame to interpolate
across chunk boundaries. `flush` holds the last frame for its remaining period, emits
the tail and resets; total output frames equal `ceil(inputFrames * outputRate / inputRate)`.
Empty/repeated flush returns empty. `reset` discards the pending tail and starts a new
independent stream. At most 196,608 scalar samples (393,216 bytes) are returned per process
call at the largest 6x expansion; flush returns at most six channel frames. Split larger
output into `AudioFrame.MAX_PAYLOAD_BYTES` chunks before playback/transport delivery.

Instances belong to one caller/thread; no lock, timestamp mapping or automatic I/O
conversion is provided. Linear interpolation has no anti-alias filter: downsampling
can alias high frequencies. This is a documented deterministic converter, with no
band-limited/high-fidelity claim. Tests cover all 36 rate pairs, mono/stereo, constant
and low-frequency sine vectors, single-frame chunks, empty/single input, signed extrema,
flush/reset, invalid input and maximum allocation. `:sdk-audio:resamplingCoverage` requires
100% lines/branches; reports are under `sdk-audio/build/reports/resampling-coverage/`.

## Android device discovery

`AndroidAudioDeviceManager(context)` queries `AudioManager.getDevices(GET_DEVICES_ALL)`
on every discovery call; `AndroidAudioDeviceManager(provider)` accepts a deterministic
fake. Real `isSource`/`isSink` flags separate inputs/outputs; a duplex endpoint may
appear in both. Duplicate IDs are collapsed per direction (first occurrence wins).
Order follows the platform snapshot. No default microphone/speaker is manufactured
when a snapshot is empty or APIs are unavailable. Errors return an empty list and
retain their cause in `lastDiscoveryError`, cleared by the next successful query.
Output volume-query failure also fails that output query, rather than inventing gain.

IDs last only for the current connection/process environment and can disappear or be
reused after reconnect. Never persist them as stable physical-device identifiers.
Enumeration is advisory, not a permission grant, selected route, format support test,
or promise that an `AudioRecord`/`AudioTrack` can initialize. Discovery uses APIs
available at minSdk 26; microphone opening still requires host permission consent.

Legacy model fields need care: microphone `source` is the Android `DEFAULT` capture
preset, **not device type**; `sampleRate` is the first positive advertised capability,
or 0 for unknown/dynamic rates, **not an active stream setting**. `bufferSize` is 0
because no per-device minimum/allocation is reported by enumeration; use the recording
factory for the desired format. Speaker `streamType`, `maxVolume` and `currentVolume`
describe the shared `STREAM_MUSIC` policy/settings, **not independent per-device gain**.
These facts are not overwritten with guessed 16-kHz/2048-byte defaults.

The device discovery instrumentation smoke test is compiled; execution still requires
a device/emulator and is reported separately on the board.

## Device preferences and topology changes

`AndroidAudioDeviceManager(context, input, output)` accepts optional caller-owned
`AudioRouting` streams (for example, an initialized native `AudioRecord` and
`AudioTrack`). It does **not** create, start, stop or release those streams, nor does
it change global speakerphone/Bluetooth policy. The caller must serialize external
stream lifecycle/replacement against routing. The no-stream context constructor
still discovers/observes devices, but selection fails rather than pretending to
route future recordings. Injectable `AudioRouteProvider` supplies the equivalent
preference/observation seam; a discovery-only provider cannot select or observe.

Selection validates the current ID/direction, delegates to the matching live
stream's `setPreferredDevice`, and changes the selected preference only if Android
accepts it. Unknown IDs, absent streams, rejected preferences, API and observer
registration exceptions return a failed `Result` without replacing the last accepted
preference. `lastRouteError` exposes native selection/fallback/cleanup failures.
Identical repeated selection emits no duplicate change. Getters describe an accepted
**preference, not a confirmed actual hardware route**: Android can choose a different
route. These APIs do not measure or monitor actual per-stream routed-device changes.

One `AudioDeviceCallback` observes topology after the first selection or listener
registration. A refreshed snapshot updates selected metadata; when an explicitly
selected endpoint disappears, its preference is cleared with `setPreferredDevice(null)`
so Android can choose a safe system default, and the selected getter/event becomes
null. No guessed first device is selected. Fallback failure is reported; the actual
route is then unknown, not claimed successful. Failed discovery snapshots do not
falsely establish unplug or clear a still-valid preference. Unrelated hot-plug events
and unchanged snapshots emit no duplicate selected-preference events.

Listeners are a deduplicated ordered set, not replayed on registration. Callbacks
describe selected-preference changes (explicit selection, metadata refresh or unplug),
not every enumerated device or confirmed hardware routing. Dispatch is synchronous
on the initiating caller / Android topology callback thread, under the manager lock.
Keep callbacks short/nonblocking. `removeDeviceListener` is a callback barrier,
supports reentrant removal and repeated removal, and suppresses the removed listener
even later in the current dispatch. Consumer `Exception`s do not block other listeners.
This adds a method to `AudioDeviceManager`; external implementations must implement it.

The manager owns its observation until `close`, even after the last listener is removed,
to preserve unplug safety for selected preferences. Close clears listeners/preferences,
requests system-default fallback, unregisters observation, and suppresses late callbacks.
Cleanup failures retain primary/suppressed causes; a failed unregister can be retried
by calling close again. Routing/registration after close fails; stateless discovery
queries remain available. The underlying caller-owned audio streams are never released.
All APIs used are available at minSdk 26; no API-31-only communication-device routing
is silently emulated. Device IDs remain transient as described above.

## Verification

For local artifact publication, source/API documentation JARs and an isolated R8
consumer build, see [Maven Local release verification](docs/local-release.md).

The complete headless CI command set, measured coverage scopes and the distinction
between source compilation and device execution are documented in [CI and coverage](docs/ci.md).

Run from the repository root using the checked-in Gradle wrapper and the toolchains/
Android SDK configured by the Gradle files. Unit/contract/local WebSocket checks:

```bash
./gradlew :sdk-core:test :sdk-core:koverXmlReport :sdk-core:koverVerify \
  :sdk-audio:testDebugUnitTest :sdk-audio:recordingConfigCoverage \
  :sdk-audio:recorderLifecycleCoverage :sdk-audio:deviceDiscoveryCoverage \
  :sdk-audio:playbackConfigCoverage :sdk-audio:playerLifecycleCoverage \
  :sdk-audio:playbackMetricsCoverage :sdk-audio:resamplingCoverage \
  :sdk-audio:audioControlsCoverage \
  :sdk-transport:testDebugUnitTest \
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
Instrumentation-source compilation is **not** execution on a device. The existing
core Kover gate remains unchanged. Task-9 scoped line/branch measurements cover core
`AudioFrame` (including its companion) and protocol `PcmFrameConversionsKt`; type
aliases have no executable model logic. No whole-SDK coverage or device-test result
is implied. Task 10's `recordingConfigCoverage` gate requires nonempty 100% line and
branch coverage for `RecordingConfig`, `AudioRecordFactory`, and all platform-adapter
classes in its scope. XML/HTML reports are under
`sdk-audio/build/reports/recording-config-coverage/`. Actual verification results are
recorded on the task board.

Tasks 11–12's `:sdk-audio:recorderLifecycleCoverage` separately requires nonempty 100%
line/branch coverage of all `AndroidAudioRecorder` and `RecordingStatistics`
executable classes, with no SDK executable exclusions. Reports are
under `sdk-audio/build/reports/recorder-lifecycle-coverage/`. Thread/latch tests do
not establish real microphone/permission/device behavior or hardware timing.

`:sdk-audio:deviceDiscoveryCoverage` requires nonempty 100% line/branch coverage of
all device discovery/routing manager, provider, observation and descriptor executable
classes, including the Android boundary. Reports:
`sdk-audio/build/reports/device-discovery-coverage/`.

`:sdk-audio:playbackConfigCoverage` requires nonempty 100% line/branch coverage of
all new playback config/factory and Android AudioTrack adapter executable classes,
without excluding Android code. Reports: `sdk-audio/build/reports/playback-config-coverage/`.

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
