plugins {
    `java-gradle-plugin`
    `maven-publish`
}
group = "dev.pyrlyn.kmpgraal"
version = "0.1.0-SNAPSHOT"
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
    withJavadocJar()
}
dependencies {
    implementation("org.graalvm.buildtools:native-gradle-plugin:1.1.17")
}
gradlePlugin {
    plugins {
        create("kmpGraalNative") {
            id = "dev.pyrlyn.kmp-graal-native"
            implementationClass = "dev.pyrlyn.kmpgraal.gradle.KmpGraalNativePlugin"
            displayName = "KMP GraalVM Native Image integration"
            description = "Build existing Kotlin JVM output as a Native Image executable"
        }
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
            description.set("KMP JVM launcher Native Image Gradle convention")
            url.set("https://github.com/pyrlyn/kmp-graal-native")
            scm {
                url.set("https://github.com/pyrlyn/kmp-graal-native")
                connection.set("scm:git:https://github.com/pyrlyn/kmp-graal-native.git")
            }
            // Root project license is intentionally pending owner decision.
        }
    }
}
