pluginManagement {
    // Added by kmp-graal-native: the reachability inventory task type for :nativeImage.
    includeBuild("../gradle-plugin")
    repositories {
        gradlePluginPortal()
        maven("https://packages.jetbrains.team/maven/p/cmp/dev")
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://packages.jetbrains.team/maven/p/cmp/dev")
    }

    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version("1.0.0")
}

rootProject.name = "chat-mpp"

include(":androidApp")
include(":shared")
include(":desktopApp")
include(":jsApp")

// Added by kmp-graal-native: Native Image wiring module (outside the sample tree)
include(":nativeImage")
project(":nativeImage").projectDir = file("../native-image")

// Resolve the standalone Feature library from source; external users use its Maven coordinate.
includeBuild("../compose-feature")

// Explicit, versioned metadata artifact; not a transitive dependency of the Feature.
includeBuild("../compose-macos-arm64-metadata")
