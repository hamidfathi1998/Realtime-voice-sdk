plugins {
    `java-library`
    alias(libs.plugins.jetbrains.kotlin.jvm)
    alias(libs.plugins.kover)
    alias(libs.plugins.dokka.javadoc)
}

description = "platform-independent PCM, state machine and session contracts"
apply(from = rootProject.file("gradle/local-publishing.gradle.kts"))

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "skipped", "failed") }
}

kover {
    reports {
        verify {
            rule { minBound(100) }
        }
    }
}
