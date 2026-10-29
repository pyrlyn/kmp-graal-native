#!/usr/bin/env bash
# Smoke test: JVM reference render -> native-image build (-O3 by default, NI_OPT=default for comparison)
# -> native render + window launch -> pixel diff. Exit 0 only if everything passes.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export GRAALVM_HOME="${GRAALVM_HOME:-$ROOT/.tools/graalvm-community-25.4.4.1.1+1.1/Contents/Home}"
OPT="${NI_OPT:-3}"
cd "$ROOT/sample"
./gradlew -q :nativeImage:installDist || exit 1
JVMBIN="$ROOT/native-image/build/install/nativeImage/bin/nativeImage"
JAVA_HOME="$GRAALVM_HOME" "$JVMBIN" render "$ROOT/out/jvm" || { echo "FAIL: JVM render"; exit 1; }
start=$(date +%s)
./gradlew -q :nativeImage:nativeCompile -PniOpt="$OPT" || { echo "FAIL: native-image build"; exit 1; }
echo "native-image build: $(( $(date +%s) - start ))s, size: $(du -h "$ROOT/native-image/build/native/nativeCompile/chat-native-O$OPT" | cut -f1)"
BIN="$ROOT/out/bin-O$OPT/chat-native-O$OPT"; rm -rf "$ROOT/out/bin-O$OPT"; cp -R "$ROOT/native-image/build/native/nativeCompile" "$ROOT/out/bin-O$OPT"
rc=0
"$BIN" render "$ROOT/out/native-O$OPT" > "$ROOT/out/native-O$OPT-render.log" 2>&1 || { echo "FAIL: native render (see out/native-O$OPT-render.log)"; grep -m1 -E 'Error|Exception' "$ROOT/out/native-O$OPT-render.log"; rc=1; }
# Window check: entry point must print KMP_ENTRY and stay alive (window open) for 8s; then screenshot + kill.
"$BIN" app > "$ROOT/out/native-O$OPT-app.log" 2>&1 & pid=$!
sleep 8
if kill -0 $pid 2>/dev/null; then kill $pid; echo "PASS: window alive"; else
  echo "FAIL: app exited"; grep -m1 -E 'Error|Exception' "$ROOT/out/native-O$OPT-app.log"; rc=1; fi
grep -q KMP_ENTRY "$ROOT/out/native-O$OPT-app.log" && echo "PASS: KMP entry point executed" || rc=1
JAVA_HOME="$GRAALVM_HOME" "$JVMBIN" compare "$ROOT/out/jvm" "$ROOT/out/native-O$OPT" || rc=1
[ $rc = 0 ] && echo "SMOKE PASS" || echo "SMOKE FAIL"
exit $rc
