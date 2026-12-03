#!/usr/bin/env bash
# Offscreen render only; no desktop session/window claim.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${GRAALVM_HOME:?Supply the pinned GraalVM CE installation}"
OPT="${NI_OPT:-default}"
mkdir -p "$ROOT/out"
RUN_DIR="$(mktemp -d "$ROOT/out/render-smoke.XXXXXX")"
cd "$ROOT/sample"
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g :nativeImage:installDist
JVMBIN="$ROOT/native-image/build/install/nativeImage/bin/nativeImage"
JAVA_HOME="$GRAALVM_HOME" "$JVMBIN" render "$RUN_DIR/jvm"
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g :nativeImage:nativeCompile -PniOpt="$OPT"
# Relocation proves sidecar directory, not a lone executable, is the distribution unit.
cp -R "$ROOT/native-image/build/native/nativeCompile" "$RUN_DIR/relocated"
"$RUN_DIR/relocated/chat-native-O$OPT" render "$RUN_DIR/native"
# Compare both inventory and deterministic images; empty/stale directories must fail.
for mode in jvm native; do
    (cd "$RUN_DIR/$mode" && find . -maxdepth 1 -name '*.png' -type f | LC_ALL=C sort) > "$RUN_DIR/$mode.files"
    test "$(wc -l < "$RUN_DIR/$mode.files" | tr -d ' ')" = 16
done
diff -u "$RUN_DIR/jvm.files" "$RUN_DIR/native.files"
JAVA_HOME="$GRAALVM_HOME" "$JVMBIN" compare "$RUN_DIR/jvm" "$RUN_DIR/native" | tee "$RUN_DIR/compare.log"
test "$(grep -c '^MATCH ' "$RUN_DIR/compare.log")" -ge 15
printf 'PASS: 15 deterministic screenshots (offscreen only); distribution size: '
du -sh "$RUN_DIR/relocated"
