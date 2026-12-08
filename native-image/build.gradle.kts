// Native Image wiring around the unmodified official Compose Multiplatform "chat" sample.
// Optimization level is selectable with -PniOpt=<level> (default "3" => -O3) so -O3 vs default can be compared.
plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeMultiplatform)
    application
    alias(libs.plugins.graalvmNative)
    // Only for the reachability inventory task type; this module wires Native Build Tools itself.
    id("dev.pyrlyn.kmp-graal-native") apply false
}

dependencies {
    implementation(project(":desktopApp"))
    implementation(project(":shared"))
    implementation(libs.kmp.graal.native.feature)
    // The traced platform metadata is version/host-specific. Do not include it on other hosts.
    if (System.getProperty("os.name") == "Mac OS X" && System.getProperty("os.arch") == "aarch64") {
        runtimeOnly(libs.compose.macos.arm64.metadata)
    }
    implementation(compose.desktop.currentOs)
    implementation(compose.material)
    implementation(compose.components.resources)
    // Feature API only at build time (provided by native-image itself).
    compileOnly(libs.graal.sdk.nativeimage)
}

kotlin { jvmToolchain(21) }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }

application { mainClass.set("kmpgraal.LauncherKt") }

val niOpt = (findProperty("niOpt") as String?) ?: "3"
val niProfile = (findProperty("niProfile") as String?) ?: "default"
val releaseProfile = niProfile == "release"
val releaseImageName = "chat-native-release"
val buildOutputJsonFileName = "native-image-build-output.json"
val generateDebugInfoDisabled = "0"
val sizeOptimizationLevel = "s"
val serialGcName = "serial"

graalvmNative {
    toolchainDetection.set(false) // use GRAALVM_HOME (user-local install in .tools)
    binaries {
        named("main") {
            imageName.set(if (releaseProfile) releaseImageName else "chat-native-O$niOpt")
            mainClass.set("kmpgraal.LauncherKt")
            if (providers.gradleProperty("strictMetadata").orNull == "true") {
                buildArgs.add("--exact-reachability-metadata")
            }
            providers.gradleProperty("experimentMetadataDir").orNull?.let { directory ->
                // Hosted platform experiment only: use fresh app-owned agent output, never publish it.
                val metadata = file(directory)
                require(metadata.resolve("reachability-metadata.json").isFile) {
                    "experimentMetadataDir must contain reachability-metadata.json"
                }
                buildArgs.add("-H:ConfigurationFileDirectories=${metadata.absolutePath}")
            }
            val defaultArgs = listOf(
                "--features=kmpgraal.KmpComposeFeature",
                if (niOpt == "default") "-H:+UnlockExperimentalVMOptions" else "-O$niOpt",
                "-H:+ReportExceptionStackTraces",
                "--no-fallback",
                "-Djava.awt.headless=false",
            )
            val releaseJson = layout.buildDirectory
                .file("native/nativeCompile/$buildOutputJsonFileName")
                .get().asFile.absolutePath
            val releaseArgs = listOf(
                "--features=kmpgraal.KmpComposeFeature",
                "-O$sizeOptimizationLevel",
                "-H:GenerateDebugInfo=$generateDebugInfoDisabled",
                // -H:+StripDebugInfo is rejected on macOS in GraalVM CE 25.4.4.1.1.
                "-H:+RemoveUnusedSymbols",
                "-H:+DeleteLocalSymbols",
                "-H:-IncludeAllLocales",
                "-H:-AddAllCharsets",
                "--gc=$serialGcName",
                "-H:+ReduceImplicitExceptionStackTraceInformation",
                "-H:+UnlockExperimentalVMOptions",
                "-H:BuildOutputJSONFile=$releaseJson",
                "-H:+ReportExceptionStackTraces",
                "--no-fallback",
                "-Djava.awt.headless=false",
            )
            buildArgs.addAll(if (releaseProfile) releaseArgs else defaultArgs)
        }
    }
    metadataRepository { enabled.set(true) }
}

dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityTasks.registerInventory(project, "main", provider { true })

// -PreachabilityMode=audit|optimized; the default builds the image exactly as before.
val reachability = extensions.create<dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityExtension>("kmpGraalReachability")
reachability.mode.set(providers.gradleProperty("reachabilityMode").orElse("compatibility"))
dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityTasks.registerPlan(project, "main", provider { true }, reachability)

tasks.withType<Copy>().configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
tasks.withType<Sync>().configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
