#!/usr/bin/env bash
# Independent non-GUI interop proof: actual Linux x64 host, exact GraalVM JDK.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${GRAALVM_HOME:?Supply the pinned GraalVM CE installation}"
test "$(uname -s)" = Linux
test "$(uname -m)" = x86_64
mkdir -p "$ROOT/out"
RUN_DIR="$(mktemp -d "$ROOT/out/interop-smoke.XXXXXX")"
EXAMPLE="$ROOT/examples/interop"
"$ROOT/sample/gradlew" -p "$ROOT/runtime" --no-daemon --max-workers=2 check jar
"$ROOT/sample/gradlew" -p "$EXAMPLE" --no-daemon --max-workers=2 :bridge:interopClasspath
jars=("$EXAMPLE/bridge/build/interop-classpath/"*.jar)
test "${#jars[@]}" -ge 3
classpath="$(IFS=:; echo "${jars[*]}")"
mkdir "$RUN_DIR/c-abi"
# No positional main class: this shared library exposes only its annotated C entrypoints.
# The Graal JDK25 no-main shared library example also supplies --shared and -o only.
"$GRAALVM_HOME/bin/native-image" --shared --exact-reachability-metadata --no-fallback \
    -cp "$classpath" -o "$RUN_DIR/c-abi/kmpinterop"
test -f "$RUN_DIR/c-abi/kmpinterop.h"
library=("$RUN_DIR/c-abi/"*kmpinterop.so)
test "${#library[@]}" = 1
test -f "${library[0]}"
gcc -std=c11 -Wall -Wextra -Werror -pthread -I "$RUN_DIR/c-abi" \
    "$EXAMPLE/c/host.c" -L "$RUN_DIR/c-abi" "-l:$(basename "${library[0]}")" \
    -Wl,-rpath,'$ORIGIN' -o "$RUN_DIR/c-abi/host"
mv "$RUN_DIR/c-abi" "$RUN_DIR/c-abi-relocated"
(cd "$RUN_DIR" && env -u LD_LIBRARY_PATH timeout 30s "$RUN_DIR/c-abi-relocated/host")

mkdir "$RUN_DIR/ffm" "$RUN_DIR/ffm/classes"
gcc -std=c11 -Wall -Wextra -Werror -fPIC -shared "$EXAMPLE/ffm/fixture.c" -o "$RUN_DIR/ffm/libffmfixture.so"
"$GRAALVM_HOME/bin/javac" -d "$RUN_DIR/ffm/classes" "$EXAMPLE/ffm/FfmSmoke.java"
"$GRAALVM_HOME/bin/java" --enable-native-access=ALL-UNNAMED -cp "$RUN_DIR/ffm/classes" \
    example.FfmSmoke "$RUN_DIR/ffm/libffmfixture.so"
"$GRAALVM_HOME/bin/native-image" --enable-native-access=ALL-UNNAMED --exact-reachability-metadata --no-fallback \
    -H:ConfigurationFileDirectories="$EXAMPLE/ffm/metadata" -cp "$RUN_DIR/ffm/classes" \
    -o "$RUN_DIR/ffm/ffm-example" example.FfmSmoke
mv "$RUN_DIR/ffm" "$RUN_DIR/ffm-relocated"
timeout 30s "$RUN_DIR/ffm-relocated/ffm-example" -XX:MissingRegistrationReportingMode=Exit "$RUN_DIR/ffm-relocated/libffmfixture.so"
echo "PASS: independent non-GUI C ABI and JDK25 FFM native interop"
