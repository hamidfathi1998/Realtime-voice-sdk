import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import java.io.ByteArrayInputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

plugins { alias(libs.plugins.android.application) }

android {
    namespace = "ir.hfathi.rvsdk.consumer"
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "ir.hfathi.rvsdk.consumer"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

val sdkVersion = providers.gradleProperty("rvsdkVersion").get()
val sdkModules = setOf("sdk-core", "sdk-security", "sdk-audio", "sdk-transport", "sdk-client")
dependencies { implementation("ir.hfathi:sdk-client:$sdkVersion") }

tasks.register("verifyResolvedSdk") {
    group = "verification"
    description = "Checks that compile/runtime graphs contain all five published SDK modules."
    doLast {
        val report = layout.buildDirectory.file("reports/local-release/resolution.txt").get().asFile
        report.parentFile.mkdirs()
        report.writeText("")
        listOf("releaseCompileClasspath", "releaseRuntimeClasspath").forEach { name ->
            val graph = configurations.getByName(name).incoming.resolutionResult.allComponents
            val modules = graph.mapNotNull { it.id as? ModuleComponentIdentifier }
                .filter { it.group == "ir.hfathi" }
            check(modules.map { it.module }.toSet() == sdkModules) { "Incomplete SDK graph: $modules" }
            check(modules.all { it.version == sdkVersion }) { "Mixed SDK versions: $modules" }
            // Force artifact resolution too: metadata-only success is insufficient.
            val files = configurations.getByName(name).resolve()
            check(files.isNotEmpty()) { "Empty $name artifacts" }
            report.appendText("$name\n${modules.sortedBy { it.module }.joinToString("\n")}\n")
        }
        println(report.readText())
    }
}

tasks.register("verifyPublishedArtifacts") {
    group = "verification"
    description = "Inspects local POMs, module metadata, binaries, sources and generated API docs."
    doLast {
        val repository = file(providers.systemProperty("maven.repo.local")
            .getOrElse("${System.getProperty("user.home")}/.m2/repository"))
        val dependencies = mapOf(
            "sdk-core" to emptySet(), "sdk-security" to emptySet(),
            "sdk-audio" to setOf("sdk-core"),
            "sdk-transport" to setOf("sdk-core", "sdk-security"),
            "sdk-client" to setOf("sdk-core", "sdk-audio", "sdk-transport", "sdk-security")
        )
        val report = layout.buildDirectory.file("reports/local-release/artifacts.txt").get().asFile
        report.parentFile.mkdirs()
        report.writeText("")
        sdkModules.sorted().forEach { module ->
            val directory = repository.resolve("ir/hfathi/$module/$sdkVersion")
            val base = "$module-$sdkVersion"
            val pom = directory.resolve("$base.pom")
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom)
            val project = document.documentElement
            fun org.w3c.dom.Element.value(name: String) = getElementsByTagName(name).item(0).textContent
            check(project.value("groupId") == "ir.hfathi")
            check(project.value("artifactId") == module && project.value("version") == sdkVersion)
            check(project.value("name").contains(module))
            val internal = (0 until document.getElementsByTagName("dependency").length).map {
                document.getElementsByTagName("dependency").item(it) as org.w3c.dom.Element
            }.filter { it.value("groupId") == "ir.hfathi" }
            check(internal.map { it.value("artifactId") }.toSet() == dependencies.getValue(module))
            check(internal.all { it.value("version") == sdkVersion && it.value("scope") == "compile" })
            val isAndroid = module in setOf("sdk-audio", "sdk-transport", "sdk-client")
            val packaging = project.getElementsByTagName("packaging").item(0)?.textContent ?: "jar"
            check(packaging == if (isAndroid) "aar" else "jar")
            check(directory.resolve("$base.module").isFile) { "Missing Gradle module metadata: $module" }
            ZipFile(directory.resolve("$base.${if (isAndroid) "aar" else "jar"}")).use { binary ->
                if (isAndroid) {
                    check(binary.getEntry("AndroidManifest.xml") != null)
                    val rules = binary.getInputStream(binary.getEntry("proguard.txt")).reader().readText()
                    check("-keepattributes" in rules && "-keep class ir.hfathi.sdk.**" !in rules)
                    val classes = binary.getInputStream(binary.getEntry("classes.jar")).readBytes()
                    ZipInputStream(ByteArrayInputStream(classes)).use { jar ->
                        check(generateSequence { jar.nextEntry }.any { it.name.startsWith("ir/hfathi/sdk/") && it.name.endsWith(".class") })
                    }
                } else {
                    check(binary.entries().asSequence().any { it.name.startsWith("ir/hfathi/sdk/") && it.name.endsWith(".class") })
                }
            }
            ZipFile(directory.resolve("$base-sources.jar")).use { sources ->
                check(sources.entries().asSequence().any { it.name.endsWith(".kt") })
                check(sources.entries().asSequence().none { "/test/" in it.name || "/androidTest/" in it.name })
            }
            ZipFile(directory.resolve("$base-javadoc.jar")).use { docs ->
                check(docs.getEntry("index.html") != null)
                check(docs.entries().asSequence().any { it.name.startsWith("ir/hfathi/sdk/") && it.name.endsWith(".html") }) {
                    "Missing SDK API pages: $module"
                }
            }
            report.appendText("ir.hfathi:$module:$sdkVersion: binary, POM, module metadata, sources, Javadoc OK\n")
        }
        println(report.readText())
    }
}

tasks.register("verifyMinifiedConsumer") {
    group = "verification"
    dependsOn("assembleRelease", "verifyResolvedSdk", "verifyPublishedArtifacts")
    doLast {
        val apk = layout.buildDirectory.file("outputs/apk/release/rvsdk-published-consumer-release-unsigned.apk").get().asFile
        ZipFile(apk).use { check(it.getEntry("classes.dex") != null && it.getEntry("AndroidManifest.xml") != null) }
        check(layout.buildDirectory.file("outputs/mapping/release/mapping.txt").get().asFile.length() > 0)
        val report = layout.buildDirectory.file("reports/local-release/minified.txt").get().asFile
        report.writeText("R8 minified consumer APK built from Maven artifacts: ${apk.name}\nCompile/build smoke only; no device execution.\n")
        println(report.readText())
    }
}
