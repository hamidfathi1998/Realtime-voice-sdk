# Android sample: permission, configuration and session controls

Task 24 replaces the scaffold screen with controls wired to the native recorder,
player, WebSocket transport and `DefaultRealtimeVoiceClient`. Apply patches 15–23
in order before this incremental patch when starting from the task-14 commit.
Patch readiness is separate from integration or release.

## Run

Use JDK 17, the Android SDK required by the root build, and an Android device or
emulator running API 26 or newer:

```sh
./gradlew :sample:installDebug
adb shell am start -n ir.hfathi.realtime_voice_sdk/.MainActivity
```

Enter a `wss://` address for your compatible server, allow microphone access, then
choose **Start session**. A host and a port in 1–65535 (when specified) are required;
credentials, query parameters and fragments are rejected. The app disables cleartext
traffic. It includes no server, sign-in service, credential field or persisted token.
For a backend requiring authentication, supply an application-owned `TokenProvider`
at the client composition point; see [security contracts](security-contracts.md).

The client and server must agree on **16,000 Hz, mono, signed little-endian PCM16**
and the [SDK-local binary/session protocol](session-wire-format.md). The sample
does not adapt a vendor protocol or negotiate formats. Native buffers are 4,096
bytes; platform support is checked when starting audio. An unsupported microphone
or speaker format produces a startup error.

## Controls and lifecycle

- Start requires valid configuration and current microphone permission. Constructing
  a client does not open a microphone or socket. Audio starts after the transport's
  real connection callback; the screen never fabricates a connected state.
- While a session is owned, configuration and repeated Start are disabled. Stop is
  available during startup and cancels it. Repeated Stop and Interrupt actions are
  gated while their operation runs. Interrupt is available while listening or
  playing server audio; it resets playback and sends the SDK interrupt control.
- Errors give a fixed recovery instruction without displaying exception details or
  server addresses. A failed start retains ownership until Stop succeeds. A failed
  Stop can be retried. No exception or transcript is logged by the screen.
- The host declares and requests `RECORD_AUDIO`. Denial keeps Start disabled; an
  app-settings shortcut supports a blocked permission request. Permission is checked
  again on return to the screen and immediately before starting. Revocation stops
  the owned session.
- A ViewModel retains configuration and the controller across configuration changes.
  Collection uses `repeatOnLifecycle(STARTED)`; it does not add another SDK observer
  on rotation. Leaving the foreground stops the session, except during a configuration
  change. ViewModel disposal attempts final cleanup even when its scope is cancelled.
  A platform cleanup failure remains a failure; cleanup success is not fabricated.
- The address is kept in memory only. View state/autofill do not persist the endpoint;
  process death resets it. Status and error text use polite accessibility live regions;
  controls have visible labels, touch targets and an input label/error.

For local WSS audio checks, use the [Kotlin reference server](local-server.md).
Transcript and server-event display are outside task 24 and remain planned for task 26.

## Verification scope

```sh
./gradlew :sample:testDebugUnitTest :sample:samplePolicyCoverage \
  :sample:compileDebugAndroidTestKotlin :sample:assembleDebug
./gradlew :sample:connectedDebugAndroidTest
```

The measured line/branch gate includes all production classes under
`ir.hfathi.realtime_voice_sdk.session`, including coroutine and nested classes.
It rejects empty scope/data and any missed line or branch. Reports are written to
`sample/build/reports/sample-policy-coverage/`. Activity, ViewModel, generated binding
and native adapter composition are framework wiring outside that policy gate.

Controller tests use virtual time and fake clients for permission/configuration,
real-state projection, loading, repeated actions, cancelled startup, late completions,
permission revocation and cleanup errors. Robolectric tests exercise the actual view
for granted/denied permissions, invalid/missing configuration and recreation. The
instrumentation smoke test launches and recreates the screen without requesting
permission, opening a microphone or connecting to a server. Compiling it alone does
not establish that it ran. These checks do not establish real audio quality, backend
compatibility or a complete end-to-end conversation.
