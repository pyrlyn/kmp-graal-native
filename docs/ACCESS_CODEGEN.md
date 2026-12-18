---
title: "Generated static access adapters"
tags:
  - kmp-graal-native
  - reference
---

# Generated static access adapters (GNI10)

Experimental. Two artifacts, neither published yet:

| Artifact | Role |
|---|---|
| `io.github.pyrlyn:access-api` | Kotlin on the Java 21 target, depends only on the Kotlin stdlib. Four source-retained annotations and the contracts generated code implements. This is all an application ships. |
| `io.github.pyrlyn:access-codegen` | Optional KSP processor, build time only. Depends on the Kotlin stdlib and `symbol-processing-api`. |

An application that knows its type model can replace
`Class.forName(name).getDeclaredConstructor().newInstance()` and `getMethod(...).invoke(...)` by a
generated registry of typed calls. Code that no longer reflects needs no reflection registration
on Native Image.

This is not a converter for arbitrary dynamic reflection. It generates adapters for declarations
you opt in, one by one, and refuses everything it cannot generate exactly.

## What it is, in one example

```kotlin
@StaticAccess                       // key defaults to the binary name "com.example.User"
data class User(val name: String, val age: Int = 0, var nick: String? = null)
```

```kotlin
val type = AppAccess.require("com.example.User")           // was Class.forName
val user = type.constructor(String::class.java, Int::class.java, String::class.java)
    .newInstance("Ada", ParameterAccess.DEFAULT, null)      // age keeps its declared default
type.property("nick").set(user, "ada")
```

`AppAccess` is the generated registry: a Kotlin `object`, named by a processor option and
referenced directly (`AppAccess.INSTANCE` from Java). There is no `ServiceLoader` and no class
lookup behind it.

## Two separate generators

1. **Static generation**: `@StaticAccess` and `@AccessFactory` produce Kotlin sources. No metadata
   is written for them, because none is needed.
2. **Metadata generation**: `@KeepReflection` marks reflection that has to stay and produces exact
   `reachability-metadata.json` entries. It removes no reflection and generates no adapter.

Each runs only when its annotations are present and has its own options. A module can use either
one alone.

## Public surface

Package `dev.pyrlyn.kmpgraal.access`, recorded in [`API_PUBLIC.txt`](API_PUBLIC.txt).

| Annotation | On | Effect |
|---|---|---|
| `@StaticAccess(key = "")` | class, interface, enum, object | Generates a `TypeAccess`. Selects the public constructors and the public properties and functions **declared in that class**. |
| `@AccessExclude` | constructor, property or function of a `@StaticAccess` class | Leaves that one member out. |
| `@AccessFactory(key = "")` | top-level, object or companion-object function | Generates a `FactoryAccess`. |
| `@KeepReflection(rationale)` | class, constructor, function, `@get:`/`@set:`/`@field:` of a property | Generates one exact metadata entry. |

All four have source retention: the class files of annotated declarations do not change.
`@AccessExclude` and `@KeepReflection` declare no `@Target`: the processor reports every misplaced
use with its own diagnostic, which names the reason, instead of a compiler error.

| Contract | Purpose |
|---|---|
| `AccessRegistry` | `find(key)` / `require(key)`, `types()`, `factory(key, parameterTypes...)`, `factories()`, `schemaVersion()` |
| `TypeAccess<T>` | `key()`, `type()`, `objectInstance()`, `constructor(parameterTypes...)`, `property(name)`, `function(name, parameterTypes...)` and the corresponding lists |
| `ConstructorAccess<T>` | `parameters()`, `newInstance(arguments...)` |
| `FunctionAccess` | `name()`, `parameters()`, `invoke(receiver, arguments...)` |
| `PropertyAccess` | `name()`, `type()`, `isNullable`, `isWritable`, `get(receiver)`, `set(receiver, value)` |
| `FactoryAccess` | `key()`, `parameters()`, `create(arguments...)` |
| `ParameterAccess` | `name()`, `type()`, `isNullable`, `isOptional`, the `DEFAULT` placeholder |

`isNullable`, `isWritable` and `isOptional` are Kotlin properties; Java code calls them as
`isNullable()`, `isWritable()` and `isOptional()`.

Lookups mirror `java.lang.Class`: a name plus the **exact erased parameter classes**, with no
widening, boxing or subtype matching. `int` and `Integer`, `String` and `CharSequence` are
different overloads and stay different.

## Setup

KSP is applied to the one JVM target that needs it. Common code and every other target are not
touched, and no KSP is involved for modules that only call a registry.

```kotlin
// shared/build.gradle.kts (Kotlin Multiplatform)
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.ksp)                        // com.google.devtools.ksp 2.3.15
}
kotlin {
    jvm("desktopEngine")
    sourceSets.named("desktopEngineMain") {
        dependencies { implementation(libs.kmp.graal.native.access.api) }
    }
}
dependencies {
    add("kspDesktopEngine", libs.kmp.graal.native.access.codegen)   // this target only
}
ksp {
    arg("accessCodegen.registry", "com.example.access.AppAccess")
}
```

| Option | Needed when | Value |
|---|---|---|
| `accessCodegen.registry` | any `@StaticAccess` or `@AccessFactory` exists | Qualified name of the registry object, in a named package |
| `accessCodegen.metadataGroup` | any `@KeepReflection` exists | First path segment under `META-INF/native-image/` |
| `accessCodegen.metadataModule` | any `@KeepReflection` exists | Second path segment |

The annotations live in a JVM artifact, so annotated declarations belong to the JVM source set.
The processor reads only Kotlin sources of the compilation it runs in.

KSP 2.3.15 was chosen for the pinned Kotlin 2.4.21: KSP2 version numbers are decoupled from the
Kotlin version, 2.3.15 requires Kotlin Gradle Plugin 2.2.10 or newer and Gradle 8.13 or newer, and
its own build sets `kotlinBaseVersion=2.4.21`. Sources:
<https://github.com/google/ksp/blob/2.3.15/README.md> and
<https://github.com/google/ksp/blob/2.3.15/gradle.properties>, checked 2026-12-07. In this
repository the pair is exercised by `scripts/consumer-smoke.sh` (`kspDesktopEngine` in a Kotlin
Multiplatform module) and by the generator tests.

## What is generated

For the registry `com.example.access.AppAccess`:

- `AppAccess.kt`: the public registry object, with the key table and the factory adapters.
- `AppAccess_<binary name with . and $ as _>.kt`: one internal adapter object per type.

Generated code names your declarations by qualified name and calls them with **named arguments**
and typed casts, for example `com.example.User(name = accessArguments[0] as kotlin.String)`.
Kotlin itself therefore applies visibility, nullability and default values; the generator copies
none of them. The sources contain no `Class.forName`, `java.lang.reflect`, `kotlin.reflect` or method
handles, and the tests check the compiled class files for the same.

### Semantics that differ from reflection

| Topic | Generated adapter | `java.lang.reflect` |
|---|---|---|
| Exception of the called code | propagates unwrapped | wrapped in `InvocationTargetException` |
| Wrong argument or receiver type | `ClassCastException` | `IllegalArgumentException` |
| `null` for a non-null parameter | `NullPointerException` from the adapter | reaches the callee's own check |
| `Unit` function result | `kotlin.Unit`, like `KCallable.call` | `null` |
| Default values | pass `ParameterAccess.DEFAULT` | not available |
| Names | Kotlin source names (`@JvmName` is ignored) | JVM names |
| Inherited members | not listed; call them through the adapter of the declaring type | `getMethod` finds them |

`PropertyAccess.type()` and `ParameterAccess.type()` are the erased JVM class: the primitive class
for a non-null Kotlin primitive, the wrapper class for a nullable one. A property is described by
what its getter returns: `override val value: Int` of an `interface Holder<T> { val value: T }`
has the type `java.lang.Integer`, as `getValue()` has on the JVM.

### Default values

Kotlin has no source form for "use the default if a flag is set", so the adapter contains one
typed call per subset of requested defaults and selects it from `ParameterAccess.DEFAULT`
placeholders. A callable with `n` defaulted parameters gets `2^n` calls, which is why `n` is
limited to 6.

Kotlin looks up the first segment of a qualified name in an expression as a declaration before it
takes it for a package, and has no syntax for "the root package". The generated files therefore
import nothing, and every parameter and property they declare has the prefix `access`
(`accessArguments`, `accessReceiver`, `accessTypes`, ...), so that packages such as `arguments` or
`types` stay reachable. Names are escaped with backticks where needed, including the registry
name and the adapter of a class such as `` `my-dto` ``.

## Supported shapes

- Classes, data classes, interfaces, enums, abstract and sealed classes, objects and companion
  objects, including nested ones. Constructors are generated for concrete classes only.
- Constructors, primary and secondary, with default and nullable parameters.
- Properties: read always; write for a `var` whose setter is public. A property with a private,
  protected or internal setter is read-only in the adapter.
- Member functions, including overloads, operators and overrides declared in the class.
- Factories: top-level functions, object functions and companion-object functions, with or
  without `@JvmStatic`.
- Parameter and property types: classes, nullable types, primitives, primitive arrays, arrays of
  non-generic classes, parameterized types such as `Map<String, List<Int>?>` (cast to the full
  type, looked up by the erasure), function types, non-generic type aliases.
- Kotlin keywords as names.

Not selected, by rule rather than by omission: non-public members, inherited members, and
members the compiler synthesizes (`copy`, `componentN`, `equals`, `hashCode`, `toString` of a data
class; `values`, `valueOf`, `entries` of an enum).

## Unsupported shapes and their diagnostics

Every refusal is a compile-time KSP **error** of the form
`access-codegen [reason] subject: explanation`, attached to the declaration. If there is at least
one, **nothing is generated** for the whole compilation, so a registry can never silently lack a
declaration. Whatever path the declaration used before, typically reflection plus metadata, is
left exactly as it was. Resolve a refusal by removing the annotation, or by putting
`@AccessExclude` on the one member.

| Reason | Refused shape |
|---|---|
| `not-public` | Class, enclosing class or factory function that is `private`, `internal` or `protected`. An adapter would widen its visibility. |
| `inner-class` | `inner class`: needs an instance of the outer class. |
| `local-declaration` | Local classes and functions. The processor asks KSP for annotated symbols in depth, so an annotation inside a function body is reported, not skipped. |
| `invisible-annotation` | An annotation inside the body of an enum entry or of an anonymous object. KSP shows no declaration there to a processor, in depth or not, so the use is found by counting: a file must not use an annotation more often than KSP reports it for that file. |
| `type-parameters` | Generic classes, generic functions (including `reified`), generic properties. Use a non-generic `@AccessFactory` for one instantiation. |
| `value-class` | A value class as annotated type, or as a parameter, property or return type (also `UInt`, `Result`, `Duration`). The JVM method takes and returns the underlying value, and the method of a class has a mangled name. |
| `vararg` | `vararg` parameters: a call spreads a copy of the array, and KSP does not report the JVM array type. |
| `suspend` | `suspend` functions. |
| `extension-receiver` | Extension functions and extension properties, member or top-level. |
| `context-parameters` | Functions and properties with context parameters. KSP 2.3.15 reports none for source declarations, so the `context(...)` modifier is read from the declaration header in the source text. |
| `composable` | `@Composable` functions and accessors: the Compose compiler rewrites their signature. |
| `unsupported-type` | Unresolved types, platform types (`String!`), suspend function types, types carrying an annotation (`@Composable () -> Unit`), generic type aliases. |
| `jvm-signature` | A type whose JVM class cannot be written as a class constant: `Nothing`, arrays of a parameterized type (`Array<List<String>>`), `Array<in T>`. For `@KeepReflection` also an enum constructor (the JVM one takes the entry name and ordinal) and a parameter KSP reports no JVM class for, such as `Unit`. |
| `too-many-defaults` | More than 6 parameters with default values. |
| `ambiguous-default` | Leaving out defaults could resolve to another callable of that name, e.g. `f(a: String)` next to `f(a: String, b: Int = 0)`: Kotlin prefers the candidate that needs no default, and no source call pins the other one. A class and a top-level function of one name compete the same way, in both directions: `class Box(a: Int, b: String = "")` next to `fun Box(a: Int)`. Checked by parameter names, so it errs towards refusing. |
| `shadowed-call` | The generated call finds a constructor before the annotated function, whatever the defaults: an `@AccessFactory` function of an object or companion next to a class of the same name nested in it, or a member function next to an inner class of the same name. |
| `ambiguous-overload` | Two functions with one Kotlin name and one erasure, told apart only by `@JvmName`. |
| `name-clash` | A root package named exactly like a declaration of the generated sources: the registry object, an adapter object, or one of the `access...` names. The package would be hidden in the generated code. |
| `duplicate-key` | Two types with one key, two factories with one key and erasure, or two types needing one adapter class name. |
| `expect-actual` | `expect`/`actual` declarations: default values live on the `expect` side. |
| `not-callable` | `@Deprecated` with level `ERROR` or `HIDDEN`, or an API that requires opt-in. |
| `default-package` | Declarations in the root package: generated code in a named package cannot reference them. |
| `factory-owner` | `@AccessFactory` on a member function of a class: it needs an instance. |
| `unsupported-target` | The annotation on a Java class, an annotation class, or a declaration it does not apply to. |
| `misplaced-exclude` | `@AccessExclude` anywhere but on a public constructor, property or function declared directly in a `@StaticAccess` class. |
| `missing-option` | A required processor option is absent or malformed. |
| `generated-source` | Any of the four annotations on a declaration in a source that another processor generates. See below. |

Sources generated by other processors reach this one in a later KSP round. The registry and the
metadata are single files that list every declaration, and they are written in the first round;
KSP does not let a processor write a file twice. An annotated declaration that only appears in a
later round is therefore not added: it is reported as `generated-source` and the build fails.
This is the one refusal that comes after output was written, so the files of the first round
exist next to the error; they lack the late declarations and the failed build must not be used.

Additionally for `@KeepReflection`:

| Reason | Refused shape |
|---|---|
| `keep-target` | A property without `@get:`, `@set:` or `@field:` (it is up to three JVM members); `@field:` without a backing field or on a companion-object property (the class holding the field depends on the enclosing declaration); a private accessor, including `private set`; an accessor of a `const val` or `@JvmField` property (there is none); an enum entry (it is a field, keep the enum class); the constructor of an annotation class (an interface has none); a parameter. |
| `keep-rationale` | Blank rationale. |
| `mangled-jvm-name` | Internal functions and accessors, including `internal set` (the JVM name contains the module name); signatures with value classes; every member of a value class; in a `@JvmMultifileClass` file, private functions and backing fields other than `const` (they live in a compiler-named part class). |
| `ambiguous-jvm-member` | `@JvmStatic` and `@JvmOverloads`: several JVM methods for one declaration. |
| `vararg`, `suspend`, `extension-receiver`, `context-parameters`, `composable`, `type-parameters` (reified only), `local-declaration` | KSP does not report an exact JVM signature for these. |

The complete list is exercised by `access-codegen/src/fixtures/unsupported`, whose
`diagnostics.txt` is the exact expected output.

## Kept reflection: exact metadata with provenance

```kotlin
@KeepReflection(rationale = "Loaded by name from a plugin descriptor")
class Legacy @KeepReflection(rationale = "Instantiated by the plugin loader") constructor(val name: String)
```

produces two resources, packaged with the module:

```
META-INF/native-image/<metadataGroup>/<metadataModule>/access-codegen/reachability-metadata.json
META-INF/native-image/<metadataGroup>/<metadataModule>/access-codegen/reachability-provenance.json
```

`reachability-metadata.json` has one `reflection` entry per type, listing only the named methods
(with exact JVM parameter types) and fields. `allDeclared*` and `allPublic*` switches are never
written. A member rule implies the entry for its type.

`reachability-provenance.json` records why each entry exists:

```json
{
  "schema": 1,
  "owner": "generated",
  "generator": "access-codegen 1",
  "rules": [
    {
      "type": "com.example.Legacy",
      "member": "<init>(java.lang.String)",
      "access": "invoke",
      "rationale": "Instantiated by the plugin loader",
      "source": "Legacy.kt"
    }
  ]
}
```

KSP derives a JVM descriptor from the Kotlin parameter list alone, so it is only right where the
JVM method takes exactly those parameters. The processor adds the one hidden parameter the source
states, the enclosing instance of an inner-class constructor
(`Table$Row.<init>(Table, int)`), and refuses every other shape whose JVM owner, name or
parameters differ (tables above). Native Image ignores an entry for a member that does not exist,
so a wrong descriptor would silently unregister the member; `fixtureRun` therefore resolves every
generated entry against the compiled fixture classes.

`member` is `name(parameterTypes)` for a method or constructor, the bare field name for a field,
and `null` for a type rule; `access` is `type`, `invoke` or `field`; `source` is a file name, never
a path. Entries are unconditional: no `typeReached` condition is generated.

## Versioning, determinism, incremental builds

- **Generator schema**: `1`. It is written into the header of every generated source, returned by
  `AccessRegistry.schemaVersion()`, and named in the provenance `generator` field. It changes with
  any change to generated sources, metadata layout or provenance.
- **Deterministic**: output is a function of the sources and options. Types, members, factories
  and rules are sorted; there are no timestamps and no absolute paths. The tests run the generator
  twice on the same sources at two different paths and compare bytes.
- **Incremental**: each adapter is an isolating KSP output of the file declaring its type. The
  registry and the two metadata files are aggregating outputs of every file with an annotated
  declaration. A test makes five edits in a row (a class added to a file, a file added, the class
  removed, the file removed, and an edit to an unannotated file holding a supertype and a type
  alias an adapter was derived from), runs KSP incrementally after each and compares with a clean
  run. Like KSP's Gradle plugin, the test empties the output directory before an incremental run;
  KSP itself restores the outputs of unchanged sources and never deletes a stale one.

## Migration, as done in `examples/consumer`

The independent KMP consumer keeps both paths side by side.

| | `:launcher`, without adapter | `:launcher-static`, with adapter |
|---|---|---|
| Entry point | `example.MainKt` (Kotlin, in `:shared`) | `example.launcher.StaticMain` (plain Java, in the launcher) |
| Type lookup | `Class.forName(key)` + `getMethod("suffix")` | `ConsumerAccess.INSTANCE.require(key)` + `function("suffix")` |
| Native Image registration | `AppFeature` registers the whole `example` package for reflection | none for application classes; the default Feature only |

Steps taken, in order:

1. Add `access-api` to the JVM source set and the processor to `kspDesktopEngine`
   (`shared/build.gradle.kts`).
2. Annotate the type: `@StaticAccess class ReflectiveMessage`.
3. Replace the reflective lookup by the registry lookup in a second entry point.
4. Drop the package fallback (`featureClass`) for that entry point.

`scripts/consumer-smoke.sh` runs both variants on the JVM. In `native` mode it first builds and
runs them the way a consumer gets them, with the default configuration or the profile selected by
`NI_PROFILE` and without any strict flag, and then builds both again as strict images
(`--exact-reachability-metadata` at build, `-XX:MissingRegistrationReportingMode=Exit` at run). It
requires identical output from both variants each time, checks that the KMP jar carries no
reflection metadata, and prints both Native Image build reports of the strict builds. It fails if
the adapter variant does not have fewer reflection-registered types; every other field is printed,
not asserted.

The generated registry of the consumer is placed outside the `example` package. Otherwise the
package fallback of the legacy launcher would register the adapters for reflection and inflate
the "without adapter" image.

### Measured effect

macOS arm64, GraalVM CE 25.4.4.1.1, `-O1`, strict images. Fields of the Native Image build report
(`-H:BuildOutputJSONFile`), eight builds of each variant, six in the tree and two of the staged
copy made by the release audit; a single value means all eight agreed. The last three builds were
made after the merge of `origin/main` at `dc36ccb`.
The `origin/main` column is the launcher before this change (one build, commit `97c7d95`), to show
that carrying the annotation and the registry on the classpath does not inflate the legacy image.

| Field | `origin/main` launcher | `:launcher` without adapter | `:launcher-static` with adapter |
|---|---:|---:|---:|
| `analysis_results.types.reflection` | 243 | 243 | 240 |
| `analysis_results.methods.reflection` | 492 | 492 to 496 | 487 to 493 |
| `analysis_results.fields.reflection` | 35 | 35 | 35 |
| `analysis_results.types.reachable` | 4096 | 4096 | 4107 |
| `analysis_results.methods.reachable` | 18453 | 18455 | 18469 |
| `analysis_results.fields.reachable` | 4655 | 4655 | 4668 |
| `image_details.code_area.bytes` | 5312800 | 5312992 to 5313040 | 5315200 to 5316544 |
| `image_details.total_bytes` | 13063896 | 13063896 | 13063904 |

The table was measured while `access-api` was a Java module. After its conversion to Kotlin, one
strict build of each variant (the staged copy of the release audit): without the adapter nothing
changed (243 reflection types, 4096 / 18455 / 4655 reachable types / methods / fields, code area
5313024, total 13063896); with the adapter 240 reflection types, 4109 / 18478 / 4668 reachable,
code area 5316112, total 13063904. The Kotlin contracts cost 2 reachable types and 9 reachable
methods more than the Java ones; the reflection counts and the image size are the same.

What the numbers say:

- **Fewer registrations.** Three types leave the reflection set. The analysis entry points
  (`-H:+PrintAnalysisCallTree`, one build of each variant) name the methods: `example.MainKt.main`,
  `example.MainKt.report`, `example.MessageKt.commonMessage`, `example.ReflectiveMessage.<init>` and
  `example.ReflectiveMessage.suffix` are reflection roots without the adapter and are not with it,
  together with two reflective invoke stubs and one reflective factory stub.
- **`methods.reflection` is not a usable metric here.** It differed between identical builds of
  one variant by more than the five methods the migration removes, and the ranges of the two
  variants overlap; the builds with the call-tree option reported 499 and 489. The smoke script
  prints it and asserts `types.reflection` only.
- **More reachable code, not less.** The registry, the adapter objects and the `access-api`
  contracts add 11 types, 14 methods and 13 fields (13, 23 and 13 with the Kotlin contracts); the
  code area grows by 2.2 to 3.5 KB and the image by 8 bytes. With one opted-in type the adapter costs more than the removed registration
  saves. No size reduction is claimed for larger type models either; it has to be measured.
- **`:launcher` against `origin/main`**: two more reachable methods and about 200 bytes of code,
  from splitting the shared `report` function out of `main`. Reflection counts are unchanged.

## Design decisions

- **Class-level selection with explicit exclusion.** One annotation per DTO selects its public
  declared API. A member that cannot be generated is an error until it is excluded by name, so
  nothing is skipped silently.
- **Registry location is an option, not an annotation.** `accessCodegen.registry` names one object
  per compilation. Its absence is a diagnostic, never a guessed default.
- **Keys default to the binary class name**, the string `Class.forName` already takes, so a
  key-driven call site migrates without touching its data.
- **Exact erased-class lookup** instead of name-only lookup keeps overloads distinct and makes the
  call site a mechanical translation of `getConstructor` / `getMethod`.
- **Refusals are errors and all-or-nothing.** A warning plus a partial registry would be a silent
  skip.
- **`access-api` stays callable from plain Java.** Its default methods are JVM default methods and the
  `ParameterAccess` statics are static members, so Java users need only the Kotlin stdlib at run time,
  and nothing from KSP.

## Limits

- Only Kotlin source declarations of the compilation that runs the processor. Library classes and
  Java classes cannot be opted in; call them directly.
- Types produced by another annotation processor in the same build are reported as unresolved,
  and annotated declarations it generates are refused (`generated-source`), not processed.
- The Gradle plugin `dev.pyrlyn.kmp-graal-native` knows nothing about KSP. It is applied to the
  launcher module, the processor to the KMP module; they do not interact.
- `invisible-annotation` rests on a count over the source text with comments and string literals
  skipped. It does not see a use under an import alias, and a second, unrelated use that KSP
  reported twice would hide one it did not report at all; no such double report occurred in the
  fixtures, where both counts agree for every file.
- Context parameters are detected from source text because KSP does not report them. If a
  `context(...)` modifier is written in a form the header scan does not recognize, no diagnostic
  is raised and the generated call fails to compile instead; it never becomes a different call.
- `@Composable` shapes are refused by the qualified name of the annotation. Next to the Compose
  compiler plugin this is checked for a JVM module only (`scripts/access-compose-smoke.sh`), not
  for a Kotlin Multiplatform one and not in a Native Image.
- The strict Native Image of the fixture (`scripts/access-native-smoke.sh`) is built on the host
  that runs the script: macOS arm64 locally, Linux x64 in the `Consumer` workflow. `Tag.label()`,
  a kept method of an annotation class, is called on an instance made in code, not on one read
  from an annotated element.
- A reflection entry for a type lets Native Image answer queries such as `getMethod` for all its
  members; only the listed members can be invoked or accessed.
- Fewer reflection registrations do not imply a smaller image; see [Measured effect](#measured-effect).

## Tests

```bash
./sample/gradlew -p access-api check       # apiTest: lookup and default-mask contract, no reflection linked
./sample/gradlew -p access-codegen check   # codegenTest + fixtureRun
```

- `codegenTest` runs the processor in-process through KSP's programmatic entry point
  (`symbol-processing-aa-embeddable`, a test-only dependency) over `src/fixtures/*`: golden
  sources and metadata byte for byte, diagnostics for every unsupported shape, determinism and
  incremental correctness. `-PupdateGolden=true` rewrites the expectations. Refused fixtures are
  invalid Kotlin on purpose; only the processor's own diagnostics are compared, not the compiler
  errors KSP relays for them.
- `fixtureRun` compiles the committed golden sources with the Kotlin compiler and exercises them:
  default subsets, nullability, overloads, nested classes, parameterized types, factories, a plain
  Java caller, parity of lookup classes with `java.lang.reflect`, and existence of every metadata
  entry.

```bash
scripts/access-native-smoke.sh     # needs GRAALVM_HOME; step "Run the access fixture as a strict Native Image ..." of the Consumer workflow
scripts/access-compose-smoke.sh    # JVM only; step "Check the access generator next to the Compose compiler plugin" of the Library workflow
```

- `access-native-smoke.sh` builds the `fixtureRun` program as a Native Image with
  `--exact-reachability-metadata`, from no metadata but the generated one, and runs it with
  `-XX:MissingRegistrationReportingMode=Exit`. The program calls every adapter shape of the static
  fixture and then reaches every entry of the metadata fixture (11 types; 28 constructors,
  methods and fields) through `Class.forName` with names from the command line; its output must
  equal the JVM run line for line. A second run calls a method of a kept type that has no entry
  of its own and must exit with status 172.
- `access-compose-smoke.sh` builds `examples/access-compose`, a JVM module with the Compose
  compiler plugin of the catalog and the processor. An ordinary `@StaticAccess` class with an
  excluded `@Composable` member is generated, compiled and called, and `javap` shows that the
  Compose compiler rewrote the composables of the same compilation. With `-PrefusedComposable`
  the build has to fail with one `composable` diagnostic per annotated composable function,
  accessor and kept function, and with `unsupported-type` for a composable function type.
