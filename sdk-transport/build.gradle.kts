import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    alias(libs.plugins.android.library)
    jacoco
    alias(libs.plugins.dokka.javadoc)
}

description = "binary voice framing and secure WebSocket transport with bounded recovery"
apply(from = rootProject.file("gradle/local-publishing.gradle.kts"))

jacoco { toolVersion = "0.8.13" }

android {
    publishing { singleVariant("release") { withSourcesJar() } }
    namespace = "ir.hfathi.sdk.transport"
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
        debug { enableUnitTestCoverage = true }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.okhttp)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.kotlin.reflect)
    testRuntimeOnly(libs.junit.platform.launcher)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    api(project(":sdk-core"))
    api(project(":sdk-security"))
}

// Changed authentication boundary plus the complete existing OkHttp lifecycle/frame-I/O classes.
val securityBoundaryClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) {
    include("ir/hfathi/sdk/transport/OkHttp*.class")
    include("ir/hfathi/sdk/transport/WebSocketConfig*.class")
}
val transportCoverageData = layout.buildDirectory.file(
    "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec"
)
val securityBoundaryCoverageReport = tasks.register<JacocoReport>("securityBoundaryCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(transportCoverageData.get().asFile.isFile) { "Missing transport coverage data" }
        check(securityBoundaryClasses.files.isNotEmpty()) { "Empty transport security scope" }
    }
    executionData(transportCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(securityBoundaryClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/security-boundary-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/security-boundary-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("securityBoundaryCoverage") {
    dependsOn(securityBoundaryCoverageReport)
    executionData(transportCoverageData)
    classDirectories.from(securityBoundaryClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

// Task 27 includes the complete changed manager/config, scheduler and existing
// OkHttp adapter. Nested classes/lambdas are included; no executable exclusions.
val reconnectClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) {
    include("ir/hfathi/sdk/transport/OkHttp*.class")
    include("ir/hfathi/sdk/transport/WebSocketConfig*.class")
    include("ir/hfathi/sdk/transport/*TransportScheduler*.class")
    include("ir/hfathi/sdk/transport/ScheduledHandle*.class")
}
val reconnectCoverageReport = tasks.register<JacocoReport>("reconnectCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(transportCoverageData.get().asFile.isFile) { "Missing transport coverage data" }
        check(reconnectClasses.files.isNotEmpty()) { "Empty reconnect coverage scope" }
    }
    executionData(transportCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(reconnectClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/reconnect-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/reconnect-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("reconnectCoverage") {
    dependsOn(reconnectCoverageReport)
    executionData(transportCoverageData)
    classDirectories.from(reconnectClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

tasks.withType<Test> {
    systemProperty("rvsdk.fixtures", rootProject.file("protocol-fixtures/v1").absolutePath)
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}

tasks.register<JavaExec>("verifyReferenceReconnect") {
    dependsOn("compileDebugUnitTestSources")
    val unitTests = tasks.named<Test>("testDebugUnitTest")
    classpath = files(unitTests.map { it.classpath }, unitTests.map { it.testClassesDirs })
    mainClass.set("ir.hfathi.sdk.transport.ReferenceReconnectCheck")
    doFirst {
        args(listOf("rvsdkReconnectEndpoint", "rvsdkReconnectTrustStore").map {
            providers.gradleProperty(it).orNull ?: error("Provide -P$it; see docs/transport-lifecycle.md")
        })
    }
}
