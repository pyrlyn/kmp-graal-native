---
title: Review notes (Dec 27)
tags:
  - kmp-graal-native
  - research
---

# Review notes (Dec 27)

Remarks from a review of `main` on 2026-12-27: the changes since Dec 24 (AWT JNI registration of `Thread.yield`, the release verifier timeout, contract platform names) and a pass over the runtime library, the Feature's classpath scanner and directives, the Gradle plugin's verifier and JSON writer, and the Python scripts. All `scripts/test-*.py` suites pass locally (104 tests and 3 setup checks). No bugs were found.

## Compiled Python files are committed

`scripts/__pycache__/platform-smoke.cpython-314.pyc` and `scripts/__pycache__/reachability-compare.cpython-314.pyc` are tracked (added in #37), and `.gitignore` has no rule for `__pycache__/`. Running any of the script tests writes more `.pyc` files next to them (the tests load the scripts with `importlib`), which then show up as untracked changes, and the committed ones go stale as soon as a script changes.

Suggestion: remove the two files and add `__pycache__/` to `.gitignore`.

## The release version check accepts either marker, by substring

[NativeImageReleaseVerifier.kt](../../gradle-plugin/src/main/kotlin/dev/pyrlyn/kmpgraal/gradle/NativeImageReleaseVerifier.kt) line 71 passes when the image contains the pinned CE vendor version **or** the JDK version, and line 155 does the same for `native-image --version`. Both are plain substring searches, so `25.4.4.1.1` is also found inside `25.4.4.1.10` or `25.4.4.1.12`, and a toolchain that only shares the JDK version passes as well. The class comment describes the check as matching the pinned vendor version and the matching JDK version.

Suggestion: require the CE vendor version, and match it with a boundary (the byte after it must not be a digit or `.`); keep the JDK version as an additional check rather than an alternative, or update the comment to say that either is enough.
