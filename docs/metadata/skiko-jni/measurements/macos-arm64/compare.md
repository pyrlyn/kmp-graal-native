# Baseline comparison (A = before, B = after)

| Side | Commit | Dirty |
|---|---:|---:|
| A | 432ec3fc981918bf417c1692edcb340af0d21a8d | False |
| B | 432ec3fc981918bf417c1692edcb340af0d21a8d | True |

Deltas are B minus A of the medians; a relative delta is given only when A is a non-zero number.

## Mismatch (comparison forced with --allow-mismatch)

- workloads.compose-offscreen.build_configuration.classpath: removed [], added ["native-image/build/kmpGraalNative/plan/generated"]
- workloads.compose-offscreen.definition.gradle.cold: "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true --no-build-cache :nativeImage:nativeCompile" -> "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true -PreachabilityMode=optimized --no-build-cache :nativeImage:nativeCompile"
- workloads.compose-offscreen.definition.gradle.warm: "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true :nativeImage:nativeCompile --rerun" -> "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true -PreachabilityMode=optimized :nativeImage:nativeCompile --rerun"

## compose-offscreen cold

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 63.570 | 58.445 | -5.125 | -8.06% | 3 / 3 |
| native-image total time (s) | 43.598 | 39.413 | -4.185 | -9.60% | 3 / 3 |
| native-image builder peak RSS (bytes) | 3,667,427,328 | 3,510,009,856 | -157,417,472 | -4.29% | 3 / 3 |
| first run wall time (s) | 3.086 | 2.954 | -0.132 | -4.29% | 3 / 3 |
| run wall time (s) | 1.328 | 1.338 | +0.010 | +0.74% | 3 / 3 |
| run peak RSS (bytes) | 292,290,560 | 290,242,560 | -2,048,000 | -0.70% | 3 / 3 |
| executable (bytes) | 102,650,584 | 98,163,512 | -4,487,072 | -4.37% | 3 / 3 |
| code area (bytes) | 25,557,936 | 23,279,904 | -2,278,032 | -8.91% | 3 / 3 |
| image heap (bytes) | 76,021,760 | 73,859,072 | -2,162,688 | -2.84% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 44,593,464 | 44,593,464 | +0 | +0.00% | 3 / 3 |
| other data (bytes) | 1,070,888 | 1,024,536 | -46,352 | -4.33% | 3 / 3 |
| sidecar files (bytes) | 4,949,376 | 4,949,376 | +0 | +0.00% | 3 / 3 |
| distribution (bytes) | 107,599,960 | 103,112,888 | -4,487,072 | -4.17% | 3 / 3 |
| distribution files (count) | 13 | 13 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 48,705 | 41,360 | -7,345 | -15.08% | 3 / 3 |
| image heap objects (count) | 430,283 | 395,513 | -34,770 | -8.08% | 3 / 3 |
| embedded resources (count) | 17 | 17 | +0 | +0.00% | 3 / 3 |
| types total (count) | 17,002 | 16,940 | -62 | -0.36% | 3 / 3 |
| types reachable (count) | 15,019 | 14,953 | -66 | -0.44% | 3 / 3 |
| types reflection (count) | 2,059 | 2,059 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 831 | 169 | -662 | -79.66% | 3 / 3 |
| methods total (count) | 99,155 | 96,576 | -2,579 | -2.60% | 3 / 3 |
| methods reachable (count) | 76,106 | 69,987 | -6,119 | -8.04% | 3 / 3 |
| methods reflection (count) | 1,622 | 1,628 | +6 | +0.37% | 3 / 3 |
| methods jni (count) | 6,496 | 147 | -6,349 | -97.74% | 3 / 3 |
| fields total (count) | 41,620 | 41,273 | -347 | -0.83% | 3 / 3 |
| fields reachable (count) | 25,380 | 25,245 | -135 | -0.53% | 3 / 3 |
| fields reflection (count) | 4,442 | 4,442 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 2,026 | 186 | -1,840 | -90.82% | 3 / 3 |

## compose-offscreen warm

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 53.324 | 49.707 | -3.617 | -6.78% | 3 / 3 |
| native-image total time (s) | 41.953 | 38.873 | -3.080 | -7.34% | 3 / 3 |
| native-image builder peak RSS (bytes) | 3,643,113,472 | 3,546,644,480 | -96,468,992 | -2.65% | 3 / 3 |
| first run wall time (s) | 2.975 | 2.941 | -0.034 | -1.16% | 3 / 3 |
| run wall time (s) | 1.342 | 1.338 | -0.004 | -0.28% | 3 / 3 |
| run peak RSS (bytes) | 292,438,016 | 289,669,120 | -2,768,896 | -0.95% | 3 / 3 |
| executable (bytes) | 102,650,584 | 98,163,512 | -4,487,072 | -4.37% | 3 / 3 |
| code area (bytes) | 25,558,080 | 23,279,040 | -2,279,040 | -8.92% | 3 / 3 |
| image heap (bytes) | 76,021,760 | 73,859,072 | -2,162,688 | -2.84% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 44,593,464 | 44,593,464 | +0 | +0.00% | 3 / 3 |
| other data (bytes) | 1,070,744 | 1,025,400 | -45,344 | -4.23% | 3 / 3 |
| sidecar files (bytes) | 4,949,376 | 4,949,376 | +0 | +0.00% | 3 / 3 |
| distribution (bytes) | 107,599,960 | 103,112,888 | -4,487,072 | -4.17% | 3 / 3 |
| distribution files (count) | 13 | 13 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 48,705 | 41,360 | -7,345 | -15.08% | 3 / 3 |
| image heap objects (count) | 430,290 | 395,504 | -34,786 | -8.08% | 3 / 3 |
| embedded resources (count) | 17 | 17 | +0 | +0.00% | 3 / 3 |
| types total (count) | 17,002 | 16,940 | -62 | -0.36% | 3 / 3 |
| types reachable (count) | 15,019 | 14,953 | -66 | -0.44% | 3 / 3 |
| types reflection (count) | 2,059 | 2,059 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 831 | 169 | -662 | -79.66% | 3 / 3 |
| methods total (count) | 99,154 | 96,576 | -2,578 | -2.60% | 3 / 3 |
| methods reachable (count) | 76,106 | 69,987 | -6,119 | -8.04% | 3 / 3 |
| methods reflection (count) | 1,629 | 1,623 | -6 | -0.37% | 3 / 3 |
| methods jni (count) | 6,496 | 147 | -6,349 | -97.74% | 3 / 3 |
| fields total (count) | 41,620 | 41,275 | -345 | -0.83% | 3 / 3 |
| fields reachable (count) | 25,380 | 25,245 | -135 | -0.53% | 3 / 3 |
| fields reflection (count) | 4,442 | 4,442 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 2,026 | 186 | -1,840 | -90.82% | 3 / 3 |
