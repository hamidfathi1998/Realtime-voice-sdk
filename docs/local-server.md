# Local Kotlin server and Android audio checks

The server lives at [`reference-server/`](../reference-server/README.md), beside
`sample/` and the SDK modules in this repository. Its independent JVM build leaves
the Android toolchain unchanged. First apply the accepted patches through task 24,
then the task-25 server patch. Patch delivery alone is not integration or release.

## Build, TLS and USB

Use JDK 17, the checked-in Gradle wrapper, the configured Android SDK, `openssl`, and
an Android API 26+ device. Server versions, limits and all environment options are
listed in its README. From the Git root:

```sh
./gradlew -p reference-server check installDist
sh reference-server/scripts/setup-local-tls.sh
adb devices -l
adb -s <device-id> reverse tcp:8443 tcp:8443
adb -s <device-id> push reference-server/.local/ca.pem /sdcard/Download/rvsdk-local-ca.crt
```

On the Android device, open Settings → Security → Encryption & credentials → Install
a certificate → CA certificate (the wording differs by Android/OEM), and select
`rvsdk-local-ca.crt`. Install only this generated public CA, not its private key or
the server keystore. The debug sample trusts user-installed CAs. The release resource
trusts system CAs only; debug trust does not disable TLS or hostname verification.
The sample never permits cleartext `ws://` traffic. Generating a certificate does
not install its CA in Android; installing it on macOS also does not establish Android
trust. Screen-lock confirmation or a device security setting may be required.

```sh
./gradlew :sample:installDebug
adb -s <device-id> shell am start -n ir.hfathi.realtime_voice_sdk/.MainActivity
cd reference-server
RVSDK_MODE=ECHO build/install/rvsdk-reference-server/bin/rvsdk-reference-server
```

Leave that terminal running. In another terminal at the Git root:

```sh
curl --cacert reference-server/.local/ca.pem https://localhost:8443/health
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
transcripts; future sample fixture/transcript tests must label synthetic events.

Fault checks use `RVSDK_DELAY_MS=1500` or `RVSDK_DISCONNECT_AFTER_FRAMES=30`. Check the
actual error state and manual recovery with Stop/Start. Task 27 adds recovery at the
transport layer; the session client still terminates on transport errors and does
not automatically resume microphone/session state. See
[transport recovery](transport-lifecycle.md) for the independent real WSS check.
SDK `HEARTBEAT` probes are echoed by payload and bypass the application's receive
sequence/disconnect counter. Ktor's RFC 6455 WebSocket ping/pong is independent.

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

Ctrl+C stops the server and closes sessions. Remove forwarding with
`adb -s <device-id> reverse --remove tcp:8443`. Remove the imported test CA through
Android Settings when finished, and remove the downloaded public certificate from
the device. Generated `.local/` keys are ignored by Git; retain them for later local
runs or remove that specific directory manually after stopping the server. Do not
commit keys, personal recordings, credentials or local keystores.
