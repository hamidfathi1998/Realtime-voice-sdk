# Android sample: session controls, events and transcripts

The checked-in sample is wired to the native recorder, player, WebSocket transport
and `DefaultRealtimeVoiceClient`. It demonstrates host permission/lifecycle policy
and bounded event/transcript display. For integrating a separate app, use
[SDK usage](sdk-usage.md) and the [implementation specification](specification.md).

## Run

Use the checked-in wrapper, Android SDK platform 36.1/build-tools 36.1.0 and an Android
device or emulator running API 26+. The Android Gradle daemon requests Java 21 while
source/target compatibility remains Java 17; see [tooling](release-notes.md#tooling-baseline).
For the reference server, complete [debug CA and USB setup](local-server.md) first.

```sh
./gradlew :sample:assembleDebug
adb -s <device-id> install -r sample/build/outputs/apk/debug/sample-debug.apk
adb -s <device-id> shell am start -n ir.hfathi.realtime_voice_sdk/.MainActivity
```

Enter a `wss://` address for your compatible server, allow microphone access, then
choose **Start session**. A host and a port in 1–65535 (when specified) are required;
credentials, query parameters and fragments are rejected. The app disables cleartext
traffic. The companion `reference-server/` provides fixture playback and loopback;
it has no ASR, AI, sign-in service or token issuer. The Android app has no credential
field or persisted token.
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
  controls have visible labels, touch targets and an input label/error. The screen
  title, SDK events and Transcripts are headings for screen reader navigation.

For local WSS audio checks, use the [Kotlin reference server](local-server.md).

## Events and transcripts

The screen displays SDK event, received audio-chunk/PCM-byte, Interrupt and
disconnect counts. These count SDK deliveries, not speaker output, underruns,
server frames, or end-to-end latency. Speech-start/stop indicators reflect SDK
control events. Reference-server controls are synthetic test events, not VAD or ASR.
No transcript is invented for the reference fixture or loopback audio.

For a compatible backend that actually sends transcripts, each speaker's partial
entry is updated in place until final. Final entries remain in received order;
identical text in separate final events remains a separate utterance. At most
50 entries of 2,048 characters each are retained. Conversation text is displayed
only in memory and is not logged, stored in view state or copied to diagnostics.

The controller subscribes once to SDK state and events **before** starting a
session. Its ViewModel owns the subscriptions; Activity recreation only renders
the same StateFlow snapshot and does not replay or duplicate SDK events. Stop
and owner disposal cancel both subscriptions. A new Start resets the display
history; Stop retains the last session's counters/transcripts for inspection.
Process death clears all of it. No second recorder or microphone capture is added.

Runtime errors use the SDK taxonomy to show fixed network/TLS/USB, authentication,
audio/permission, protocol/PCM or generic recovery instructions. Raw exception
messages, credentials and server responses are never interpolated. Stop before
retrying. The standalone transport can reconnect with bounded backoff, but the composed
session treats transport failure as terminal and stops its owned resources. The sample
requires Stop/Start; it does not resume microphone/session state automatically.

## Verification scope

```sh
./gradlew :sample:testDebugUnitTest :sample:samplePolicyCoverage \
  :sample:compileDebugAndroidTestKotlin :sample:assembleDebug :sample:lintDebug
```

Only with a device/emulator connected, execute the instrumentation smoke test:

```sh
./gradlew :sample:connectedDebugAndroidTest
```

The measured line/branch gate includes all production classes under
`ir.hfathi.realtime_voice_sdk.session`, including coroutine and nested classes.
It rejects empty scope/data and any missed line or branch. Reports are written to
`sample/build/reports/sample-policy-coverage/`. Activity, ViewModel, generated binding
and native adapter composition are framework wiring outside that policy gate.

Controller tests use virtual time and fake clients for permission/configuration,
real-state projection, loading, repeated actions, cancelled startup, late completions,
permission revocation, cleanup errors, synchronous startup events, ordered
partial/final transcripts, bounded display memory, every error category and
subscription cleanup across repeated sessions. Robolectric tests exercise the actual view
for granted/denied permissions, invalid/missing configuration and recreation. The
instrumentation smoke test launches and recreates the screen without requesting
permission, opening a microphone or connecting to a server. Compiling it alone does
not establish that it ran. These checks do not establish real audio quality, backend
compatibility or a complete end-to-end conversation.

## Sample lint review

The [original CI report](https://github.com/hamidfathi1998/Realtime-voice-sdk/actions/runs/49107720124)
and both local runs of `:sample:lintDebug` had zero errors. The XML report is at
`sample/build/reports/lint-results-debug.xml`. Lint checks repository metadata, so
version notices can change even with the same dependency pins. For example, the
local run classified `kotlinx-coroutines-test` under `GradleDependency` instead of
`NewerVersionAvailable`.

| Issue ID | CI at `fe0d2cd` | Local at `f0a319f` | After fixes |
| --- | ---: | ---: | ---: |
| `UnusedAttribute` | 3 | 3 | 0 |
| `UseKtx` | 1 | 1 | 0 |
| `OldTargetApi` | 1 | 1 | 1 |
| `AndroidGradlePluginVersion` | 3 | 3 | 3 |
| `GradleDependency` | 9 | 10 | 10 |
| `NewerVersionAvailable` | 11 | 10 | 10 |
| **Warnings** | **28** | **28** | **24** |

Android added the `accessibilityHeading` XML attribute in API 28. AppCompat already
backported it during inflation. The activity now calls `ViewCompat.setAccessibilityHeading`
directly. `SampleActivityTest` checks the accessibility nodes of all three headings,
the event counters and the transcript body on APIs 26, 27, 28 and 35. The app settings
shortcut uses AndroidX `toUri()` for the same `package:` URI.

The remaining notices concern the [tooling baseline](release-notes.md#tooling-baseline).

- `OldTargetApi` — keep target 36 with compile SDK 36.1 until the next platform is
  available in CI and microphone permission, backgrounding and audio routing have
  been tested under its target-specific behavior.
- `AndroidGradlePluginVersion` — review the wrapper and both Android plugins together.
  The Java 21 daemon, Java 17 toolchains and coverage tasks that read AGP output
  paths need to work with the chosen combination.
- `GradleDependency` and `NewerVersionAvailable` — upgrade related libraries together.
  Check AndroidX and Material on API 26, pair coroutine and test versions, and run
  the [WSS checks](ci.md#commands) for OkHttp and MockWebServer changes. Recheck
  coverage and both [minified consumer builds](local-release.md#publish-and-inspect)
  when changing Kotlin, test tooling or published dependencies.
