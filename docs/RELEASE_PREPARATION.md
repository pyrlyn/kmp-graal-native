---
title: "Release preparation and compatibility gate"
tags:
  - kmp-graal-native
  - guide
---

# Release preparation and compatibility gate (GNI06)

This prepares a release locally; **it does not authorize or perform public
package publication, a Git tag, deployment, or a general support claim**.
The upstream-blocked native GUI milestone #6 / PR #13 remains open.

## Local staging coordinates

| Artifact | Coordinate |
|---|---|
| Hosted Feature | io.github.pyrlyn:compose-feature:0.1.0-SNAPSHOT |
| Optional Java 21 runtime | io.github.pyrlyn:runtime:0.1.0-SNAPSHOT |
| Gradle implementation | io.github.pyrlyn:kmp-graal-native-gradle-plugin:0.1.0-SNAPSHOT |
| Gradle marker (POM) | dev.pyrlyn.kmp-graal-native:dev.pyrlyn.kmp-graal-native.gradle.plugin:0.1.0-SNAPSHOT |
| Host-specific candidate | io.github.pyrlyn:compose-macos-arm64-metadata:0.1.0-macos-arm64-graal25.4.4.1.1-compose1.12.2 |
| Access annotations and contracts | io.github.pyrlyn:access-api:0.1.0-SNAPSHOT |
| Optional KSP processor | io.github.pyrlyn:access-codegen:0.1.0-SNAPSHOT |

Versions are existing development coordinates, not a selected release version.
The Java package/API namespace and Gradle plugin ID are existing consumer
contracts; changing either is a compatibility decision, not just publishing
metadata. The marker group/artifact are derived from the plugin ID, while the
implementation Maven group is separate. Verify ownership of the desired Maven
namespace and Gradle Plugin Portal ID before selecting public coordinates. If
a published namespace must change, review migration/alias options and rerun
the independent consumer and API gates against the intended coordinates; do
not silently rename packages or plugin IDs.
The metadata jar is still explicitly opt-in and tied to the exact host/version
tuple. No artifact embeds the entire Graal SDK or copied sample material.
The Feature and runtime have no transitive runtime SDK dependency. The plugin marker
depends on its implementation, which depends on Native Build Tools. `access-api` depends only on
`kotlin-stdlib`; `access-codegen` is build-time only and depends on exactly `kotlin-stdlib` and
`symbol-processing-api`.

```bash
# Staging only (JVM consumer)
scripts/release-audit.sh jvm
# Actual Linux x64 host with pinned GraalVM, also exercises staged native apps
GRAALVM_HOME=/path/to/exact/graalvm scripts/release-audit.sh native
```

This creates a fresh Maven **file** repository under an owned `out/release-audit…`
directory, publishes there using the explicit stagingRepositoryDir property,
verifies actual POM coordinates/dependencies/JAR inventory/plugin marker, and
copies the independent example into a fresh Gradle build with no included
composite builds. Dependency resolution uses only that local repository for
Pyrlyn coordinates, not ~/.m2 or source substitution; public upstream
dependencies are resolved as usual. The same JVM/native resource/reflection
consumer gates execute through the staged plugin marker and artifacts.

No remote publication repository, release job, credentials, or package upload
is configured. Staging output is not a release distribution.

## API and reproducibility

`docs/API_PUBLIC.txt` records public/protected class declarations, method and
field descriptors from the merged GNI05 baseline `624ea775` using Java 21 javap.
The build gate checks all twenty-four documented API classes, including the
protected Feature constructor, policy enum, runtime lifecycle, Gradle
extension/entrypoint, the reachability extension and tasks (added by GNI07
and GNI08) and (added with GNI10) the access annotations, registry contracts
and the KSP processor provider. It intentionally fails for any signature change; additive
changes require explicit review of source and binary compatibility before
refreshing the baseline. It is a descriptor-level gate, not a proof of
behavioral compatibility or downstream Kotlin exhaustive-switch safety.
The separate real consumer and C ABI tests exercise behavior.

Two checks keep a new public class from slipping past that list:

- The Kotlin modules (`gradle-plugin`, `access-api`, `access-codegen`) commit their whole public API
  as `<module>/api/*.api`. Their `check` compares it with the code, so a pull request fails at once.
  After an intended change, run `./sample/gradlew -p <module> updateKotlinAbi` and review the diff.
  The dump leaves out Kotlin `internal` declarations.
- For the Java modules (`compose-feature`, `runtime`), `scripts/api-snapshot.py` refuses a public
  class of the jar that its list does not name.

The dumps show four public types of the plugin that `docs/API_PUBLIC.txt` never listed:
`VerifyNativeReleaseImage`, `NativeImageBinaryFormats`, `NativeImageReleaseProfile` and
`NativeImageReleaseVerifier`. Decide before the first release whether consumers may use them;
if not, make them `internal`.

Timestamps and archive entry order are normalized. The staging audit rebuilds
each binary/source archive and compares SHA-256 bytes on the same toolchain
and workspace, then inspects actual staged package contents. This is same-host
repeatability, not a cross-host reproducible native binary or deterministic
Maven snapshot timestamp guarantee. Snapshot publication metadata may contain
timestamps.

## License / NOTICE audit and blockers

The project license is the Apache License, Version 2.0. Root `LICENSE` and
`NOTICE` are added in companion pull requests in this batch. Published module
POMs (`compose-feature`, `runtime`, the Gradle plugin and its marker,
`compose-macos-arm64-metadata`, `access-api` and `access-codegen`) declare:

- name: The Apache License, Version 2.0
- url: https://www.apache.org/licenses/LICENSE-2.0.txt
- distribution: repo

The copied original JetBrains chat sample retains its own
[sample/LICENSE.txt](../sample/LICENSE.txt), Apache-2.0, including JetBrains
copyright notice. It remains a sample, not part of the published library jar.
The Maven group is `io.github.pyrlyn`, the same group tessera and procwatch publish
under (previously `dev.pyrlyn.kmpgraal`). The Java package names
(`dev.pyrlyn.kmpgraal.*`) and the Gradle plugin id (`dev.pyrlyn.kmp-graal-native`,
which also fixes the plugin marker coordinates) are unchanged consumer contracts.

Initial exact direct artifact audit, from their Maven POM declarations:

| Dependency | Version | Declared license | Evidence |
|---|---|---|---|
| org.graalvm.sdk:nativeimage | 25.4.4.1.1 | UPL-1.0 | [POM](https://repo.maven.apache.org/maven2/org/graalvm/sdk/nativeimage/25.4.4.1.1/nativeimage-25.4.4.1.1.pom) |
| org.graalvm.sdk:word | 25.4.4.1.1 | UPL-1.0 | [POM](https://repo.maven.apache.org/maven2/org/graalvm/sdk/word/25.4.4.1.1/word-25.4.4.1.1.pom) |
| org.graalvm.buildtools:native-gradle-plugin | 1.1.17 | UPL-1.0 | [POM](https://repo.maven.apache.org/maven2/org/graalvm/buildtools/native-gradle-plugin/1.1.17/native-gradle-plugin-1.1.17.pom) |
| org.jetbrains.kotlin:kotlin-stdlib | 2.4.21 | Apache-2.0 | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.4.21/kotlin-stdlib-2.4.21.pom) |
| com.google.devtools.ksp:symbol-processing-api | 2.3.15 | Apache-2.0 | [POM](https://repo.maven.apache.org/maven2/com/google/devtools/ksp/symbol-processing-api/2.3.15/symbol-processing-api-2.3.15.pom) |
| org.jetbrains.compose.desktop:desktop-jvm-macos-arm64 | 1.12.2 | Apache-2.0 | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/compose/desktop/desktop-jvm-macos-arm64/1.12.2/desktop-jvm-macos-arm64-1.12.2.pom) |
| org.jetbrains.skiko:skiko-awt | 0.150.2 | Apache-2.0 | [POM](https://repo.maven.apache.org/maven2/org/jetbrains/skiko/skiko-awt/0.150.2/skiko-awt-0.150.2.pom) |

This is a factual declaration audit, **not a complete transitive or binary
redistribution compliance determination**. Before publishing any artifact,
review actual resolved transitive dependency graph and bundled files, preserve
required third-party LICENSE/NOTICE, review the exact GraalVM CE distribution
terms for any redistributed generated JDK library/shim sidecars, verify sample
attribution and separately approve publishing credentials/namespace/version.
No standalone native distribution is published by this workflow.

## Release checklist

- [x] Project license is Apache-2.0; root LICENSE/NOTICE are in companion PRs;
      published module POMs declare the license.
- [ ] Owner approves release coordinates (Maven group is now
      `io.github.pyrlyn`; the Gradle plugin id is still
      `dev.pyrlyn.kmp-graal-native`).
- [ ] Complete actual transitive and redistributed-file license audit.
- [ ] Exact-head CI: API baseline, repeated archive bytes, file-Maven POM/JAR
      inspection, actual staged JVM/native consumer and prior runtime/interop,
      metadata and offscreen tests.
- [ ] Resolve #6 upstream macOS GUI blocker and complete the intended support
      matrix, or owner explicitly narrows the advertised release scope.
- [ ] Document verified host/version tuple and explicit unsupported behavior.
- [ ] Reachability mode: a release keeps `compatibility` as the default. The shipped
      profiles are opt-in (`optimized`) and tied to exact jar hashes; changing the default
      needs the conditions in
      [[NATIVE_IMAGE_OPTIMIZATION#When the default may change|NATIVE_IMAGE_OPTIMIZATION.md]]
      and the owner's decision.
- [ ] Verify namespace and plugin ID ownership and marker compatibility with
      existing users; approve public publisher, credentials, package destination
      and version.
- [ ] Publish only after all above gates; verify consumer resolution from that
      destination and perform rollback/revocation planning.

Until these decisions/checks are complete, milestone #8 remains open even if
the local staging preparation PR is green.
