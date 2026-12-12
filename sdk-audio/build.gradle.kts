import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    alias(libs.plugins.android.library)
    jacoco
    alias(libs.plugins.dokka.javadoc)
}

description = "Android PCM recording, playback, routing and audio controls"
apply(from = rootProject.file("gradle/local-publishing.gradle.kts"))

jacoco { toolVersion = "0.8.13" }

android {
    publishing { singleVariant("release") { withSourcesJar() } }
    namespace = "ir.hfathi.sdk.audio"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 26

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    api(project(":sdk-core"))
}

tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> {
        // Robolectric loads application bytecode without a code-source location.
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*") // JDK reflection machinery, never SDK production code.
    }
}

// Task-10 production scope, including nested/generated classes in the changed sources.
// No executable adapter/config logic is excluded. Not a whole-SDK coverage claim.
val recordingCoverageClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) {
    include("ir/hfathi/sdk/audio/RecordingConfig*.class")
    include("ir/hfathi/sdk/audio/AudioRecord*.class")
    include("ir/hfathi/sdk/audio/AndroidAudioRecord*.class")
}
val recordingCoverageData = layout.buildDirectory.file(
    "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec"
)

val requireRecordingCoverageInputs = tasks.register("requireRecordingCoverageInputs") {
    dependsOn("testDebugUnitTest")
    doLast {
        check(recordingCoverageData.get().asFile.isFile) { "Missing recording coverage execution data" }
        check(recordingCoverageClasses.files.isNotEmpty()) { "Empty recording coverage class scope" }
    }
}

val recordingConfigCoverageReport = tasks.register<JacocoReport>("recordingConfigCoverageReport") {
    dependsOn(requireRecordingCoverageInputs)
    executionData(recordingCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(recordingCoverageClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/recording-config-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/recording-config-coverage/html")
    }
}

tasks.register<JacocoCoverageVerification>("recordingConfigCoverage") {
    dependsOn(recordingConfigCoverageReport)
    executionData(recordingCoverageData)
    classDirectories.from(recordingCoverageClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit {
                    counter = kind
                    value = "MISSEDCOUNT"
                    maximum = "0".toBigDecimal()
                }
                limit {
                    counter = kind
                    value = "TOTALCOUNT"
                    minimum = "1".toBigDecimal()
                }
            }
        }
    }
}

// Task-11/12 executable lifecycle, frame delivery and statistics, including worker lambdas.
val recorderLifecycleClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) {
    include("ir/hfathi/sdk/audio/AndroidAudioRecorder*.class")
    include("ir/hfathi/sdk/audio/RecordingStatistics*.class")
}

val recorderLifecycleCoverageReport = tasks.register<JacocoReport>("recorderLifecycleCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(recordingCoverageData.get().asFile.isFile) { "Missing recorder coverage execution data" }
        check(recorderLifecycleClasses.files.isNotEmpty()) { "Empty recorder lifecycle class scope" }
    }
    executionData(recordingCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(recorderLifecycleClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/recorder-lifecycle-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/recorder-lifecycle-coverage/html")
    }
}

tasks.register<JacocoCoverageVerification>("recorderLifecycleCoverage") {
    dependsOn(recorderLifecycleCoverageReport)
    executionData(recordingCoverageData)
    classDirectories.from(recorderLifecycleClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

val deviceDiscoveryClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) {
    include("ir/hfathi/sdk/audio/AndroidAudioDevice*.class")
    include("ir/hfathi/sdk/audio/PlatformAudioDevice*.class")
    include("ir/hfathi/sdk/audio/MusicStreamVolume*.class")
}
val deviceDiscoveryCoverageReport = tasks.register<JacocoReport>("deviceDiscoveryCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(recordingCoverageData.get().asFile.isFile) { "Missing device discovery coverage data" }
        check(deviceDiscoveryClasses.files.isNotEmpty()) { "Empty device discovery scope" }
    }
    executionData(recordingCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(deviceDiscoveryClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/device-discovery-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/device-discovery-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("deviceDiscoveryCoverage") {
    dependsOn(deviceDiscoveryCoverageReport)
    executionData(recordingCoverageData)
    classDirectories.from(deviceDiscoveryClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

val playbackConfigClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) {
    include("ir/hfathi/sdk/audio/PlaybackConfig*.class")
    include("ir/hfathi/sdk/audio/AudioTrack*.class")
    include("ir/hfathi/sdk/audio/AndroidAudioTrack*.class")
}
val playbackConfigCoverageReport = tasks.register<JacocoReport>("playbackConfigCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(recordingCoverageData.get().asFile.isFile) { "Missing playback config coverage data" }
        check(playbackConfigClasses.files.isNotEmpty()) { "Empty playback config scope" }
    }
    executionData(recordingCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(playbackConfigClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/playback-config-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/playback-config-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("playbackConfigCoverage") {
    dependsOn(playbackConfigCoverageReport)
    executionData(recordingCoverageData)
    classDirectories.from(playbackConfigClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

val playerLifecycleClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) { include("ir/hfathi/sdk/audio/AndroidAudioPlayer*.class") }
val playerLifecycleCoverageReport = tasks.register<JacocoReport>("playerLifecycleCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(recordingCoverageData.get().asFile.isFile) { "Missing player coverage data" }
        check(playerLifecycleClasses.files.isNotEmpty()) { "Empty player lifecycle scope" }
    }
    executionData(recordingCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(playerLifecycleClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/player-lifecycle-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/player-lifecycle-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("playerLifecycleCoverage") {
    dependsOn(playerLifecycleCoverageReport)
    executionData(recordingCoverageData)
    classDirectories.from(playerLifecycleClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

val playbackMetricsClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) {
    include("ir/hfathi/sdk/audio/PlaybackMetrics*.class")
    include("ir/hfathi/sdk/audio/PlaybackStatistics*.class")
    include("ir/hfathi/sdk/audio/PlaybackTelemetry*.class")
}
val playbackMetricsCoverageReport = tasks.register<JacocoReport>("playbackMetricsCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(recordingCoverageData.get().asFile.isFile) { "Missing playback metrics coverage data" }
        check(playbackMetricsClasses.files.isNotEmpty()) { "Empty playback metrics scope" }
    }
    executionData(recordingCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(playbackMetricsClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/playback-metrics-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/playback-metrics-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("playbackMetricsCoverage") {
    dependsOn(playbackMetricsCoverageReport)
    executionData(recordingCoverageData)
    classDirectories.from(playbackMetricsClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

val resamplingClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) { include("ir/hfathi/sdk/audio/PcmResampler*.class") }
val resamplingCoverageReport = tasks.register<JacocoReport>("resamplingCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(recordingCoverageData.get().asFile.isFile) { "Missing resampling coverage data" }
        check(resamplingClasses.files.isNotEmpty()) { "Empty resampling scope" }
    }
    executionData(recordingCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(resamplingClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/resampling-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/resampling-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("resamplingCoverage") {
    dependsOn(resamplingCoverageReport)
    executionData(recordingCoverageData)
    classDirectories.from(resamplingClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

val audioControlsClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) {
    include("ir/hfathi/sdk/audio/AudioEffect*.class")
    include("ir/hfathi/sdk/audio/AndroidAudioEffect*.class")
    include("ir/hfathi/sdk/audio/EffectAudioRecord*.class")
    include("ir/hfathi/sdk/audio/PlaybackVolume*.class")
}
val audioControlsCoverageReport = tasks.register<JacocoReport>("audioControlsCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(recordingCoverageData.get().asFile.isFile) { "Missing audio controls coverage data" }
        check(audioControlsClasses.files.isNotEmpty()) { "Empty audio controls scope" }
    }
    executionData(recordingCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(audioControlsClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/audio-controls-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/audio-controls-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("audioControlsCoverage") {
    dependsOn(audioControlsCoverageReport)
    executionData(recordingCoverageData)
    classDirectories.from(audioControlsClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}
