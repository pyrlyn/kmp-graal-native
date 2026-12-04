plugins { `java-library`; `maven-publish` }
group = "dev.pyrlyn.kmpgraal"
version = libs.versions.kmpGraalNative.get()
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
    withJavadocJar()
}
val runtimeTestSources = sourceSets.create("runtimeTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
val runtimeTest = tasks.register<JavaExec>("runtimeTest") {
    dependsOn(runtimeTestSources.classesTaskName)
    classpath = runtimeTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.runtime.RuntimeTest")
}
tasks.check { dependsOn(runtimeTest) }
apply(from = rootDir.resolve("../gradle/pom-license.gradle.kts"))

publishing {
    publications {
        create<MavenPublication>("runtime") { from(components["java"]) }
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
            description.set("Optional JVM / Native Image runtime context and resource lifecycle")
            url.set("https://github.com/pyrlyn/kmp-graal-native")
            scm {
                url.set("https://github.com/pyrlyn/kmp-graal-native")
                connection.set("scm:git:https://github.com/pyrlyn/kmp-graal-native.git")
            }
        }
    }
}
