# Rollout evidence (GNI13)

Before/after measurements of the whole optimization layer and the list of checks that guard it.
How to use the layer is in [NATIVE_IMAGE_OPTIMIZATION.md](../../NATIVE_IMAGE_OPTIMIZATION.md).

Two rules for everything on this page: a number is given only where a recorded sample backs it,
and a platform is named for a check only where the check really runs on it, locally or in a
workflow of this repository.

## Paired series (macOS arm64)

[measurements/macos-arm64](measurements/macos-arm64/compare.md): `compatibility` against
`optimized`, both built from commit `f6ce1b4` with a clean tree, GraalVM CE 25.4.4.1.1 (JDK 25),
Gradle 9.8.2, Kotlin 2.4.21, Compose Multiplatform 1.12.2, Skiko 0.150.2, the same flags and the
same input. Per mode and workload: three cold builds (no build cache) and three warm builds
(`--rerun`), five runs of each executable. `baseline.json` of each side records the host, the
tool versions, the exact Gradle command lines and the image build configuration; `samples/`
holds one raw JSON per build.

```bash
python3 scripts/reachability-baseline.py measure --workload all \
    --out docs/metadata/rollout/measurements/macos-arm64/compatibility
python3 scripts/reachability-baseline.py measure --workload all \
    --gradle-property kmpGraalNative.reachability.mode=optimized \
    --out docs/metadata/rollout/measurements/macos-arm64/optimized
python3 scripts/reachability-baseline.py report docs/metadata/rollout/measurements/macos-arm64/compatibility
python3 scripts/reachability-baseline.py report docs/metadata/rollout/measurements/macos-arm64/optimized
python3 scripts/reachability-baseline.py compare --allow-mismatch \
    docs/metadata/rollout/measurements/macos-arm64/compatibility/baseline.json \
    docs/metadata/rollout/measurements/macos-arm64/optimized/baseline.json \
    --out docs/metadata/rollout/measurements/macos-arm64/compare.md
```

`--allow-mismatch` is needed because the two sides differ by design: the Gradle property and
the generated directory on the image classpath. The comparison lists exactly these differences
at its top. The committed files are regenerated and compared by
`scripts/test-reachability-baseline.py`, so a table cannot drift from its samples.

Medians of the cold builds:

| Workload | Metric | compatibility | optimized | Delta |
|---|---|---:|---:|---:|
| plain JVM application | executable, bytes | 4,909,776 | 4,909,776 | 0 |
| | reachable methods | 9,147 | 9,147 | 0 |
| | `native-image` total time, s | 14.621 | 14.682 | +0.061 |
| KMP consumer, custom JVM target | executable, bytes | 13,212,664 | 13,212,664 | 0 |
| | reachable methods | 18,516 | 18,516 | 0 |
| | `native-image` total time, s | 21.853 | 21.975 | +0.122 |
| Compose chat sample, offscreen render | executable, bytes | 102,650,584 | 75,773,240 | -26,877,344 |
| | distribution (13 files), bytes | 107,599,960 | 80,722,616 | -26,877,344 |
| | code area, bytes | 25,558,016 | 23,279,072 | -2,278,944 |
| | image heap, bytes | 76,021,760 | 51,642,368 | -24,379,392 |
| | embedded resources, bytes | 44,593,464 | 22,387,768 | -22,205,696 |
| | reachable methods | 76,106 | 69,987 | -6,119 |
| | JNI types / methods / fields | 831 / 6,496 / 2,026 | 169 / 147 / 186 | -662 / -6,349 / -1,840 |
| | `native-image` total time, s | 44.500 | 41.009 | -3.491 |
| | builder peak RSS, bytes | 3,885,989,888 | 3,479,797,760 | -406,192,128 |
| | first run wall time, s | 3.033 | 2.999 | -0.034 |
| | run wall time, s | 1.334 | 1.335 | +0.001 |
| | run peak RSS, bytes | 292,110,336 | 290,242,560 | -1,867,776 |

Neutral and negative results, stated as plainly as the positive one:

- The plain application and the KMP consumer do not change at all. No profile applies to them,
  and nothing in the layer makes an image without Compose smaller.
- The Compose application does not start or run faster, and its memory use while running is
  the same within the spread of the samples.
- The time of the image build goes down by 3 to 4 seconds of about 44 for the Compose sample.
  For the small workloads it does not change: their warm medians differ by about a second
  between two modes that build the identical image, so differences of that size are not results.
- Reflection method counts differ by a few between identical builds (for example 500 and 492
  for the consumer). They are not a result either.
- Reflection registrations of Compose and Skiko are untouched: 2,059 types in both modes.

The release image profile (`-PniProfile=release`) and the optimized mode are independent and
combine. One strict build each, with the release verifier and the 15 screenshots passing:
96,109,152 bytes in compatibility mode, 69,001,072 bytes in optimized mode. These two are
single builds, not medians.

Earlier series of single steps are kept where they were made:
[skiko-jni](../skiko-jni/measurements/macos-arm64/compare.md) (JNI profile alone) and
[resources](../resources/measurements/macos-arm64/compare.md) (both profiles).

## Other platforms (hosted CI, one run each)

[ci/platform-47898988148.jsonl](ci/platform-47898988148.jsonl) holds the `PLATFORM_METRICS`
lines of the Platform workflow
[run 47898988148](https://github.com/pyrlyn/kmp-graal-native/actions/runs/47898988148)
at commit `e07d3dc` (JNI profile only; the resources profile did not exist yet and has no entry
for these platforms). Each job traces the sample on its host, builds a strict image, compares
the 15 deterministic screenshots with the JVM and shows a real self-closing AWT window.

| Host | Mode | Executable, bytes | Distribution, bytes | Native window shown, s |
|---|---|---:|---:|---:|
| Linux x64 (Xvfb, software rendering) | compatibility | 97,519,872 | 101,832,984 | 0.122 |
| | optimized | 91,490,560 | 95,803,672 | 0.102 |
| Linux arm64 (Xvfb, software rendering) | compatibility | 95,422,584 | 99,855,984 | 0.117 |
| | optimized | 89,393,272 | 93,826,672 | 0.083 |
| Windows x64 | compatibility | 90,116,096 | 93,950,456 | 0.237 |
| | optimized | 84,312,064 | 88,146,424 | 0.193 |
| macOS arm64 | compatibility | 102,667,032 | 107,616,408 | hangs (XFAIL) |
| | optimized | 98,179,992 | 103,129,368 | hangs (XFAIL) |

One run per cell on shared runners: the byte counts are exact, the window times are single
observations and the build times of these runs are not comparable. The macOS native window
hangs in both modes ([oracle/graal#13994](https://github.com/oracle/graal/issues/13994)).

## Correctness gates

Every native check builds with `--exact-reachability-metadata` and runs with
`-XX:MissingRegistrationReportingMode=Exit`, unless the row says otherwise.

| What | Check | Modes | Where it runs |
|---|---|---|---|
| Plain Java application | `scripts/consumer-smoke.sh native` (`:plain`) | both | macOS arm64 locally; Linux x64 in CI. Not a strict image: the consumer examples keep their default flags |
| Independent KMP consumer, custom JVM target | `scripts/consumer-smoke.sh native` (`:launcher`), JVM and native output compared | both | same |
| Reflection: unused class, unused overloads, query against invoke, inherited member, class loaded by computed name | `scripts/reachability-smoke.sh native` (`examples/reachability`) | both, plus a stale contract with and without `failOnMismatch` | macOS arm64 locally; Linux x64 in CI |
| Optional feature branch | same fixture, `fixture.MainWithOptional`: the conditional rules appear only when the caller is reachable | optimized | same |
| Retention and elimination by name | same fixture: analysis call tree and embedded-resources report of each image | both | same |
| ServiceLoader | same fixture: provider inside the replaced package, not listed in the contract | both | same |
| Resources: used, unused, wrong hash, other platform, wrong exclusion | same fixture | both | same |
| JNI lookups of Skiko (exact profile) | `scripts/render-smoke.sh` with `NI_STRICT=1`: 15 deterministic screenshots, JVM against native | both, default and release image profile | macOS arm64 locally and in CI |
| JNI callbacks behind a real window | `scripts/platform-smoke.py` | both | Linux x64, Linux arm64, Windows x64 in CI: pass. macOS arm64: the window hangs in both modes (upstream), so not covered |
| Compose resources and ICU data of the sample | the same two render checks | both | as above |
| Profile for another version or platform, stale or foreign contract | `FeatureDirectivesTest`, `RegistrationPlanTest`, the fixture | n/a | every host that builds the modules |
| Plan task: cache, invalidation, modes, invalid configuration | `KmpGraalNativePluginTest` (Gradle TestKit) | n/a | every host that builds the plugin |
| Public JVM API | `scripts/api-snapshot.py` against `docs/API_PUBLIC.txt` | n/a | local and CI (release audit) |
| C host of a shared library, FFM downcall and upcall | `scripts/interop-smoke.sh` | not applicable | Linux x64 in CI. These images are built by calling `native-image` directly, without the plugin and the hosted Feature, so the layer is not involved and the check is unchanged |

Not covered by any automated check, in any mode: interactive use of a window (input,
clipboard, input methods, accessibility), GPU presentation, fonts beyond the 15 screenshots,
localized resource bundles (a strict image of the sample aborts under `de_DE` and `ja_JP`
because of a registration that is missing with or without this layer), and macOS x64.
