# Baseline comparison (A = before, B = after)

| Side | Commit | Dirty |
|---|---:|---:|
| A | f6ce1b4e3673fae0c7486e8ee27a5426cfb281db | False |
| B | f6ce1b4e3673fae0c7486e8ee27a5426cfb281db | False |

Deltas are B minus A of the medians; a relative delta is given only when A is a non-zero number.

## Mismatch (comparison forced with --allow-mismatch)

- workloads.compose-offscreen.build_configuration.classpath: removed [], added ["native-image/build/kmpGraalNative/plan/generated"]
- workloads.compose-offscreen.definition.gradle.cold: "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true --no-build-cache :nativeImage:nativeCompile" -> "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true -PkmpGraalNative.reachability.mode=optimized --no-build-cache :nativeImage:nativeCompile"
- workloads.compose-offscreen.definition.gradle.warm: "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true :nativeImage:nativeCompile --rerun" -> "sample/gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g -PniOpt=default -PstrictMetadata=true -PkmpGraalNative.reachability.mode=optimized :nativeImage:nativeCompile --rerun"
- workloads.consumer.build_configuration.classpath: removed [], added ["examples/consumer/launcher/build/kmpGraalNative/plan/generated"]
- workloads.consumer.definition.gradle.cold: "sample/gradlew -p examples/consumer --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m --no-build-cache :launcher:nativeCompile" -> "sample/gradlew -p examples/consumer --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m -PkmpGraalNative.reachability.mode=optimized --no-build-cache :launcher:nativeCompile"
- workloads.consumer.definition.gradle.warm: "sample/gradlew -p examples/consumer --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m :launcher:nativeCompile --rerun" -> "sample/gradlew -p examples/consumer --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m -PkmpGraalNative.reachability.mode=optimized :launcher:nativeCompile --rerun"
- workloads.plain.build_configuration.classpath: removed [], added ["examples/consumer/plain/build/kmpGraalNative/plan/generated"]
- workloads.plain.definition.gradle.cold: "sample/gradlew -p examples/consumer --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m --no-build-cache :plain:nativeCompile" -> "sample/gradlew -p examples/consumer --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m -PkmpGraalNative.reachability.mode=optimized --no-build-cache :plain:nativeCompile"
- workloads.plain.definition.gradle.warm: "sample/gradlew -p examples/consumer --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m :plain:nativeCompile --rerun" -> "sample/gradlew -p examples/consumer --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m -PkmpGraalNative.reachability.mode=optimized :plain:nativeCompile --rerun"

## plain cold

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 24.180 | 24.259 | +0.079 | +0.33% | 3 / 3 |
| native-image total time (s) | 14.621 | 14.682 | +0.061 | +0.42% | 3 / 3 |
| native-image builder peak RSS (bytes) | 1,453,457,408 | 1,445,429,248 | -8,028,160 | -0.55% | 3 / 3 |
| first run wall time (s) | 0.234 | 0.255 | +0.021 | +8.87% | 3 / 3 |
| run wall time (s) | 0.008 | 0.011 | +0.003 | +36.90% | 3 / 3 |
| run peak RSS (bytes) | 8,601,600 | 8,601,600 | +0 | +0.00% | 3 / 3 |
| executable (bytes) | 4,909,776 | 4,909,776 | +0 | +0.00% | 3 / 3 |
| code area (bytes) | 2,009,920 | 2,009,920 | +0 | +0.00% | 3 / 3 |
| image heap (bytes) | 2,752,512 | 2,752,512 | +0 | +0.00% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 120 | 120 | +0 | +0.00% | 3 / 3 |
| other data (bytes) | 147,344 | 147,344 | +0 | +0.00% | 3 / 3 |
| sidecar files (bytes) | 0 | 0 | +0 | n/a | 3 / 3 |
| distribution (bytes) | 4,909,776 | 4,909,776 | +0 | +0.00% | 3 / 3 |
| distribution files (count) | 1 | 1 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 4,704 | 4,704 | +0 | +0.00% | 3 / 3 |
| image heap objects (count) | 43,227 | 43,229 | +2 | +0.00% | 3 / 3 |
| embedded resources (count) | 1 | 1 | +0 | +0.00% | 3 / 3 |
| types total (count) | 4,236 | 4,238 | +2 | +0.05% | 3 / 3 |
| types reachable (count) | 2,213 | 2,213 | +0 | +0.00% | 3 / 3 |
| types reflection (count) | 80 | 80 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 49 | 49 | +0 | +0.00% | 3 / 3 |
| methods total (count) | 28,495 | 28,525 | +30 | +0.11% | 3 / 3 |
| methods reachable (count) | 9,147 | 9,147 | +0 | +0.00% | 3 / 3 |
| methods reflection (count) | 192 | 193 | +1 | +0.52% | 3 / 3 |
| methods jni (count) | 48 | 48 | +0 | +0.00% | 3 / 3 |
| fields total (count) | 5,669 | 5,669 | +0 | +0.00% | 3 / 3 |
| fields reachable (count) | 2,017 | 2,017 | +0 | +0.00% | 3 / 3 |
| fields reflection (count) | 35 | 35 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 34 | 34 | +0 | +0.00% | 3 / 3 |

## plain warm

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 23.100 | 21.819 | -1.281 | -5.55% | 3 / 3 |
| native-image total time (s) | 15.174 | 14.120 | -1.055 | -6.95% | 3 / 3 |
| native-image builder peak RSS (bytes) | 1,476,657,152 | 1,474,707,456 | -1,949,696 | -0.13% | 3 / 3 |
| first run wall time (s) | 0.227 | 0.240 | +0.013 | +5.68% | 3 / 3 |
| run wall time (s) | 0.009 | 0.012 | +0.003 | +39.08% | 3 / 3 |
| run peak RSS (bytes) | 8,585,216 | 8,617,984 | +32,768 | +0.38% | 3 / 3 |
| executable (bytes) | 4,909,776 | 4,909,776 | +0 | +0.00% | 3 / 3 |
| code area (bytes) | 2,009,920 | 2,009,920 | +0 | +0.00% | 3 / 3 |
| image heap (bytes) | 2,752,512 | 2,752,512 | +0 | +0.00% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 120 | 120 | +0 | +0.00% | 3 / 3 |
| other data (bytes) | 147,344 | 147,344 | +0 | +0.00% | 3 / 3 |
| sidecar files (bytes) | 0 | 0 | +0 | n/a | 3 / 3 |
| distribution (bytes) | 4,909,776 | 4,909,776 | +0 | +0.00% | 3 / 3 |
| distribution files (count) | 1 | 1 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 4,704 | 4,704 | +0 | +0.00% | 3 / 3 |
| image heap objects (count) | 43,232 | 43,229 | -3 | -0.01% | 3 / 3 |
| embedded resources (count) | 1 | 1 | +0 | +0.00% | 3 / 3 |
| types total (count) | 4,244 | 4,252 | +8 | +0.19% | 3 / 3 |
| types reachable (count) | 2,213 | 2,213 | +0 | +0.00% | 3 / 3 |
| types reflection (count) | 80 | 80 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 49 | 49 | +0 | +0.00% | 3 / 3 |
| methods total (count) | 28,495 | 28,522 | +27 | +0.09% | 3 / 3 |
| methods reachable (count) | 9,147 | 9,147 | +0 | +0.00% | 3 / 3 |
| methods reflection (count) | 194 | 194 | +0 | +0.00% | 3 / 3 |
| methods jni (count) | 48 | 48 | +0 | +0.00% | 3 / 3 |
| fields total (count) | 5,669 | 5,669 | +0 | +0.00% | 3 / 3 |
| fields reachable (count) | 2,017 | 2,017 | +0 | +0.00% | 3 / 3 |
| fields reflection (count) | 35 | 35 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 34 | 34 | +0 | +0.00% | 3 / 3 |

## consumer cold

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 35.556 | 35.582 | +0.026 | +0.07% | 3 / 3 |
| native-image total time (s) | 21.853 | 21.975 | +0.122 | +0.56% | 3 / 3 |
| native-image builder peak RSS (bytes) | 1,558,200,320 | 1,561,624,576 | +3,424,256 | +0.22% | 3 / 3 |
| first run wall time (s) | 0.313 | 0.300 | -0.013 | -4.25% | 3 / 3 |
| run wall time (s) | 0.013 | 0.011 | -0.001 | -11.20% | 3 / 3 |
| run peak RSS (bytes) | 11,337,728 | 11,304,960 | -32,768 | -0.29% | 3 / 3 |
| executable (bytes) | 13,212,664 | 13,212,664 | +0 | +0.00% | 3 / 3 |
| code area (bytes) | 5,392,736 | 5,392,752 | +16 | +0.00% | 3 / 3 |
| image heap (bytes) | 7,536,640 | 7,536,640 | +0 | +0.00% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 175,512 | 175,512 | +0 | +0.00% | 3 / 3 |
| other data (bytes) | 283,288 | 283,272 | -16 | -0.01% | 3 / 3 |
| sidecar files (bytes) | 0 | 0 | +0 | n/a | 3 / 3 |
| distribution (bytes) | 13,212,664 | 13,212,664 | +0 | +0.00% | 3 / 3 |
| distribution files (count) | 1 | 1 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 10,935 | 10,935 | +0 | +0.00% | 3 / 3 |
| image heap objects (count) | 123,631 | 123,629 | -2 | -0.00% | 3 / 3 |
| embedded resources (count) | 5 | 5 | +0 | +0.00% | 3 / 3 |
| types total (count) | 6,105 | 6,103 | -2 | -0.03% | 3 / 3 |
| types reachable (count) | 4,074 | 4,074 | +0 | +0.00% | 3 / 3 |
| types reflection (count) | 242 | 242 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 58 | 58 | +0 | +0.00% | 3 / 3 |
| methods total (count) | 45,518 | 45,595 | +77 | +0.17% | 3 / 3 |
| methods reachable (count) | 18,516 | 18,516 | +0 | +0.00% | 3 / 3 |
| methods reflection (count) | 500 | 492 | -8 | -1.60% | 3 / 3 |
| methods jni (count) | 52 | 52 | +0 | +0.00% | 3 / 3 |
| fields total (count) | 11,467 | 11,467 | +0 | +0.00% | 3 / 3 |
| fields reachable (count) | 4,661 | 4,661 | +0 | +0.00% | 3 / 3 |
| fields reflection (count) | 35 | 35 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 58 | 58 | +0 | +0.00% | 3 / 3 |

## consumer warm

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 28.931 | 27.665 | -1.266 | -4.38% | 3 / 3 |
| native-image total time (s) | 20.895 | 19.730 | -1.165 | -5.58% | 3 / 3 |
| native-image builder peak RSS (bytes) | 1,570,930,688 | 1,566,834,688 | -4,096,000 | -0.26% | 3 / 3 |
| first run wall time (s) | 0.329 | 0.327 | -0.002 | -0.61% | 3 / 3 |
| run wall time (s) | 0.015 | 0.013 | -0.003 | -16.34% | 3 / 3 |
| run peak RSS (bytes) | 11,304,960 | 11,304,960 | +0 | +0.00% | 3 / 3 |
| executable (bytes) | 13,212,664 | 13,212,664 | +0 | +0.00% | 3 / 3 |
| code area (bytes) | 5,392,752 | 5,392,752 | +0 | +0.00% | 3 / 3 |
| image heap (bytes) | 7,536,640 | 7,536,640 | +0 | +0.00% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 175,512 | 175,512 | +0 | +0.00% | 3 / 3 |
| other data (bytes) | 283,272 | 283,272 | +0 | +0.00% | 3 / 3 |
| sidecar files (bytes) | 0 | 0 | +0 | n/a | 3 / 3 |
| distribution (bytes) | 13,212,664 | 13,212,664 | +0 | +0.00% | 3 / 3 |
| distribution files (count) | 1 | 1 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 10,935 | 10,935 | +0 | +0.00% | 3 / 3 |
| image heap objects (count) | 123,626 | 123,635 | +9 | +0.01% | 3 / 3 |
| embedded resources (count) | 5 | 5 | +0 | +0.00% | 3 / 3 |
| types total (count) | 6,096 | 6,102 | +6 | +0.10% | 3 / 3 |
| types reachable (count) | 4,074 | 4,074 | +0 | +0.00% | 3 / 3 |
| types reflection (count) | 242 | 242 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 58 | 58 | +0 | +0.00% | 3 / 3 |
| methods total (count) | 45,469 | 45,539 | +70 | +0.15% | 3 / 3 |
| methods reachable (count) | 18,516 | 18,516 | +0 | +0.00% | 3 / 3 |
| methods reflection (count) | 493 | 493 | +0 | +0.00% | 3 / 3 |
| methods jni (count) | 52 | 52 | +0 | +0.00% | 3 / 3 |
| fields total (count) | 11,467 | 11,467 | +0 | +0.00% | 3 / 3 |
| fields reachable (count) | 4,661 | 4,661 | +0 | +0.00% | 3 / 3 |
| fields reflection (count) | 35 | 35 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 58 | 58 | +0 | +0.00% | 3 / 3 |

## compose-offscreen cold

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 65.897 | 60.860 | -5.037 | -7.64% | 3 / 3 |
| native-image total time (s) | 44.500 | 41.009 | -3.491 | -7.85% | 3 / 3 |
| native-image builder peak RSS (bytes) | 3,885,989,888 | 3,479,797,760 | -406,192,128 | -10.45% | 3 / 3 |
| first run wall time (s) | 3.033 | 2.999 | -0.034 | -1.11% | 3 / 3 |
| run wall time (s) | 1.334 | 1.335 | +0.001 | +0.07% | 3 / 3 |
| run peak RSS (bytes) | 292,110,336 | 290,242,560 | -1,867,776 | -0.64% | 3 / 3 |
| executable (bytes) | 102,650,584 | 75,773,240 | -26,877,344 | -26.18% | 3 / 3 |
| code area (bytes) | 25,558,016 | 23,279,072 | -2,278,944 | -8.92% | 3 / 3 |
| image heap (bytes) | 76,021,760 | 51,642,368 | -24,379,392 | -32.07% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 44,593,464 | 22,387,768 | -22,205,696 | -49.80% | 3 / 3 |
| other data (bytes) | 1,070,808 | 851,800 | -219,008 | -20.45% | 3 / 3 |
| sidecar files (bytes) | 4,949,376 | 4,949,376 | +0 | +0.00% | 3 / 3 |
| distribution (bytes) | 107,599,960 | 80,722,616 | -26,877,344 | -24.98% | 3 / 3 |
| distribution files (count) | 13 | 13 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 48,705 | 41,360 | -7,345 | -15.08% | 3 / 3 |
| image heap objects (count) | 430,275 | 395,500 | -34,775 | -8.08% | 3 / 3 |
| embedded resources (count) | 17 | 15 | -2 | -11.76% | 3 / 3 |
| types total (count) | 17,002 | 16,940 | -62 | -0.36% | 3 / 3 |
| types reachable (count) | 15,019 | 14,953 | -66 | -0.44% | 3 / 3 |
| types reflection (count) | 2,059 | 2,059 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 831 | 169 | -662 | -79.66% | 3 / 3 |
| methods total (count) | 99,159 | 96,560 | -2,599 | -2.62% | 3 / 3 |
| methods reachable (count) | 76,106 | 69,987 | -6,119 | -8.04% | 3 / 3 |
| methods reflection (count) | 1,623 | 1,624 | +1 | +0.06% | 3 / 3 |
| methods jni (count) | 6,496 | 147 | -6,349 | -97.74% | 3 / 3 |
| fields total (count) | 41,618 | 41,273 | -345 | -0.83% | 3 / 3 |
| fields reachable (count) | 25,380 | 25,245 | -135 | -0.53% | 3 / 3 |
| fields reflection (count) | 4,442 | 4,442 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 2,026 | 186 | -1,840 | -90.82% | 3 / 3 |

## compose-offscreen warm

| Metric | A median | B median | Delta | Relative | n (A / B) |
|---|---:|---:|---:|---:|---:|
| Gradle wall time (s) | 56.272 | 53.055 | -3.217 | -5.72% | 3 / 3 |
| native-image total time (s) | 44.174 | 41.005 | -3.169 | -7.17% | 3 / 3 |
| native-image builder peak RSS (bytes) | 3,740,254,208 | 3,383,492,608 | -356,761,600 | -9.54% | 3 / 3 |
| first run wall time (s) | 3.126 | 2.993 | -0.133 | -4.25% | 3 / 3 |
| run wall time (s) | 1.339 | 1.362 | +0.023 | +1.73% | 3 / 3 |
| run peak RSS (bytes) | 292,192,256 | 289,947,648 | -2,244,608 | -0.77% | 3 / 3 |
| executable (bytes) | 102,650,584 | 75,773,240 | -26,877,344 | -26.18% | 3 / 3 |
| code area (bytes) | 25,558,080 | 23,279,856 | -2,278,224 | -8.91% | 3 / 3 |
| image heap (bytes) | 76,021,760 | 51,642,368 | -24,379,392 | -32.07% | 3 / 3 |
| embedded resources (inside image heap) (bytes) | 44,593,464 | 22,387,768 | -22,205,696 | -49.80% | 3 / 3 |
| other data (bytes) | 1,070,744 | 851,016 | -219,728 | -20.52% | 3 / 3 |
| sidecar files (bytes) | 4,949,376 | 4,949,376 | +0 | +0.00% | 3 / 3 |
| distribution (bytes) | 107,599,960 | 80,722,616 | -26,877,344 | -24.98% | 3 / 3 |
| distribution files (count) | 13 | 13 | +0 | +0.00% | 3 / 3 |
| compilation units (count) | 48,705 | 41,360 | -7,345 | -15.08% | 3 / 3 |
| image heap objects (count) | 430,276 | 395,496 | -34,780 | -8.08% | 3 / 3 |
| embedded resources (count) | 17 | 15 | -2 | -11.76% | 3 / 3 |
| types total (count) | 17,003 | 16,940 | -63 | -0.37% | 3 / 3 |
| types reachable (count) | 15,019 | 14,953 | -66 | -0.44% | 3 / 3 |
| types reflection (count) | 2,059 | 2,059 | +0 | +0.00% | 3 / 3 |
| types jni (count) | 831 | 169 | -662 | -79.66% | 3 / 3 |
| methods total (count) | 99,156 | 96,571 | -2,585 | -2.61% | 3 / 3 |
| methods reachable (count) | 76,106 | 69,987 | -6,119 | -8.04% | 3 / 3 |
| methods reflection (count) | 1,625 | 1,621 | -4 | -0.25% | 3 / 3 |
| methods jni (count) | 6,496 | 147 | -6,349 | -97.74% | 3 / 3 |
| fields total (count) | 41,617 | 41,275 | -342 | -0.82% | 3 / 3 |
| fields reachable (count) | 25,380 | 25,245 | -135 | -0.53% | 3 / 3 |
| fields reflection (count) | 4,442 | 4,442 | +0 | +0.00% | 3 / 3 |
| fields jni (count) | 2,026 | 186 | -1,840 | -90.82% | 3 / 3 |
