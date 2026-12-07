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
    local output="$FIXTURE/app/build/native/nativeCompile"
    # Reports carry a timestamp in their name; an earlier build's must not be taken for this one's.
    rm -rf "$output/reports" "$output/embedded-resources.json"
    # What the analysis reached and what the image embeds, as Native Image reports it: the
    # evidence the comparison uses instead of a missing symbol in a stripped executable.
    NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:BuildOutputJSONFile=$RUN_DIR/$name.build.json -H:+PrintAnalysisCallTree -H:PrintAnalysisCallTreeType=CSV -H:+GenerateEmbeddedResourcesFile -Ddev.pyrlyn.kmpgraal.report=$RUN_DIR/$name.feature.json" \
        gradle :app:nativeCompile "$@" > "$RUN_DIR/$name.build.log" 2>&1 || { cat "$RUN_DIR/$name.build.log" >&2; exit 1; }
    cp "$output/reachability-fixture" "$RUN_DIR/$name"
    cp "$output"/reports/call_tree_methods_*.csv "$RUN_DIR/$name.methods.csv"
    cp "$output/embedded-resources.json" "$RUN_DIR/$name.resources.json"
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

# Resources: the jar entry nothing reads is left out only by a contract for exactly this jar and platform.
grep -E 'contract fixture-assets applied: .* excluded resources=1$' "$RUN_DIR/optimized.build.log"
build assets-stale base -PreachabilityMode=optimized -PassetsContract=stale
# A contract for another platform is dropped by the plan like the stale one, so the image it would
# give is the one just built: nativeCompile has nothing to do, which is the check.
gradle :app:nativeCompile -PreachabilityMode=optimized -PassetsContract=foreign > "$RUN_DIR/assets-foreign.build.log" 2>&1 \
    || { cat "$RUN_DIR/assets-foreign.build.log" >&2; exit 1; }
grep -F '> Task :app:nativeCompile UP-TO-DATE' "$RUN_DIR/assets-foreign.build.log"
python3 -B - "$FIXTURE/app/build/kmpGraalNative/plan/plan.json" <<'PY'
import json, sys
contract = next(entry for entry in json.load(open(sys.argv[1], encoding="utf-8"))["contracts"] if entry["id"] == "fixture-assets")
if contract["status"] != "not-applicable":
    raise SystemExit(f"FAIL: a contract for another platform must not apply: {contract}")
print("fixture-assets for another platform:", "; ".join(contract["problems"]))
PY
# A contract that excludes the entry the application reads is a lie no check can see at build time;
# the strict run has to end on it rather than continue with a missing resource.
NATIVE_IMAGE_OPTIONS="-Ddev.pyrlyn.kmpgraal.report=$RUN_DIR/assets-wrong.feature.json" \
    gradle :app:nativeCompile -PreachabilityMode=optimized -PassetsContract=wrong > "$RUN_DIR/assets-wrong.build.log" 2>&1 \
    || { cat "$RUN_DIR/assets-wrong.build.log" >&2; exit 1; }
if "$FIXTURE/app/build/native/nativeCompile/reachability-fixture" -XX:MissingRegistrationReportingMode=Exit \
    > "$RUN_DIR/assets-wrong.native" 2>&1; then
    echo "Expected the strict run to fail when the contract excludes a resource that is read" >&2
    exit 1
fi
grep -F 'composeResources/fixture.assets/files/used.txt' "$RUN_DIR/assets-wrong.native"

python3 -B "$ROOT/scripts/reachability-compare.py" "$RUN_DIR" | tee "$RUN_DIR/compare.txt"
echo "PASS: registration plan fixture, native mode (strict metadata, MissingRegistrationReportingMode=Exit)"
