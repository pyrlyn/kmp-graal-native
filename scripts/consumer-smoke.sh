#!/usr/bin/env bash
# Independent composite Gradle consumer, no publishing to the user's Maven cache.
# The KMP consumer is checked in two variants that must print the same lines:
#   launcher         reflection (Class.forName) plus the AppFeature package fallback, "without adapter"
#   launcher-static  generated access registry, no application reflection, "with adapter"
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
# On a machine without the Gradle distribution the wrapper prints its download progress to
# stdout. Fetch it first, so the runs captured below hold nothing but the program's output.
gradle -q --version > /dev/null
gradle -q :launcher:run --args=example.ReflectiveMessage > "$RUN_DIR/launcher.jvm"
grep -Fx 'Hello, KMP! desktopEngine' "$RUN_DIR/launcher.jvm"
grep -Fx 'RUNTIME=jvm' "$RUN_DIR/launcher.jvm"
grep -Fx 'RESOURCE_CLEANUP=ok' "$RUN_DIR/launcher.jvm"
gradle -q :launcher-static:run --args=example.ReflectiveMessage > "$RUN_DIR/launcher-static.jvm"
# With/without adapter parity on the JVM.
diff -u "$RUN_DIR/launcher.jvm" "$RUN_DIR/launcher-static.jvm"
# The adapter variant must not get its type through metadata instead: the KMP jar carries the
# generated registry, and no reachability metadata with a reflection section.
SHARED_JAR="$CONSUMER/shared/build/libs/shared-desktopengine.jar"
unzip -Z1 "$SHARED_JAR" > "$RUN_DIR/shared.entries"
grep -Fx 'consumer/access/ConsumerAccess.class' "$RUN_DIR/shared.entries"
grep -E '^META-INF/native-image/.*\.json$' "$RUN_DIR/shared.entries" > "$RUN_DIR/shared.metadata"
grep -Fx 'META-INF/native-image/example/consumer/reachability-metadata.json' "$RUN_DIR/shared.metadata"
test "$(wc -l < "$RUN_DIR/shared.metadata" | tr -d ' ')" = 1
if unzip -p "$SHARED_JAR" 'META-INF/native-image/*.json' | grep -F '"reflection"'; then
    echo "Unexpected reflection metadata in the KMP consumer jar" >&2
    exit 1
fi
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
    # The configuration consumers get by default (or the selected profile): no strict metadata flags.
    gradle ${PROFILE_PROPS[@]+"${PROFILE_PROPS[@]}"} :launcher:nativeCompile :launcher-static:nativeCompile :plain:nativeCompile
    if [ -n "${REACHABILITY_MODE:-}" ]; then
        # A mode that was asked for but not used would let this run pass as proof of that mode.
        for project in launcher plain; do
            grep -F "\"mode\": \"$REACHABILITY_MODE\"" "$CONSUMER/$project/build/kmpGraalNative/plan/plan.json"
        done
    fi
    "$CONSUMER/launcher/build/native/nativeCompile/kmp-example" example.ReflectiveMessage > "$RUN_DIR/launcher.native"
    "$CONSUMER/launcher-static/build/native/nativeCompile/kmp-example-static" example.ReflectiveMessage > "$RUN_DIR/launcher-static.native"
    "$CONSUMER/plain/build/native/nativeCompile/plain-example" > "$RUN_DIR/plain.native"
    printf '%s\n' 'Hello, KMP! desktopEngine' 'RUNTIME=native-executable' 'RESOURCE_CLEANUP=ok' > "$RUN_DIR/launcher.expected"
    diff -u "$RUN_DIR/launcher.expected" "$RUN_DIR/launcher.native"
    test "$(cat "$RUN_DIR/plain.native")" = 'Hello, JVM!'
    grep -Fx 'Hello, KMP! desktopEngine' "$RUN_DIR/launcher.native"
    grep -Fx 'RUNTIME=native-executable' "$RUN_DIR/launcher.native"
    grep -Fx 'RESOURCE_CLEANUP=ok' "$RUN_DIR/launcher.native"
    grep -Fx 'Hello, JVM!' "$RUN_DIR/plain.native"
    # With/without adapter parity in that configuration.
    diff -u "$RUN_DIR/launcher.native" "$RUN_DIR/launcher-static.native"
    # Sizes of the images built above, before the strict builds below replace them.
    LAUNCHER_BYTES="$(wc -c < "$CONSUMER/launcher/build/native/nativeCompile/kmp-example" | tr -d ' ')"
    PLAIN_BYTES="$(wc -c < "$CONSUMER/plain/build/native/nativeCompile/plain-example" | tr -d ' ')"
    printf 'EXECUTABLE_BYTES_LAUNCHER=%s EXECUTABLE_BYTES_PLAIN=%s PROFILE=%s REACHABILITY_MODE=%s\n' \
        "$LAUNCHER_BYTES" "$PLAIN_BYTES" "${NI_PROFILE:-default}" "${REACHABILITY_MODE:-build script}"
    # In addition, strict images: exact reachability metadata at build, and a missing registration
    # ends the run instead of being answered leniently. Always the default profile: the release
    # profile writes its own build report, and the comparison below needs one fixed configuration.
    # The report path is not a task input, so --rerun keeps an up-to-date image from skipping it.
    for variant in launcher launcher-static; do
        NATIVE_IMAGE_OPTIONS="${NATIVE_IMAGE_OPTIONS:+$NATIVE_IMAGE_OPTIONS }-H:+UnlockExperimentalVMOptions -H:BuildOutputJSONFile=$RUN_DIR/$variant.build.json" \
            gradle -PstrictMetadata=true ":$variant:nativeCompile" --rerun
    done
    STRICT_RUN=-XX:MissingRegistrationReportingMode=Exit
    "$CONSUMER/launcher/build/native/nativeCompile/kmp-example" "$STRICT_RUN" example.ReflectiveMessage > "$RUN_DIR/launcher.strict"
    "$CONSUMER/launcher-static/build/native/nativeCompile/kmp-example-static" "$STRICT_RUN" example.ReflectiveMessage > "$RUN_DIR/launcher-static.strict"
    diff -u "$RUN_DIR/launcher.expected" "$RUN_DIR/launcher.strict"
    # With/without adapter parity as strict images, and JVM/native parity of the adapter variant.
    diff -u "$RUN_DIR/launcher.strict" "$RUN_DIR/launcher-static.strict"
    sed 's/^RUNTIME=jvm$/RUNTIME=native-executable/' "$RUN_DIR/launcher-static.jvm" | diff -u - "$RUN_DIR/launcher-static.strict"
    # Measured, not promised: print both build reports and require only what the migration is
    # for and what the report states reproducibly, fewer reflection-registered types. Its count
    # of reflection methods differed between identical builds of one variant, and the adapter adds
    # reachable code of its own, so everything else is reported as it comes out.
    python3 - "$RUN_DIR/launcher.build.json" "$RUN_DIR/launcher-static.build.json" <<'PY'
import json
import sys

without, adapter = (json.load(open(path, encoding="utf-8")) for path in sys.argv[1:3])
rows = [(f"{kind}.{field}", lambda report, kind=kind, field=field: report["analysis_results"][kind][field])
        for kind in ("types", "methods", "fields") for field in ("reflection", "reachable")]
rows.append(("code_area.bytes", lambda report: report["image_details"]["code_area"]["bytes"]))
rows.append(("total_bytes", lambda report: report["image_details"]["total_bytes"]))
print(f"{'BUILD REPORT':<20}{'without adapter':>18}{'with adapter':>16}{'delta':>10}")
for name, read in rows:
    print(f"{name:<20}{read(without):>18}{read(adapter):>16}{read(adapter) - read(without):>+10}")
before = without["analysis_results"]["types"]["reflection"]
after = adapter["analysis_results"]["types"]["reflection"]
if after >= before:
    raise SystemExit(f"Adapter variant did not reduce reflection-registered types: {before} -> {after}")
PY
fi
echo "PASS: generated access adapter variant matches the reflective launcher, ${1:-jvm} mode"
echo "PASS: independent KMP custom-JVM and plain JVM consumer, ${1:-jvm} mode"
