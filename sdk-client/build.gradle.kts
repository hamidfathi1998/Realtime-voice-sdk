import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    alias(libs.plugins.android.library)
    jacoco
    alias(libs.plugins.dokka.javadoc)
}

description = "session lifecycle and duplex PCM composition over Android audio and transport"
apply(from = rootProject.file("gradle/local-publishing.gradle.kts"))

jacoco { toolVersion = "0.8.13" }

android {
    publishing { singleVariant("release") { withSourcesJar() } }
    namespace = "ir.hfathi.sdk.client"
    compileSdk {
        version = release(36) { minorApiLevel = 1 }
    }
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    buildTypes { debug { enableUnitTestCoverage = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":sdk-core"))
    api(project(":sdk-audio"))
    api(project(":sdk-transport"))
    api(project(":sdk-security"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.mockwebserver)
}

// Entire client production package, including nested coroutine/lambda classes.
// Android-generated resource/manifest classes contain no client policy.
val sessionClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) { include("ir/hfathi/sdk/client/**/*.class") }
val sessionData = layout.buildDirectory.file(
    "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec"
)
val sessionCoverageReport = tasks.register<JacocoReport>("sessionCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(sessionData.get().asFile.isFile) { "Missing session coverage data" }
        check(sessionClasses.files.isNotEmpty()) { "Empty session production scope" }
    }
    executionData(sessionData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(sessionClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/session-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/session-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("sessionCoverage") {
    dependsOn(sessionCoverageReport)
    executionData(sessionData)
    classDirectories.from(sessionClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}
