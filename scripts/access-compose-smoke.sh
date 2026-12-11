#!/usr/bin/env bash
# access-codegen next to the Compose compiler plugin, in one compilation (JVM only, no Native Image).
#
# examples/access-compose applies the Compose compiler plugin of the catalog and the KSP processor.
# 1. An ordinary @StaticAccess class is generated, compiled and called, while the Compose compiler
#    rewrites the @Composable functions of the same compilation.
# 2. With the sources under src/refused, every @Composable shape is refused by its real
#    annotation, and nothing is generated.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MODULE="$ROOT/examples/access-compose"
mkdir -p "$ROOT/out"
RUN_DIR="$(mktemp -d "$ROOT/out/access-compose-smoke.XXXXXX")"
gradle() {
    "$ROOT/sample/gradlew" -p "$MODULE" --no-daemon --max-workers="${GRADLE_WORKERS:-2}" "-Dorg.gradle.jvmargs=-Xmx${GRADLE_HEAP:-1536m}" "$@"
}

# On a machine without the Gradle distribution the wrapper prints its download progress to
# stdout. Fetch it first, so the runs captured below hold nothing but the program's output.
gradle -q --version > /dev/null
gradle -q run > "$RUN_DIR/run.txt"
printf '%s\n' 'Hello, Compose!' '[text]' > "$RUN_DIR/run.expected"
diff -u "$RUN_DIR/run.expected" "$RUN_DIR/run.txt"
test -f "$MODULE/build/generated/ksp/main/kotlin/composecheck/access/CheckAccess.kt"
# The Compose compiler really ran here: both composables take a Composer on the JVM.
javap -p -cp "$MODULE/build/classes/kotlin/main" composecheck.MainKt composecheck.Greeting > "$RUN_DIR/javap.txt"
grep -Fq 'Screen(composecheck.Greeting, androidx.compose.runtime.Composer, int)' "$RUN_DIR/javap.txt"
grep -Fq 'Render(androidx.compose.runtime.Composer, int)' "$RUN_DIR/javap.txt"

if gradle -q -PrefusedComposable=true kspKotlin > "$RUN_DIR/refused.log" 2>&1; then
    echo "Expected access-codegen to refuse the @Composable declarations" >&2
    exit 1
fi
for subject in 'composecheck.Card' 'composecheck.Panel.Body' 'composecheck.Panel.accent' 'composecheck.Kept.Painted'; do
    grep -Fq "access-codegen [composable] $subject: " "$RUN_DIR/refused.log"
done
# A composable function type is refused as an annotated type.
grep -Fq 'access-codegen [unsupported-type] composecheck.Panel.slot parameter content: ' "$RUN_DIR/refused.log"
grep -Fq 'access-codegen: 5 problem(s), nothing was generated.' "$RUN_DIR/refused.log"
GENERATED="$MODULE/build/generated/ksp/main"
if [ -d "$GENERATED" ] && find "$GENERATED" -type f | grep -q .; then
    echo "The refused run left generated files" >&2
    exit 1
fi
echo "PASS: access-codegen with the Compose compiler plugin; 5 composable shapes refused"
