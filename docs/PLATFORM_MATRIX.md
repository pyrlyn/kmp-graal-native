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
