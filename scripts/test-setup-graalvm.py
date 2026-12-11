#!/usr/bin/env python3
"""Checks locate_native_image in .github/actions/setup-graalvm/setup-graalvm.sh.

GraalVM CE archives ship two native-image launchers: bin/native-image next to java, and
lib/svm/bin/native-image. find returns them in file system order, so the setup must pick the
one with java next to it whatever the order is.
"""

import os
import platform
import stat
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / ".github" / "actions" / "setup-graalvm" / "setup-graalvm.sh"
HOME_PARTS = ("graalvm-community", "Contents", "Home") if platform.system() == "Darwin" else ("graalvm-community",)


def touch_executable(path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("#!/bin/sh\n")
    path.chmod(path.stat().st_mode | stat.S_IXUSR)


def locate(root: Path) -> str:
    env = dict(os.environ, GITHUB_WORKSPACE=str(ROOT))
    result = subprocess.run(
        ["bash", "-c", 'source "$1" && locate_native_image "$2"', "bash", str(SCRIPT), str(root)],
        capture_output=True, text=True, env=env, check=True,
    )
    return result.stdout.strip()


def check(name: str, svm_first: bool) -> None:
    with tempfile.TemporaryDirectory() as tmp:
        home = Path(tmp).joinpath(*HOME_PARTS)
        svm = home / "lib" / "svm" / "bin" / "native-image"
        launcher = home / "bin" / "native-image"
        order = (svm, launcher) if svm_first else (launcher, svm)
        for path in order:
            touch_executable(path)
        touch_executable(home / "bin" / "java")
        found = locate(Path(tmp))
        if found != str(launcher):
            sys.exit(f"{name}: expected {launcher}, got {found!r}")


def check_missing_java() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        home = Path(tmp).joinpath(*HOME_PARTS)
        touch_executable(home / "bin" / "native-image")
        found = locate(Path(tmp))
        if found:
            sys.exit(f"no java: expected nothing, got {found!r}")


def main() -> None:
    check("svm launcher created first", svm_first=True)
    check("JDK launcher created first", svm_first=False)
    check_missing_java()
    print("setup-graalvm: 3 checks passed")


if __name__ == "__main__":
    main()
