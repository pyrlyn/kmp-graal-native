---
title: Build and test
tags:
  - kmp-graal-native
  - guide
---

# Build and test

## Toolchain

| Tool | Version | Where it is pinned |
| --- | --- | --- |
| JDK for Gradle and the Java toolchain | Temurin 21 | [mise.toml](../mise.toml), `JavaLanguageVersion.of(21)` in the build files |
| Gradle | 9.8.2 | [mise.toml](../mise.toml) and the wrapper in `sample/gradle/wrapper` |
| GraalVM CE | 25.4.4.1.1 (JDK 25.0.4.1.1) | `[env]` table of [mise.toml](../mise.toml): release tag, archive prefix, SHA-256 per platform |
| Kotlin | 2.4.21 | [gradle/libs.versions.toml](../gradle/libs.versions.toml) |
| Compose Multiplatform | 1.12.2 | same catalog |
| Native Build Tools | 1.1.17 | same catalog |
| Graal SDK (`org.graalvm.sdk:nativeimage`) | 25.4.4.1.1 | same catalog |
| KSP | 2.3.15 | same catalog, used by `access-codegen` only |

GraalVM is not installed by the build. Every native step expects `GRAALVM_HOME` to point at an
installed GraalVM CE of the pinned version. In CI the composite action
[.github/actions/setup-graalvm](../.github/actions/setup-graalvm/action.yml) downloads the archive
named in `mise.toml` and verifies its SHA-256 on Linux and macOS runners; the Windows job of the
`Platform` workflow downloads and verifies the Windows archive in its own step.

Versions are changed in the version catalog, `mise.toml` and the Gradle wrapper only.

## Layout of the builds

There is no root build. Each module is a standalone Gradle build, run with the wrapper that
lives in `sample/`:

```bash
./sample/gradlew -p <module directory> <tasks>
```

Builds that need another module resolve it from source with `includeBuild`
(see [[Modules]]).

## Module checks

All tests are plain `main()` programs registered as `JavaExec` tasks and attached to `check`;
there is no test framework dependency.

```bash
./sample/gradlew -p compose-feature check jar   # policyTest, scannerTest, reportTest, directivesTest
./sample/gradlew -p runtime check               # runtimeTest
./sample/gradlew -p gradle-plugin check         # pluginTest, reachabilityTest, planTest, verifierTest
./sample/gradlew -p access-api check            # apiTest
./sample/gradlew -p access-codegen check        # codegenTest, fixtureRun
```

`codegenTest` compares the generator output with the committed golden files;
`-PupdateGolden=true` rewrites them.

## Script checks

Python checks, run by the `library` job without Gradle or GraalVM:

```bash
python3 -B scripts/test-platform-smoke.py
python3 -B scripts/test-reachability-baseline.py
python3 -B scripts/test-skiko-jni-inventory.py
python3 -B scripts/test-resource-inventory.py
python3 -B scripts/test-setup-graalvm.py
python3 scripts/metadata-audit.py
```

`test-reachability-baseline.py` regenerates every `baseline.md` and `compare.md` under
`docs/metadata/` from the committed samples and requires them to be identical, and
`test-resource-inventory.py` does the same for its fixture output. Those files are changed by
rerunning the generator, not by hand.

Smoke scripts. Unless noted they need `GRAALVM_HOME`:

```bash
scripts/access-compose-smoke.sh                 # JVM only
scripts/consumer-smoke.sh jvm                   # JVM only
scripts/consumer-smoke.sh native
scripts/access-native-smoke.sh
scripts/reachability-smoke.sh                   # JVM; add `native` for strict images
scripts/interop-smoke.sh                        # Linux x64 only
scripts/render-smoke.sh                         # NI_STRICT=1 for exact reachability metadata
python3 scripts/platform-smoke.py --display hosted-desktop
scripts/release-audit.sh jvm                    # or `native`
```

Environment variables read by the smoke scripts include `NI_OPT`, `NI_PROFILE`, `NI_STRICT`,
`NI_SKIP_RENDER` and `REACHABILITY_MODE`. The scripts write their run output under `out/`, which
is ignored by Git.

## The sample

```bash
cd sample
./gradlew :nativeImage:run --args="app"                 # JVM: the sample window
./gradlew :nativeImage:nativeCompile                    # native image, -O3
./gradlew :nativeImage:nativeCompile -PniOpt=default    # default optimization level
./gradlew :nativeImage:nativeCompile -PniProfile=release
```

The executable is written to `native-image/build/native/nativeCompile/` as `chat-native-O<level>`
or `chat-native-release`. `scripts/smoke.sh` runs the whole sequence and expects GraalVM under
`.tools/` unless `GRAALVM_HOME` is set.

## Continuous integration

All workflows run on pushes and pull requests to `main`.

| Workflow | Jobs |
| --- | --- |
| [library.yml](../.github/workflows/library.yml) | `library` (Ubuntu): module checks of `compose-feature`, `access-api`, `access-codegen`, the Python tests, the metadata audit and artifact inspection. `sample-render`, `sample-render-optimized` (macOS 15): strict render of the sample, also in optimized mode for the default and release profiles. `sample-native-profile`: profile builds on Ubuntu and macOS |
| [consumer.yml](../.github/workflows/consumer.yml) | `scripts/consumer-smoke.sh native` in the default and the forced `optimized` mode, `scripts/access-native-smoke.sh`, and a profile matrix on Ubuntu and macOS |
| [platform.yml](../.github/workflows/platform.yml) | `scripts/platform-smoke.py` on macOS 15, Ubuntu x64 and Ubuntu arm64 (under Xvfb), and on Windows, each in `compatibility` and `optimized` mode |
| [reachability.yml](../.github/workflows/reachability.yml) | `scripts/reachability-smoke.sh native` |
| [interop.yml](../.github/workflows/interop.yml) | `scripts/interop-smoke.sh`, which also runs `check` of `runtime` |
| [release-audit.yml](../.github/workflows/release-audit.yml) | `scripts/release-audit.sh native`: `check` of `compose-feature`, `runtime`, `gradle-plugin`, `compose-macos-arm64-metadata`, `access-api` and `access-codegen`, then local staging and the staged consumer; nothing is published |

Dependency updates are proposed by Renovate ([renovate.json](../renovate.json)).
