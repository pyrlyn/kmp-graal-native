#!/usr/bin/env python3
"""Check the lossless original trace partition; compare fresh trace only diagnostically."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ORIGINAL = ROOT / "docs/metadata/original-macos-arm64-trace.json"
APPLICATION = ROOT / "native-image/src/main/resources/META-INF/native-image/kmpgraal/kmp-compose/reachability-metadata.json"
PLATFORM = ROOT / "compose-macos-arm64-metadata/src/main/resources/META-INF/native-image/dev.pyrlyn.kmpgraal/compose-macos-arm64-metadata/reachability-metadata.json"
ORIGINAL_SHA256 = "dbe85c0efb67bf703274d707bdc6940c55bc015063c8203a5ae6774f2782eb9e"
APP_TYPES = {"MainKt", "android.os.Build", "android.os.Build$VERSION"}
APP_RESOURCE_PREFIX = "composeResources/chat_mpp.shared.generated.resources/"


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def canonical(records):
    return Counter(json.dumps(record, sort_keys=True, separators=(",", ":")) for record in records)


def is_app(kind, record):
    if kind == "reflection":
        return record.get("type") in APP_TYPES
    return record.get("glob", "").startswith(APP_RESOURCE_PREFIX)


def family(name):
    if name.startswith(("org.jetbrains.skiko.", "org.jetbrains.skia.")):
        return "Skiko/Skia"
    if name.startswith("androidx.compose."):
        return "Compose"
    if name.startswith(("kotlin.", "kotlinx.")):
        return "Kotlin/coroutines"
    if name.startswith(("java.", "javax.", "sun.", "com.apple.", "com.sun.")):
        return "JDK/macOS"
    return "other"


def require(value, message):
    if not value:
        raise SystemExit(message)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--fresh", type=Path, help="Agent output to compare, never automatically merged")
    args = parser.parse_args()
    require(hashlib.sha256(ORIGINAL.read_bytes()).hexdigest() == ORIGINAL_SHA256,
            "Historical agent evidence changed")
    original, app, platform = map(load, (ORIGINAL, APPLICATION, PLATFORM))
    expected = {"reflection": (164, 3, 161), "resources": (21, 3, 18)}
    require(set(original) == set(app) == set(platform) == set(expected), "Unexpected metadata keys")
    for kind, counts in expected.items():
        require(tuple(len(d[kind]) for d in (original, app, platform)) == counts, f"{kind}: unexpected count")
        require(canonical(original[kind]) == canonical(app[kind]) + canonical(platform[kind]),
                f"{kind}: partition lost/added/changed historical records")
        require(all(is_app(kind, record) for record in app[kind]), f"{kind}: platform record in app")
        require(not any(is_app(kind, record) for record in platform[kind]), f"{kind}: app record in platform")
        print(f"{kind}: historical={counts[0]} app={counts[1]} platform={counts[2]}")
    types = platform["reflection"]
    print("platform reflection families:", dict(sorted(Counter(family(r["type"]) for r in types).items())))
    print("platform JNI-tagged records:", sum(bool(r.get("jniAccessible")) for r in types))
    print("PASS: exact historical record partition (no app metadata in platform bundle)")
    if args.fresh:
        fresh = load(args.fresh)
        require(isinstance(fresh, dict) and bool(fresh), "Fresh tracing-agent output empty")
        for kind in sorted(set(original) | set(fresh)):
            before, after = canonical(original.get(kind, [])), canonical(fresh.get(kind, []))
            print(f"fresh {kind}: total={sum(after.values())} exact-shared={sum((before & after).values())} "
                  f"fresh-only={sum((after-before).values())} historic-only={sum((before-after).values())}")
        require(bool(fresh.get("reflection")) and bool(fresh.get("resources")),
                "Fresh tracing-agent output missing reflection/resources")
        print("PASS: fresh trace captured; differences diagnostic, not a coverage proof")


if __name__ == "__main__":
    main()
