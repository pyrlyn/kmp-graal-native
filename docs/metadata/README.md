# Reachability metadata audit (GNI03)

## Provenance and scope

The original October 29 prototype tracing-agent JSON is preserved verbatim in
`original-macos-arm64-trace.json` (original baseline `1ec4c3a`).
SHA-256: `dbe85c0efb67bf703274d707bdc6940c55bc015063c8203a5ae6774f2782eb9e`.
This is a trace of one app, with both render and window paths according to its
recorded README, not a complete list of everything any Compose application uses.

The split is intentionally lossless and conservative:

| Records | Historical | Sample-owned | Platform candidate |
|---|---:|---:|---:|
| Reflection / JNI | 164 | 3 | 161 |
| Resources / bundles | 21 | 3 | 18 |

Sample-owned: `MainKt`, two optional Android probe types observed in this trace,
and chat-specific drawable paths. The platform candidate retains 44 Skiko/Skia,
6 Compose, 25 Kotlin/coroutines, 86 JDK/macOS reflection records, including 109
JNI-tagged records; the 18 resource/bundle records cover service providers, Skiko
checksum, JDK ICU/AWT, accessibility and localization. Locale-specific resource
records are trace evidence, not support for arbitrary locales. Array types and
member access metadata can differ from the Feature's broad class/query registration.
We do not remove apparently redundant static records without a real native test.

The platform artifact carries a `reachability-provenance.json` sidecar with owner `trace`, so the
[reachability inventory](../REACHABILITY_INVENTORY.md) reports its records as trace-derived.
Native Image does not read that file.

The reusable hosted Feature remains platform-neutral. **The metadata artifact is
separate and opt-in**, not automatically selected by the Gradle convention plugin
or transitively bundled with the Feature. Sample wiring opts in only on macOS ARM64.

Proposed coordinate (not published):
`io.github.pyrlyn:compose-macos-arm64-metadata:0.1.0-macos-arm64-graal25.4.4.1.1-compose1.12.2`.

Use only for the tested tuple:

| Component | Exact baseline |
|---|---|
| Native host | macOS ARM64 |
| GraalVM Community | 25.4.4.1.1+1.1 (JDK 25.0.4.1.1) |
| Kotlin | 2.4.21 |
| Compose Multiplatform | 1.12.2 |
| Skiko | 0.150.2 |
| Gradle | 9.8.2 |
| Native Build Tools | 1.1.17 |

Other hosts / versions are unsupported for this bundle until tested. The Linux x64
small consumer result is not Linux Compose support. The sample offscreen result is
not an interactive GUI, arbitrary font/localization, or event/accessibility proof.
The fallback scanner is not yet a complete module-path or exploded-directory scanner.

For an independent composite consumer on this exact host and dependency tuple,
add `includeBuild("/path/to/repo/compose-macos-arm64-metadata")` in settings and
explicitly add the above coordinate to the desktop launcher's `runtimeOnly`
dependencies. Keep all application-specific metadata with your app. No version or
OS selection happens automatically for external consumers.

## Validation

```bash
python3 scripts/metadata-audit.py
./sample/gradlew -p compose-macos-arm64-metadata jar
GRAALVM_HOME=/path/to/exact/graalvm NI_STRICT=1 scripts/render-smoke.sh
```

The first command verifies historical file hash, counts, exact normalized-record
multisets, ownership and absence of sample-specific records in the platform artifact.
CI also verifies the jar contains its metadata but no compiled classes or historical
trace. A fresh JVM tracing-agent run executes the deterministic renderer, saves its
JSON outside source directories, and prints record-level overlap/differences. Different
agent conditions and the earlier window workload mean differences are expected. This
is diagnostic only: fresh output is never automatically merged or interpreted as
complete coverage.

The strict build uses `--exact-reachability-metadata`; the actual relocated native
executable runs with `-XX:MissingRegistrationReportingMode=Exit` so missing reflective
or resource registration cannot be silently swallowed by application code. Both
inventories must contain 16 identically named PNGs, 15 deterministic screenshots must
match the JVM reference pixel-for-pixel, and the known dynamic whole-app screenshot
is excluded from the equality gate. Keep the existing interactive smoke script
for a real desktop session. Hosted strict evidence is pending in this draft.

Official references: [reachability metadata](https://www.graalvm.org/jdk25/reference-manual/native-image/metadata/),
[Tracing Agent](https://www.graalvm.org/jdk25/reference-manual/native-image/metadata/AutomaticMetadataCollection/),
[missing registration diagnostics](https://www.graalvm.org/jdk25/reference-manual/native-image/guides/troubleshoot-run-time-errors/).
