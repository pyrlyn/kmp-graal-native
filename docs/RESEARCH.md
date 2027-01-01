---
title: "KMP + GraalVM Native Image: research and architecture"
tags:
  - kmp-graal-native
  - research
---

# KMP + GraalVM Native Image: research and architecture

Status: initial library extraction, not a production support guarantee.

## What GraalVM actually compiles

A KMP application has a JVM target producing bytecode; Native Image performs closed-world analysis
of that bytecode. A Compose Desktop application uses JVM/AWT/Skiko. This integration is not a new
Kotlin compiler backend and does not replace Kotlin/Native targets, iOS frameworks, Android,
JS or Wasm. Kotlin/Native and Native Image use distinct runtime models. A shared native C ABI
is a separate feature with a distinct lifetime and compatibility contract.

- [Kotlin Compose desktop distributions and JVM target selection](https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html)
- [GraalVM JDK 25 reachability metadata](https://www.graalvm.org/jdk25/reference-manual/native-image/metadata/)
- [Native Build Tools Gradle metadata guide](https://www.graalvm.org/dev/reference-manual/native-image/guides/use-reachability-metadata-repository-gradle/)
- [GraalVM shared library guide](https://www.graalvm.org/jdk25/reference-manual/native-image/guides/build-native-shared-library/)
- [macOS AWT upstream implementation](https://github.com/oracle/graal/pull/13282)

Closed-world analysis requires explicit information for dynamic reflection, JNI callbacks,
resource lookup and other dynamic capabilities. The Graal Feature API is appropriate for
classpath scanning where the exact dependency classes are selected at build time; fine-grained
static metadata is preferable when the owning application knows exact members. An agent trace
covers only exercised behavior. Therefore an agent trace of the chat sample is not general
Compose metadata, and must not ship as if it covered arbitrary applications.

## Evidence from the previous prototype

Baseline repository commit `1ec4c3a31e8aa54ae34a19c57f825e7b3f7a5a28`. Its README
reports macOS arm64 success for the official chat sample using GraalVM CE 25.4.4.1.1,
Kotlin 2.4.21, Compose Multiplatform 1.12.2 / Skiko 0.150.2, Gradle 9.8.2 and Native
Build Tools 1.1.17. It reported 15 deterministic pixel-identical screenshots at -O3 and
default optimization; one nondeterministic screenshot excluded. These are historical
sample-specific results, not newly measured here. The compiled binary was 131 MiB or
98 MiB, not total distribution size. Prior CE 25.0.2 failed AWT on macOS rather than
a Kotlin compilation issue; the upstream AWT implementation is linked above.

The original Feature scanned only jar entries and selected application jars using an
absolute checkout-path substring. This is unsuitable for external Gradle consumers.
It also co-located 164 reflection records and 21 resource records from the sample agent
run with reusable Compose/Skiko logic.

## Proposed layers

1. **Hosted Feature library** (current extraction): a Java 21 library with no Kotlin
   compiler dependency. Use the public Graal hosted APIs; scan classpath jars for
   Compose runtime and Skiko/Skia, native libraries/checksums and Compose resources.
   Application-package or jar-stem fallback is opt-in. Keep all sample-generated
   metadata in the sample. No Graal SDK transitive runtime dependency.
2. **Gradle convention/plugin**: integrate the existing KMP JVM target via Native
   Build Tools and explicit JVM target/main class/toolchain/optimization. Validate
   conflicting conventions instead of silently picking a target. Test custom JVM target
   names, standalone JVM apps and composite/published consumers. Do not download or
   select a different JDK behind the user's back.
3. **Reachability metadata and platform adapter**: prove minimal metadata using real
   native execution and strict missing-registration detection. Decide which records
   belong to Compose/Skiko upstream, which to this library, and which to app code.
   Validate platform-specific AWT and Skiko resources. Named modules are refused, and
   duplicate-class precedence is an explicit gap of the classpath scanner; exploded class
   directories and multi-release jars are scanned ([[Architecture#Hosted Feature]]).
4. **Distribution**: retain generated library directory including AWT native sidecars
   and test from a relocated directory on each real OS/architecture; distinguish
   headless image checks from actual window launch (and interactions in later tests).
5. **Optional runtime API**: keep runtime components separate from hosted library.
   Initially explore native-image detection and safe resource lifecycle only if apps
   need them; don't invent wrappers for existing Graal APIs. Assess C ABI shared-library
   export and FFM separately, with ownership, thread entry/exit, exception-to-error
   conversion, stable ABI and resource release contracts.

## Support matrix and acceptance

| Target | Status |
|---|---|
| macOS arm64 Compose Desktop | Historical sample pass; library extraction requires fresh full smoke |
| macOS x64 | Unverified |
| Linux x64 / arm64 | Unverified; require actual target host and headless/window tests |
| Windows x64 | Unverified; require actual native build and DLL packaging |
| Kotlin/Native, Android, iOS, JS/Wasm | Out of scope for Graal JVM-bytecode path |

Pin exact versions, test on each actual platform instead of cross-compile assumptions.
Test plain JVM consumer, KMP custom-JVM target, Compose screenshot/sample; report
separately library build/API tests, native compilation, runtime, visual golden,
packaging. For measurements record JVM vs native build/start times, RSS, total
distribution sizes and deterministic outputs with versions and workload. Avoid claims
about overall speed or production readiness until measured.

Roadmap: [#2](https://github.com/pyrlyn/kmp-graal-native/issues/2)
- [GNI01 #3](https://github.com/pyrlyn/kmp-graal-native/issues/3): explicit reusable Feature and registration
- [GNI02 #4](https://github.com/pyrlyn/kmp-graal-native/issues/4): Gradle plugin and independent consumer
- [GNI03 #5](https://github.com/pyrlyn/kmp-graal-native/issues/5): metadata/versions audit
- [GNI04 #6](https://github.com/pyrlyn/kmp-graal-native/issues/6): native platform matrix and packaging
- [GNI05 #7](https://github.com/pyrlyn/kmp-graal-native/issues/7): runtime/native interop architecture
- [GNI06 #8](https://github.com/pyrlyn/kmp-graal-native/issues/8): API/release/consumer docs
