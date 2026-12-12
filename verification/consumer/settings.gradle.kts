pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
    repositories {
        // These artifacts must resolve from the tested local publication, never
        // project substitution, a public repository or another cached SDK copy.
        exclusiveContent {
            forRepository {
                maven {
                    name = "verifiedMavenLocal"
                    url = uri(providers.systemProperty("maven.repo.local")
                        .getOrElse("${System.getProperty("user.home")}/.m2/repository"))
                    metadataSources {
                        if (!providers.gradleProperty("rvsdkPomOnly").map(String::toBoolean).getOrElse(false)) {
                            gradleMetadata()
                        }
                        mavenPom()
                        ignoreGradleMetadataRedirection()
                    }
                }
            }
            filter { includeGroup("ir.hfathi") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "rvsdk-published-consumer"
