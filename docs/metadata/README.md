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
The fallback scanner reads classpath jars and exploded directories; the module path is refused.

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

## Baseline (GNI07)

`scripts/reachability-baseline.py` measures what the current settings build and
retain. It changes no build file, optimization level, debug or link flag; it only
sets `NATIVE_IMAGE_OPTIONS` to ask Native Image for its own reports. The evidence
for one host is committed under `baseline/<os>-<arch>/`:

| File | Content |
|---|---|
| `samples/<workload>-<cold\|warm>-<n>.json` | One raw sample per build, as measured |
| `reports/<workload>.json` | Compact summaries of the optional analysis reports |
| `baseline.json` | Environment tuple, definitions, medians, min, max, UNKNOWN items and all raw samples |
| `baseline.md` | The same as tables |

Current evidence: [`baseline/macos-arm64/baseline.md`](baseline/macos-arm64/baseline.md).
The numbers are exactly what was measured on that host for that dependency tuple.
They are not a prediction for another host, version or application, and no saving
is promised from them.

### Workloads

| Name | Build | Run and check |
|---|---|---|
| `plain` | `examples/consumer` `:plain:nativeCompile` | no arguments; stdout is `Hello, JVM!` |
| `consumer` | `examples/consumer` `:launcher:nativeCompile` (independent KMP consumer) | `example.ReflectiveMessage`; the three lines `scripts/consumer-smoke.sh` expects |
| `compose-offscreen` | `sample` `:nativeImage:nativeCompile -PniOpt=default -PstrictMetadata=true` | `-XX:MissingRegistrationReportingMode=Exit render <dir>`; exactly the 16 expected PNG files |

Gradle flags are those of `scripts/consumer-smoke.sh` and of
`scripts/render-smoke.sh` with `NI_STRICT=1`.

### Definitions

- **Cold build**: the `build`, `.gradle` and `.kotlin` directories of every Gradle
  build and project the workload uses are deleted first; Gradle runs with
  `--no-daemon --no-build-cache`. The Gradle user home (wrapper distribution,
  dependency and transform caches) and the operating system file cache are kept, so
  no download time is included. Wall time covers configuration, compilation of all
  included builds and the Native Image step.
- **Warm build**: runs directly after its matched cold build with nothing deleted;
  Gradle runs with `--no-daemon` and `--rerun` on the `nativeCompile` task, so only
  the Native Image step is re-executed. Gradle start-up and configuration are still
  included.
- **Matched**: every build of a series uses the same GraalVM, Gradle flags,
  optimization level, strictness and class path. `report` refuses samples that
  disagree on the environment tuple, the workload definition, the builder
  configuration, the user-origin `-H:` options or the image class path.
- **Builder time and peak RSS** come from the Native Image build output JSON
  (`-H:BuildOutputJSONFile`). The builder is not a child of the Gradle client, so
  its memory cannot be measured from outside.
- **Sizes**: executable bytes; distribution bytes (every file in the
  `nativeCompile` output directory, listed per file); code area, image heap and
  embedded resources from the build output JSON (embedded resources are part of
  the image heap); `other` is the image total minus code area minus image heap.
  Sections and segments are read from the executable's own Mach-O, ELF or PE
  headers by a small parser in the script, so no binutils are needed.
- **Runs**: after every build the executable runs its workload several times
  (default 5). Wall time and peak RSS (`ru_maxrss` from `wait4`) are recorded per
  run. Where the platform has no `wait4` (Windows) peak RSS is `UNKNOWN`. The
  first run is also reported on its own: it is the first start of a freshly
  linked executable and includes whatever the operating system does once per new
  binary.
- **Aggregation**: median, min and max over the builds of one workload and mode.
  Run metrics are first reduced to the median of the runs of each build.
- **UNKNOWN** means the evidence does not say. Optional Native Image options are
  detected with `native-image --expert-options-all`; a field whose option is
  missing is `UNKNOWN`, never estimated. `baseline.md` ends with the full list.

### Optional analysis reports

`measure --reports` adds two untimed builds per workload, because the CSV call
tree is tabular but only the TXT call tree states a parsing reason per root:

1. `-H:+PrintAnalysisCallTree -H:PrintAnalysisCallTreeType=CSV -H:TrackDynamicAccess=all -H:+BuildOutputCodeBreakdownFile -H:+PrintHeapHistogram`
2. `-H:+PrintAnalysisCallTree -H:PrintAnalysisCallTreeType=TXT`

Only compact summaries are committed; the raw reports are copied to the ignored `out/`
directory. They give code-area bytes per origin (module or class-path entry) and
package, call-tree methods per origin and top-level package, image-heap bytes per
class, analysis roots per kind and dynamic-access call sites per class-path entry.
A root is called JNI, reflection or entry point only when its stated reason names
`JNIAccessFeature`, `ReflectionDataBuilder` or `CEntryPointCallStubSupport`. A bare
`root method` proves no cause and is counted as `UNKNOWN`; every other reason is
grouped by its form and listed as the report words it. The call tree is a
breadth-first reduction of the call graph, so its method count is not the
reachable-method count of the build output.

### Reproduce

```bash
export GRAALVM_HOME=/path/to/exact/graalvm
python3 scripts/reachability-baseline.py measure --workload all --reports \
    --out docs/metadata/baseline/macos-arm64
python3 scripts/reachability-baseline.py report docs/metadata/baseline/macos-arm64
python3 -B scripts/test-reachability-baseline.py
```

`measure` needs Python 3.11 or newer, takes `--builds N` (matched cold and warm
pairs, default 3) and `--runs K` (default 5), and replaces the samples of the
workloads it measures. Run it on an otherwise idle machine. `report` is a pure
function of the committed samples: the test suite regenerates `baseline.json` and
`baseline.md` from them and requires byte-identical files. `report --inventory
FILE` copies the top-level `summary` object of a class-path inventory JSON
verbatim under `inventory`; without it the field is `UNKNOWN`.

Before and after a change, on the same host and toolchain:

```bash
python3 scripts/reachability-baseline.py compare before/baseline.json after/baseline.json
```

`compare` prints absolute and relative deltas of the medians per metric. It refuses
to compare when host, toolchain, definitions, workload definitions or build
configuration differ; `--allow-mismatch` compares anyway and prints every
difference. The source commit is expected to differ and is printed, not checked.

`measure --gradle-property NAME=VALUE` adds `-PNAME=VALUE` to every build of a
series and records it in the workload definition, for example
`--gradle-property reachabilityMode=optimized` for the Compose sample. A series
measured this way differs from the default one in its definition and class path, so
`compare` needs `--allow-mismatch` and lists exactly those differences above the
table.

### Limitations

- `compose-offscreen` renders offscreen. It is not a GUI check: no window, input,
  focus or accessibility path runs. macOS GUI behaviour is not covered here; see
  issue #6.
- One host and one dependency tuple. Evidence for Linux and Windows does not exist
  until `measure` is run there.
- Committed files hold no absolute paths, user names, host names or environment
  variable values: paths are repository-relative, file names, or start with a
  `<gradle-user-home>` or `<sample-dir>` placeholder. `report` refuses to write a
  file that would break this.
- Timings depend on machine load and on what is already in the Gradle user home
  and the file cache. Compare medians of matched series, not single builds.
