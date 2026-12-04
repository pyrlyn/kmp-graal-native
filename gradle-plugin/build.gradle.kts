plugins {
    `java-gradle-plugin`
    `maven-publish`
}
group = "dev.pyrlyn.kmpgraal"
version = libs.versions.kmpGraalNative.get()
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
    withJavadocJar()
}
dependencies {
    implementation(libs.graal.native.gradle.plugin)
}

val verifierTestSources = sourceSets.create("verifierTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}

dependencies {
    add(verifierTestSources.implementationConfigurationName, gradleApi())
}

val verifierTest = tasks.register<JavaExec>("verifierTest") {
    dependsOn(verifierTestSources.classesTaskName)
    classpath = verifierTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.gradle.NativeImageReleaseVerifierTest")
}

tasks.check { dependsOn(verifierTest) }

// Library coordinates used by the plugin are generated from the shared version catalog, so the
// public constants FEATURE_LIBRARY / SDK stay compile-time constants without a hardcoded version.
val sharedVersionCatalog = rootDir.resolve("../gradle/libs.versions.toml")
val generatedCoordinatesDir = layout.buildDirectory.dir("generated/sources/libraryCoordinates/java")

fun catalogVersion(catalog: String, name: String): String {
    val pattern = Regex("""(?m)^\s*""" + Regex.escape(name) + """\s*=\s*"([^"]+)"""")
    val matches = pattern.findAll(catalog).toList()
    require(matches.size == 1) { "Expected exactly one version '$name' in $sharedVersionCatalog" }
    return matches.single().groupValues[1]
}

val generateLibraryCoordinates = tasks.register("generateLibraryCoordinates") {
    val catalogFile = sharedVersionCatalog
    val outputDir = generatedCoordinatesDir
    inputs.file(catalogFile).withPropertyName("versionCatalog")
    outputs.dir(outputDir).withPropertyName("generatedSources")
    doLast {
        val catalog = catalogFile.readText()
        val libraryVersion = catalogVersion(catalog, "kmpGraalNative")
        val graalSdkVersion = catalogVersion(catalog, "graalSdk")
        val target = outputDir.get().file("dev/pyrlyn/kmpgraal/gradle/LibraryCoordinates.java").asFile
        target.parentFile.mkdirs()
        target.writeText(
            """
            |package dev.pyrlyn.kmpgraal.gradle;
            |
            |/** Generated from gradle/libs.versions.toml by generateLibraryCoordinates. Do not edit. */
            |final class LibraryCoordinates {
            |    private LibraryCoordinates() {}
            |
            |    static final String LIBRARY_VERSION = "$libraryVersion";
            |    static final String FEATURE_LIBRARY = "dev.pyrlyn.kmpgraal:compose-feature:" + LIBRARY_VERSION;
            |    static final String SDK = "org.graalvm.sdk:nativeimage:$graalSdkVersion";
            |}
            |
            """.trimMargin(),
        )
    }
}

sourceSets.main {
    java.srcDir(generateLibraryCoordinates)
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
apply(from = rootDir.resolve("../gradle/pom-license.gradle.kts"))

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
        }
    }
}
