plugins { `java-library`; `maven-publish` }
group = "dev.pyrlyn.kmpgraal"
version = "0.1.0-macos-arm64-graal25.4.4.1.1-compose1.12.2"
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
publishing {
    publications {
        create<MavenPublication>("metadata") { from(components["java"]) }
    }
}

// Release audit writes only to an explicitly supplied local file repository.
// No remote publication destination or credentials are configured.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
publishing {
    providers.gradleProperty("stagingRepositoryDir").orNull?.let { directory ->
        repositories {
            maven {
                name = "staging"
                url = uri(file(directory))
            }
        }
    }
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.convention(project.name)
            description.set("Opt-in exact macOS ARM64 Compose reachability metadata candidate")
            url.set("https://github.com/pyrlyn/kmp-graal-native")
            scm {
                url.set("https://github.com/pyrlyn/kmp-graal-native")
                connection.set("scm:git:https://github.com/pyrlyn/kmp-graal-native.git")
            }
            // Root project license is intentionally pending owner decision.
        }
    }
}
