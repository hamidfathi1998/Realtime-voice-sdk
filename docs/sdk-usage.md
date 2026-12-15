# Use the Android SDK

The Android libraries require API 26+. Public Kotlin packages begin with
`ir.hfathi.sdk`; the sample application ID is `ir.hfathi.realtime_voice_sdk`.
Use the [implementation specification](specification.md) for wire/PCM contracts and
[release notes](release-notes.md) for tested tooling and alpha limitations.

## Resolve the local artifacts

From this repository, publish the five libraries with the checked-in wrapper:

```sh
./gradlew publishToMavenLocal --console=plain --max-workers=2
```

In a separate Android app, add Maven Local to dependency repositories in
`settings.gradle.kts`, alongside Google and Maven Central:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenLocal { content { includeGroup("ir.hfathi") } }
        google()
        mavenCentral()
    }
}
```

Then add the client to the app's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("ir.hfathi:sdk-client:0.1.0-alpha")
}
```

The client exposes the other four SDK modules transitively. Use Java 17 source/target
compatibility and a Kotlin/Android toolchain compatible with the published metadata;
the verified consumer uses AGP 9.0.0 and Kotlin 2.2.10. Its compile SDK is 36.1 and
target SDK is 36. The [independent consumer](../verification/consumer/build.gradle.kts)
also demonstrates exclusive local resolution and R8 minification. For an isolated
repository rather than `~/.m2/repository`, follow [local release verification](local-release.md).
These coordinates are not published to Maven Central.

## Host permissions and ownership

Declare these permissions in the host manifest:

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
```

The host requests runtime microphone consent before starting a session, handles denial
and revocation, and owns foreground/background policy, audio focus and route choices.
The SDK does not display permission prompts or start a foreground service. The sample
stops when leaving the foreground, retaining its owner through configuration changes.
Do not share a session's recorder, player or transport with another owner.

## Compose compatible adapters

This example uses the same 16 kHz mono PCM16 format and 4,096-byte native buffers as
the sample and reference server. Constructing it opens no microphone or socket.
Buffers below a device's native minimum cause an explicit startup failure; 4,096 bytes
is the tested configuration, not a universal device minimum.

```kotlin
package ir.hfathi.example.voice

import ir.hfathi.sdk.audio.AndroidAudioPlayer
import ir.hfathi.sdk.audio.AndroidAudioRecorder
import ir.hfathi.sdk.audio.PlaybackConfig
import ir.hfathi.sdk.audio.RecordingConfig
import ir.hfathi.sdk.client.DefaultRealtimeVoiceClient
import ir.hfathi.sdk.client.SessionAudioFormat
import ir.hfathi.sdk.core.RealtimeVoiceClient
import ir.hfathi.sdk.security.TokenProvider
import ir.hfathi.sdk.transport.OkHttpTransportManager
import ir.hfathi.sdk.transport.WebSocketConfig

class VoiceSession(endpoint: String, hostTokens: TokenProvider? = null) {
    private val transport = OkHttpTransportManager()
    val client: RealtimeVoiceClient = DefaultRealtimeVoiceClient(
        transport = transport,
        recorder = AndroidAudioRecorder(
            RecordingConfig(sampleRate = 16_000, bufferSize = 4096)
        ),
        player = AndroidAudioPlayer(
            PlaybackConfig(sampleRate = 16_000, bufferSize = 4096)
        ),
        config = WebSocketConfig(url = endpoint),
        format = SessionAudioFormat(sampleRate = 16_000, channels = 1),
        tokenProvider = hostTokens
    )

    // Call from the owner's cleanup coroutine; propagate cleanup failures for retry.
    suspend fun dispose() {
        client.stopSession()
        transport.close()
    }
}
```

Use `wss://localhost:8443/voice` with the [local debug CA and USB forwarding](local-server.md)
for the bundled server; pass no token provider for that server. Its certificate must
be trusted by the actual Android host app. The sample's debug trust override does
not change another app's trust configuration.

`WebSocketConfig` requires TLS by default and keeps certificate/hostname validation.
The sample additionally rejects credentials, query strings and fragments in endpoints.
The low-level transport permits explicit insecure test configuration, but the sample
uses WSS only. Avoid embedding secrets in addresses.

## State, events and calls

Subscribe to `client.state` and `client.events` in owner-scoped coroutines before
calling `startSession()`. `state` is a `StateFlow` starting at Idle. Events use a hot
`SharedFlow` with no replay and a 64-event buffer; events emitted without a subscriber
are lost and slow collectors may miss events. An Android screen can render a retained
ViewModel snapshot using `repeatOnLifecycle`, as the sample does, while its owner
keeps the single SDK subscription.

- `startSession()` acquires/refreshes a token if configured, waits for the real socket
  open callback, starts playback, then capture. Listening means capture is running.
- Captured PCM is routed automatically. `sendAudio(frame)` sends an additional matching
  PCM frame; it is not required to forward the recorder's own callbacks.
- `interrupt()` resets local playback and sends the SDK interrupt control while capture
  continues. Incoming audio accepted by the player emits `ServerAudioChunk`; it does
  not establish that the speaker played it. Transcript/speech events require actual
  compatible controls from the peer.
- `stopSession()` cancels pending startup and releases owned session resources. It is
  idempotent after successful cleanup; the client can start again. Duplicate starts
  fail while ownership remains. Failed releases remain owned for a subsequent Stop.
- At final disposal, successfully stop the session before closing its concrete transport.
  `RealtimeVoiceClient` has no `close()` method. `OkHttpTransportManager.close()` shuts
  its scheduler permanently; create a new owner for later use.

Run suspend calls from the host's lifecycle-owned scope. Handle `VoiceError` and caller
cancellation; cancellation cleanup must be allowed to finish. If disposing from a
cancelled owner, use a bounded host cleanup policy and `NonCancellable` as appropriate,
without swallowing native cleanup failures. Raw causes can contain sensitive data;
use `Redaction.error` for logs. See [session ownership and failure semantics](session-lifecycle.md).

## Inject application credentials

For an authenticated peer, implement `TokenProvider.getToken()` and
`refreshToken(previous: AccessToken)` using the application's trusted credential
service, then pass that provider as `hostTokens`. Each returns
`AccessToken(secret, expiresAtEpochMs)` with a short-lived bearer and Unix epoch expiry.
Never derive that expiry from `System.nanoTime()` or bake a long-lived provider key
into an Android app.

The client caches credentials in memory, obtains them before opening resources and
refreshes an expired/rejected token once per acquisition. Authentication failure ends
the session; Stop and a new explicit Start can refresh a rejected token. The standalone
transport's automatic retries reuse their configuration and do not fetch new tokens.
There is no vendor credential endpoint, persistence or automatic live-session refresh.
See [token and diagnostic contracts](security-contracts.md) for validation/redaction.

## Match PCM explicitly

Use `ir.hfathi.sdk.core.models.AudioFrame`: signed little-endian PCM16, one or two
interleaved channels, nonempty complete channel frames and at most 65,536 bytes.
The core value defaults to 24 kHz mono, recording to 16 kHz, playback to 24 kHz and
`SessionAudioFormat` to 16 kHz. Explicitly configure recorder, player, session and
peer to the same format; the session does not negotiate or resample.

Timestamps are monotonic nanoseconds in the producing clock domain. They are not
Unix time and cannot be subtracted across the phone and server to measure latency.
The [shared PCM contract](audio-reference.md#shared-pcm-frame) describes copying, conversion
and migration from the former audio/protocol model classes.
