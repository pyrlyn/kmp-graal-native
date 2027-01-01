---
title: Architecture
tags:
  - kmp-graal-native
  - architecture
---

# Architecture

The project has a build-time side and a small optional run-time side. At build time a Gradle
plugin configures Native Build Tools for a launcher module, and a hosted Feature runs inside the
`native-image` builder. At run time an application may use two small libraries; neither is
required.

```mermaid
flowchart TD
    subgraph Gradle["Gradle (launcher module)"]
        plugin["gradle-plugin<br/>dev.pyrlyn.kmp-graal-native"]
        inventory["kmpGraalNativeInventory<br/>inventory.json / inventory.md"]
        plan["kmpGraalNativePlan<br/>plan.json / plan.md / generated/"]
        nbt["Native Build Tools<br/>nativeCompile"]
    end
    subgraph Builder["native-image builder"]
        feature["compose-feature<br/>ComposeNativeImageFeature"]
        metadata["reachability metadata<br/>(app, libraries, optional platform artifact)"]
    end
    subgraph App["application code"]
        kmp["KMP JVM target<br/>(shared module)"]
        runtime["runtime (optional)"]
        access["access-api + generated adapters (optional)"]
    end
    codegen["access-codegen<br/>KSP processor"]
    profiles["bundled profiles<br/>skiko-jni, skiko-resources"]

    plugin --> nbt
    plugin --> inventory
    plugin --> plan
    profiles --> plan
    plan -- "optimized mode: generated/ joins the image classpath" --> nbt
    kmp --> nbt
    nbt --> feature
    metadata --> nbt
    feature -- "registers reflection, JNI, resources" --> exe["native executable + sidecar libraries"]
    codegen -- "generates sources and exact metadata" --> access
    access --> kmp
    runtime --> kmp
```

## Components

### Hosted Feature

[ComposeNativeImageFeature](../compose-feature/src/main/java/dev/pyrlyn/kmpgraal/ComposeNativeImageFeature.java)
implements `org.graalvm.nativeimage.hosted.Feature`. In `beforeAnalysis` it scans the
application classpath (`ClasspathJarScanner`) and asks a `RegistrationPolicy` what to do with each
entry:

| Entry | Registration |
| --- | --- |
| Classes in `org.jetbrains.skiko.*` and `org.jetbrains.skia.*` | JNI and reflection |
| Classes in `androidx.compose.runtime.*` (when Compose is on the classpath) | reflection |
| Classes in an application package or jar the application opted in | reflection, including invocation of declared members |
| Skiko native libraries and their `.sha256` files, `icudtl.dat`, `composeResources/**` | resource |

What counts as an entry depends on the kind of classpath element:

| Classpath element | Handling |
| --- | --- |
| Jar | every entry |
| Multi-release jar | the entries the target JDK sees, under their base name, so a class or resource that exists only below `META-INF/versions/` is included |
| Exploded directory | every file, reported as `<directory name>/`; an application jar stem never matches a directory, an application package does |
| Named module | refused: the build stops when Compose, Skiko or the Feature was loaded from the module path. An application package without a single class on the classpath only prints a warning |

Application packages and jars are never selected by default. An application opts in by
subclassing the Feature with `RegistrationPolicy.defaults().withApplicationPackage(...)` or
`withApplicationJarStem(...)`.

The Feature also reads directives from `META-INF/kmp-graal-native/feature-directives.txt` on the
classpath. Directives come from the registration plan and tell the Feature which blanket
registrations an exact contract replaces. When the system property `dev.pyrlyn.kmpgraal.report`
names a file, the Feature writes a JSON report of what it registered; the smoke scripts use it to
check that a requested mode took effect.

The Graal SDK is a `compileOnly` dependency of the library, so it is never part of an
application's runtime distribution.

### Gradle plugin

[KmpGraalNativePlugin](../gradle-plugin/src/main/kotlin/dev/pyrlyn/kmpgraal/gradle/KmpGraalNativePlugin.kt)
applies `application` and `org.graalvm.buildtools.native` to a **separate JVM launcher module**
and refuses to be applied to a Kotlin Multiplatform module. It then:

- depends on the `<jvmTarget>RuntimeElements` configuration of the selected KMP project;
- adds the Feature library and `--features=<featureClass>` when `composeFeature` is true;
- sets `--no-fallback`, the optimization level, and for the `release` profile the size flags of
  `NativeImageReleaseProfile` plus the `verifyNativeRelease` task after `nativeCompile`;
- disables Native Build Tools toolchain detection: the GraalVM installation is supplied by the
  user;
- fails the build on conflicting settings (two main classes, `--features` or `-O` in `buildArgs`,
  a shared library or fallback image) instead of picking one.

### Reachability inventory and plan

Two tasks describe and optionally change what an image registers. Both write only under
`build/kmpGraalNative/`.

- `kmpGraalNativeInventory` reads the image classpath and the configuration directories of the
  binary and reports every registration rule with its origin ([[REACHABILITY_INVENTORY]]).
- `kmpGraalNativePlan` evaluates **contracts**: exact lists of classes, members and resources,
  each tied to the SHA-256 of the jars it was derived from. The plugin ships two profiles for
  Skiko 0.150.2; an application can add its own ([[REGISTRATION_PLAN]]).

The plan has three modes. `compatibility` (default) and `audit` leave the image as it is; `audit`
also reports what would be replaced. In `optimized` mode the plan's generated directory joins the
image classpath and carries directives and metadata for the Feature. A contract that does not
match the image is not applied and the blanket registration stays, unless `failOnMismatch` is
set ([[NATIVE_IMAGE_OPTIMIZATION#What happens when something does not match]]).

### Platform metadata

Metadata that came from a tracing-agent run of the chat sample is not part of the Feature.
The records that are not specific to the sample (Skiko/Skia, Compose, Kotlin and JDK/macOS
entries of that trace) are a separate, explicitly opt-in artifact,
`compose-macos-arm64-metadata`, tied to one host, GraalVM and Compose version. Records that belong to the sample stay in the sample's own module. The partition and its
audit are described in [[docs/metadata/README|the reachability metadata audit]].

### Access adapters

`access-codegen` is a KSP processor applied to one JVM target. For declarations annotated with
`@StaticAccess` or `@AccessFactory` it generates Kotlin sources: typed calls behind a
string-keyed registry object that implements the contracts of `access-api`. For `@KeepReflection`
it writes exact `reachability-metadata.json` entries with a provenance sidecar. Shapes it cannot
generate exactly are compile-time errors. See [[ACCESS_CODEGEN]].

### Runtime library

`runtime` has no dependencies. `RuntimeEnvironment` reports whether the code runs in a native
image (and whether as an executable or a shared library) from the documented `ImageInfo` system
properties. `NativeResources` opens a classpath resource as a stream, or copies it to a
caller-owned temporary file for native APIs that need a path. See [[RUNTIME_INTEROP]].

## Build flow of one image

1. The launcher module is configured by the plugin; the KMP JVM target's runtime output and the
   Feature library are on the image classpath.
2. `nativeCompile` runs. In `optimized` mode the plan task runs first and its generated directory
   is added to the image classpath.
3. Inside the builder, the Feature scans the classpath and registers classes and resources,
   honouring the directives of applied contracts. Native Image also reads the reachability
   metadata shipped by the application and its dependencies.
4. Native Image writes the executable. For a Compose Desktop image it also writes sidecar
   native libraries (AWT and related) next to it; the whole output directory is what gets distributed
   ([[PLATFORM_MATRIX]]).
5. With the `release` profile, `verifyNativeRelease` checks the binary format and the embedded
   versions of the produced executable and runs it with the configured smoke arguments. The
   executable must contain the exact pinned GraalVM version and its JDK version; a different
   GraalVM release on the same JDK is refused.

## Design decisions

These are stated in the code or the existing documents:

- **Feature API and metadata only.** No Kotlin compiler change and no private Native Image API
  ([[RESEARCH#What GraalVM actually compiles]]).
- **A separate launcher module.** Applying the Java `application` plugin inside a KMP module
  conflicts with KMP's own JVM compilation model, so the plugin targets a JVM module that depends
  on the KMP target.
- **No toolchain provisioning.** The plugin never downloads or selects a JDK; `GRAALVM_HOME`
  points at an installed GraalVM.
- **Sample traces are not library metadata.** A tracing-agent run covers only what one
  application exercised, so it is kept as evidence and partitioned, not shipped as general
  Compose metadata.
- **Conservative by default.** Blanket registration stays unless a contract is proven for the
  exact jars on the classpath; a mismatch falls back instead of producing a smaller but wrong
  image.
- **Evidence is committed.** Measurements and inventories under `docs/metadata/` are generated by
  scripts and regenerated in tests, so a number in a document can be traced to a recorded sample.
