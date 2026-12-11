#!/usr/bin/env bash
# Prepare only a local ephemeral Maven file repository. Never contact a publication endpoint.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$ROOT/out"
RUN_DIR="$(mktemp -d "$ROOT/out/release-audit.XXXXXX")"
STAGING="$RUN_DIR/maven"
mkdir "$STAGING"
gradle() {
    local project="$1"; shift
    "$ROOT/sample/gradlew" -p "$ROOT/$project" --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1g "$@"
}
for module in compose-feature runtime gradle-plugin compose-macos-arm64-metadata access-api access-codegen; do
    artifacts=(jar)
    if [ "$module" != compose-macos-arm64-metadata ]; then artifacts+=(sourcesJar); fi
    gradle "$module" check "${artifacts[@]}"
    (
        cd "$ROOT/$module/build/libs"
        shasum -a 256 ./*.jar | LC_ALL=C sort
    ) > "$RUN_DIR/$module.first"
    gradle "$module" --rerun-tasks "${artifacts[@]}"
    (
        cd "$ROOT/$module/build/libs"
        shasum -a 256 ./*.jar | LC_ALL=C sort
    ) > "$RUN_DIR/$module.second"
    diff -u "$RUN_DIR/$module.first" "$RUN_DIR/$module.second"
    gradle "$module" "-PstagingRepositoryDir=$STAGING" publishAllPublicationsToStagingRepository
    echo "PASS: repeated JAR bytes $module"
done
python3 "$ROOT/scripts/api-snapshot.py" \
    --feature "$ROOT/compose-feature/build/libs/compose-feature-0.1.0-SNAPSHOT.jar" \
    --runtime "$ROOT/runtime/build/libs/runtime-0.1.0-SNAPSHOT.jar" \
    --plugin "$ROOT/gradle-plugin/build/libs/kmp-graal-native-gradle-plugin-0.1.0-SNAPSHOT.jar" \
    --access "$ROOT/access-api/build/libs/access-api-0.1.0-SNAPSHOT.jar" \
    --codegen "$ROOT/access-codegen/build/libs/access-codegen-0.1.0-SNAPSHOT.jar"
python3 "$ROOT/scripts/staging-audit.py" "$STAGING" "$RUN_DIR/consumer"
# No composite includes in the copied fixture. No ~/.m2 publication.
export KMP_GRAAL_STAGING_REPO="$STAGING"
export KMP_GRAAL_CONSUMER_DIR="$RUN_DIR/consumer"
"$ROOT/scripts/consumer-smoke.sh" "${1:-jvm}"
echo "PASS: local file-Maven release preparation only; no external publication"
