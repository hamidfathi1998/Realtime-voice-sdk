# Sustained PCM over local WSS

The [sample check](../sample/scripts/check-reference-events.py) can run a timed
duplex workload against the two reference server modes. From the repository root,
with `JAVA_HOME` pointing to JDK 17 and the [Android build tools](ci.md) installed, run

```sh
./gradlew -p reference-server check installDist --max-workers=2
sh reference-server/scripts/setup-local-tls.sh
python3 sample/scripts/check-reference-events.py --soak-seconds 1800
```

The timer includes the first two sessions and rounds up to a complete segment.
Use `--soak-seconds 1` to check one pair. Without the option the script runs the
usual sample controller smoke checks. The long run is separate from unit tests.

## Workload and measurements

The [runner](../sample/src/test/java/ir/hfathi/realtime_voice_sdk/ReferenceSoak.kt)
alternates two reusable `DefaultRealtimeVoiceClient` instances, one per server.
Each session opens a fresh verified TLS socket and sends 100 frames of 16 kHz
mono PCM16 through `sendAudio`, with a 20 ms delay after each 640-byte frame.
ECHO returns all 64,000 bytes. REFERENCE plays the 86,416-byte speech fixture
while input continues. The runner waits for the end control, checks every byte,
stops the session and verifies idle state, stopped audio and a disconnected socket.
It retains at most one response per endpoint, capped at 160,000 bytes each.

The client samples its JVM after the first pair, at segment boundaries following
each minute, on disposal and after 5 seconds. Runs of at least a minute add a
65-second idle sample. The launcher reads each server's `/health` approximately
once per minute and checks totals at the end. `peak` counts audio frames between
the transport callback and the in-memory player write, including work in progress.
`pending` must reach zero after every segment. The counters exclude socket buffers,
control frames and native audio queues. Descriptor counts require a Unix JVM.

## Results for `9dcdb34`

On macOS arm64 with Corretto 17.0.6+10 and a 128 MiB maximum heap per JVM, the
run completed **476 sessions in 1,802 seconds**. Each server received 23,800
frames. The client verified 35,799,008 returned PCM bytes. All 31 pairs of server
health samples showed at most one active session in total. Both servers ended
with zero active sessions and zero errors.

| Client sample | Sessions | Used heap (KiB) | Live threads | SDK schedulers | OkHttp threads | Open descriptors | Peak outstanding PCM |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| First pair, 8 s | 2 | 22,960 | 17 | 1 | 4 | 167 | 1 |
| 602 s | 155 | 51,851 | 17 | 1 | 3 | 167 | 1 |
| 1,202 s | 314 | 14,105 | 19 | 1 | 4 | 167 | 1 |
| 1,802 s | 476 | 50,984 | 19 | 1 | 4 | 167 | 1 |
| 5 s after disposal | 476 | 50,984 | 17 | 0 | 3 | 167 | 0 |
| 65 s after disposal | 476 | 50,984 | 13 | 0 | 0 | 167 | 0 |

Across all 30 running samples, the peak outstanding PCM count reached two.
Used heap fluctuated between 14,105 and 82,777 KiB, with repeated drops and
no sustained increase in the sampled minima. A separate `lsof` check at the
five-second cooldown found 158 JAR descriptors and no TCP sockets in the client.
Six shared coroutine dispatcher workers remained at the final sample. The SDK
scheduler and OkHttp threads had exited. No forced GC was used. These observations
cover this workload only and cannot rule out leaks or establish device audio quality.

The first trial exposed a close during overlapping REFERENCE playback and capture
after only 62,720 returned bytes. Cancelling a pending receive at the playback
deadline could leave an incoming frame undelivered and trigger Ktor's bounded
channel close policy. The server now selects between the next frame and the
deadline. A 17-session trial and the full run above completed with that change.
