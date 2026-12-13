# Local Kotlin server and Android audio checks

The server lives at [`reference-server/`](../reference-server/README.md), beside
`sample/` and the SDK modules. Android/server sources, scripts and documentation all
share [the same origin repository](https://github.com/hamidfathi1998/Realtime-voice-sdk).
Its independent JVM build pins Kotlin 2.3.21 and Ktor/Netty 3.6.2 without upgrading
the Android dependencies. Use the checked-in Gradle 9.2.1 wrapper and JDK 17 for the
server distribution. The Android build requests a Java 21 daemon and targets Java 17.

This guide is the device/demo procedure. The [server README](../reference-server/README.md)
owns the environment-variable table and server limits; [CI](ci.md) owns headless
verification commands. Fixture/loopback audio and synthetic controls do not provide
ASR, VAD, AI conversation or credential validation.

## Build, TLS and USB

Use `openssl`, Android SDK platform 36.1/build-tools 36.1.0, `adb` and an Android API 26+
device. Set `JAVA_HOME` to a JDK 17 installation. From the Git root:

```sh
./gradlew -p reference-server check installDist
sh reference-server/scripts/setup-local-tls.sh
```

In that terminal start the server and leave it running:

```sh
cd reference-server
RVSDK_MODE=ECHO build/install/rvsdk-reference-server/bin/rvsdk-reference-server
```

In a second terminal at the Git root:

```sh
curl --cacert reference-server/.local/ca.pem https://localhost:8443/health
adb devices -l
adb -s <device-id> reverse tcp:8443 tcp:8443
adb -s <device-id> push reference-server/.local/ca.pem /sdcard/Download/rvsdk-local-ca.crt
```

Replace `<device-id>` with the actual serial reported by `adb devices -l`; it is a
placeholder, not a literal shell argument. A ready health response includes
`"status":"ready"`, `"mode":"ECHO"`, `"format":"pcm16le/16000/mono"` and initially
`"active":0`. The default bind is `127.0.0.1:8443` with `/health` and WSS `/voice`.
If using another port, set `RVSDK_PORT` and change the URL and both forwarding ports
together. USB forwarding avoids exposing the local service on the LAN.

On the Android device, open Settings → Security → Encryption & credentials → Install
a certificate → CA certificate (the wording differs by Android/OEM), and select
`rvsdk-local-ca.crt`. Install only this generated public CA, not its private key or
the server keystore. The debug sample trusts user-installed CAs. The release resource
trusts system CAs only; debug trust does not disable TLS or hostname verification.
The sample never permits cleartext `ws://` traffic. Generating a certificate does
not install its CA in Android; installing it on macOS also does not establish Android
trust. Screen-lock confirmation or a device security setting may be required.

```sh
./gradlew :sample:assembleDebug
adb -s <device-id> install -r sample/build/outputs/apk/debug/sample-debug.apk
adb -s <device-id> shell am start -n ir.hfathi.realtime_voice_sdk/.MainActivity
```

In the sample, enter `wss://localhost:8443/voice`, allow microphone access, and choose
Start. USB `adb reverse` forwards the phone's loopback port to the Mac; it does not
create TLS itself. A successful `/health` request verifies server readiness, not
Android microphone quality or a completed voice exchange.

## Two checks

For **ECHO**, speak during the default three-second capture window. The server returns
that exact bounded PCM once, at the PCM sample rate. It ignores capture during and
after playback; choose Stop then Start for another segment. If the sound is silent,
inspect microphone permission, route and capture metrics before blaming transport.

For **REFERENCE**, stop the server and restart with `RVSDK_MODE=REFERENCE`. Start a
new sample session. After the first valid microphone frame, the server sends the
public-domain spoken word “hello” four times, with short pauses (2.7005 seconds).
The fixture isolates the downstream path
but is not a complete quality benchmark. Use headphones for an initial echo check;
open speaker/microphone tests should be recorded separately because of feedback.

Interrupt cancels the active server producer. Already transmitted bytes may have a
short tail because v1 has no turn IDs. The end-of-audio control means the server's
send window ended, not that the hardware speaker drained. The server emits no
transcripts; transcript tests use explicitly synthetic compatible controls.

Fault checks use `RVSDK_DELAY_MS=1500` or `RVSDK_DISCONNECT_AFTER_FRAMES=30`. Check the
actual error state and manual recovery with Stop/Start. Recovery is implemented at
the standalone transport layer; the session client still terminates on errors and does
not automatically resume microphone/session state. See
[transport recovery](transport-lifecycle.md) for the independent real WSS check.
SDK `HEARTBEAT` probes are echoed by payload and bypass the application's receive
sequence/disconnect counter. Ktor's RFC 6455 WebSocket ping/pong is independent.

The [30-minute streaming check](streaming-soak.md) measures JVM resources and
outstanding PCM across repeated ECHO and REFERENCE sessions using in-memory audio.

## Physical-device and recording procedure

Record the device model/API, physical/emulator status, sample commit or patch tree,
mode, capture duration, audio route and USB/Wi-Fi connection method. Run both modes,
permission denial/recovery, repeated Start/Stop, Interrupt, background/foreground,
rotation and server shutdown. Observe counters, audible clipping/dropouts and SDK
underruns during a longer run with repeated segments. These observations do not
produce a measured acoustic latency number; monotonic clocks on the Mac and phone
have unrelated origins. Keep USB and separately tested Wi-Fi results distinct.

For a manual 60–90 second demo, use a physical Android phone with scrcpy and OBS:

1. Install the tools separately and make a ten-second test capture first. The
   project does not silently install them or publish video.
2. Mirror the app with `scrcpy -s <device-id> --record rvsdk-demo.mp4`. Check that the
   recording contains the intended output audio; default forwarding may reroute
   playback to the Mac. `--audio-dup` is an optional Android 13+ device-dependent
   alternative. Record the actual route.
3. Capture scrcpy and the safe server counters in OBS. Use the Mac microphone for
   narration; do not request the Android microphone from a second recording app.
4. Show connection, a spoken echo segment, the reference fixture, Interrupt and
   Stop/Start. State that this is audio transport testing. Keep an unfiltered
   original for comparison; screen capture alone cannot prove speaker quality.
5. Export MP4/H.264 with an audio track, inspect it, and prepare a small README clip
   or Release asset for later user-reviewed publication. No video is uploaded by the
   setup commands.

For a small GitHub demo, prefer 720p/30 fps and a 60–90 second clip; use an H.264
video track, AAC audio and MP4 fast-start if re-encoding in OBS or another editor.
Check the current GitHub upload limit before attaching the file. A recording command
alone does not guarantee codec, audio presence or playback route: inspect the exported
file and play it back. Keep endpoint credentials, notifications and personal speech
out of the capture. Label on-screen fixture/transcript demonstrations as synthetic.

Scrcpy audio forwarding depends on Android version, selected source and capture policy.
Its default output capture may divert sound from the phone, and `--audio-dup` requires
supported Android/device behavior. Do not use a second phone-microphone recording source
alongside SDK capture: Android may deny access, silence a client or change its route.
Use Mac narration and headphones first, and record which output was actually heard.
OBS filters/noise suppression and scrcpy buffering change the demo audio; keep an
unfiltered comparison and do not infer physical speaker quality from a screen recording.

Suggested device evidence record:

| Field | Record from the actual run |
| --- | --- |
| Device/build | Model, Android API, physical/emulator, SDK commit and debug/release variant |
| Connection | USB forwarding or separately configured/tested Wi-Fi, endpoint port and mode |
| Audio | Input/output route, headphones/speaker, scrcpy source/duplication and native format support |
| Exercise | Duration, repeated segment count, permission denial/revocation, rotation, background, Interrupt and disconnect |
| Result | Observed clipping/dropouts, actual errors/counters, nullable native underruns and cleanup outcome |
| Latency | Measurement method and clock/signal basis, or explicitly “not measured” |

Do not subtract server and phone monotonic timestamps. A defensible acoustic latency
result needs a shared capture/time reference and a stated measurement method; SDK queue
latency estimates and headless WSS timing do not supply it. Keep quality observations
separate from measured latency and avoid a numeric target without evidence.

An emulator can verify connection/UI behavior; it cannot establish physical phone
microphone/speaker quality. If hardware is unavailable, record that limitation.

## Troubleshooting and cleanup

| Symptom | Check |
| --- | --- |
| Connection refused | Server still running, correct port, `adb -s … reverse --list`, `/health` with `--cacert` |
| Certificate failure | Import the matching `.local/ca.pem` into this device, use the debug APK, verify certificate dates and `localhost` SAN |
| Hostname failure | Keep `localhost` for USB; a LAN IP needs a matching SAN and a separate run |
| Startup audio failure | Permission and native 16 kHz mono PCM16 support; buffers are checked against platform minimum |
| Invalid SDK input | One binary envelope/message, correct CRC/length, ordered sequence and `[1,4]` interrupt |
| Queue/underrun issue | Avoid whole-file bursts; inspect actual counters/routes and use paced chunks |
| Echo repeats nothing | One segment/session by design; Stop then Start; check capture duration and microphone input |
| Gradle/JDK mismatch | Use the checked-in wrapper; Android daemon requests Java 21, server/toolchains use Java 17; allow configured provisioning or install matching JDKs |
| No fixture sound | Reference output waits for the first accepted PCM frame; inspect permission/capture and verify a fresh session |
| Silent phone during recording | Check scrcpy forwarding/duplication, media volume and the actual output route; test without screen capture |
| No transcripts or AI reply | Expected for this server; it returns fixture/loopback PCM and synthetic controls only |
| Expired/incomplete TLS setup | Check certificate dates and matching CA/keystore. The script reuses complete setups and rejects incomplete keys; stop the server and inspect the specific local setup before replacing it |

Ctrl+C stops the server and closes sessions. Remove forwarding with
`adb -s <device-id> reverse --remove tcp:8443`. Remove the imported test CA through
Android Settings when finished, and remove the downloaded public certificate from
the device. Generated `.local/` keys are ignored by Git; retain them for later local
runs or remove that specific directory manually after stopping the server. Do not
commit keys, personal recordings, credentials or local keystores.

No physical Android device was connected for the task-30 acceptance run; instrumentation
was compiled only. See [release evidence](release-notes.md#verification-evidence) for the
headless baseline and keep device/audio results pending until this procedure is run.
