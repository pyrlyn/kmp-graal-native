---
title: "Native Image optimization"
tags:
  - kmp-graal-native
  - guide
---

# Native Image optimization: onboarding, fallback and limits (GNI13)

The hosted Feature registers whole packages of Compose, Skiko and Skia for reflection, JNI and
resources, because without further knowledge it cannot tell what will be looked up at run time.
The optimization layer replaces such a blanket registration with an exact list, but only where the
list is proven for the exact artifacts on the image classpath. Everything else stays as it was.

This page is the entry point. Details: [[REACHABILITY_INVENTORY|reachability inventory]],
[[REGISTRATION_PLAN|registration plan and contracts]], evidence for the shipped profiles in
[[docs/metadata/skiko-jni/README|metadata/skiko-jni]] and [[docs/metadata/resources/README|metadata/resources]],
measurements in [[docs/metadata/rollout/README|metadata/rollout]]. Reflection in your own code is a
separate opt-in: [[ACCESS_CODEGEN|generated static access adapters]] replace it with generated
calls and keep exact metadata only for what stays reflective.

## Modes

| Mode | Image | Use it to |
|---|---|---|
| `compatibility` (default) | exactly as without the layer | keep the behaviour of earlier versions |
| `audit` | exactly as without the layer | see in `plan.json` / `plan.md` what `optimized` would replace |
| `optimized` (opt-in) | applicable contracts replace blanket registrations | build the smaller image |

The default is `compatibility` and this page does not propose to change it; see
[When the default may change](#when-the-default-may-change).

## Onboarding

```bash
# 1. Inventory: what is on the image classpath and which rule registers what. Read-only.
./gradlew :launcher:kmpGraalNativeInventory

# 2. Audit: what the contracts would replace. The image is not changed.
./gradlew :launcher:kmpGraalNativePlan -PkmpGraalNative.reachability.mode=audit \
    -PkmpGraalNative.inventory=build/kmpGraalNative/inventory/inventory.json

# 3. Build and test the optimized image. Keep the strict flags while you evaluate it.
./gradlew :launcher:nativeCompile -PkmpGraalNative.reachability.mode=optimized
./launcher/build/native/nativeCompile/<image> -XX:MissingRegistrationReportingMode=Exit
```

Once the optimized image passes your own tests, make it permanent in the build script:

```kotlin
kmpGraalNative {
    reachability {
        mode.set("optimized")
        // failOnMismatch.set(true)   // fail the build instead of falling back, e.g. in release CI
    }
}
```

Build the image under test with `--exact-reachability-metadata` and run it with
`-XX:MissingRegistrationReportingMode=Exit`. With these two a registration that is missing ends
the process with exit code 172 and names the member, instead of surfacing later as a different
error. Every check of this repository runs that way.

### Going back

Set the mode to `compatibility` in the build script, or pass
`-PkmpGraalNative.reachability.mode=compatibility`, which overrides the build script. Nothing has
to be deleted: the layer writes only under `build/kmpGraalNative/`, and in `compatibility` and
`audit` mode its generated directory is empty and not on the image classpath.

## What happens when something does not match

A contract is applied only when it is proven to describe this image. In every other case the
blanket registration stays, and the build says why.

| Situation | Result | Where it is reported |
|---|---|---|
| Another version of the library (any jar hash differs) | contract `not-applicable`, blanket registration | `plan.json`, `plan.md` |
| Another OS or architecture than the contract names | contract `not-applicable`, blanket registration | `plan.json`, `plan.md` |
| Unknown schema, unknown key, invalid descriptor, non-empty `unresolved` | contract `rejected`, blanket registration | `plan.json`, `plan.md` |
| A listed class, method, field or jar entry does not exist in the image build | contract disabled for this build, blanket registration | build log: `contract <id> does not match this image: …; keeping blanket registration` |
| A jar contains an entry the resources contract does not list | contract disabled for this build, every resource embedded | build log, same line |
| Two different jars with the file name a contract pins | contract disabled for this build | build log, same line |
| Any of the above with `failOnMismatch.set(true)` | the image build fails | build log |
| The hosted Feature is disabled (`composeFeature.set(false)`) | nothing is generated | `plan.json` |
| Target JDK older than 23 or unknown | reflection rules are generated without `typeReached` conditions | `plan.json`, under `unknown` |
| Unknown value of the mode | the build fails during configuration | Gradle error |

Two things the layer never does: it does not edit, merge or remove metadata of the application,
of libraries, of the GraalVM metadata repository or of traces, and it does not treat a class,
member or resource as unused because one run did not touch it. Only a contract removes a blanket
registration, and a contract is a statement about the code with its evidence attached.

## Supported combinations

Tested with GraalVM CE 25.4.4.1.1 (JDK 25), Gradle 9.8.2, Native Build Tools 1.1.17, Kotlin
2.4.21, Compose Multiplatform 1.12.2 and Skiko 0.150.2. A profile is tied to the SHA-256 of the
jars it was derived from; with any other version it is not applied.

| Profile | macOS arm64 | Linux x64 | Linux arm64 | Windows x64 | macOS x64 |
|---|---|---|---|---|---|
| `skiko-jni` (Skiko 0.150.2) | applied; strict offscreen render | applied; strict render and window (CI) | applied; strict render and window (CI) | applied; strict render and window (CI) | not built, not tested |
| `skiko-resources` (Skiko 0.150.2) | applied; strict offscreen render | no profile | no profile | no profile | no profile |

"Strict render" is the 15 deterministic screenshots compared pixel by pixel with the JVM, from an
image built with exact reachability metadata and run with missing-registration reporting set to
Exit. "Window" is a real self-closing AWT window (on Linux under Xvfb with software rendering);
it is not interactive desktop coverage. On macOS arm64 the native window hangs in every mode
because of [oracle/graal#13994](https://github.com/oracle/graal/issues/13994), so the members
only a window uses (`MetalRedrawer.onOcclusionStateChanged`, `CAccessible`) have not been
executed in a native image there.

Applications without Compose (plain JVM, a KMP library with a custom JVM target) get no profile.
For them `optimized` builds the same image as `compatibility` unless they supply their own
contract.

## Your own contract

For application code that is looked up by reflection (plugins, handlers found by name), write a
contract as described in [[REGISTRATION_PLAN#Contract format|REGISTRATION_PLAN.md]] and add it
with `contracts.from(...)`. List each member with its JVM descriptor on its declaring class, and
put the place of the reflective call under `evidence`. The plan verifies that what you listed
exists; that the list is complete is your claim. `examples/reachability` is a working example
with unused classes, unused overloads, an optional feature, a stale contract and resources.

## Upgrading Skiko or Compose

After an upgrade the jar hashes differ, the shipped profiles are `not-applicable`, and the image
is built with blanket registration again: larger, and correct. A profile for the new version is
generated from the sources of the new tag, never from a trace:

```bash
python3 scripts/skiko-jni-inventory.py --help      # JNI lookup targets, see metadata/skiko-jni
python3 scripts/resource-inventory.py --help       # embedded resources, see metadata/resources
```

A new profile is added to `profiles/index.txt` next to the old one; profiles of older versions
stay, so both versions keep working.

## Measured effect

Three workloads, strict metadata, the same commit for both modes, three cold and three warm
builds per mode and five runs per build, on one macOS arm64 host. Medians of the cold builds;
everything else, including the raw samples, is in [[docs/metadata/rollout/README|metadata/rollout]].

| Compose chat sample | compatibility | optimized | Delta |
|---|---:|---:|---:|
| Executable, bytes | 102,650,584 | 75,773,240 | -26,877,344 |
| Distribution (13 files), bytes | 107,599,960 | 80,722,616 | -26,877,344 |
| Code area, bytes | 25,558,016 | 23,279,072 | -2,278,944 |
| Image heap, bytes | 76,021,760 | 51,642,368 | -24,379,392 |
| Embedded resources, bytes | 44,593,464 | 22,387,768 | -22,205,696 |
| Reachable methods | 76,106 | 69,987 | -6,119 |
| JNI types / methods / fields | 831 / 6,496 / 2,026 | 169 / 147 / 186 | -662 / -6,349 / -1,840 |
| `native-image` total time, s | 44.500 | 41.009 | -3.491 |
| Builder peak RSS, bytes | 3,885,989,888 | 3,479,797,760 | -406,192,128 |
| Run wall time, s | 1.334 | 1.335 | +0.001 |
| Run peak RSS, bytes | 292,110,336 | 290,242,560 | -1,867,776 |

Where the bytes come from: 22,205,696 are the Skiko library of the other architecture and its
checksum, which the image never loads (`skiko-resources`, macOS arm64 only); the rest is code
and heap that only the blanket JNI registration kept reachable (`skiko-jni`).

What does not change, and is reported as such:

- **Run time and memory of the application.** Wall time and peak RSS of the render run are the
  same within the spread of the samples. The layer makes the image smaller, not faster.
- **Applications without Compose.** For the plain JVM application and the KMP consumer no profile
  applies. Executable, code area, image heap and every reachable count are identical in both
  modes (4,909,776 and 13,212,664 bytes), and Gradle reports their `nativeCompile` as up to date
  when only the mode changes.
- **Reflection registrations of Compose and Skiko**: 2,059 types in both modes.
- **The sidecar libraries**: 4,949,376 bytes in both modes.

On the hosted CI runners the JNI profile alone (no resources profile exists there) gave, in one
run per platform, an executable smaller by 6,029,312 bytes on Linux x64 and Linux arm64 and by
5,804,032 bytes on Windows x64, with the real window shown in both modes. These are single runs
on shared machines and say nothing about build time.

## Known limits

- **One application, one host.** The numbers come from the chat sample on macOS arm64. Nothing
  here predicts the effect on another application.
- **Reflection on Compose and Skiko classes is still blanket.** No contract is shipped for it:
  there is no proof yet of which classes are accessed reflectively. Application classes are a
  different matter: see [[ACCESS_CODEGEN]].
- **Resources are pruned on macOS arm64 only**, and only the library of the other architecture.
  Compose resources of an application, locales, resource bundles and service descriptors are
  never pruned.
- **Locales.** A strict image of the sample aborts under `de_DE` and `ja_JP`
  (`MissingReflectionRegistrationError` for `FormatData_de` / `FormatData_ja`). This is the same
  in every mode and exists without this layer; it is a missing registration to add, not something
  to optimize away.
- **Sidecar libraries.** The files next to the executable (`libawt`, `libjawt`, fonts and so on)
  are not touched, so the distribution shrinks by exactly as many bytes as the executable.
- **Reflection method counts are noisy.** Native Image reports a slightly different number of
  reflection methods for identical builds; type counts are stable. Checks compare types.
- **FFM and the C host example** do not use Skiko; no profile applies to them and their checks
  run unchanged.
- **Debug information** is neither removed nor reduced by any mode.

## When the default may change

Not yet. Before `optimized` can be proposed as the default, each of these has to hold:

1. the window path with the profiles is executed in a native image on macOS (blocked upstream);
2. the profiles are proven on more than one application;
3. clipboard, input methods, accessibility and fonts beyond the 15 screenshots are covered by a
   strict automated check;
4. a second Skiko version has gone through the profile generation, to show the process works
   for an upgrade.

Until then the mode is opt-in, and a release never publishes anything by itself.
