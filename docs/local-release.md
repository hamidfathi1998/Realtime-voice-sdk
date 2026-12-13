# Maven Local publication and isolated consumer

The five SDK libraries publish as `ir.hfathi:<module>:0.1.0-alpha`:

| Artifact | Binary | Public SDK dependencies |
| --- | --- | --- |
| `sdk-core` | JAR | None; coroutines remain a public dependency |
| `sdk-security` | JAR | None; coroutines remain a public dependency |
| `sdk-audio` | Release AAR | `sdk-core` |
| `sdk-transport` | Release AAR | `sdk-core`, `sdk-security` |
| `sdk-client` | Release AAR | All four libraries above |

Each publication includes a POM, Gradle module metadata, a sources JAR and a Javadoc
JAR generated from Kotlin API comments with Dokka 2.3.1. The version matches
`VoiceSdkCore.VERSION`. This is an alpha local build; no public repository,
credentials, signing or release tag is configured. `sample/`, the verification app
and `reference-server/` are not Maven SDK artifacts.

## Publish and inspect

Set `JAVA_HOME` to JDK 17 and use the checked-in wrapper with Android SDK platform
36.1/build-tools 36.1.0. The Android root requests a Java 21 daemon independently of
that launcher; library JVM toolchains and Java source/target remain 17. The independent
consumer can run with JDK 17. See [tooling baseline](release-notes.md#tooling-baseline).
To publish into the usual Maven Local repository:

```sh
./gradlew publishToMavenLocal --console=plain --max-workers=2
./gradlew -p verification/consumer verifyMinifiedConsumer --console=plain --max-workers=2
```

For a repeatable check independent of other Maven Local artifacts, direct **both**
builds to an empty, task-specific repository under the ignored `build/` directory:

```sh
./gradlew publishToMavenLocal \
  -Dmaven.repo.local="$PWD/build/local-release/m2" --console=plain --max-workers=2
./gradlew -p verification/consumer verifyMinifiedConsumer \
  -Dmaven.repo.local="$PWD/build/local-release/m2" --console=plain --max-workers=2
./gradlew -p verification/consumer verifyMinifiedConsumer -PrvsdkPomOnly=true \
  -Dmaven.repo.local="$PWD/build/local-release/m2" --rerun-tasks --console=plain --max-workers=2
```

The consumer is an independent Gradle build: it is not included in root settings,
has no project/composite dependency substitution and declares only
`implementation("ir.hfathi:sdk-client:0.1.0-alpha")`. The shared version catalog
pins its Android tooling but supplies no SDK source dependency. Exclusive repository
content ensures `ir.hfathi` artifacts come from the selected local directory.

`verifyMinifiedConsumer` resolves compile and runtime graphs, checks all five module
versions, inspects POM scopes/dependencies, AAR bytecode/manifest/consumer rules,
sources and generated API docs, and builds an R8-minified release APK. The POM-only
run disables Gradle metadata to verify that Maven dependency metadata also works.
Reports are in `verification/consumer/build/reports/local-release/`; the APK and R8
mapping are under that build's `outputs/` directory. The APK is unsigned and is not
installed by these commands.

The consumer uses direct SDK API calls to link session composition, native audio
adapters and protocol conversion. It does not start a session or acquire microphone
access. A successful compile/R8 build establishes artifact linking and shrinker
compatibility for this usage, not runtime microphone/speaker quality or full API
binary compatibility. Host apps still request microphone consent and declare their
network/audio permissions.

## Consumer shrinker rules

The release AARs carry `consumer-rules.pro`. SDK classes use direct calls, so no
keep-all SDK rule is added; R8 can remove unused paths. Generic, nested-class and
annotation attributes are retained. OkHttp and coroutines carry their own rules in
their artifacts. There is no global `-dontwarn` to hide unresolved classes.

## Companion server

The local server remains an independent build in the same repository. Reproduce its
distribution and startup from the repository root:

```sh
./gradlew -p reference-server check installDist --console=plain --max-workers=2
sh reference-server/scripts/setup-local-tls.sh
cd reference-server
RVSDK_MODE=ECHO build/install/rvsdk-reference-server/bin/rvsdk-reference-server
```

In another terminal, from the Git root:

```sh
curl --cacert reference-server/.local/ca.pem https://localhost:8443/health
```

Stop with Ctrl+C. Follow
[local TLS, USB and device setup](local-server.md) for the sample's actual audio
checks. The headless [CI WSS checks](ci.md) validate exact in-memory PCM over the
real Netty/TLS engine. The server is not uploaded or embedded in the SDK's AARs.
