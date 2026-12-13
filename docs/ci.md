# Headless CI and measured coverage

The GitHub Actions workflow in [`.github/workflows/ci.yml`](../.github/workflows/ci.yml)
is the reproducible headless gate for the Android SDK and the local Kotlin reference
server. It runs on Ubuntu with Temurin JDK 17 as the launcher and the checked-in
Gradle 9.2.1 wrapper. The Android root build's `gradle/gradle-daemon-jvm.properties`
requests a Java 21 daemon; configured toolchain provisioning resolves that separately.
JVM library/server toolchains and Android Java source/target levels remain 17. The
independent server/consumer builds do not inherit the root daemon criteria file.
It does not run an Android instrumentation test: compiling instrumentation sources is
the strongest result available when no emulator or physical device is provisioned.
It also does not measure microphone, speaker, acoustic quality, route behavior or
latency. The separate local WSS smoke commands exchange deterministic in-memory PCM.

## Commands

Run the same gates locally from the repository root with `JAVA_HOME` pointing to
JDK 17, Android SDK platform 36.1/build-tools 36.1.0 and the requested Java 21 daemon
available or provisionable. See [tooling baseline](release-notes.md#tooling-baseline).

```sh
./gradlew -p reference-server check installDist \
  --rerun-tasks --console=plain --max-workers=2

./gradlew \
  :sdk-core:test :sdk-core:koverXmlReport :sdk-core:koverHtmlReport :sdk-core:koverVerify \
  :sdk-security:test :sdk-security:securityCoverage \
  :sdk-audio:testDebugUnitTest \
  :sdk-audio:recordingConfigCoverage \
  :sdk-audio:recorderLifecycleCoverage \
  :sdk-audio:deviceDiscoveryCoverage \
  :sdk-audio:playbackConfigCoverage \
  :sdk-audio:playerLifecycleCoverage \
  :sdk-audio:playbackMetricsCoverage \
  :sdk-audio:resamplingCoverage \
  :sdk-audio:audioControlsCoverage \
  :sdk-client:testDebugUnitTest :sdk-client:sessionCoverage \
  :sdk-transport:testDebugUnitTest \
  :sdk-transport:reconnectCoverage \
  :sdk-transport:securityBoundaryCoverage \
  :sample:testDebugUnitTest :sample:samplePolicyCoverage \
  :sample:lintDebug \
  :sdk-audio:assembleDebug :sdk-transport:assembleDebug :sample:assembleDebug \
  :sdk-audio:compileDebugAndroidTestKotlin \
  :sdk-transport:compileDebugAndroidTestKotlin \
  :sample:compileDebugAndroidTestKotlin \
  --rerun-tasks --console=plain --max-workers=2

sh reference-server/scripts/setup-local-tls.sh
python3 sample/scripts/check-reference-events.py
python3 sample/scripts/check-reference-events.py --soak-seconds 1
python3 sdk-transport/scripts/check-reference-reconnect.py
```

The short [duplex streaming check](streaming-soak.md) completes one ECHO and
REFERENCE pair. The 30-minute measurement is opt-in.

CI also runs the [Maven Local publication and isolated consumer](local-release.md)
checks, including a minified release build with Gradle module metadata and with
POM-only resolution. These use an isolated repository under `build/local-release/m2`
and publish nothing to a remote Maven repository.

The server build is intentionally independent. Its Kotlin 2.3.21, Ktor/Netty 3.6.2,
JUnit 5.10.2, JaCoCo 0.8.14 and JVM 17 pins are declared in
[`reference-server/build.gradle.kts`](../reference-server/build.gradle.kts); the
Android build uses its own version catalog and does not consume the server's
dependencies. The server is built with the root wrapper so the Gradle distribution
itself is also pinned in `gradle/wrapper/gradle-wrapper.properties`.

## Coverage scopes

Every scoped JaCoCo task requires a nonempty production class set and **zero missed
LINE and BRANCH counters**. The core Kover task applies the same 100% verification to
the Kotlin/JVM module. XML and HTML reports are generated under each module's
`build/reports/` directory and are uploaded by CI.

| Gate | Production scope | Deliberate exclusions |
| --- | --- | --- |
| `sdk-core:koverVerify` | Core Kotlin/JVM production code | Kover's Kotlin compiler-generated implementation details are not a separate SDK policy; no Android framework is present in this module. |
| `sdk-security:securityCoverage` | `ir/hfathi/sdk/security/**/*.class` | No SDK executable security class is excluded; this is not a whole dependency graph claim. |
| `sdk-audio:*Coverage` | The explicit recording, recorder, device/routing, playback, metrics, resampling and audio-control class patterns in `sdk-audio/build.gradle.kts` | Android framework/runtime internals, generated resources and unrelated audio classes outside the named task scope. Nested classes and lambdas in each named pattern are included. |
| `sdk-client:sessionCoverage` | `ir/hfathi/sdk/client/**/*.class` | Android-generated resource/manifest classes; the scope is client production code, not third-party/framework bytecode. |
| `sdk-transport:reconnectCoverage` | OkHttp transport, `WebSocketConfig`, scheduler and `ScheduledHandle` classes | Android-generated resources, third-party OkHttp code and protocol classes outside the named reconnect scope. |
| `sdk-transport:securityBoundaryCoverage` | OkHttp transport and `WebSocketConfig` classes | Same generated/framework/third-party exclusions; this is the authentication/transport boundary scope, not all transport policy. |
| `sample:samplePolicyCoverage` | `ir/hfathi/realtime_voice_sdk/session/**/*.class` | Activity/ViewModel composition, Android view binding, generated resources and native Android adapters. The session policy is the executable, platform-independent sample scope. |
| `reference-server:jacocoTestCoverageVerification` | `ir/hfathi/rvsdk/server/policy/**` including codec, sequence, limits, pacing and audio policy | Ktor/Netty/TLS/environment/counter binding in `Server.kt`, framework bytecode and generated classes. Those bindings are exercised by in-memory and real TLS integration tests but are not represented as a 100% policy claim. |

The exclusions are scope definitions, not hidden coverage suppression: no `@Generated`,
empty class directory or zero-total report is accepted by the verification tasks. A
device/emulator run, physical audio quality check and hardware latency measurement are
outside this CI gate and must be reported separately when actually performed.

## Failure probe

The coverage gate has been checked with a temporary local mutation: an uncalled
policy method containing a conditional branch was added to the reference-server
source, and `jacocoTestCoverageVerification` failed on the resulting missed line
and branch. The method was then removed and the clean gate passed again. The
repository does not retain that experiment. This confirms that a passing CI result
is an enforced measured gate rather than a report-only step.
