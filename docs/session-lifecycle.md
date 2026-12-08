# Session composition

`sdk-client` supplies `ir.hfathi.sdk.client.DefaultRealtimeVoiceClient`, implementing
the platform-neutral `RealtimeVoiceClient` contract. Core remains Kotlin/JVM-only;
neither adapter depends on the other. Inject an initially stopped `TransportManager`,
`AudioRecorder`, `AudioPlayer`, `WebSocketConfig` and optionally a coroutine dispatcher
(IO by default). These adapters must be exclusive to that client while it owns them.
The host still requests recording permission and chooses compatible audio settings.
`SessionAudioFormat` defaults to 16 kHz mono; both adapters and the peer must use
that explicit PCM16 format. The client validates outgoing PCM and does not silently
resample or mix channels. An injectable `SessionCodec` controls the backend-specific
message mapping; see [session wire format](session-wire-format.md) for the SDK-local default.

Task 20 introduced lifecycle, without a session wire handshake or invented server
acknowledgment. `startSession` registers a listener, requests the WebSocket connection,
awaits `onConnected` within `connectionTimeoutMs`, starts the player, then starts the
recorder. States progress Idle/Failed → Connecting → Connected → Listening. Here
Listening means the local capture resource is running. Task 21 registers its sole
recording listener before capture starts and routes captured PCM and `sendAudio`
through the same per-session `SequenceManager`. Successful sends mean local transport
queue acceptance. Wrong-format public PCM fails without changing session state or
consuming a sequence; wrong-format captured PCM is a session protocol failure.

All suspend API calls serialize adapter ownership on a mutex and use the configured
dispatcher. A second start while resources are owned fails with `IllegalStateException`.
Repeated stop is a no-op, and successful stop permits restart. A stop currently waits
for an in-progress start; cancelling the start coroutine cancels its handshake and
cleans it up. More concurrent/callback recovery scenarios belong to task 22.

Resources are registered for cleanup **before** their acquisition is attempted, so
partially failing acquisitions are stopped too. Shutdown invalidates old connection
callbacks and cancels the callback worker, then attempts recorder stop, recording
listener removal, player stop, transport disconnect and transport-listener removal,
in reverse acquisition order. Successful releases are never repeated.
Cleanup continues after each error, retains suppressed errors, and retains ownership
of failed releases for an explicit subsequent stop; another start is blocked until
cleanup succeeds. Blocking native calls must respect their adapter contracts; the
coroutine dispatcher cannot forcibly interrupt an arbitrary native implementation.

Startup failure maps transport/authentication/audio errors to `VoiceError` and sets
Failed. Caller cancellation cleans up in a noncancellable context, resets to Idle on
success, and propagates the cancellation. Cleanup failure leaves Failed and retained
ownership. An actual completed stop emits one Disconnected event; repeated idle stops
do not. State/events follow the core hot-flow contract (no event replay, 64-event
buffer, slow collectors may miss events). Runtime transport-loss recovery still
belongs to task 22. No real microphone/speaker/server test is implied.

Capture/network callbacks only enqueue immutable inputs; they never call another
adapter or wait for the lifecycle mutex. The per-session worker serializes input
processing and public calls on that mutex. Its queue defaults to 32 entries, is
configurable within 1..64 and accepts at most 65,536 bytes per network payload (at
most 4 MiB of PCM payload at capacity 64, plus bounded object overhead). Overflow
fails and cleans up the session instead of silently dropping PCM. Network payloads
are copied before returning to their owner. Stopped callbacks are ignored; worker
cancellation plus the mutex prevents a late callback from emitting into a new run.

Incoming sequence validation uses the documented UInt serial-number policy, with
duplicates/stale values ignored and gaps accepted. Outgoing and incoming counters
are independent and reset per new session. Accepted server PCM is queued to the
player, transitions to Speaking and emits `ServerAudioChunk`; that event means queue
acceptance, not audible output. The server-audio-ended control returns to Listening.
Partial/final and user/server transcript flags are preserved. User-speech controls
emit one start/stop event per matching pair, suppressing duplicate state changes.

`interrupt` while active stops/flushes and restarts the owned player, increments a
local playback epoch, sends one interrupt control and emits Interrupted, returning
to Listening. Capture continues. Already queued server PCM from an older epoch is
discarded; transcript/other controls retain their order. An interrupt echo is ignored.
There is no peer turn identifier in this codec, so audio arriving **after** the
interrupt callback cannot be identified as an old server turn; the peer must honor
the interrupt or provide an injected codec/protocol with turn IDs. Repeated active
interrupt calls are distinct actions. Idle/pending-cleanup calls fail explicitly.
Send/playback/codec/queue failures clean up and set Failed, with one Disconnected
event; no successful audio event is emitted for a rejected player write.

Run `./gradlew :sdk-client:testDebugUnitTest :sdk-client:sessionCoverage
:sdk-client:assembleDebug --console=plain` (as one shell command). The coverage gate
requires nonempty 100% lines and branches for every executable class under
`ir/hfathi/sdk/client`, including nested coroutine classes, with no client exclusions.
Reports: `sdk-client/build/reports/session-coverage/`. Existing module checks remain
required; device execution is separate from compiling instrumentation sources.
