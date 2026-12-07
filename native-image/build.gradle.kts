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

graalvmNative {
    toolchainDetection.set(false) // use GRAALVM_HOME (user-local install in .tools)
    binaries {
        named("main") {
            imageName.set("chat-native-O$niOpt")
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
            buildArgs.addAll(
                "--features=kmpgraal.KmpComposeFeature",
                if (niOpt == "default") "-H:+UnlockExperimentalVMOptions" else "-O$niOpt",
                "-H:+ReportExceptionStackTraces",
                "--no-fallback",
                "-Djava.awt.headless=false",
            )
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
