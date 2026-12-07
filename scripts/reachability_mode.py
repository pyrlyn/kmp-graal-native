#!/usr/bin/env python3
"""Did an image build use the registration plan mode it was asked for?

Usage: reachability_mode.py <feature-report.json> <mode>

The report is the one the hosted Feature writes when the image is built with
-Ddev.pyrlyn.kmpgraal.report=<file>. Shared by the smoke scripts so that each of them fails the
same way when a mode did not take effect.
"""
import json
from pathlib import Path
import sys

MODES = ("compatibility", "audit", "optimized")


def applied_contracts(report, mode):
    """Contracts the hosted Feature applied; a mode that did not do what it names is an error.

    Without this an optimized run whose profile silently fell back would pass as proof of the profile."""
    contracts = report.get("contracts", [])
    applied = sorted(entry["id"] for entry in contracts if entry["applied"])
    if mode == "optimized" and (not applied or len(applied) != len(contracts)):
        raise RuntimeError(f"optimized mode, but the Feature applied {applied} of {len(contracts)} contracts: "
                           + "; ".join(problem for entry in contracts for problem in entry["problems"]))
    if mode != "optimized" and contracts:
        raise RuntimeError(f"{mode} mode must not hand contracts to the Feature, found {len(contracts)}")
    return applied


def main():
    if len(sys.argv) != 3 or sys.argv[2] not in MODES:
        raise SystemExit(f"usage: reachability_mode.py <feature-report.json> <{'|'.join(MODES)}>")
    try:
        applied = applied_contracts(json.loads(Path(sys.argv[1]).read_text(encoding="utf-8")), sys.argv[2])
    except RuntimeError as error:
        raise SystemExit(f"FAIL: {error}")
    print(f"REACHABILITY {sys.argv[2]} contracts applied: {applied}")


if __name__ == "__main__":
    main()
