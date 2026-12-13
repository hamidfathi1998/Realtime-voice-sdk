plugins {
    kotlin("jvm") version "2.3.21"
    application
    jacoco
}

kotlin { jvmToolchain(17) }
application { mainClass.set("ir.hfathi.rvsdk.server.ServerKt") }
sourceSets.main { resources.srcDir("fixtures") }
jacoco { toolVersion = "0.8.14" }

dependencies {
    implementation("io.ktor:ktor-server-netty:3.6.2")
    implementation("io.ktor:ktor-server-websockets:3.6.2")
    implementation("ch.qos.logback:logback-classic:1.5.32")
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
    testImplementation("io.ktor:ktor-server-test-host:3.6.2")
    testImplementation("io.ktor:ktor-client-websockets:3.6.2")
    testImplementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}

tasks.test {
    useJUnitPlatform()
    systemProperty("rvsdk.fixtures", rootDir.resolve("../protocol-fixtures/v1").absolutePath)
    systemProperty("rvsdk.speech", rootDir.resolve("fixtures/hello.pcm").absolutePath)
    systemProperty("rvsdk.serverRoot", rootDir.absolutePath)
    finalizedBy(tasks.jacocoTestReport)
}
val policyClasses = sourceSets.main.get().output.asFileTree.matching {
    include("**/policy/**")
}
tasks.jacocoTestReport {
    dependsOn(tasks.test)
    classDirectories.setFrom(policyClasses)
    reports { xml.required.set(true); html.required.set(true) }
}
tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.jacocoTestReport)
    classDirectories.setFrom(policyClasses)
    violationRules {
        rule {
            limit { counter = "LINE"; minimum = "1.0".toBigDecimal() }
            limit { counter = "BRANCH"; minimum = "1.0".toBigDecimal() }
        }
    }
    doFirst { check(!policyClasses.isEmpty) { "Coverage policy scope is empty" } }
}
tasks.check { dependsOn(tasks.jacocoTestCoverageVerification) }
