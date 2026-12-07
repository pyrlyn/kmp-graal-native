#!/usr/bin/env bash
# Strict Native Image parity for the access-codegen runtime fixture.
#
# The fixture program (access-codegen/src/fixtureRun) calls every generated adapter shape
# (defaults, nullable, overloads, nested, generic, factories) and reaches every member kept by
# @KeepReflection through run-time names. The image is built with --exact-reachability-metadata
# from nothing but the generated metadata and must print what the JVM prints. A member without
# an entry has to end the run as a missing registration.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${GRAALVM_HOME:?Supply the pinned GraalVM CE installation}"
MODULE="$ROOT/access-codegen"
OUT="$MODULE/build/fixtureNative"
MAIN=dev.pyrlyn.kmpgraal.access.codegen.fixture.FixtureRunTestKt
KEEP=fixture.keep.
# Exit status of a native executable that stops on a missing registration.
MISSING_REGISTRATION=172

"$ROOT/sample/gradlew" -p "$MODULE" --no-daemon --max-workers="${GRADLE_WORKERS:-2}" "-Dorg.gradle.jvmargs=-Xmx${GRADLE_HEAP:-1536m}" -q fixtureNativeInputs --rerun
CLASSPATH_VALUE="$(cat "$OUT/classpath.txt")"
grep -q '^PASS: ' "$OUT/jvm.txt"

"$GRAALVM_HOME/bin/native-image" -Ob --exact-reachability-metadata \
    -cp "$CLASSPATH_VALUE" -o "$OUT/fixture-run" "$MAIN" > "$OUT/native-image.log" 2>&1 || {
    cat "$OUT/native-image.log" >&2
    exit 1
}
STRICT_RUN=-XX:MissingRegistrationReportingMode=Exit
"$OUT/fixture-run" "$STRICT_RUN" portable "$KEEP" > "$OUT/native.txt"
diff -u "$OUT/jvm.txt" "$OUT/native.txt"

# Negative case. On the JVM the call simply works, which shows that the member exists and that
# only its registration is missing in the image.
"$GRAALVM_HOME/bin/java" -cp "$CLASSPATH_VALUE" "$MAIN" unregistered "$KEEP" untouched > "$OUT/unregistered.jvm"
grep -Fxq 'found=untouched' "$OUT/unregistered.jvm"
grep -Fxq 'invoked=1' "$OUT/unregistered.jvm"
set +e
"$OUT/fixture-run" "$STRICT_RUN" unregistered "$KEEP" untouched > "$OUT/unregistered.native" 2>&1
status=$?
set -e
if [ "$status" != "$MISSING_REGISTRATION" ]; then
    echo "Expected exit $MISSING_REGISTRATION for an unregistered member, got $status" >&2
    cat "$OUT/unregistered.native" >&2
    exit 1
fi
# The type is kept, so the query still answers; the call is what has no entry.
grep -Fxq 'found=untouched' "$OUT/unregistered.native"
if grep -Fq 'invoked=' "$OUT/unregistered.native"; then
    echo "The unregistered member was invoked" >&2
    exit 1
fi
echo "PASS: strict Native Image repeats the JVM run of the access fixture ($(grep -c '' "$OUT/native.txt") lines); an unregistered member exits $MISSING_REGISTRATION"
