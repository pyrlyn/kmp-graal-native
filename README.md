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
- `.tools/` – user-local GraalVM CE 25.0.2 (not system-wide).

## Run
```bash
export GRAALVM_HOME=$PWD/.tools/graalvm-community-openjdk-25.0.2+10.1/Contents/Home
cd sample
./gradlew :nativeImage:run --args="app"                 # JVM: official sample window
./gradlew :nativeImage:nativeCompile                    # native image, -O3
./gradlew :nativeImage:nativeCompile -PniOpt=default    # native image, default (-O2)
../native-image/build/native/nativeCompile/chat-native-O3 app
cd .. && scripts/smoke.sh            # NI_OPT=default scripts/smoke.sh for the default level
```
Regenerate metadata: run the JVM build with
`-agentlib:native-image-agent=config-merge-dir=agent-out` for `render` and `app`, copy the result into META-INF.

## Status (2026-10-29, macOS arm64)
- JVM: all 16 screenshots render; window opens.
- Native Image build: PASS (-O3 accepted by GraalVM CE 25.0.2, "optimization level: 3").
- Native run: FAIL at AWT native library loading, before any Skia rendering:
  `java.lang.UnsatisfiedLinkError: Can't load library: awt | java.library.path = [.]`
  from `java.awt.Toolkit.loadLibraries` (via `SwingUtilities.invokeLater` <- `org.jetbrains.skiko.SwingDispatcher`).
  Skiko's own `libskiko-macos-arm64.dylib` loads (System.load succeeds). GraalVM Native Image does not
  support AWT on macOS (no AWT JNI libs are produced next to the binary; pointing `java.library.path`
  at the JDK's `libawt.dylib` does not help). Even offscreen `ImageComposeScene` needs AWT because
  Compose desktop dispatches via Swing.
