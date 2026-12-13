import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    `java-library`
    alias(libs.plugins.jetbrains.kotlin.jvm)
    jacoco
    alias(libs.plugins.dokka.javadoc)
}

description = "token acquisition, expiry and diagnostic redaction contracts"
apply(from = rootProject.file("gradle/local-publishing.gradle.kts"))

kotlin { jvmToolchain(17) }
jacoco { toolVersion = "0.8.13" }

dependencies {
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

val securityClasses = fileTree(layout.buildDirectory.dir("classes/kotlin/main")) {
    include("ir/hfathi/sdk/security/**/*.class")
}
val securityCoverageData = layout.buildDirectory.file("jacoco/test.exec")
val securityCoverageReport = tasks.register<JacocoReport>("securityCoverageReport") {
    dependsOn("test")
    doFirst {
        check(securityClasses.files.isNotEmpty()) { "Empty security production scope" }
        check(securityCoverageData.get().asFile.isFile) { "Missing security coverage data" }
    }
    executionData(securityCoverageData)
    sourceDirectories.from(file("src/main/java"))
    classDirectories.from(securityClasses)
    reports {
        xml.required = true
        html.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/security-coverage/report.xml")
        html.outputLocation = layout.buildDirectory.dir("reports/security-coverage/html")
    }
}
tasks.register<JacocoCoverageVerification>("securityCoverage") {
    dependsOn(securityCoverageReport)
    executionData(securityCoverageData)
    classDirectories.from(securityClasses)
    violationRules {
        rule {
            listOf("LINE", "BRANCH").forEach { kind ->
                limit { counter = kind; value = "MISSEDCOUNT"; maximum = "0".toBigDecimal() }
                limit { counter = kind; value = "TOTALCOUNT"; minimum = "1".toBigDecimal() }
            }
        }
    }
}
