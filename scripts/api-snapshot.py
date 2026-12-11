#!/usr/bin/env python3
"""Textual public/protected JVM descriptor gate, not a full semantic ABI checker."""
import argparse
import difflib
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[1]
BASELINE = ROOT / "docs/API_PUBLIC.txt"
CLASSES = {
    "feature": [
        "dev.pyrlyn.kmpgraal.ComposeNativeImageFeature",
        "dev.pyrlyn.kmpgraal.RegistrationPolicy",
        "dev.pyrlyn.kmpgraal.RegistrationPolicy$ClassRegistration",
    ],
    "runtime": [
        "dev.pyrlyn.kmpgraal.runtime.MaterializedResource",
        "dev.pyrlyn.kmpgraal.runtime.NativeResources",
        "dev.pyrlyn.kmpgraal.runtime.RuntimeEnvironment",
    ],
    "plugin": [
        "dev.pyrlyn.kmpgraal.gradle.KmpGraalNativeExtension",
        "dev.pyrlyn.kmpgraal.gradle.KmpGraalNativePlugin",
        "dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityExtension",
        "dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityInventoryTask",
        "dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityPlanTask",
        "dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityTasks",
    ],
    "access": [
        "dev.pyrlyn.kmpgraal.access.AccessExclude",
        "dev.pyrlyn.kmpgraal.access.AccessFactory",
        "dev.pyrlyn.kmpgraal.access.AccessRegistry",
        "dev.pyrlyn.kmpgraal.access.ConstructorAccess",
        "dev.pyrlyn.kmpgraal.access.FactoryAccess",
        "dev.pyrlyn.kmpgraal.access.FunctionAccess",
        "dev.pyrlyn.kmpgraal.access.KeepReflection",
        "dev.pyrlyn.kmpgraal.access.ParameterAccess",
        "dev.pyrlyn.kmpgraal.access.PropertyAccess",
        "dev.pyrlyn.kmpgraal.access.StaticAccess",
        "dev.pyrlyn.kmpgraal.access.TypeAccess",
    ],
    # The processor is loaded by KSP as a service; its provider is the only class users name.
    "codegen": [
        "dev.pyrlyn.kmpgraal.access.codegen.AccessCodegenProvider",
    ],
}


def snapshot(paths):
    sections = []
    for artifact, classes in CLASSES.items():
        sections.append(f"# {artifact}")
        for name in classes:
            text = subprocess.check_output(
                ["javap", "-protected", "-s", "-classpath", str(paths[artifact]), name],
                text=True, encoding="utf-8",
            )
            sections.extend(line.strip() for line in text.splitlines()
                            if line.strip() and not line.startswith("Compiled from "))
            sections.append("")
    return "\n".join(sections) + "\n"


def main():
    parser = argparse.ArgumentParser()
    for artifact in CLASSES:
        parser.add_argument(f"--{artifact}", type=Path, required=True)
    parser.add_argument("--write-baseline", action="store_true",
                        help="Explicit maintainer-only snapshot refresh; review API changes before committing")
    args = parser.parse_args()
    actual = snapshot(vars(args))
    if args.write_baseline:
        BASELINE.write_text(actual, encoding="utf-8")
        print("Baseline written; review signature changes")
        return
    expected = BASELINE.read_text(encoding="utf-8")
    if actual != expected:
        print("".join(difflib.unified_diff(expected.splitlines(True), actual.splitlines(True),
                  "committed API", "built API")), end="")
        raise SystemExit("Public/protected API signature change requires explicit compatibility review")
    count = sum(len(classes) for classes in CLASSES.values())
    print(f"PASS: {count} public/protected JVM API classes match committed descriptor baseline")


if __name__ == "__main__":
    main()
