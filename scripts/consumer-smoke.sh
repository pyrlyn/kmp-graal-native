#!/usr/bin/env bash
# Independent composite Gradle consumer, no publishing to the user's Maven cache.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CONSUMER="${KMP_GRAAL_CONSUMER_DIR:-$ROOT/examples/consumer}"
test -f "$CONSUMER/settings.gradle.kts"
mkdir -p "$ROOT/out"
RUN_DIR="$(mktemp -d "$ROOT/out/consumer-smoke.XXXXXX")"
# REACHABILITY_MODE forces the registration plan mode of every build; unset, the build scripts decide.
MODE_PROPS=()
if [ -n "${REACHABILITY_MODE:-}" ]; then
    MODE_PROPS=("-PkmpGraalNative.reachability.mode=$REACHABILITY_MODE")
fi
gradle() {
    "$ROOT/sample/gradlew" -p "$CONSUMER" --no-daemon --max-workers="${GRADLE_WORKERS:-2}" "-Dorg.gradle.jvmargs=-Xmx${GRADLE_HEAP:-1536m}" \
        ${MODE_PROPS[@]+"${MODE_PROPS[@]}"} "$@"
}
gradle -q :launcher:run --args=example.ReflectiveMessage > "$RUN_DIR/launcher.jvm"
grep -Fx 'Hello, KMP! desktopEngine' "$RUN_DIR/launcher.jvm"
grep -Fx 'RUNTIME=jvm' "$RUN_DIR/launcher.jvm"
grep -Fx 'RESOURCE_CLEANUP=ok' "$RUN_DIR/launcher.jvm"
gradle -q :plain:run > "$RUN_DIR/plain.jvm"
grep -Fx 'Hello, JVM!' "$RUN_DIR/plain.jvm"
for spec in 'missingTargetName:Set both kmpGraalNative.targetProject and jvmTarget' 'conflictingMain:application.mainClass conflicts'; do
    property="${spec%%:*}"
    expected="${spec#*:}"
    if gradle -q -P"$property" help > "$RUN_DIR/$property.log" 2>&1; then
        echo "Expected configuration failure: $property" >&2
        exit 1
    fi
    grep -F "$expected" "$RUN_DIR/$property.log"
done
if [ "${1:-jvm}" = native ]; then
    : "${GRAALVM_HOME:?Supply the pinned GraalVM CE installation}"
    PROFILE="${NI_PROFILE:-default}"
    PROFILE_PROPS=()
    if [ "$PROFILE" = release ]; then
        PROFILE_PROPS=(-PkmpGraalNativeProfile=release)
    fi
    gradle ${PROFILE_PROPS[@]+"${PROFILE_PROPS[@]}"} :launcher:nativeCompile :plain:nativeCompile
    if [ -n "${REACHABILITY_MODE:-}" ]; then
        # A mode that was asked for but not used would let this run pass as proof of that mode.
        for project in launcher plain; do
            grep -F "\"mode\": \"$REACHABILITY_MODE\"" "$CONSUMER/$project/build/kmpGraalNative/plan/plan.json"
        done
    fi
    "$CONSUMER/launcher/build/native/nativeCompile/kmp-example" example.ReflectiveMessage > "$RUN_DIR/launcher.native"
    "$CONSUMER/plain/build/native/nativeCompile/plain-example" > "$RUN_DIR/plain.native"
    printf '%s\n' 'Hello, KMP! desktopEngine' 'RUNTIME=native-executable' 'RESOURCE_CLEANUP=ok' > "$RUN_DIR/launcher.expected"
    diff -u "$RUN_DIR/launcher.expected" "$RUN_DIR/launcher.native"
    test "$(cat "$RUN_DIR/plain.native")" = 'Hello, JVM!'
    grep -Fx 'Hello, KMP! desktopEngine' "$RUN_DIR/launcher.native"
    grep -Fx 'RUNTIME=native-executable' "$RUN_DIR/launcher.native"
    grep -Fx 'RESOURCE_CLEANUP=ok' "$RUN_DIR/launcher.native"
    grep -Fx 'Hello, JVM!' "$RUN_DIR/plain.native"
fi
if [ "${1:-jvm}" = native ]; then
    LAUNCHER_BYTES="$(wc -c < "$CONSUMER/launcher/build/native/nativeCompile/kmp-example" | tr -d ' ')"
    PLAIN_BYTES="$(wc -c < "$CONSUMER/plain/build/native/nativeCompile/plain-example" | tr -d ' ')"
    printf 'EXECUTABLE_BYTES_LAUNCHER=%s EXECUTABLE_BYTES_PLAIN=%s PROFILE=%s REACHABILITY_MODE=%s\n' \
        "$LAUNCHER_BYTES" "$PLAIN_BYTES" "${NI_PROFILE:-default}" "${REACHABILITY_MODE:-build script}"
fi
echo "PASS: independent KMP custom-JVM and plain JVM consumer, ${1:-jvm} mode"
