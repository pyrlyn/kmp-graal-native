# Baseline comparison (A = before, B = after)

| Side | Commit | Dirty |
|---|---:|---:|
| A | 0de34357d764fe58a6226b4787329940c51db142 | False |
| B | 0de34357d764fe58a6226b4787329940c51db142 | False |

Deltas are B minus A of the medians; a relative delta is given only when A is a non-zero number.

## Mismatch (comparison forced with --allow-mismatch)

- workloads.compose-offscreen.build_configuration.classpath: removed [], added ["native-image/build/kmpGraalNative/plan/generated"]
- workloads.compose-offscreen.definition.gradle.cold: "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true --no-build-cache :nativeImage:nativeCompile" -> "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true -PreachabilityMode=optimized --no-build-cache :nativeImage:nativeCompile"
- workloads.compose-offscreen.definition.gradle.warm: "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true :nativeImage:nativeCompile --rerun" -> "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true -PreachabilityMode=optimized :nativeImage:nativeCompile --rerun"

## compose-offscreen cold

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 69.774 | 65.045 | -4.729 | -6.78% | 3 / 3 |
| native-image total time (s) | 47.381 | 44.898 | -2.483 | -5.24% | 3 / 3 |
| native-image builder peak RSS (bytes) | 3,537,502,208 | 3,209,347,072 | -328,155,136 | -9.28% | 3 / 3 |
| first run wall time (s) | 3.821 | 2.897 | -0.925 | -24.20% | 3 / 3 |
| run wall time (s) | 1.352 | 1.333 | -0.018 | -1.35% | 3 / 3 |
| run peak RSS (bytes) | 292,225,024 | 290,029,568 | -2,195,456 | -0.75% | 3 / 3 |
| executable (bytes) | 102,650,584 | 75,773,240 | -26,877,344 | -26.18% | 3 / 3 |
| code area (bytes) | 25,558,112 | 23,279,840 | -2,278,272 | -8.91% | 3 / 3 |
| image heap (bytes) | 76,021,760 | 51,642,368 | -24,379,392 | -32.07% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 44,593,464 | 22,387,768 | -22,205,696 | -49.80% | 3 / 3 |
| other data (bytes) | 1,070,712 | 851,032 | -219,680 | -20.52% | 3 / 3 |
| sidecar files (bytes) | 4,949,376 | 4,949,376 | +0 | +0.00% | 3 / 3 |
| distribution (bytes) | 107,599,960 | 80,722,616 | -26,877,344 | -24.98% | 3 / 3 |
| distribution files (count) | 13 | 13 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 48,705 | 41,360 | -7,345 | -15.08% | 3 / 3 |
| image heap objects (count) | 430,276 | 395,497 | -34,779 | -8.08% | 3 / 3 |
| embedded resources (count) | 17 | 15 | -2 | -11.76% | 3 / 3 |
| types total (count) | 17,003 | 16,940 | -63 | -0.37% | 3 / 3 |
| types reachable (count) | 15,019 | 14,953 | -66 | -0.44% | 3 / 3 |
| types reflection (count) | 2,059 | 2,059 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 831 | 169 | -662 | -79.66% | 3 / 3 |
| methods total (count) | 99,157 | 96,591 | -2,566 | -2.59% | 3 / 3 |
| methods reachable (count) | 76,106 | 69,987 | -6,119 | -8.04% | 3 / 3 |
| methods reflection (count) | 1,624 | 1,620 | -4 | -0.25% | 3 / 3 |
| methods jni (count) | 6,496 | 147 | -6,349 | -97.74% | 3 / 3 |
| fields total (count) | 41,617 | 41,273 | -344 | -0.83% | 3 / 3 |
| fields reachable (count) | 25,380 | 25,245 | -135 | -0.53% | 3 / 3 |
| fields reflection (count) | 4,442 | 4,442 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 2,026 | 186 | -1,840 | -90.82% | 3 / 3 |

## compose-offscreen warm

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 65.886 | 55.352 | -10.534 | -15.99% | 3 / 3 |
| native-image total time (s) | 52.165 | 43.326 | -8.840 | -16.95% | 3 / 3 |
| native-image builder peak RSS (bytes) | 3,948,118,016 | 3,365,404,672 | -582,713,344 | -14.76% | 3 / 3 |
| first run wall time (s) | 3.040 | 2.882 | -0.157 | -5.17% | 3 / 3 |
| run wall time (s) | 1.330 | 1.342 | +0.012 | +0.93% | 3 / 3 |
| run peak RSS (bytes) | 292,077,568 | 290,111,488 | -1,966,080 | -0.67% | 3 / 3 |
| executable (bytes) | 102,650,584 | 75,773,240 | -26,877,344 | -26.18% | 3 / 3 |
| code area (bytes) | 25,557,152 | 23,279,888 | -2,277,264 | -8.91% | 3 / 3 |
| image heap (bytes) | 76,021,760 | 51,642,368 | -24,379,392 | -32.07% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 44,593,464 | 22,387,768 | -22,205,696 | -49.80% | 3 / 3 |
| other data (bytes) | 1,071,672 | 850,984 | -220,688 | -20.59% | 3 / 3 |
| sidecar files (bytes) | 4,949,376 | 4,949,376 | +0 | +0.00% | 3 / 3 |
| distribution (bytes) | 107,599,960 | 80,722,616 | -26,877,344 | -24.98% | 3 / 3 |
| distribution files (count) | 13 | 13 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 48,705 | 41,360 | -7,345 | -15.08% | 3 / 3 |
| image heap objects (count) | 430,271 | 395,498 | -34,773 | -8.08% | 3 / 3 |
| embedded resources (count) | 17 | 15 | -2 | -11.76% | 3 / 3 |
| types total (count) | 17,002 | 16,940 | -62 | -0.36% | 3 / 3 |
| types reachable (count) | 15,019 | 14,953 | -66 | -0.44% | 3 / 3 |
| types reflection (count) | 2,059 | 2,059 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 831 | 169 | -662 | -79.66% | 3 / 3 |
| methods total (count) | 99,153 | 96,584 | -2,569 | -2.59% | 3 / 3 |
| methods reachable (count) | 76,106 | 69,987 | -6,119 | -8.04% | 3 / 3 |
| methods reflection (count) | 1,621 | 1,619 | -2 | -0.12% | 3 / 3 |
| methods jni (count) | 6,496 | 147 | -6,349 | -97.74% | 3 / 3 |
| fields total (count) | 41,618 | 41,274 | -344 | -0.83% | 3 / 3 |
| fields reachable (count) | 25,380 | 25,245 | -135 | -0.53% | 3 / 3 |
| fields reflection (count) | 4,442 | 4,442 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 2,026 | 186 | -1,840 | -90.82% | 3 / 3 |
