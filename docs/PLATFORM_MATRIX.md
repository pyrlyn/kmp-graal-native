---
title: "Host packaging and Compose native smoke matrix"
tags:
  - kmp-graal-native
  - reference
---

# Host packaging and Compose native smoke matrix (GNI04)

This is an experimental **actual-host** matrix, not cross-compilation or a general
platform support guarantee. The existing macOS ARM64 strict offscreen gate and
Linux x64 small KMP CLI consumer remain separate required checks.

| Host | Display | Evidence required |
|---|---|---|
| macOS ARM64 | hosted desktop | strict 16-file/15 deterministic render + self-closing AWT window |
| Linux x64 | Xvfb virtual display | same host JVM/native strict render and window |
| Linux ARM64 | Xvfb virtual display | same host JVM/native strict render and window |
| Windows x64 | hosted desktop | same host JVM/native strict render and window |

All matrix entries use published exact GraalVM CE 25.4.4.1.1 release archives
verified against their SHA-256, not local installations; Gradle/Kotlin/Compose/Skiko
remain the baseline versions. For an exploratory new host, the tracing agent
observes only the test application's render and small window, writes a fresh
host-specific trace into `out/`, and that trace is include-only for this
experiment. It is **not** committed as a reusable metadata bundle and does not
demonstrate that arbitrary applications run without app-owned metadata.

The test runs JVM rendering and a limited Compose window, compiles Native Image
with exact reachability, relocates the entire generated directory (native
executable plus sidecars), runs native render with missing-registration reporting
set to Exit, verifies the exact 16 expected PNG names and pixel equality of the
15 deterministic images, and runs a self-closing real AWT window. A marker is
emitted only when `window.isShowing` and positive dimensions hold. This measures
hosted window existence and normal disposal, **not** an interactive user
desktop, first GPU presentation, input, accessibility or production installer.
Xvfb is a virtual display. The unmodified sample's full app has a separate
manual smoke mode.

Metrics are printed as `PLATFORM_METRICS` and stored under the run output:
native Gradle compile wall time, executable bytes, **total** relocated file bytes
and count (including all sidecars), inventory and deterministic matches, and
elapsed process launch to WINDOW_SHOWN on JVM and native. The JVM measurement
uses a separate non-agent run. These are one-run fixture measurements, not a
general startup/performance benchmark.

No host is considered supported from workflow configuration alone: each must
produce a real successful run. Failures remain visible and unsupported; no
silent skip or fallback is accepted. At introduction the new matrix was
unverified; previous evidence is restricted to macOS ARM64 offscreen rendering.

Run on an appropriately provisioned host:
```bash
GRAALVM_HOME=/path/to/exact/graalvm python3 scripts/platform-smoke.py --display hosted-desktop
# Linux with a virtual display:
GRAALVM_HOME=/path/to/exact/graalvm xvfb-run -a python3 scripts/platform-smoke.py --display virtual-xvfb
```
Windows uses `scripts/windows-platform-smoke.cmd` from a runner with Visual
Studio C++ tools and Python.

## First actual matrix results and JAWT packaging follow-up

Run [47252066373](https://github.com/pyrlyn/kmp-graal-native/actions/runs/47252066373)
at `89c0ac9`: the native offscreen golden passed 15/15 on macOS ARM64, Linux
x64 and Windows x64; all three native GUI runs failed. Linux ARM64 failed even
earlier in the JVM renderer (runner missing `libEGL.so.1`).

- Linux x64: Skiko's native loader attempted `(null)/lib/libjawt.so` and
  aborted. Native Image did not emit a JAWT sidecar in this first build.
- Windows x64: the generated directory contained `jawt.dll`, but Skiko
  attempted `(null)\bin\jawt.dll` and aborted.
- macOS ARM64: native window timed out before its marker; JVM window and
  native offscreen render passed. Cause not established; added explicit stage
  markers so the next run pinpoints the blocked boundary.

In the exact [Skiko v0.150.2 loader](https://github.com/JetBrains/skiko/blob/v0.150.2/skiko/src/jvmMain/cpp/common/jawt.cc),
JAWT is located via Java's `java.home` property, then a platform-specific
subdirectory. Graal does not implicitly provide a complete JDK installation
inside a native executable. Its [literal loadLibrary mechanism](https://github.com/oracle/graal/blob/graal-25.4.4.1.1/substratevm/src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/jdk/JNIRegistrationSupport.java#L155)
discovers JDK libraries during analysis. The follow-up explicitly requests
`System.loadLibrary("jawt")` on Linux/Windows, requires the **emitted** matching
sidecar, and constructs only the JAWT subdirectory within the relocated native
distribution. The window process receives `-Djava.home=<relocated directory>`;
it must not point to, or copy a random library from, the full builder JDK.
Success of this layout is pending CI.

The Linux hosted job installs the standard EGL loader package only when the
SONAME is absent. Xvfb explicitly selects `SKIKO_RENDER_API=SOFTWARE_COMPAT`
for both JVM and native via the documented
[Skiko render selection](https://github.com/JetBrains/skiko/blob/v0.150.2/skiko/src/jvmMain/kotlin/org/jetbrains/skiko/SkikoProperties.kt).
The first x64 JVM window logged a missing GL context before loading a fallback;
the next run is intentionally a software-rendered virtual-display test, not a
test of hardware accelerated OpenGL. The marker and strict equality gates are
unchanged. macOS and Windows continue with their host-default rendering.

## Second actual matrix (JAWT + EGL corrections)

Run [47260478155](https://github.com/pyrlyn/kmp-graal-native/actions/runs/47260478155)
at `9895e60` passed the full gate on Windows x64, Linux x64 and Linux ARM64:
strict native 16-file inventory / 15 deterministic matches, relocated JAWT
sidecars, actual WINDOW_SHOWN and normal disposal. Linux used explicit software
compatibility under virtual Xvfb; Windows used host-default render selection.

| Host | Native compile wall s | Executable bytes | Distribution bytes (11 files) | JVM window shown s | Native window shown s |
|---|---:|---:|---:|---:|---:|
| Windows x64 | 207.898 | 90,116,096 | 93,950,456 | 1.047 | 0.203 |
| Linux x64 | 254.061 | 97,519,872 | 101,832,984 | 1.162 | 0.123 |
| Linux ARM64 | 190.033 | 95,488,120 | 99,921,520 | 1.043 | 0.106 |

macOS ARM64 again passed native offscreen 15/15 and JVM window. Native window
reached WINDOW_APPLICATION_ENTER but timed out before WINDOW_CONTENT. This is
consistent with the upstream [Darwin AWT/Swing event-loop hang #13994](https://github.com/oracle/graal/issues/13994):
native main thread does not pump AppKit CFRunLoop while the EDT waits for it.
The [proposed Graal fix #13996](https://github.com/oracle/graal/pull/13996) is open;
the issue's application workaround uses internal JDK methods and may need forced
`Runtime.halt(0)`, which is **not** a valid clean-exit solution here.

Next run captures a bounded native call-stack sample only for the directly
launched Darwin child on timeout, then terminates it and retains the failure.
Offscreen metrics are recorded before the window gate so partial native render
evidence is not lost. No skip, forced successful exit, or default GUI support
claim; the macOS native window remains blocked pending evidence.

## Reachability modes on the matrix (GNI09, GNI13)

Every host of the matrix runs twice, in `compatibility` and in `optimized` mode
(`REACHABILITY_MODE`, see [[NATIVE_IMAGE_OPTIMIZATION]]). An
optimized run reads the report of the hosted Feature and fails when a contract fell back, so
it cannot pass as proof of a profile that was not applied. Gates and markers are the same in
both modes.

Run [47898988148](https://github.com/pyrlyn/kmp-graal-native/actions/runs/47898988148) at
`e07d3dc`, with the `skiko-jni` profile applied in the optimized jobs: Linux x64, Linux ARM64
and Windows x64 passed the full gate in both modes, including WINDOW_SHOWN and normal disposal
of the native window; macOS ARM64 passed the offscreen gate in both modes and its native
window hung in both, as before. The numbers of that run are in
[[docs/metadata/rollout/README|metadata/rollout]]. The `skiko-resources` profile exists for macOS
ARM64 only, so on the other hosts an optimized image embeds the same resources as a
compatible one.
