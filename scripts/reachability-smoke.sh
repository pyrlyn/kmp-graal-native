#!/usr/bin/env bash
# Registration plan fixture: the same application built with blanket registration and with an
# exact contract must print the same output, natively and on the JVM, under strict metadata.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FIXTURE="$ROOT/examples/reachability"
mkdir -p "$ROOT/out"
RUN_DIR="$(mktemp -d "$ROOT/out/reachability-smoke.XXXXXX")"
gradle() {
    "$ROOT/sample/gradlew" -p "$FIXTURE" --no-daemon --max-workers="${GRADLE_WORKERS:-2}" "-Dorg.gradle.jvmargs=-Xmx${GRADLE_HEAP:-1536m}" "$@"
}

# On a fresh machine the wrapper reports its download on stdout, which would end up in the
# compared application output.
gradle --version > /dev/null
gradle -q :app:run > "$RUN_DIR/base.jvm"
gradle -q :app:run -PfixtureMain=fixture.MainWithOptional > "$RUN_DIR/optional.jvm"
diff -u "$FIXTURE/expected/base.txt" "$RUN_DIR/base.jvm"
diff -u "$FIXTURE/expected/optional.txt" "$RUN_DIR/optional.jvm"

# Plans need no GraalVM: audit reports, optimized generates, compatibility generates nothing.
for mode in compatibility audit optimized; do
    gradle -q :app:kmpGraalNativePlan "-PreachabilityMode=$mode"
    cp "$FIXTURE/app/build/kmpGraalNative/plan/plan.json" "$RUN_DIR/plan-$mode.json"
    (cd "$FIXTURE/app/build/kmpGraalNative/plan/generated" && find . -type f | LC_ALL=C sort) > "$RUN_DIR/generated-$mode.files"
done
test ! -s "$RUN_DIR/generated-compatibility.files"
test ! -s "$RUN_DIR/generated-audit.files"
test "$(wc -l < "$RUN_DIR/generated-optimized.files" | tr -d ' ')" = 3
grep -q '"status": "would-apply"' "$RUN_DIR/plan-audit.json"
grep -q '"status": "applied"' "$RUN_DIR/plan-optimized.json"

if [ "${1:-jvm}" != native ]; then
    echo "PASS: registration plan fixture, jvm mode (no image was built)"
    exit 0
fi
: "${GRAALVM_HOME:?Supply the pinned GraalVM CE installation}"

# build <name> <expected output> <gradle arguments...>
build() {
    local name="$1" expected="$2"; shift 2
    NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:BuildOutputJSONFile=$RUN_DIR/$name.build.json -Ddev.pyrlyn.kmpgraal.report=$RUN_DIR/$name.feature.json" \
        gradle :app:nativeCompile "$@" > "$RUN_DIR/$name.build.log" 2>&1 || { cat "$RUN_DIR/$name.build.log" >&2; exit 1; }
    cp "$FIXTURE/app/build/native/nativeCompile/reachability-fixture" "$RUN_DIR/$name"
    # A registration the plan dropped ends the process instead of surfacing as a catchable error.
    "$RUN_DIR/$name" -XX:MissingRegistrationReportingMode=Exit > "$RUN_DIR/$name.native" || { cat "$RUN_DIR/$name.native" >&2; exit 1; }
    diff -u "$FIXTURE/expected/$expected.txt" "$RUN_DIR/$name.native"
}

build compatibility base -PreachabilityMode=compatibility
build optimized base -PreachabilityMode=optimized
build optimized-optional optional -PreachabilityMode=optimized -PfixtureMain=fixture.MainWithOptional
# A contract that no longer matches the code keeps the blanket registration, with a diagnostic...
build stale base -PreachabilityMode=optimized -PfixtureContract=reachability/stale-contract.json
grep -F 'contract fixture-stale does not match this image' "$RUN_DIR/stale.build.log"
grep -F 'method fixture.plugins.Greeter#renamed(Ljava/lang/String;)Ljava/lang/String; not found' "$RUN_DIR/stale.build.log"
# ...or stops the build when the application asks for that.
if gradle :app:nativeCompile -PreachabilityMode=optimized -PfixtureContract=reachability/stale-contract.json -PfailOnMismatch=true \
    > "$RUN_DIR/stale-fail.build.log" 2>&1; then
    echo "Expected the image build to fail for a stale contract with failOnMismatch" >&2
    exit 1
fi
grep -F 'contract fixture-stale does not match this image' "$RUN_DIR/stale-fail.build.log"

python3 -B "$ROOT/scripts/reachability-compare.py" "$RUN_DIR" | tee "$RUN_DIR/compare.txt"
echo "PASS: registration plan fixture, native mode (strict metadata, MissingRegistrationReportingMode=Exit)"
