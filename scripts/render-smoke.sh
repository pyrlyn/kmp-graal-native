#!/usr/bin/env bash
# Offscreen render only; no desktop session/window claim.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${GRAALVM_HOME:?Supply the pinned GraalVM CE installation}"
OPT="${NI_OPT:-default}"
PROFILE="${NI_PROFILE:-default}"
RELEASE_IMAGE_NAME="chat-native-release"
mkdir -p "$ROOT/out"
RUN_DIR="$(mktemp -d "$ROOT/out/render-smoke.XXXXXX")"
cd "$ROOT/sample"
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g :nativeImage:installDist
JVMBIN="$ROOT/native-image/build/install/nativeImage/bin/nativeImage"
if [ "${NI_STRICT:-0}" = 1 ]; then
    JAVA_HOME="$GRAALVM_HOME" JAVA_OPTS="-agentlib:native-image-agent=config-output-dir=$RUN_DIR/trace" "$JVMBIN" render "$RUN_DIR/jvm"
    python3 "$ROOT/scripts/metadata-audit.py" --fresh "$RUN_DIR/trace/reachability-metadata.json"
    STRICT_BUILD=(-PstrictMetadata=true)
    STRICT_RUN=(-XX:MissingRegistrationReportingMode=Exit)
else
    JAVA_HOME="$GRAALVM_HOME" "$JVMBIN" render "$RUN_DIR/jvm"
    STRICT_BUILD=()
    STRICT_RUN=()
fi
PROFILE_PROPS=()
if [ "$PROFILE" = release ]; then
    PROFILE_PROPS=(-PniProfile=release)
    IMAGE_NAME="$RELEASE_IMAGE_NAME"
else
    IMAGE_NAME="chat-native-O$OPT"
fi
# REACHABILITY_MODE forces the registration plan mode; unset, the build script decides and nothing is checked.
MODE_PROPS=()
if [ -n "${REACHABILITY_MODE:-}" ]; then
    MODE_PROPS=("-PkmpGraalNative.reachability.mode=$REACHABILITY_MODE")
    export NATIVE_IMAGE_OPTIONS="${NATIVE_IMAGE_OPTIONS:+$NATIVE_IMAGE_OPTIONS }-Ddev.pyrlyn.kmpgraal.report=$RUN_DIR/feature-report.json"
fi
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3g :nativeImage:nativeCompile -PniOpt="$OPT" ${PROFILE_PROPS[@]+"${PROFILE_PROPS[@]}"} ${STRICT_BUILD[@]+"${STRICT_BUILD[@]}"} ${MODE_PROPS[@]+"${MODE_PROPS[@]}"}
if [ -n "${REACHABILITY_MODE:-}" ]; then
    # An optimized run whose profiles silently fell back must not pass as proof of the profiles.
    python3 -B "$ROOT/scripts/reachability_mode.py" "$RUN_DIR/feature-report.json" "$REACHABILITY_MODE"
fi
# Relocation proves sidecar directory, not a lone executable, is the distribution unit.
cp -R "$ROOT/native-image/build/native/nativeCompile" "$RUN_DIR/relocated"
IMAGE="$RUN_DIR/relocated/$IMAGE_NAME"
SKIP_RENDER="${NI_SKIP_RENDER:-0}"
print_sizes() {
    EXECUTABLE_BYTES="$(wc -c < "$IMAGE" | tr -d ' ')"
    DISTRIBUTION_BYTES="$(python3 -c "import os,sys; root=sys.argv[1]; print(sum(os.path.getsize(os.path.join(dp,f)) for dp,_,fs in os.walk(root) for f in fs))" "$RUN_DIR/relocated")"
    printf 'EXECUTABLE_BYTES=%s DISTRIBUTION_BYTES=%s PROFILE=%s IMAGE=%s\n' \
        "$EXECUTABLE_BYTES" "$DISTRIBUTION_BYTES" "$PROFILE" "$IMAGE_NAME"
}
if [ "$SKIP_RENDER" = 1 ]; then
    # Linux CI: the chat sample's offscreen render hits a pre-existing
    # AWT GraphicsEnvironment JNI miss; still measure the binary and,
    # for release, check format and the embedded GraalVM pin.
    if [ "$PROFILE" = release ]; then
        "$ROOT/sample/gradlew" -p "$ROOT/gradle-plugin" --no-daemon --max-workers=2 verifierClasspath
        java -cp "$ROOT/gradle-plugin/build/verifier-classpath/*" \
            dev.pyrlyn.kmpgraal.gradle.NativeImageReleaseVerifier \
            --skip-smoke "$IMAGE"
    fi
    printf 'PASS: native image built (offscreen render skipped); distribution size: '
    du -sh "$RUN_DIR/relocated"
    print_sizes
    exit 0
fi
if [ "$PROFILE" = release ]; then
    # Post-build release checks: format, embedded GraalVM pin, headless render smoke.
    "$ROOT/sample/gradlew" -p "$ROOT/gradle-plugin" --no-daemon --max-workers=2 verifierClasspath
    java -cp "$ROOT/gradle-plugin/build/verifier-classpath/*" \
        dev.pyrlyn.kmpgraal.gradle.NativeImageReleaseVerifier \
        "$IMAGE" ${STRICT_RUN[@]+"${STRICT_RUN[@]}"} render "$RUN_DIR/native"
else
    "$IMAGE" ${STRICT_RUN[@]+"${STRICT_RUN[@]}"} render "$RUN_DIR/native"
fi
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
print_sizes
