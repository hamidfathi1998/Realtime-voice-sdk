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
Token/refresh injection and safe diagnostic output are described in
[security contracts](security-contracts.md).

There is no session wire handshake or invented server acknowledgment. `startSession`
registers a listener, requests the WebSocket connection,
awaits `onConnected` within `connectionTimeoutMs`, starts the player, then starts the
recorder. States progress Idle/Failed → Connecting → Connected → Listening. Here
Listening means the local capture resource is running. The client registers its sole
recording listener before capture starts and routes captured PCM and `sendAudio`
through the same per-session `SequenceManager`. Successful sends mean local transport
queue acceptance. Wrong-format public PCM fails without changing session state or
consuming a sequence; wrong-format captured PCM is a session protocol failure.

All suspend API calls serialize adapter ownership on a mutex and use the configured
dispatcher. A second start while resources are owned fails with `IllegalStateException`.
Repeated stop is a no-op, and successful stop permits restart. Stop cancels the
current startup job before acquiring the mutex, so a pending handshake
does not wait for its timeout. The original start caller receives cancellation and
cleanup completes before stop returns. Cancelling that start directly has the same
cleanup behavior. Calls queued around each other take effect in mutex order; a
new start that begins after a completed stop is a distinct session attempt.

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
buffer, slow collectors may miss events). No real microphone/speaker/server test is implied.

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

`interrupt` increments the playback epoch, stops and restarts the owned player,
and sends one interrupt control. The client checks for terminal callbacks after
each player operation, encoding and sending. Success requires local send acceptance
and a clear final connection check. A close observed by that check ends the run
without emitting Interrupted. A later close follows the successful Interrupted
event with Disconnected. Cleanup skips an already stopped player and retries a
failed release on Stop. On success, capture continues and the state returns to
Listening. Already queued server PCM from an older epoch is
discarded; transcript/other controls retain their order. An interrupt echo is ignored.
There is no peer turn identifier in this codec, so audio arriving **after** the
interrupt callback cannot be identified as an old server turn; the peer must honor
the interrupt or provide an injected codec/protocol with turn IDs. Repeated active
interrupt calls are distinct actions. Idle/pending-cleanup calls fail explicitly.
Send/playback/codec/queue failures clean up and set Failed, with one Disconnected
event; no successful audio event is emitted for a rejected player write.

Each `startSession()` uses a copy of `WebSocketConfig` with `maxReconnectAttempts = 0`.
The client keeps the caller's TLS, timeout and heartbeat settings and uses the configured
token unless a token provider supplies one. A negative retry count still fails startup.
The session protocol has no way to resume sequence counters on a replacement socket.
A normal remote close (code 1000) during capture or playback therefore stops both audio
adapters, sets Failed with `VoiceError.Network` and emits one `Disconnected`. Use Stop
then Start to open a new connection with fresh counters. The client never replays PCM.

Startup checks for terminal failures after each acquisition, so an immediate
open-then-close cannot report Listening or keep audio running. Authentication errors
map to Authentication, malformed/checksum/codec/session errors to Protocol, and
remaining transport failures to Network. The public error message omits untrusted
callback reasons, messages and details. Dependency
exceptions retain their original cause for programmatic diagnosis; callers should
not log raw causes containing sensitive data.

Queued terminal failure takes priority over a new public send/interrupt. Old callbacks
cannot change a later run. A fatal run emits at most one Disconnected, including
when its failed cleanup is retried; repeated cleanup errors are suppressed only once
by identity. Concurrent starts reject while owned; stop/interrupt and the callback
worker serialize resource access. Cancelled player/recorder startup cleans partially
acquired resources and emits no successful audio. Tests use virtual time and
deterministic fakes; they do not establish native thread deadlines or hardware behavior.

The audio contracts expose synchronous operation failures, not asynchronous native
worker-error callbacks. The client handles exceptions/results from start/stop/write
and queued PCM processing; it cannot observe a recorder/player worker failure that
its adapter does not report. Native Android adapter `lastError` remains separately
inspectable. The [standalone transport](transport-lifecycle.md) supports bounded
reconnect when used directly.

At final owner disposal, call `stopSession()` successfully before closing the concrete
`OkHttpTransportManager` to shut its scheduler permanently. The core client interface
has no `close()` method. Keep ownership if cleanup fails so Stop can be retried.
See the [composition example](sdk-usage.md#compose-compatible-adapters).

```sh
./gradlew :sdk-client:testDebugUnitTest :sdk-client:sessionCoverage \
  :sdk-client:assembleDebug --console=plain
```

The coverage gate
requires nonempty 100% lines and branches for every executable class under
`ir/hfathi/sdk/client`, including nested coroutine classes, with no client exclusions.
Reports: `sdk-client/build/reports/session-coverage/`. Existing module checks remain
required; device execution is separate from compiling instrumentation sources.

## Core state transitions

The [state machine](../sdk-core/src/main/java/ir/hfathi/sdk/core/statemachine/SessionStateMachine.kt)
accepts these transitions. Repeating the current state has no effect. `fail()` and
`reset()` can move directly to Failed and Idle. The client additionally requires
successful release of all owned resources before another Start.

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
