# kmp-graal-native

Compose Multiplatform (Kotlin Multiplatform + Skiko/Skia) on GraalVM Native Image using only the
Feature API and reachability metadata. No Kotlin compiler changes.

## Layout
- `sample/` – official JetBrains sample `examples/chat` copied verbatim from
  github.com/JetBrains/compose-multiplatform @ f8ca339d8b2ec19b4471ef216181747233363e61.
  Only change: 3 lines appended to `sample/settings.gradle.kts` to include `:nativeImage`.
- `native-image/` – added module:
  - `src/main/java/kmpgraal/KmpComposeFeature.java` – Feature: JNI + reflection for skiko/skia,
    reflection for sample + compose runtime, resources for `libskiko-*.dylib(.sha256)` and composeResources.
  - `src/main/resources/META-INF/native-image/kmpgraal/kmp-compose/reachability-metadata.json` –
    generated with `native-image-agent` (JVM render + app run).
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
Regenerate metadata: run the JVM build with
`-agentlib:native-image-agent=config-merge-dir=agent-out` for `render` and `app`, copy the result into META-INF.

## Versions (latest stable as of 2026-10-29)
GraalVM CE 25.4.4.1.1, Kotlin 2.4.21, Compose Multiplatform 1.12.2 (Skiko 0.150.2), Gradle 9.8.2,
org.graalvm.buildtools.native 1.1.17, org.graalvm.sdk:nativeimage 25.4.4.1.1.
Bumped in the sample: `gradle.properties` (kotlin.version, compose.version) and the Gradle wrapper only.

| GraalVM \ Compose | 1.12.0 (Kotlin 2.4.20, Gradle 9.5.0) | 1.12.2 (Kotlin 2.4.21, Gradle 9.8.2) |
|---|---|---|
| CE 25.0.2 | FAIL: `Can't load library: awt` | not run |
| CE 25.4.4.1.1 | PASS (15/15 match) | PASS (15/15 match) - default |

## Status (2026-10-29, macOS arm64, Apple Silicon)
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
