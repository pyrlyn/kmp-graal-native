---
title: Usage
tags:
  - kmp-graal-native
  - guide
---

# Usage

> [!warning]
> No artifact is published. An application consumes the modules from a checkout through Gradle
> included builds. APIs and the supported version tuple are experimental.

Requirements: an installed GraalVM CE of the pinned version with `GRAALVM_HOME` pointing at it,
and the version tuple listed in [[Build#Toolchain]].

## Gradle plugin in a launcher module

The plugin is applied to a **separate JVM launcher module**, not to the Kotlin Multiplatform
module. Applying it to a KMP module fails the build.

```kotlin
// settings.gradle.kts
pluginManagement { includeBuild("/path/to/kmp-graal-native/gradle-plugin") }
includeBuild("/path/to/kmp-graal-native/compose-feature")
include(":shared", ":launcher")
```

```kotlin
// launcher/build.gradle.kts
plugins { id("dev.pyrlyn.kmp-graal-native") }

kmpGraalNative {
    targetProject.set(":shared")      // KMP project that owns the JVM target
    jvmTarget.set("desktopEngine")    // exact name of that JVM target
    mainClass.set("example.MainKt")
    imageName.set("my-native-app")
    optimization.set("1")
}
```

```bash
./gradlew :launcher:run
GRAALVM_HOME=/path/to/graalvm ./gradlew :launcher:nativeCompile
./launcher/build/native/nativeCompile/my-native-app
```

A complete, tested example is [examples/consumer](../examples/consumer).

### Extension properties

From
[KmpGraalNativeExtension](../gradle-plugin/src/main/kotlin/dev/pyrlyn/kmpgraal/gradle/KmpGraalNativeExtension.kt)
and the conventions set in `KmpGraalNativePlugin`:

| Property | Default | Meaning |
| --- | --- | --- |
| `mainClass` | none, required | JVM entry point class |
| `imageName` | project name | Executable file name without extension |
| `optimization` | `default` | `default`, `0`, `1`, `2` or `3`; ignored by the `release` profile |
| `targetProject`, `jvmTarget` | unset | KMP project path and JVM target name; set both or neither |
| `composeFeature` | `true` | Add the Feature library and `--features=` |
| `featureClass` | `dev.pyrlyn.kmpgraal.ComposeNativeImageFeature` | Feature class; an application subclass needs `composeFeature` true |
| `profile` | `default` | `default` or `release`; `-PkmpGraalNativeProfile=` overrides it |
| `releaseSmokeArguments` | empty | Arguments for the run that `verifyNativeRelease` performs |
| `releaseSmokeTimeoutSeconds` | `120` | Timeout of that run |
| `expectedGraalVmVersion` | `25.4.4.1.1` | GraalVM version the release image must embed |

With neither `targetProject` nor `jvmTarget`, the launcher is an ordinary JVM application with
its own sources; `composeFeature.set(false)` builds a plain application without the Feature.

The plugin owns the Feature, the optimization level and the executable settings. `--features`,
`-O...`, `--fallback` or `--shared` in `graalvmNative` `buildArgs`, or a different main class or
image name there, fail the build. Other build arguments, such as
`--exact-reachability-metadata`, can be added to the `main` binary as usual.

### Release profile

`profile.set("release")` or `-PkmpGraalNativeProfile=release` replaces the optimization level
with the size-oriented flags of
[NativeImageReleaseProfile](../gradle-plugin/src/main/kotlin/dev/pyrlyn/kmpgraal/gradle/NativeImageReleaseProfile.kt)
(`-Os`, no debug information, default locales and charsets, serial GC) and runs
`verifyNativeRelease` after `nativeCompile`.

### Reachability tasks

```bash
./gradlew :launcher:kmpGraalNativeInventory
./gradlew :launcher:kmpGraalNativePlan -PkmpGraalNative.reachability.mode=audit
./gradlew :launcher:nativeCompile -PkmpGraalNative.reachability.mode=optimized
```

```kotlin
kmpGraalNative {
    reachability {
        mode.set("optimized")             // compatibility (default), audit, optimized
        // contracts.from("reachability/my-contract.json")
        // bundledProfiles.set(false)     // default true
        // failOnMismatch.set(true)       // default false
    }
}
```

Start with [[NATIVE_IMAGE_OPTIMIZATION]]; the reports are described in
[[REACHABILITY_INVENTORY]] and the contract format in [[REGISTRATION_PLAN#Contract format]].

## The Feature without the plugin

A build that configures Native Build Tools itself adds the library and selects the Feature:

```text
--features=dev.pyrlyn.kmpgraal.ComposeNativeImageFeature
```

The default Feature registers Compose and Skiko rules only. To let it register application
classes for reflection, subclass it and select the subclass instead. The Graal SDK is needed as
`compileOnly` to compile the subclass:

```java
import dev.pyrlyn.kmpgraal.ComposeNativeImageFeature;
import dev.pyrlyn.kmpgraal.RegistrationPolicy;

public final class AppFeature extends ComposeNativeImageFeature {
    public AppFeature() {
        super(RegistrationPolicy.defaults().withApplicationPackage("com.example.app"));
    }
}
```

`withApplicationJarStem("name")` selects a whole application jar instead. Precise reachability
metadata in the application is preferred over either fallback. The sample's
[native-image/build.gradle.kts](../native-image/build.gradle.kts) shows the wiring without the
plugin, including `ReachabilityTasks.registerInventory` and `registerPlan`.

Setting the system property `dev.pyrlyn.kmpgraal.report` to a file path in the image build makes
the Feature write its registration report there.

## Platform metadata (macOS arm64)

The Feature does not bring platform metadata. On the tested macOS arm64 tuple an application can
add the opt-in artifact explicitly, as described in
[[docs/metadata/README|the reachability metadata audit]].

## Runtime library

```kotlin
NativeResources.materialize(MyApp::class.java, "/assets/foo", 1024L * 1024).use { resource ->
    callFileBasedNativeApi(resource.path())
} // file deleted
```

`NativeResources.open` returns a stream; `RuntimeEnvironment` answers whether the code runs in a
native image. The application still owns the reachability metadata of its resources. Details and
the C host and FFM examples are in [[RUNTIME_INTEROP]].

## Static access adapters

Annotate the types that are looked up by name, apply KSP with the processor to the one JVM target
that contains them, and name the registry object:

```kotlin
dependencies { add("kspDesktopEngine", libs.kmp.graal.native.access.codegen) }
ksp { arg("accessCodegen.registry", "com.example.access.AppAccess") }
```

```kotlin
@StaticAccess
data class User(val name: String, val age: Int = 0, var nick: String? = null)

val type = AppAccess.require("com.example.User")
val user = type.constructor(String::class.java, Int::class.java, String::class.java)
    .newInstance("Ada", ParameterAccess.DEFAULT, null)
```

Setup, supported and refused shapes, `@KeepReflection` and the migration steps are in
[[ACCESS_CODEGEN]].

## Checking an image

Build the image under test with `--exact-reachability-metadata` and run it with
`-XX:MissingRegistrationReportingMode=Exit`. A missing registration then ends the process with
exit code 172 and names the member. The checks of this repository run that way.

A Compose Desktop image is distributed as the whole `nativeCompile/` output directory: the
executable needs the native libraries Native Image writes next to it ([[PLATFORM_MATRIX]]).
