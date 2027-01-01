---
title: Modules
tags:
  - kmp-graal-native
  - module
---

# Modules

There is no root Gradle build. Each directory below is its own build with its own
`settings.gradle.kts`, run with the wrapper in `sample/`
(`./sample/gradlew -p <directory> ...`). All of them import the shared version catalog
[gradle/libs.versions.toml](../gradle/libs.versions.toml). Published coordinates use the group
`io.github.pyrlyn`; nothing is published yet.

## compose-feature

Hosted Native Image Feature for Compose Desktop and Skiko. Java 21, plain `java-library`.

- [ComposeNativeImageFeature](../compose-feature/src/main/java/dev/pyrlyn/kmpgraal/ComposeNativeImageFeature.java):
  the Feature; subclass it to pass an application `RegistrationPolicy`.
- [RegistrationPolicy](../compose-feature/src/main/java/dev/pyrlyn/kmpgraal/RegistrationPolicy.java):
  immutable rules deciding which classes and resources are registered.
- `ClasspathJarScanner`, `FeatureDirectives`, `RegistrationReport`: package-private helpers for
  classpath scanning, plan directives and the build report.
- Depends on `org.graalvm.sdk:nativeimage` as `compileOnly` only.
- Tests: `policyTest`, `scannerTest`, `reportTest`, `directivesTest` (source set `policyTest`).

## gradle-plugin

The Gradle plugin `dev.pyrlyn.kmp-graal-native`, written in Kotlin.

- [KmpGraalNativePlugin](../gradle-plugin/src/main/kotlin/dev/pyrlyn/kmpgraal/gradle/KmpGraalNativePlugin.kt)
  and [KmpGraalNativeExtension](../gradle-plugin/src/main/kotlin/dev/pyrlyn/kmpgraal/gradle/KmpGraalNativeExtension.kt):
  the `kmpGraalNative { }` extension and the launcher wiring.
- `NativeImageReleaseProfile`, `NativeImageReleaseVerifier`, `VerifyNativeReleaseImage`,
  `NativeImageBinaryFormats`: the `release` profile and the `verifyNativeRelease` task.
- [reachability/](../gradle-plugin/src/main/kotlin/dev/pyrlyn/kmpgraal/gradle/reachability):
  `ReachabilityTasks` registers `kmpGraalNativeInventory` and `kmpGraalNativePlan`;
  `MetadataParser`, `ClasspathScanner` and `Inventory` build the inventory; `Contract`,
  `RegistrationPlan` and `Rule` evaluate contracts.
- [profiles/](../gradle-plugin/src/main/resources/dev/pyrlyn/kmpgraal/gradle/profiles): the bundled
  profiles `skiko-jni-0.150.2.json` and `skiko-resources-0.150.2.json`, listed in `index.txt`.
- Depends on the Native Build Tools Gradle plugin. The Kotlin stdlib is `compileOnly`, because
  Gradle supplies its own. The coordinates of the Feature library and the Graal SDK are generated
  from the version catalog by `generateLibraryCoordinates`.
- Tests: `pluginTest` (Gradle TestKit), `reachabilityTest`, `planTest`, `verifierTest`.

Documented in [[REACHABILITY_INVENTORY]], [[REGISTRATION_PLAN]] and
[[NATIVE_IMAGE_OPTIMIZATION]].

## runtime

Optional run-time helpers. Java 21, no dependencies.

- [RuntimeEnvironment](../runtime/src/main/java/dev/pyrlyn/kmpgraal/runtime/RuntimeEnvironment.java):
  `isNativeImageRuntime()`, `isNativeImageBuildTime()`, `isNativeExecutable()`,
  `isNativeSharedLibrary()`.
- [NativeResources](../runtime/src/main/java/dev/pyrlyn/kmpgraal/runtime/NativeResources.java):
  `open(anchor, absoluteName)` and `materialize(anchor, absoluteName, maxBytes)`.
- `MaterializedResource`: the closeable temporary file returned by `materialize`.
- Test: `runtimeTest`.

Documented in [[RUNTIME_INTEROP]].

## access-api

Kotlin library with the annotations (`@StaticAccess`, `@AccessExclude`, `@AccessFactory`,
`@KeepReflection`) and the contracts generated code implements (`AccessRegistry`, `TypeAccess`,
`ConstructorAccess`, `FunctionAccess`, `PropertyAccess`, `FactoryAccess`, `ParameterAccess`).
Sources are in [access-api/src/main/kotlin](../access-api/src/main/kotlin/dev/pyrlyn/kmpgraal/access).
It depends only on the Kotlin stdlib. Test: `apiTest`.

## access-codegen

Optional KSP processor that generates the adapters and the kept-reflection metadata.

- [AccessCodegenProcessor](../access-codegen/src/main/kotlin/dev/pyrlyn/kmpgraal/access/codegen/AccessCodegenProcessor.kt):
  the processor, registered through `META-INF/services`.
- `Analyzer` and `TypeMapper` validate declarations; `Renderer` and `MetadataRenderer` write the
  Kotlin sources and the metadata; `Diagnostics` holds the identifiers of every refusal reason.
- Depends on `symbol-processing-api`. Test-only: `symbol-processing-aa-embeddable`, to run the
  processor in-process.
- Tests: `codegenTest` (golden files under
  [src/fixtures](../access-codegen/src/fixtures)) and `fixtureRun` (compiles and runs the golden
  output).

Documented in [[ACCESS_CODEGEN]].

## compose-macos-arm64-metadata

Resource-only artifact with `reachability-metadata.json` and a provenance file for the tested
macOS arm64 stack. Its version names the tuple it belongs to
(`0.1.0-macos-arm64-graal25.4.4.1.1-compose1.12.2`). It is not a transitive dependency of the
Feature; an application adds it explicitly. See
[[docs/metadata/README|the reachability metadata audit]].

## sample and native-image

`sample/` is the JetBrains chat sample (Android, iOS, desktop and JS applications plus a shared
module). Its settings file includes [native-image/](../native-image) as the project
`:nativeImage` and holds the Gradle wrapper every other build uses.

`native-image/` wires Native Build Tools directly, without the convention plugin:

- [Launcher.kt](../native-image/src/main/kotlin/kmpgraal/Launcher.kt): entry point with the modes
  `app`, `window-smoke`, `render <dir>` and `compare <a> <b>`.
- `Render.kt`, `Tetris.kt`, `Compare.kt`, `WindowSmoke.kt`: offscreen screenshots, a deterministic
  canvas scene, the pixel diff and the self-closing window.
- [KmpComposeFeature.java](../native-image/src/main/java/kmpgraal/KmpComposeFeature.java): the
  sample's subclass of the Feature.
- Gradle properties read by [build.gradle.kts](../native-image/build.gradle.kts): `niOpt`,
  `niProfile`, `strictMetadata`, `experimentMetadataDir`, `reachabilityMode`.

## examples

| Directory | What it checks |
| --- | --- |
| [examples/consumer](../examples/consumer) | Independent composite build using the plugin: `:shared` (KMP with the JVM target `desktopEngine`), `:launcher` (reflection plus an `AppFeature` package fallback), `:launcher-static` (generated access registry), `:plain` (plain Java application, `composeFeature` off) |
| [examples/reachability](../examples/reachability) | Registration plan fixture: `:app` with contracts under `app/reachability/`, `:assets` with Compose resources, expected output under `expected/` |
| [examples/interop](../examples/interop) | `:shared` and `:bridge` for a Native Image shared library called from `c/host.c`, and an FFM example under `ffm/` |
| [examples/access-compose](../examples/access-compose) | The KSP processor next to the Compose compiler plugin in one compilation |

## scripts

Shell and Python (standard library only) programs under [scripts/](../scripts).

| Script | Purpose |
| --- | --- |
| `smoke.sh` | JVM render, native build, native render and window launch, pixel diff, for the sample |
| `render-smoke.sh` | Offscreen render of the sample; `NI_STRICT=1` traces the JVM and builds with exact metadata |
| `platform-smoke.py`, `windows-platform-smoke.cmd` | Same-host JVM and native render plus the self-closing window |
| `consumer-smoke.sh` | `examples/consumer` as JVM (`jvm`) or also as native executables (`native`) |
| `reachability-smoke.sh`, `reachability-compare.py`, `reachability_mode.py` | Registration plan fixture and the checks on its images |
| `access-native-smoke.sh`, `access-compose-smoke.sh` | Access adapter fixture as a strict native image; the processor with Compose |
| `interop-smoke.sh` | C host and FFM examples on Linux x64 |
| `release-audit.sh`, `staging-audit.py`, `api-snapshot.py` | Local staging repository, staged consumer, public API descriptor gate |
| `metadata-audit.py` | Partition check of the historical trace |
| `reachability-baseline.py`, `resource-inventory.py`, `skiko-jni-inventory.py` | Generators of the evidence under `docs/metadata/` and of the Skiko JNI profile |
| `test-*.py` | Dependency-free tests of the Python programs and of the GraalVM setup action |
