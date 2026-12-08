# Session composition

`sdk-client` supplies `ir.hfathi.sdk.client.DefaultRealtimeVoiceClient`, implementing
the platform-neutral `RealtimeVoiceClient` contract. Core remains Kotlin/JVM-only;
neither adapter depends on the other. Inject an initially stopped `TransportManager`,
`AudioRecorder`, `AudioPlayer`, `WebSocketConfig` and optionally a coroutine dispatcher
(IO by default). These adapters must be exclusive to that client while it owns them.
The host still requests recording permission and chooses compatible audio settings.

Task 20 composes lifecycle, without a session wire handshake or invented server
acknowledgment. `startSession` registers a listener, requests the WebSocket connection,
awaits `onConnected` within `connectionTimeoutMs`, starts the player, then starts the
recorder. States progress Idle/Failed → Connecting → Connected → Listening. Here
Listening means the local capture resource is running; PCM routing arrives in task
21. `sendAudio` and `interrupt` explicitly throw `UnsupportedOperationException` in
this incremental delivery. Incoming frames are not interpreted yet.

All suspend API calls serialize adapter ownership on a mutex and use the configured
dispatcher. A second start while resources are owned fails with `IllegalStateException`.
Repeated stop is a no-op, and successful stop permits restart. A stop currently waits
for an in-progress start; cancelling the start coroutine cancels its handshake and
cleans it up. More concurrent/callback recovery scenarios belong to task 22.

Resources are registered for cleanup **before** their acquisition is attempted, so
partially failing acquisitions are stopped too. Shutdown invalidates old connection
callbacks, then attempts recorder stop, player stop, transport disconnect and listener
removal, in reverse acquisition order. Successful releases are never repeated.
Cleanup continues after each error, retains suppressed errors, and retains ownership
of failed releases for an explicit subsequent stop; another start is blocked until
cleanup succeeds. Blocking native calls must respect their adapter contracts; the
coroutine dispatcher cannot forcibly interrupt an arbitrary native implementation.

Startup failure maps transport/authentication/audio errors to `VoiceError` and sets
Failed. Caller cancellation cleans up in a noncancellable context, resets to Idle on
success, and propagates the cancellation. Cleanup failure leaves Failed and retained
ownership. An actual completed stop emits one Disconnected event; repeated idle stops
do not. State/events follow the core hot-flow contract (no event replay, 64-event
buffer, slow collectors may miss events). Runtime transport-loss recovery and PCM
events are not claimed by task 20. No real microphone/speaker/server test is implied.

Run `./gradlew :sdk-client:testDebugUnitTest :sdk-client:sessionCoverage
:sdk-client:assembleDebug --console=plain` (as one shell command). The coverage gate
requires nonempty 100% lines and branches for every executable class under
`ir/hfathi/sdk/client`, including nested coroutine classes, with no client exclusions.
Reports: `sdk-client/build/reports/session-coverage/`. Existing module checks remain
required; device execution is separate from compiling instrumentation sources.
