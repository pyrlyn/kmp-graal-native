#!/usr/bin/env python3
"""Compares the fixture images of scripts/reachability-smoke.sh and checks what must hold.

Reads <name>.build.json (Native Image build output) and <name>.feature.json (Feature report)
for every image the smoke builds. Prints raw numbers; the only
assertions are the ones the plan guarantees, never a size target.
"""
import csv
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


def reached(run_dir, name):
    """Methods the analysis reached, as "<class>#<method>(<parameter types>)", from the call tree report."""
    with (run_dir / f"{name}.methods.csv").open(encoding="utf-8", newline="") as handle:
        return {f"{row['Type']}#{row['Name']}({'' if row['Parameters'] == 'empty' else ','.join(row['Parameters'].replace(',', ' ').split())})"
                for row in csv.DictReader(handle)}


def embedded(run_dir, name):
    return {entry["name"] for entry in json.loads((run_dir / f"{name}.resources.json").read_text(encoding="utf-8"))}


def require(condition, message):
    if not condition:
        raise SystemExit("FAIL: " + message)


# What the fixture calls, and what only a blanket registration keeps alive.
# ReverseCodec is a ServiceLoader provider in the replaced package that the contract does not list.
USED_METHODS = ("fixture.plugins.Greeter#run(java.lang.String)", "fixture.plugins.Greeter#<init>()",
                "fixture.plugins.ReverseCodec#encode(java.lang.String)")
UNUSED_METHODS = ("fixture.plugins.Greeter#run(int)", "fixture.plugins.Greeter#run(java.lang.String,int)",
                  "fixture.plugins.Unused#repeat(java.lang.String,int)",
                  "fixture.plugins.Unused#format(java.lang.String,java.lang.Object)")
USED_RESOURCE = "composeResources/fixture.assets/files/used.txt"
UNUSED_RESOURCE = "composeResources/fixture.assets/files/unused.txt"
# Kept by the contract although this run never asks for it: the locale of another user.
OTHER_LOCALE = "composeResources/fixture.assets/values-pl/greeting.txt"
SHARED_RESOURCE = "composeResources/fixture.assets/files/shared.txt"


def evidence(run_dir):
    """Named members and entries in the analysis reports, not only counts that happen to move."""
    methods = {name: reached(run_dir, name) for name in ("compatibility", "optimized", "stale")}
    resources = {name: embedded(run_dir, name) for name in ("compatibility", "optimized", "assets-stale")}
    for method in USED_METHODS:
        for name, found in methods.items():
            require(method in found, f"{name}: {method} is called and must be reachable")
    for method in UNUSED_METHODS:
        # The positive case: without a contract, or with one that fell back, the member is retained.
        require(method in methods["compatibility"], f"compatibility: blanket registration must retain {method}")
        require(method in methods["stale"], f"stale: the fallback must retain {method}")
        require(method not in methods["optimized"], f"optimized: {method} is not in the contract and must be unreachable")
    for name, found in resources.items():
        require(USED_RESOURCE in found, f"{name}: {USED_RESOURCE} is read and must be embedded")
        require(OTHER_LOCALE in found, f"{name}: {OTHER_LOCALE} is unread here but must stay embedded")
        require(SHARED_RESOURCE in found, f"{name}: {SHARED_RESOURCE} is in two jars and must be embedded")
    require(UNUSED_RESOURCE in resources["compatibility"] and UNUSED_RESOURCE in resources["assets-stale"],
            f"{UNUSED_RESOURCE} must stay embedded without an applicable resources contract")
    require(UNUSED_RESOURCE not in resources["optimized"], f"optimized: {UNUSED_RESOURCE} must not be embedded")
    print(f"analysis reports: {len(USED_METHODS)} used and {len(UNUSED_METHODS)} unused methods, "
          "used, unused, localized and duplicate resources are where they must be")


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
    evidence(run_dir)


if __name__ == "__main__":
    main()
