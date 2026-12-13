import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    alias(libs.plugins.android.application)
    jacoco
}

jacoco { toolVersion = "0.8.13" }

android {
    namespace = "ir.hfathi.realtime_voice_sdk"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "ir.hfathi.realtime_voice_sdk"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { viewBinding = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    implementation(project(":sdk-core"))
    implementation(project(":sdk-audio"))
    implementation(project(":sdk-transport"))
    implementation(project(":sdk-client"))
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
}

tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

// All non-framework sample policy, including coroutine and nested classes.
// Activity/ViewModel/view binding and the Android adapter composition contain framework wiring.
val samplePolicyClasses = fileTree(layout.buildDirectory.dir(
    "intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
)) { include("ir/hfathi/realtime_voice_sdk/session/**/*.class") }
val samplePolicyData = layout.buildDirectory.file(
    "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec"
)
val samplePolicyCoverageReport = tasks.register<JacocoReport>("samplePolicyCoverageReport") {
    dependsOn("testDebugUnitTest")
    doFirst {
        check(samplePolicyClasses.files.isNotEmpty()) { "Empty sample policy scope" }
        check(samplePolicyData.get().asFile.isFile) { "Missing sample policy coverage data" }
    }
    executionData(samplePolicyData)
    classDirectories.from(samplePolicyClasses)
    sourceDirectories.from(file("src/main/java"))
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/sample-policy-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/sample-policy-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("samplePolicyCoverage") {
    dependsOn(samplePolicyCoverageReport)
    executionData(samplePolicyData)
    classDirectories.from(samplePolicyClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}

// Explicit live-engine check, separate from deterministic unit tests and device audio.
tasks.register<JavaExec>("verifyReferenceServer") {
    dependsOn("compileDebugUnitTestSources")
    val unitTests = tasks.named<Test>("testDebugUnitTest")
    classpath = files(unitTests.map { it.classpath }, unitTests.map { it.testClassesDirs })
    mainClass.set("ir.hfathi.realtime_voice_sdk.ReferenceServerCheck")
    doFirst {
        args(listOf("rvsdkSmokeEndpoint", "rvsdkSmokePcm", "rvsdkSmokeTrustStore").map {
            providers.gradleProperty(it).orNull ?: error("Provide -P$it (see sample/scripts/check-reference-events.py)")
        })
    }
}

// Opt in via sample/scripts/check-reference-events.py --soak-seconds 1800.
tasks.register("prepareReferenceSoak") {
    dependsOn("compileDebugUnitTestSources")
    val unitTests = tasks.named<Test>("testDebugUnitTest")
    val runtime = files(unitTests.map { it.testClassesDirs }, unitTests.map { it.classpath })
    inputs.files(runtime)
    val classpathFile = layout.buildDirectory.file("soak/classpath.txt")
    doLast {
        val target = classpathFile.get().asFile
        target.parentFile.mkdirs()
        target.writeText(runtime.asPath)
    }
}
