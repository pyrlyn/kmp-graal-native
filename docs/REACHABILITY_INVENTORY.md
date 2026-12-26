---
title: "Reachability inventory"
tags:
  - kmp-graal-native
  - reference
---

# Reachability inventory (GNI07)

`kmpGraalNativeInventory` describes what one Native Image binary is asked to keep and who asked
for it. It reads the image classpath and the binary's Native Image configuration directories and
writes two files into `build/kmpGraalNative/inventory/`:

- `inventory.json` – machine-readable, deterministic, free of absolute paths;
- `inventory.md` – the same summary for a reviewer.

The task changes nothing: no classpath entry, metadata file or build argument is modified, and
`nativeCompile` does not depend on it. It is the evidence later optimization steps start from.

## Running it

The convention plugin registers the task for the `main` binary:

```bash
./gradlew :launcher:kmpGraalNativeInventory
```

A build that configures Native Build Tools directly can register the same task:

```kotlin
plugins { id("dev.pyrlyn.kmp-graal-native") apply false }
dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityTasks.registerInventory(project, "main", provider { true })
```

Two optional inputs make the report complete. Both come from one real image build of the same
classpath, so the inventory never guesses them:

| Input | How to produce it | Gradle property |
|---|---|---|
| Feature registration report | add `-Ddev.pyrlyn.kmpgraal.report=<file>` to the image build | `-PkmpGraalNative.featureReport=<file>` |
| Native Image build output | add `-H:BuildOutputJSONFile=<file>` to the image build | `-PkmpGraalNative.buildOutput=<file>` |

`NATIVE_IMAGE_OPTIONS` passes both without touching a build file:

```bash
NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:BuildOutputJSONFile=$PWD/out/build-output.json -Ddev.pyrlyn.kmpgraal.report=$PWD/out/feature-report.json" \
  ./gradlew :launcher:nativeCompile
./gradlew :launcher:kmpGraalNativeInventory \
  -PkmpGraalNative.featureReport=$PWD/out/feature-report.json \
  -PkmpGraalNative.buildOutput=$PWD/out/build-output.json
```

The Feature writes its report only when that system property is set. Without it the Feature
registers exactly what it registered before and writes nothing.

## What the report contains

| Section | Content |
|---|---|
| `target` | OS, architecture, binary name, GraalVM and Java version read from `$GRAALVM_HOME/release` |
| `classpath` | every entry in classpath order: coordinates, SHA-256, size, class and resource counts, signature, multi-release versions, embedded metadata files with their hashes |
| `duplicates` | classes and resources present in more than one entry, with the entry that wins |
| `feature` | Feature class, registration policy and unresolved classes from the Feature report |
| `rules` | one record per registration with its owner, classpath entry, source file and source hash |
| `summary` | counts by kind and by owner, reachability roots, duplicate rules, image totals |
| `unknown` | everything the inventory could not establish |

Rule kinds keep apart what Native Image treats differently:

| Kind | Effect |
|---|---|
| `reflection.type` | the type is known to reflection |
| `reflection.query` | members can be looked up; the method bodies are **not** made reachable |
| `reflection.invoke`, `reflection.field`, `reflection.unsafe-allocated` | members can be invoked, read or allocated; invocation makes code reachable |
| `jni.type`, `jni.invoke`, `jni.field` | JNI lookup from native code; `jni.invoke` makes code reachable |
| `serialization`, `proxy`, `lambda` | as in the reachability metadata schema |
| `resource.glob`, `resource.bundle` | embedded resources and bundles |
| `foreign.downcall`, `foreign.upcall`, `foreign.direct-upcall` | FFM stubs |
| `service.provider` | `META-INF/services` entries found on the classpath |
| `unknown` | present in the input but not understood; reported, never dropped |

A bulk rule (`allDeclaredMethods`, the Feature's per-class registration) is one record whose
`members` field counts the members it covers. `summary.roots` adds up the members registered for
invocation, exactly and through bulk rules.

Owners say where a rule comes from:

| Owner | Source |
|---|---|
| `feature` | registered in code by the hosted Feature |
| `application` | metadata in a project jar, a classpath directory or a configured directory |
| `library` | metadata shipped inside an external module |
| `repository` | GraalVM reachability metadata repository, matched by Native Build Tools |
| `trace` | tracing-agent output, as declared by a provenance sidecar |
| `generated` | generator output, as declared by a provenance sidecar |

The reachability metadata schema has no field for provenance. A producer can put
`reachability-provenance.json` next to its `reachability-metadata.json`:

```json
{"schema": 1, "owner": "trace", "generator": "native-image-agent"}
```

Native Image ignores the file. The inventory uses `owner` and `generator` for every rule of that
directory. `compose-macos-arm64-metadata` carries such a sidecar because its records are a
partition of one tracing-agent run.

## Reading it correctly

- The inventory lists what is **requested**. A rule that the report shows as a duplicate, or that
  no trace touched, is not thereby unused: reflection and JNI lookups happen at run time, and one
  trace covers one workload.
- `summary.image.attribution` compares the image totals with the rules the inventory can see.
  The remainder (`builtInOrUnattributed`) is registered by GraalVM itself or by a source the
  inventory does not read. It is reported as a number, not explained away.
- Anything that could not be read is `UNKNOWN`: a missing Feature report, a missing build output,
  an unknown target JDK for a multi-release jar, an unparseable metadata file, a
  `native-image.properties` file (its arguments are not interpreted).
- Hashes cover file content only. The task is cacheable and relocatable: the same inputs in
  another checkout produce the same bytes.

## Formats read

`reachability-metadata.json` (schema v1.2.0 of GraalVM for JDK 25, and the `jni`, `serialization`
and `bundles` sections of v1.1.0), plus the legacy `reflect-config.json`, `jni-config.json`,
`resource-config.json`, `proxy-config.json` and `serialization-config.json`. Schema reference:
<https://www.graalvm.org/jdk25/reference-manual/native-image/metadata/> (checked 2026-12-07).
