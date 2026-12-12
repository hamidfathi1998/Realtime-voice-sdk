import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication

// Only Maven Local is configured. No remote repository, signing or credentials.
apply(plugin = "maven-publish")

plugins.withId("java-library") {
    extensions.configure<JavaPluginExtension> { withSourcesJar() }
}

val apiJavadocJar = tasks.register<Jar>("apiJavadocJar") {
    dependsOn("dokkaGeneratePublicationJavadoc")
    archiveClassifier.set("javadoc")
    from(layout.buildDirectory.dir("dokka/javadoc"))
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// AGP creates its release component after evaluating the Android DSL.
afterEvaluate {
    extensions.configure<PublishingExtension> {
        publications.register<MavenPublication>("release") {
            from(components[if (plugins.hasPlugin("com.android.library")) "release" else "java"])
            artifactId = project.name
            artifact(apiJavadocJar)
            pom {
                name.set("Realtime Voice SDK — ${project.name}")
                description.set("Kotlin voice SDK: ${project.description}")
                url.set("https://github.com/hamidfathi1998/Realtime-voice-sdk")
                scm {
                    url.set("https://github.com/hamidfathi1998/Realtime-voice-sdk")
                    connection.set("scm:git:https://github.com/hamidfathi1998/Realtime-voice-sdk.git")
                }
                developers {
                    developer { id.set("hamidfathi1998"); name.set("Hamid Fathi") }
                }
            }
        }
    }
}
