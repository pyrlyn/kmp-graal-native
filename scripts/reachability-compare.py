#!/usr/bin/env python3
"""Compares the fixture images of scripts/reachability-smoke.sh and checks what must hold.

Reads <name>.build.json (Native Image build output) and <name>.feature.json (Feature report)
for every image the smoke builds. Prints raw numbers; the only
assertions are the ones the plan guarantees, never a size target.
"""
import json
import sys
from pathlib import Path


def load(run_dir, name):
    build = json.loads((run_dir / f"{name}.build.json").read_text(encoding="utf-8"))
    feature = json.loads((run_dir / f"{name}.feature.json").read_text(encoding="utf-8"))
    analysis = build["analysis_results"]
    details = build["image_details"]
    contracts = feature.get("contracts", [])
    return {
        "feature reflection classes": feature["summary"]["reflection"],
        "feature invoke classes": sum(1 for entry in feature["classes"] if entry["reflection"] == "invoke"),
        "contracts applied": sum(1 for entry in contracts if entry["applied"]),
        "resources left out by a contract": sum(len(entry.get("excludedResources", [])) for entry in contracts),
        "embedded resources": details["image_heap"]["resources"]["count"],
        "embedded resource bytes": details["image_heap"]["resources"]["bytes"],
        "classes taken over by a contract": sum(entry["replacedReflectionClasses"] for entry in contracts),
        "reflection types": analysis["types"]["reflection"],
        "reflection methods": analysis["methods"]["reflection"],
        "reflection fields": analysis["fields"]["reflection"],
        "reachable types": analysis["types"]["reachable"],
        "reachable methods": analysis["methods"]["reachable"],
        "code area bytes": details["code_area"]["bytes"],
        "image heap bytes": details["image_heap"]["bytes"],
        "total bytes": details["total_bytes"],
    }


def require(condition, message):
    if not condition:
        raise SystemExit("FAIL: " + message)


def main():
    run_dir = Path(sys.argv[1])
    names = ["compatibility", "optimized", "optimized-optional", "stale", "assets-stale"]
    data = {name: load(run_dir, name) for name in names}
    metrics = list(data["compatibility"])
    print("| Metric | " + " | ".join(names) + " |")
    print("|---|" + "---:|" * len(names))
    for metric in metrics:
        print(f"| {metric} | " + " | ".join(str(data[name][metric]) for name in names) + " |")
    compatibility, optimized, optional, stale, assets_stale = (data[name] for name in names)
    require(compatibility["contracts applied"] == 0 and compatibility["feature invoke classes"] > 0,
            "compatibility mode must keep the blanket registration")
    require(optimized["contracts applied"] == 2 and optimized["feature invoke classes"] == 0,
            "optimized mode must replace the blanket registration of the plugin package")
    require(optimized["classes taken over by a contract"] == compatibility["feature invoke classes"],
            "every class of the package must be accounted for by the contract")
    for metric in ("reflection methods", "reachable methods", "code area bytes"):
        require(optimized[metric] < compatibility[metric], f"{metric} did not decrease with an exact contract")
    # The only field of the package is accessed, so the exact list keeps it: no fewer, but never more.
    require(optimized["reflection fields"] <= compatibility["reflection fields"], "reflection fields increased")
    # Types, not methods: the number of reflection methods of the JDK itself varies by a few
    # between two builds of the same image, the number of types does not.
    require(optional["reflection types"] > optimized["reflection types"],
            "the conditional rules must appear only when the optional feature is reachable")
    # The resources contract is independent of the stale reflection one and still applies.
    require(stale["contracts applied"] == 1 and stale["feature invoke classes"] == compatibility["feature invoke classes"],
            "a stale contract must fall back to the blanket registration")
    # assets-stale is the optimized image without the resources contract, so the two differ by
    # exactly what that contract does. Compatibility is no reference here: it embeds more, because
    # the code the reflection contract makes unreachable pulls in resources of its own.
    require(assets_stale["contracts applied"] == 1 and assets_stale["resources left out by a contract"] == 0,
            "a contract for another jar must leave every resource embedded")
    require(optimized["resources left out by a contract"] == 1
            and optimized["embedded resources"] == assets_stale["embedded resources"] - 1
            and optimized["embedded resource bytes"] < assets_stale["embedded resource bytes"],
            "the resources contract must leave out exactly the one entry nothing reads")
    require(stale["resources left out by a contract"] == 1
            and stale["embedded resources"] == compatibility["embedded resources"] - 1,
            "the resources contract must not depend on the reflection contract")


if __name__ == "__main__":
    main()
