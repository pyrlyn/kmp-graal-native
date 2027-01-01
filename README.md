> [!WARNING]
> **In development.** This project has no stable release yet.

<h1><picture><source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg"><img src="assets/logo.svg" width="32" height="32" align="absmiddle" alt=""></picture> kmp-graal-native</h1>

Compose Multiplatform (Kotlin Multiplatform + Skiko/Skia) on GraalVM Native Image using only the
Feature API and reachability metadata. No Kotlin compiler changes.

Documentation starts at [docs/Home.md](docs/Home.md).

## Reusable library (experimental)

The standalone `compose-feature/` Java library separates shared Native Image Feature logic
from the chat sample. Build and run its registration policy checks with:

```bash
./sample/gradlew -p compose-feature check jar
```

It is intended as the hosted dependency `io.github.pyrlyn:compose-feature:0.1.0-SNAPSHOT`;
the current sample resolves it directly via a Gradle included build. It is **not published** yet.
In an external JVM desktop application with the library available, explicitly select
`--features=dev.pyrlyn.kmpgraal.ComposeNativeImageFeature` in Native Build Tools. This
registers Compose/Skiko rules only; keep application reachability metadata in the app.
Explicit app packages/jar stems register declared members for reflective invocation/access as well
as queries; default Compose/Skiko reflection rules remain query-only.
If broad fallback registration is required, subclass and specify explicit Java package
or application jar stem (sample adapter below):

```java
import dev.pyrlyn.kmpgraal.ComposeNativeImageFeature;
import dev.pyrlyn.kmpgraal.RegistrationPolicy;

public final class AppFeature extends ComposeNativeImageFeature {
    public AppFeature() {
        super(RegistrationPolicy.defaults().withApplicationPackage("com.example.app"));
    }
}
```

Select the subclass instead of the default Feature; supply the Graal hosted API as
`compileOnly` if compiling an adapter. The API is hosted at image build time, not
the Kotlin/Native runtime. The Feature does not transitively bundle platform metadata. A separate opt-in
macOS ARM64 metadata artifact is documented in [the reachability audit](docs/metadata/README.md). See [research and roadmap](docs/RESEARCH.md).

## Gradle integration (experimental, composite build)

A convention plugin now wires Native Build Tools to an existing Kotlin JVM target.
It deliberately uses a **separate JVM launcher module**, which avoids applying Gradle's
Java/application plugin to the Kotlin Multiplatform project itself.

In an independent Gradle consumer, include the two source builds from an available checkout
until Maven publication is ready:

```kotlin
// settings.gradle.kts
pluginManagement { includeBuild("/path/to/kmp-graal-native/gradle-plugin") }
includeBuild("/path/to/kmp-graal-native/compose-feature")
include(":shared", ":launcher")
```

Keep your existing KMP target, e.g. `kotlin { jvm("desktopEngine") }`. In the launcher:

```kotlin
plugins { id("dev.pyrlyn.kmp-graal-native") }
kmpGraalNative {
    targetProject.set(":shared")      // explicit KMP producer project
    jvmTarget.set("desktopEngine")   // exact existing JVM target name
    mainClass.set("example.MainKt")
    imageName.set("my-native-app")
    optimization.set("1")           // default, 0, 1, 2, or 3
    // profile.set("release")         // optional: -Os and other safe size flags
    // featureClass.set("example.AppFeature") // optional app-owned Feature subclass
}
```

Run:

```bash
./gradlew :launcher:run
GRAALVM_HOME=/path/to/pinned/graalvm ./gradlew :launcher:nativeCompile
./launcher/build/native/nativeCompile/my-native-app
```

The plugin's default profile leaves Native Image flags unchanged. Set
`kmpGraalNative.profile` to `release`, or pass `-PkmpGraalNativeProfile=release`,
to apply the size-oriented flags (`-Os`, no debug info, default locales/charsets,
serial GC) and to run the post-build release verifier. The sample module uses
`-PniProfile=release` for the same profile.

Set neither `targetProject` nor `jvmTarget` for an ordinary Java/JVM launcher that
contains its own application sources; `composeFeature.set(false)` disables the hosted
Compose library for a plain app. The plugin requires a user-provided GraalVM installation;
it does not download a toolchain. Supported API and exact version tuple are experimental.

See [independent consumer fixture](examples/consumer), or run `scripts/consumer-smoke.sh jvm`
for JVM plus configuration-negative checks; use `native` with GraalVM to build/run both
real Native Image executables. This fixture is not Compose Desktop rendering; the separate
chat sample render workflow continues to cover the Compose/Skiko stack.

`./gradlew :launcher:kmpGraalNativeInventory` writes a read-only report of the image classpath
and of every Native Image registration with its origin; see
[reachability inventory](docs/REACHABILITY_INVENTORY.md).

`kmpGraalNative { reachability { mode.set("audit") } }` reports which blanket registrations an
exact contract could replace, and `optimized` applies them; the default `compatibility` changes
nothing. `-PkmpGraalNative.reachability.mode=compatibility|audit|optimized` overrides the build
script from the command line. See [registration plan and exact contracts](docs/REGISTRATION_PLAN.md).

Start with [Native Image optimization](docs/NATIVE_IMAGE_OPTIMIZATION.md): how to adopt and
leave `optimized` mode, what happens when a profile does not match, which combinations are
tested, and what was measured. For the Compose chat sample on macOS arm64 the executable went
from 102,650,584 to 75,773,240 bytes; a plain JVM application and a KMP consumer without
Compose are unchanged, and no application starts or runs faster.

## Optional runtime / C interop

See [runtime API and native interop](docs/RUNTIME_INTEROP.md) for the
dependency-free Java 21 runtime artifact, explicit resource lifecycle,
versioned C ABI shared-library example and independent JDK 25 FFM example.
They are separate from GUI support and not yet published as packages.

## Generated static access adapters (experimental)

An application with a known type model can drop reflection, and with it the reflection
registration, for the types it opts in. `access-api` is a Kotlin artifact, whose only dependency is the Kotlin stdlib, with the
annotations and registry contracts; `access-codegen` is an optional KSP processor, applied to one
JVM target, that generates typed calls and a string-keyed registry.

```kotlin
@StaticAccess                                   // source-retained, class file unchanged
class ReflectiveMessage { fun suffix() = "desktopEngine" }
```

```java
// was: Class.forName(key).getDeclaredConstructor().newInstance() + getMethod("suffix").invoke(...)
TypeAccess<?> type = ConsumerAccess.INSTANCE.require(key);
Object value = type.function("suffix").invoke(type.constructor().newInstance());
```

Unsupported shapes are compile-time errors and generate nothing; reflection that has to stay is
declared with `@KeepReflection` and becomes exact reachability metadata with a provenance sidecar.
It does not convert arbitrary dynamic reflection. Design, the exact supported and refused shapes,
and migration steps are in [docs/ACCESS_CODEGEN.md](docs/ACCESS_CODEGEN.md).

`examples/consumer` carries both variants: `:launcher` (reflection plus the `AppFeature` package
fallback) and `:launcher-static` (generated registry, plain Java entry point, no application
reflection). `scripts/consumer-smoke.sh native` builds and runs both in the default configuration
and again as strict images, requires identical output each time, and prints the build reports of
the strict builds. Measured on macOS arm64 with GraalVM CE 25.4.4.1.1, `-O1`, eight builds of each
variant:

| Build report field | Without adapter | With adapter | Delta |
|---|---:|---:|---:|
| `types.reflection` | 243 | 240 | -3 |
| `methods.reflection` | 492 to 496 | 487 to 493 | not reproducible |
| `fields.reflection` | 35 | 35 | 0 |
| `types.reachable` | 4096 | 4107 | +11 |
| `methods.reachable` | 18455 | 18469 | +14 |
| `fields.reachable` | 4655 | 4668 | +13 |
| `code_area.bytes` | 5312992 to 5313040 | 5315200 to 5316544 | +2176 to +3536 |
| `total_bytes` | 13063896 | 13063904 | +8 |

The migration removes the reflection registration of the application classes. For this one-type
example the generated adapter adds more reachable code than the removed registration saves, so
the image is not smaller. Details and the per-method view are in
[docs/ACCESS_CODEGEN.md](docs/ACCESS_CODEGEN.md#measured-effect).

## Release preparation

The [release audit](docs/RELEASE_PREPARATION.md) stages Maven artifacts and
the Gradle plugin marker into a local file repository, checks public API
descriptors and repeated jar bytes, and tests a staged consumer. This is not
public publication. Project license and actual support matrix remain explicit
release gates.

Published modules (`compose-feature`, `runtime`, `gradle-plugin`, `access-api`, `access-codegen`)
also attach a javadoc jar (`withJavadocJar()`), staged next to the binary and sources jars; the
Kotlin-only `access-codegen` has no Java sources, so its javadoc jar is empty. The resource-only
`compose-macos-arm64-metadata` artifact has no Java sources and publishes no javadoc.

## Tests

All tests are plain `main()`-style Java checks (no test framework dependency) and run as part of
`check`:

```bash
./sample/gradlew -p compose-feature check   # policyTest (RegistrationPolicy) + reportTest (registration report) + scannerTest (classpath scanning) + directivesTest (exact contracts)
./sample/gradlew -p runtime check           # runtimeTest
./sample/gradlew -p gradle-plugin check     # pluginTest (Gradle TestKit functional checks of the plugin) + reachabilityTest (inventory) + planTest (contracts and registration plan)
scripts/reachability-smoke.sh               # registration plan fixture on the JVM; add `native` with GRAALVM_HOME for strict images
./sample/gradlew -p access-api check        # apiTest (lookup and default-argument contract)
./sample/gradlew -p access-codegen check    # codegenTest (generator golden files, diagnostics) + fixtureRun (compiled golden output)
```

Two scripts go beyond `check` for the access modules. `scripts/access-native-smoke.sh` (needs
`GRAALVM_HOME`) builds the generator's runtime fixture as a strict Native Image and requires the
output of the JVM run, plus exit status 172 for a member without a metadata entry.
`scripts/access-compose-smoke.sh` builds `examples/access-compose`, a JVM module that applies the
Compose compiler plugin together with the processor.

`access-codegen` is the one module with a test-only dependency: `symbol-processing-aa-embeddable`,
KSP's own programmatic entry point, so the processor runs in-process instead of in a nested Gradle
build. The tests themselves are still plain `main()` programs.

`scannerTest` exercises the package-private `ClasspathJarScanner`, which selects resource and
class entries from classpath jars and directories before `ComposeNativeImageFeature` registers them with the
Native Image hosted APIs. `pluginTest` uses Gradle TestKit (part of Gradle itself) with throwaway
builds under `gradle-plugin/build/testkit` and an isolated Gradle user home there; it checks the
plugin's dependencies, tasks, Native Image build arguments, KMP target wiring and validation errors,
and that the inventory task is up to date on a second run and comes from the build cache in a
second checkout. `reachabilityTest` checks metadata parsing (current schema, legacy files, overloads,
unknown content), classpath scanning and the determinism of the inventory report.

## Layout
- `sample/` – official JetBrains sample `examples/chat` copied verbatim from
  github.com/JetBrains/compose-multiplatform @ f8ca339d8b2ec19b4471ef216181747233363e61.
  Local changes include wiring `:nativeImage` and the standalone Feature library in settings.
- `compose-feature/` – standalone reusable hosted Java API and registration policy.
- `compose-macos-arm64-metadata/` – separate version-specific metadata candidate for the tested macOS ARM64 stack.
- `runtime/` – optional dependency-free runtime context and resource lifecycle.
- `access-api/` – Kotlin annotations and registry contracts for generated access adapters; depends only on the Kotlin stdlib.
- `access-codegen/` – optional KSP processor generating those adapters and exact kept-reflection metadata.
- `examples/access-compose/` – JVM module checking the processor next to the Compose compiler plugin.
- `examples/interop/` – external C host and independent JDK 25 FFM examples.
- `gradle-plugin/` – JVM launcher integration plugin; `examples/consumer/` tests its independent use.
- `native-image/` – sample integration module:
  - `src/main/java/kmpgraal/KmpComposeFeature.java` – sample-specific adapter for the reusable Feature.
  - `src/main/resources/META-INF/native-image/kmpgraal/kmp-compose/reachability-metadata.json` –
    sample-owned subset of the original `native-image-agent` trace. Platform records are in the separate metadata candidate.
  - `src/main/kotlin/kmpgraal/` – `Launcher.kt` (modes `app` | `render <dir>` | `compare <a> <b>`),
    `Render.kt` (component screenshots via `ImageComposeScene`), `Tetris.kt` (deterministic Canvas Tetris),
    `Compare.kt` (pixel diff).
  - `build.gradle.kts` – `org.graalvm.buildtools.native` with `--features=kmpgraal.KmpComposeFeature`, `-O3`.
- `scripts/smoke.sh` – end-to-end smoke test.
- `.tools/` – user-local GraalVM CE 25.4.4.1.1 (25.0.2 kept for the failure repro), not system-wide.

## Run
```bash
export GRAALVM_HOME=$PWD/.tools/graalvm-community-25.4.4.1.1+1.1/Contents/Home
cd sample
./gradlew :nativeImage:run --args="app"                 # JVM: official sample window
./gradlew :nativeImage:nativeCompile                    # native image, -O3
./gradlew :nativeImage:nativeCompile -PniOpt=default    # native image, default (-O2)
../native-image/build/native/nativeCompile/chat-native-O3 app
cd .. && scripts/smoke.sh            # NI_OPT=default scripts/smoke.sh for the default level
```
Compare fresh agent metadata and run strict native render:
`GRAALVM_HOME=/path/to/exact/graalvm NI_STRICT=1 scripts/render-smoke.sh`. Review diffs before updating any metadata; do not blindly copy a new agent trace into the reusable artifact.

## Versions (latest stable as of 2026-10-29)
GraalVM CE 25.4.4.1.1, Kotlin 2.4.21, Compose Multiplatform 1.12.2 (Skiko 0.150.2), Gradle 9.8.2,
org.graalvm.buildtools.native 1.1.17, org.graalvm.sdk:nativeimage 25.4.4.1.1, KSP 2.3.15 (access-codegen only).
Bumped in the sample: `gradle.properties` (kotlin.version, compose.version) and the Gradle wrapper only.

Dependency, plugin and library versions live in one shared Gradle version catalog,
[`gradle/libs.versions.toml`](gradle/libs.versions.toml). Each build (the library modules,
`examples/*` and `sample/`, which also builds `native-image/`) imports it as `libs` in its
`settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}
```

Build scripts then use `libs.*` accessors, and published module versions are
`version = libs.versions.kmpGraalNative.get()`. The Gradle plugin's public constants
`FEATURE_LIBRARY` and `SDK` are filled from the same catalog by the
`generateLibraryCoordinates` task, so they contain no hardcoded version. Bump versions in the
catalog (and the Gradle wrapper) only.
### Tool pins in `mise.toml`

The root [`mise.toml`](mise.toml) records the tool versions this repository uses:
Temurin 21 (`java`, the Gradle toolchain and `actions/setup-java`) and Gradle 9.8.2
(the `sample/` wrapper).

GraalVM CE is not a mise `[tools]` entry. CI needs the exact archive of release tag
`graal-25.4.4.1.1` with a verified SHA-256, and mise's `java` plugin cannot name that
release tag. Instead, the `[env]` table of `mise.toml` holds the release tag, the archive
prefix, the download base URL and the SHA-256 of each platform archive. The composite
action [`.github/actions/setup-graalvm`](.github/actions/setup-graalvm/action.yml) reads
those values, so all workflows share one GraalVM download and verification step.
`mise env` exports the same `GRAALVM_CE_*` variables in a local shell. When bumping
GraalVM CE, update only `mise.toml`.

| GraalVM \ Compose | 1.12.0 (Kotlin 2.4.20, Gradle 9.5.0) | 1.12.2 (Kotlin 2.4.21, Gradle 9.8.2) |
|---|---|---|
| CE 25.0.2 | FAIL: `Can't load library: awt` | not run |
| CE 25.4.4.1.1 | PASS (15/15 match) | PASS (15/15 match) - default |

See [actual-host platform matrix](docs/PLATFORM_MATRIX.md) for strict relocated distribution and window smoke experiments.

## Historical prototype status (2026-10-29, macOS arm64, Apple Silicon)
GraalVM CE **25.4.4.1.1** (Innovation 4, JDK 25.0.4.1.1), user-local in `.tools/` - required.

| check | -O3 | default (-O2) |
|---|---|---|
| native-image build | PASS, 1m17s | PASS, 61s |
| binary size | 131 MiB | 98 MiB |
| app mode: KMP entry + window process alive 8s | PASS | PASS |
| 15 deterministic screenshots vs JVM | 15/15 identical | 15/15 identical |

`sample_ChatAppWithScaffold` differs in every run (also JVM vs JVM): the sample itself uses
`Random` colors, the wall clock and timed messages. O3 vs default: 15/15 identical.

### Why AWT is needed
Compose Desktop is built on AWT/Swing: `ComposeWindow` is a `JFrame`, Skiko renders through
`skiko-awt` (`SkiaLayer` is an AWT component), and `Dispatchers.Main` / `postDelayed` use
`org.jetbrains.skiko.SwingDispatcher` (`SwingUtilities.invokeLater`). Even offscreen
`ImageComposeScene` goes through it. It cannot be excluded without changing Compose itself.

### The `Can't load library: awt` failure and the fix
With GraalVM CE 25.0.2 the binary fails with
`java.lang.UnsatisfiedLinkError: Can't load library: awt | java.library.path = [.]`
(`java.awt.Toolkit.loadLibraries`). Cause: on Darwin native-image did not copy AWT libraries,
did not create the `libjvm`/`libjava` shims and did not register AWT JNI
(`JNIRegistrationAWTSupport` was `@Platforms(LINUX, WINDOWS)`, `afterImageWrite` returned early on Darwin):
oracle/graal#4124, #13272. A user Feature cannot fix this: the needed APIs
(`com.oracle.svm.core.jdk.NativeLibrarySupport`, `com.oracle.svm.hosted.c.NativeLibraries`) are not exported,
and pointing `java.library.path` at the JDK's `libawt.dylib` still fails (its `JNI_OnLoad` expects HotSpot).
Fixed upstream by oracle/graal#13282 (GR-74511, merged 2026-05); GraalVM CE 25.4.4.1.1 emits
`libawt*.dylib, libfontmanager, libfreetype, liblcms, libmlib_image, libjavajpeg, libosxapp, libosxui`
plus `libjvm`/`libjava` shims next to the binary. Ship the whole `nativeCompile/` directory.
