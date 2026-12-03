// Native Image wiring around the unmodified official Compose Multiplatform "chat" sample.
// Optimization level is selectable with -PniOpt=<level> (default "3" => -O3) so -O3 vs default can be compared.
plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeMultiplatform)
    application
    id("org.graalvm.buildtools.native") version "1.1.17"
}

dependencies {
    implementation(project(":desktopApp"))
    implementation(project(":shared"))
    implementation("dev.pyrlyn.kmpgraal:compose-feature:0.1.0-SNAPSHOT")
    implementation(compose.desktop.currentOs)
    implementation(compose.material)
    implementation(compose.components.resources)
    // Feature API only at build time (provided by native-image itself).
    compileOnly("org.graalvm.sdk:nativeimage:25.4.4.1.1")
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

tasks.withType<Copy>().configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
tasks.withType<Sync>().configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
