# 🎙️ Realtime Voice SDK

Stream microphone audio from Android to a server over a secure WebSocket. The
Kotlin client can play replies while recording and interrupt playback on demand.

[![Android SDK CI](https://github.com/hamidfathi1998/Realtime-voice-sdk/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/hamidfathi1998/Realtime-voice-sdk/actions/workflows/ci.yml)
**Android API 26+** · **Kotlin** · [0.1.0-alpha](docs/release-notes.md) · [Maven Local](docs/local-release.md)

![A phone sends microphone audio to the server over a secure WebSocket. A separate return path carries audio to the speaker.](docs/voice-flow.svg)

[Android sample](docs/sample-app.md) · [SDK guide](docs/sdk-usage.md) · [Audio reference](docs/audio-reference.md) · [Wire protocol](docs/session-wire-format.md)

## 🚀 Quick start

Test both audio directions locally without a phone or an account. Set `JAVA_HOME`
to JDK 17 and install Android SDK 36.1, Python 3 and OpenSSL. The Android build
requests a [Java 21 Gradle daemon](docs/release-notes.md#tooling-baseline).
Run these commands from the repository root.

```sh
./gradlew -p reference-server installDist
sh reference-server/scripts/setup-local-tls.sh
python3 sample/scripts/check-reference-events.py --soak-seconds 1
```

The script starts two local TLS servers and compares the returned audio byte for
byte. It rounds the requested duration up to one complete pair of sessions. Look
for `segments=2`, `bytes=150416` and zero errors in both health reports.

## 📱 Run the Android sample

Start the [Kotlin reference server](reference-server/README.md) after the setup above.

```sh
cd reference-server
RVSDK_MODE=ECHO build/install/rvsdk-reference-server/bin/rvsdk-reference-server
```

1. [Connect the device over USB](docs/local-server.md#connect-the-device). Forward
   port 8443 with `adb reverse`, install the public test CA and install the debug APK.
2. Enter `wss://localhost:8443/voice`, allow microphone access and tap **Start session**.
   Speak for three seconds. `ECHO` returns that recording once. Tap **Stop session**
   and then **Start session** for another turn.
3. To check playback against a known sound, restart the server with `RVSDK_MODE=REFERENCE`.
   Start a fresh session to hear “hello” four times. Tap **Interrupt playback**
   to stop the reply while capture continues.

## Add voice to your app

Run `./gradlew publishToMavenLocal` from the repository root. In your app,
[enable Maven Local](docs/sdk-usage.md#resolve-the-local-artifacts)
and add the client dependency. It brings in all five SDK libraries.

```kotlin
dependencies {
    implementation("ir.hfathi:sdk-client:0.1.0-alpha")
}
```

Declare `INTERNET` and `RECORD_AUDIO` in the [manifest](docs/sdk-usage.md#host-permissions-and-ownership).
Request microphone permission at runtime. For a local test, your debug app must
also trust the test CA. Match the server's **16 kHz mono PCM16** on both adapters.

```kotlin
import ir.hfathi.sdk.audio.AndroidAudioPlayer
import ir.hfathi.sdk.audio.AndroidAudioRecorder
import ir.hfathi.sdk.audio.PlaybackConfig
import ir.hfathi.sdk.audio.RecordingConfig
import ir.hfathi.sdk.client.DefaultRealtimeVoiceClient
import ir.hfathi.sdk.client.SessionAudioFormat
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.transport.OkHttpTransportManager
import ir.hfathi.sdk.transport.WebSocketConfig
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class EchoSession(url: String) {
    private val socket = OkHttpTransportManager()
    private val client = DefaultRealtimeVoiceClient(
        transport = socket,
        recorder = AndroidAudioRecorder(
            RecordingConfig(sampleRate = 16_000, bufferSize = 4096)
        ),
        player = AndroidAudioPlayer(
            PlaybackConfig(sampleRate = 16_000, bufferSize = 4096)
        ),
        config = WebSocketConfig(url),
        format = SessionAudioFormat(sampleRate = 16_000, channels = 1)
    )

    suspend fun runOnce() {
        try {
            client.startSession()
            // Wait for the echo or an earlier session failure.
            val state = withTimeoutOrNull(8_000) {
                client.state.first { it is SessionState.Failed }
            }
            if (state is SessionState.Failed) throw state.error
        } finally {
            dispose()
        }
    }

    suspend fun dispose() = withContext(NonCancellable) {
        client.stopSession()
        socket.close()
    }
}
```

With the server in `ECHO` mode, keep `val echo = EchoSession("wss://localhost:8443/voice")`
in your screen's ViewModel. Call `echo.runOnce()` from a foreground coroutine.
It allows eight seconds for capture and playback, then closes the transport.
Cancel the coroutine when the screen leaves the foreground. Retry `echo.dispose()`
if cleanup fails. For repeated sessions, see
[events, Stop and restart](docs/sdk-usage.md#state-events-and-calls).

## 🧩 Architecture

```mermaid
flowchart TD
    App[Android app] --> Client[sdk-client]
    Client --> Core[sdk-core]
    Client <--> Audio[sdk-audio]
    Client <--> Transport[sdk-transport]
    Transport --> Security[sdk-security]
    Transport <-->|WSS| Peer[Voice server]
```

The [client](docs/session-lifecycle.md) coordinates native audio and network I/O.
Core defines PCM frames, state and events. The host supplies [credentials](docs/security-contracts.md)
for peers that need them. See the [module dependencies](docs/specification.md#components-and-ownership).

## 🧪 Verification

| Check | Recorded result |
| --- | --- |
| [CI on `35220a5`](https://github.com/hamidfathi1998/Realtime-voice-sdk/actions/runs/49181555850) | 437 JVM tests passed. All 15 [measured scopes](docs/ci.md#coverage-scopes) reached 100% line and branch coverage. |
| [Sample lint](docs/sample-app.md#sample-lint-review) | 0 errors and 24 SDK, tool and dependency version warnings. |
| [Streaming test](docs/streaming-soak.md) | 476 local WSS sessions in 30 minutes with in-memory audio and zero server errors. |
| [Android checks](docs/release-notes.md#android-device-checks) | 6 tests passed on a Genymotion API 35 emulator. Physical audio and a recorded demo are pending. |

## Limits of this alpha

- The [standalone transport](docs/transport-lifecycle.md) retries eligible failures up to five times by default.
  A voice session uses one socket. After a disconnect, **Stop then Start** creates
  a fresh session with new counters. The client never replays speech.
- The reference server provides echo and prerecorded speech. Speech recognition,
  voice activity detection and AI responses require a compatible backend.
- The artifacts are available locally. APIs may change. See [release notes](docs/release-notes.md)
  for delivery guarantees, device limitations and remaining release work.
