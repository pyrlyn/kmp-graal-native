# Registration plan and exact contracts (GNI08)

The hosted Feature registers whole packages because, without further knowledge, it cannot tell
which members native code or reflection will look up. A **contract** is that knowledge: for the
packages it names, the complete list of types and members that need access, with the evidence
each entry comes from. `kmpGraalNativePlan` decides from the contracts what an image build keeps.

Nothing changes by default. The mode is `compatibility` unless the build says otherwise.

```kotlin
kmpGraalNative {
    reachability {
        mode.set("audit")                          // compatibility (default), audit, optimized
        contracts.from("reachability/app-contract.json")
        // bundledProfiles.set(false)              // ignore the profiles shipped with the plugin
        // failOnMismatch.set(true)                // fail the image build instead of falling back
    }
}
```

| Mode | Plan report | Image build |
|---|---|---|
| `compatibility` | written, contracts listed as `ignored` | exactly as without a plan |
| `audit` | written, contracts listed as `would-apply`, rules as `replaceable` | exactly as without a plan |
| `optimized` | written, contracts `applied`, rules `replaced` | generated directory joins the image classpath |

`./gradlew :launcher:kmpGraalNativePlan` writes `build/kmpGraalNative/plan/plan.json`, `plan.md`
and `generated/`. The generated directory is empty unless the mode is `optimized`. To see the
individual rules a contract replaces, pass an inventory of the same classpath:
`-PkmpGraalNative.inventory=build/kmpGraalNative/inventory/inventory.json`
(see [reachability inventory](REACHABILITY_INVENTORY.md)). Without it the decisions are `UNKNOWN`.

## Pipeline

The plan is part of the existing plugin and of the existing image build; there is no second
plugin and no second `nativeCompile`.

```bash
# 1. What is on the image classpath and who registers what (read-only).
./gradlew :launcher:kmpGraalNativeInventory

# 2. What exact contracts would replace, without changing the image.
./gradlew :launcher:kmpGraalNativePlan -PkmpGraalNative.reachability.mode=audit \
    -PkmpGraalNative.inventory=build/kmpGraalNative/inventory/inventory.json

# 3. The image with the contracts applied. nativeCompile runs the plan task itself.
./gradlew :launcher:nativeCompile -PkmpGraalNative.reachability.mode=optimized

# Back to the image as it was, whatever the build script says.
./gradlew :launcher:nativeCompile -PkmpGraalNative.reachability.mode=compatibility
```

- The Gradle property `kmpGraalNative.reachability.mode` overrides `reachability.mode` of the
  build script. An unknown value fails the build during configuration.
- Everything is written under `build/kmpGraalNative/`. Source metadata, metadata inside jars and
  the GraalVM metadata repository are read, never written. In `optimized` mode the directory
  `build/kmpGraalNative/plan/generated` joins the image classpath, which is how Native Image
  finds metadata of any classpath entry; `mainClass`, `--features`, `--no-fallback`, the selected
  KMP JVM target and the application's own `buildArgs` are not touched.
- `kmpGraalNativePlan` is cacheable. Its inputs are the jars of the image (by name and content),
  the contract files, the profiles shipped with the plugin, the mode, the target OS and
  architecture, the Java feature version read from `GRAALVM_HOME/release`, and the inventory when
  one is given. No environment variable other than the location of that `release` file is read,
  and no absolute path is written to the reports. A changed jar or contract gives a new plan;
  the same project in another checkout takes the plan from the build cache.
- The inventory is not an input of `nativeCompile`: it reads the image classpath, which in
  `optimized` mode contains the plan's own output. Pass it to the plan explicitly, as above.

## What the plan may change

Exactly one thing: a blanket registration **made by the hosted Feature** for a class inside a
package that an applicable contract replaces. Everything else is retained, with the reason in the
report:

- metadata of the application, of libraries, of the GraalVM metadata repository and of traces is
  never edited, removed or merged; duplicates are counted, not deleted;
- rules the plan does not understand are kept;
- a Feature rule that no applicable contract covers is kept;
- a class that is absent from a trace is not treated as unused. Only a contract removes a blanket
  registration, and a contract is a statement about the code, not about one run.

An explicit `withApplicationPackage` / `withApplicationJarStem` opt-in is a blanket registration
like any other: a contract for that package replaces it only in `optimized` mode, and the Feature
prints `contract <id> applied: replaced … classes` in the build log, so it is never silent.

## When a contract applies

A contract is applied only if all of this holds; otherwise the blanket registration stays.

1. It parses completely. An unknown schema, an unknown structural key, an invalid descriptor or a
   non-empty `unresolved` list rejects the whole contract (`rejected`).
2. Every artifact it pins for the target OS and architecture is on the image classpath with the
   same SHA-256 (`not-applicable` otherwise).
3. The hosted Feature is enabled; without it there is no blanket registration to replace.
4. During the image build the Feature resolves every listed class and member with the image class
   loader, and re-checks the artifact hashes. Any miss disables the contract for that build with
   `contract <id> does not match this image: …; keeping blanket registration`, or fails the build
   when `failOnMismatch` is set. Native Image itself would skip metadata for a missing member
   without a word, which is why this check exists.

## Contract format

```json
{
  "schema": 1,
  "profile": "app-plugins",
  "access": "reflection",
  "replaces": ["com.example.plugins"],
  "artifacts": [{"name": "plugins-1.2.jar", "sha256": "…", "os": "linux", "arch": "x64"}],
  "types": [
    {
      "type": "com.example.plugins.Greeter",
      "platforms": ["all"],
      "callers": ["com.example.Host"],
      "evidence": ["Host.java:42 Class.forName(name).getMethod(\"run\", String.class)"],
      "methods": [
        {"name": "<init>", "descriptor": "()V"},
        {"name": "run", "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"},
        {"name": "describe", "descriptor": "()Ljava/lang/String;", "access": "query"}
      ],
      "fields": [{"name": "greeting"}]
    }
  ],
  "unresolved": []
}
```

| Key | Meaning |
|---|---|
| `access` | `jni` (default) or `reflection`; one contract covers one access kind, the other stays blanket |
| `replaces` | packages (with subpackages) whose blanket Feature registration the contract takes over; a class of such a package that is not listed gets no registration of that kind |
| `artifacts` | jars the contract was derived from; `os`/`arch` restrict the pin to one platform |
| `types[].type` | binary class name; arrays as `java.lang.String[]`, nested classes with `$` |
| `types[].platforms` | `all` (default) or OS names (`macos`, `linux`, `windows`) |
| `types[].callers` | classes that perform the access (reflection only), see conditions below |
| `methods[]` | `name` plus JVM `descriptor`, so overloads are distinct; `<init>` is a constructor |
| `methods[].access` | `invoke` (default) or `query` (looked up, never invoked) |
| `fields[]` | `name`; JNI contracts also need the `descriptor` |
| `unresolved` | lookups the author could not resolve; any entry makes the contract inapplicable |

Other string-valued keys (`description`, a version) and `source` are informational.

A JNI contract may list a member on the class the lookup names even when a superclass or
interface declares it; the Feature resolves it through the hierarchy and registers the declaring
member. A reflection contract must list a member on its **declaring** class, because that is the
only place Native Image accepts it in metadata; a member listed on a subclass fails verification
with `… is declared by <class>; list it on that class`.

## What is generated

- **JNI contracts** become directives for the Feature
  (`META-INF/kmp-graal-native/feature-directives.txt`). The Feature registers exactly the listed
  classes, methods and fields for JNI and skips its blanket JNI registration for the replaced
  packages. Reflection is unaffected.
- **Reflection contracts** become `reachability-metadata.json` (with a `reachability-provenance.json`
  that marks it `generated`) plus verification-only directives. A method with `access: invoke`
  is listed in `methods`; a queried member needs only its type entry, which already allows
  lookups in the schema of GraalVM for JDK 25.

### Conditions

When a type lists `callers`, each generated entry is conditional on one caller:
`"condition": {"typeReached": "<caller>"}`. The caller is the class that executes the reflective
call, so it has been reached before the access can happen, and an image in which no caller is
reachable carries none of the metadata. This is the only case in which the plan adds a condition:
classpath presence is never used as a condition, and no class is initialized to satisfy one.
A type without `callers` is registered unconditionally.

`typeReached` is understood by Native Image since GraalVM for JDK 23. For an older or unknown
target JDK the same rules are generated without conditions, and the plan says so under `unknown`.

## Bundled profiles

A profile is a contract shipped with the plugin for one exact version of a library. The plan
considers the profiles listed in `profiles/index.txt` unless `bundledProfiles` is `false`.

| Profile | Replaces | Applies to |
|---|---|---|
| `skiko-jni` | blanket JNI registration of `org.jetbrains.skiko` and `org.jetbrains.skia` | Skiko 0.150.2: `skiko-awt-0.150.2.jar` and the runtime jar of the target platform, by SHA-256 |

With any other Skiko version the hashes differ, the profile is `not-applicable`, and the Feature
registers every declared member of both packages for JNI as before. There is no heuristic
matching of "similar" versions.

The Skiko profile lists what the native library looks up through JNI (`FindClass`,
`GetMethodID`, `GetFieldID`, `NewObjectArray`, `ThrowNew` and their static variants) in the
sources of the pinned tag, cross-checked against the published jar and the strings of every
published native library. Evidence, method and limits are in
[skiko-jni/README.md](metadata/skiko-jni/README.md). Three things to know:

- Native method **declarations** are not in the profile and need no registration: Skiko binds
  them by exported symbol name, not with `RegisterNatives`. A declaration and a lookup target are
  different things; the profile only contains lookup targets.
- JNI and reflection are independent. The profile replaces JNI registration only; the Feature's
  query-only reflection registration of the same classes is unchanged.
- The profile was proven at run time by the strict offscreen render on macOS arm64. Members that
  only a window uses (`MetalRedrawer.onOcclusionStateChanged`, `CAccessible`), and the Linux and
  Windows entries, are source-derived and have not been executed in a native image on this
  project's hosts. That is why the profile is applied only in `optimized` mode.

## Fixture

`examples/reachability` is one application built three ways by `scripts/reachability-smoke.sh`:

| Case | In the fixture |
|---|---|
| unused class and unused overloads | `fixture.plugins.Unused`, `Greeter.run(int)`, `Greeter.run(String, int)` |
| query vs invoke | `Described` is only listed with `getDeclaredMethods()` |
| inheritance | `Child.getMethod("inherited")`, declared in `Parent` and listed there |
| dynamic class loading from known options | `Class.forName` of a computed name in `fixture.plugins` |
| optional feature enabled / disabled | `fixture.MainWithOptional` links `fixture.optional.Gate`, `fixture.Main` does not |
| user metadata and duplicates | the application's own `reachability-metadata.json` (`fixture.user.UserConfigured`, and `Greeter.run` again) |
| stale contract | `reachability/stale-contract.json` names a method that does not exist |

```bash
scripts/reachability-smoke.sh            # JVM output and the three plans, no GraalVM needed
GRAALVM_HOME=/path/to/graalvm scripts/reachability-smoke.sh native
```

The native mode builds every image with `--exact-reachability-metadata`, runs it with
`-XX:MissingRegistrationReportingMode=Exit`, requires the same output as on the JVM, and compares
registrations and code area between the compatible and the optimized image.

## Limits

- A contract is as good as its evidence. The plan verifies that listed members exist, not that
  the list is complete; completeness is the author's claim and is recorded under `evidence`.
- No contract for reflection on Compose or Skiko classes is shipped: there is no proof yet of
  which of them are reflectively accessed, so their blanket query registration stays.
- JNI lookups made by libraries other than Skiko (the JDK's own AWT and Java2D natives) are not
  affected: they are registered by GraalVM and by the application's metadata, which the plan
  never touches.
- Dynamic reflection with unbounded targets (class names from user input, serialization of
  arbitrary types) cannot be described by a contract; keep the blanket registration for it.
