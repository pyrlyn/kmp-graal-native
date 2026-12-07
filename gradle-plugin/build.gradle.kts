import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    `java-gradle-plugin`
    alias(libs.plugins.kotlinJvm)
    `maven-publish`
}
group = "io.github.pyrlyn"
version = libs.versions.kmpGraalNative.get()
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
    withJavadocJar()
}

// Gradle 9.8.2 embeds Kotlin 2.4.10 with language version 2.2 and ships kotlin-stdlib itself, so a
// plugin must not bring its own stdlib (it would clash with the embedded one on the plugin classpath):
// - apiVersion/languageVersion 2.2 keep the compiled code within what the embedded runtime supports;
// - the stdlib is compileOnly, and the Kotlin Gradle plugin's default stdlib dependency is switched
//   off in gradle.properties, so the published POM gains no kotlin-stdlib dependency.
// https://docs.gradle.org/9.8.2/userguide/compatibility.html
// https://docs.gradle.org/9.8.2/userguide/kotlin_dsl.html
// https://docs.gradle.org/9.8.2/userguide/implementing_gradle_plugins_binary.html
kotlin {
    compilerOptions {
        apiVersion.set(KotlinVersion.KOTLIN_2_2)
        languageVersion.set(KotlinVersion.KOTLIN_2_2)
    }
}

dependencies {
    compileOnly(kotlin("stdlib"))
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
            |    static final String FEATURE_LIBRARY = "io.github.pyrlyn:compose-feature:" + LIBRARY_VERSION;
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

// main()-style functional tests using Gradle TestKit (part of the Gradle distribution, no new dependency).
val pluginTestSources = sourceSets.create("pluginTest")
pluginTestSources.compileClasspath += sourceSets.main.get().output
pluginTestSources.runtimeClasspath += sourceSets.main.get().output
gradlePlugin {
    testSourceSets(pluginTestSources)
}
dependencies {
    add(pluginTestSources.implementationConfigurationName, gradleTestKit())
}
val pluginTest = tasks.register<JavaExec>("pluginTest") {
    dependsOn(pluginTestSources.classesTaskName, tasks.pluginUnderTestMetadata)
    classpath = pluginTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.gradle.KmpGraalNativePluginTest")
    // Isolated Gradle user home so the nested TestKit builds never write to the developer's ~/.gradle.
    systemProperty("kmpGraalNative.testKitDir", layout.buildDirectory.dir("testkit").get().asFile.absolutePath)
    systemProperty("kmpGraalNative.pluginBuildDir", layout.projectDirectory.asFile.absolutePath)
    systemProperty("kmpGraalNative.gradleUserHome", layout.buildDirectory.dir("testkit-gradle-user-home").get().asFile.absolutePath)
}
// Parser, scanner and report checks need no nested Gradle build, so they stay a separate fast task.
val reachabilityTest = tasks.register<JavaExec>("reachabilityTest") {
    dependsOn(pluginTestSources.classesTaskName)
    classpath = pluginTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityInventoryTest")
}
val planTest = tasks.register<JavaExec>("planTest") {
    dependsOn(pluginTestSources.classesTaskName)
    classpath = pluginTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.gradle.reachability.RegistrationPlanTest")
}
tasks.check { dependsOn(pluginTest, reachabilityTest, planTest) }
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
