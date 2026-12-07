# Skiko JNI profile (GNI09)

`gradle-plugin/src/main/resources/dev/pyrlyn/kmpgraal/gradle/profiles/skiko-jni-0.150.2.json`
lists every Java class, method and field that the native code of Skiko 0.150.2
looks up through JNI. It is generated from the Skiko sources by
`scripts/skiko-jni-inventory.py`, not from a trace, and is meant to replace the
blanket JNI registration of `org.jetbrains.skiko.*` and `org.jetbrains.skia.*`
(`RegistrationPolicy.java:71-72`, `ComposeNativeImageFeature.java:60-64`).

How to read the citations in this file:

- `skiko/...:N` is a path and line in the Skiko checkout at commit
  `caed3841b8725429bb9b9805ff162a40eb7bce47`.
- `svm.src.zip` is `lib/svm/builder/svm.src.zip` of GraalVM Community
  25.4.4.1.1+1.1, sha256
  `c75c0956cc18fc55df599ee629539fc49be034d8a932b44e8f1fb265ad5e7274`.
- Artifacts are cited by name and sha256; they were downloaded from Maven
  Central and checked on 2026-12-07.

## Result

| | Blanket rule | Profile, all platforms | macOS | Linux | Windows |
|---|---:|---:|---:|---:|---:|
| JNI types | 831 | 60 | 54 | 52 | 58 |
| JNI methods | 6,496 | 65 | 55 | 53 | 63 |
| JNI fields | 2,026 | 33 | 33 | 33 | 33 |

The blanket column is the measurement quoted in issue #27 for the 705 classes
of the two packages; it was not re-measured here. The 705 classes were
re-counted from `skiko-awt-0.150.2.jar`. The profile columns come from
`--report` and from filtering `platforms`.

Of the 60 types, 49 are in the two replaced packages (45 classes and 4 array
classes, with 54 methods and 33 fields); 11 are outside them (see
[Types outside the Skiko packages](#types-outside-the-skiko-packages)).
`unresolved` is empty.

## Applied in an image (macOS arm64)

The plan task applies the profile in `optimized` mode
([registration plan](../../REGISTRATION_PLAN.md)). The Compose chat sample was
built both ways from the same commit, strict metadata in both
(`--exact-reachability-metadata`, run with
`-XX:MissingRegistrationReportingMode=Exit`), three cold and three warm builds
per mode, five runs per build. Medians of the cold builds:

| | compatibility | optimized | Delta |
|---|---:|---:|---:|
| JNI types | 831 | 169 | -662 |
| JNI methods | 6,496 | 147 | -6,349 |
| JNI fields | 2,026 | 186 | -1,840 |
| Reachable methods | 76,106 | 69,987 | -6,119 |
| Compilation units | 48,705 | 41,360 | -7,345 |
| Code area, bytes | 25,557,936 | 23,279,904 | -2,278,032 |
| Image heap, bytes | 76,021,760 | 73,859,072 | -2,162,688 |
| Executable, bytes | 102,650,584 | 98,163,512 | -4,487,072 |
| `native-image` total time, s | 43.598 | 39.413 | -4.185 |
| Builder peak RSS, bytes | 3,667,427,328 | 3,510,009,856 | -157,417,472 |
| Run wall time, s | 1.328 | 1.338 | +0.010 |

Every metric, the warm builds and the spread are in
[`measurements/macos-arm64/compare.md`](measurements/macos-arm64/compare.md);
the raw samples are next to it. These are numbers of one host and one
application, not a promise for another.

- The JNI counts that remain are larger than the profile because the JDK's own
  natives and the trace metadata register JNI access too; the plan does not
  touch them.
- Reflection is unchanged by design. The number of reflection methods moves by
  a few between builds of the same mode (1,621 to 1,633 in the six
  compatibility builds), so its delta is noise.
- Both images render the same 15 screenshots in `NI_STRICT=1
  scripts/render-smoke.sh`; the optimized one with
  `ORG_GRADLE_PROJECT_reachabilityMode=optimized`. That is an offscreen check,
  not a window.
- The comparison lists side B as dirty: the only path not committed when the
  optimized series started was the directory with the compatibility samples
  written just before. Both series are builds of commit `432ec3f`.

```bash
python3 scripts/reachability-baseline.py measure --workload compose-offscreen \
    --out docs/metadata/skiko-jni/measurements/macos-arm64/compatibility
python3 scripts/reachability-baseline.py measure --workload compose-offscreen \
    --gradle-property reachabilityMode=optimized \
    --out docs/metadata/skiko-jni/measurements/macos-arm64/optimized
```

## Two categories that must not be mixed

**Java to native.** A Java `native` declaration is bound to a C function. The
jar declares 1,112 native methods in 117 classes. Skiko binds them by exported
symbol name only:

- `RegisterNatives` does not occur anywhere in the checkout (the scanner
  reports `"registerNatives": []`; a text search of the whole checkout finds
  no file containing the word).
- `JNI_OnLoad` only stores the `JavaVM` and returns the JNI version
  (`skiko/src/jvmMain/cpp/common/impl/Library.cc:11-19`).
- The published libraries export the functions: `nm -gU` shows 1,020 defined
  `_Java_` symbols in each macOS library, `nm -D --defined-only` shows 1,011
  in each Linux library, and the export table (`objdump -p`) of each Windows
  library has 1,068. 1,083 of the 1,112 declarations have a symbol in at
  least one library.
- Native Image resolves a `native` method by looking up the short symbol and
  then the long symbol in the loaded libraries
  (`svm.src.zip`, `com/oracle/svm/core/jni/access/JNINativeLinkage.java:187-221`).
  `RegisterNatives` is the only path that goes through the JNI dictionary
  instead (`com/oracle/svm/core/jni/functions/JNIFunctions.java:400-422`).

So no `native` declaration of Skiko needs a JNI registration, and none is in
the profile. `--check-jar` and `--check-lib` report this category for
information only.

29 declarations have neither a `Java_` function in the scanned sources nor a
symbol in any library (the list is printed by `--check-jar`; examples:
`org.jetbrains.skia.DrawableKt.Drawable_nInit`,
`org.jetbrains.skia.shaper.ShaperKt.RunHandler_nCreate`). For
`Drawable_nInit` the sources define the function under another class name,
`Java_org_jetbrains_skia_Drawable_1jvmKt_Drawable_1nInit`
(`skiko/src/jvmMain/cpp/common/Drawable.cc:55`). Whether the other 28 follow
the same pattern was not checked one by one; it does not affect the profile.

**Native to Java.** `FindClass`, `GetMethodID`, `GetStaticMethodID`,
`GetFieldID`, `GetStaticFieldID`, `ThrowNew` and `NewObjectArray` reach Java
by name at run time. These are what the profile contains. Skiko performs most
of them once, in an `onLoad` chain called from
`Java_org_jetbrains_skia_impl_Library__1nAfterLoad`
(`skiko/src/jvmMain/cpp/common/impl/Library.cc:21-31`), not from `JNI_OnLoad`.

## Source and how it maps to 0.150.2

| Fact | Evidence |
|---|---|
| Tag `v0.150.2` is commit `caed3841b8725429bb9b9805ff162a40eb7bce47` | `git ls-remote https://github.com/JetBrains/skiko refs/tags/v0.150.2` (lightweight tag); the GitHub release "Version 0.150.2", <https://github.com/JetBrains/skiko/releases/tag/v0.150.2>, published 2026-09-28, targets the same commit |
| The Kotlin sources of the published jar are the sources of that commit | All 310 files of `skiko-awt-0.150.2-sources.jar` (sha256 `7a10e5e7ec5363ed6ea3b089fd5d619d0088e9e6c05459a33da256a95f9b1d4b`, equal to the `.sha256` on Maven Central) are byte-identical to `skiko/src/<source set>/kotlin/...` in the checkout |
| The jar was built with the Skia this commit pins | `org.jetbrains.skiko.Version` in `skiko-awt-0.150.2.jar` holds `0.150.2` and `m150-a3f509bf52`; `skiko/gradle.properties:11` is `dependencies.skia=m150-a3f509bf52` |
| The native sources match the published libraries | `--check-lib` (below): every Java class name and JNI descriptor string in each library is in the profile, and the `Java_` symbols match the source functions |

The version number itself is not in the tree (`skiko/gradle.properties:8` is
`deploy.version=0.0.0`), and the C++ sources are not part of any published
artifact. The last row is therefore agreement between source and binary, not
a reproducible-build proof.

Artifacts hashed into the profile; each sha256 and sha1 equals the checksum
file Maven Central publishes next to the jar
(`https://repo1.maven.org/maven2/org/jetbrains/skiko/<artifact>/0.150.2/`):

| Artifact | sha256 |
|---|---|
| `skiko-awt-0.150.2.jar` | `6b36a9d9a931f5b4aedc3722ae9e769d13e945a8f18bd480340e625ea10e0171` |
| `skiko-awt-runtime-macos-arm64-0.150.2.jar` | `abea519fa519f7245412011cc3ab7a5852cb333b3dc3cac08a83f5bd806c7bec` |
| `skiko-awt-runtime-linux-x64-0.150.2.jar` | `c6c1f9fa37464fd0bcca6e486a6b35307b6e2436199de9d009f877121de1c5c2` |
| `skiko-awt-runtime-linux-arm64-0.150.2.jar` | `aa124057c6e50bdea9e0deb4e85649f0c3d78ecd66e3b1b5751bcbe251dfba59` |
| `skiko-awt-runtime-windows-x64-0.150.2.jar` | `eebad490c2828198e86e641cbd44958617867ce70f893b21852f07d0be099c0a` |
| `skiko-awt-runtime-windows-arm64-0.150.2.jar` | `17109a3d107b0877afc387050c7bca438b517c9dac746724b366dce616fad78d` |

## Method

### Which sources are scanned

The scanner mirrors the JVM native build. The C++ task compiles
`src/commonMain/cpp/common`, `src/jvmMain/cpp/common`,
`src/awtMain/cpp/common`, `src/awtMain/cpp/<os>` and `src/jvmTest/cpp`
(`skiko/buildSrc/src/main/kotlin/tasks/configuration/JvmTasksConfiguration.kt:57-63`,
headers at `:69-72`); the Objective-C++ task compiles
`src/awtMain/objectiveC/<os>` (`:214-216`). 151 files were read: 116 common,
9 Linux, 10 macOS, 16 Windows. `platforms` is `["all"]` when a lookup has a
site in a common tree, otherwise the set of OS trees that contain it.

Kotlin/Native, JS/Wasm, iOS, tvOS and Android trees are excluded because they
are not compiled into the JVM library (the list and the reason for each is
`EXCLUDED_TREES` in the script). A native source file outside both lists
stops the run, so a new tree in a future Skiko cannot be skipped silently.

The checkout is read as data. Nothing in it is executed, and its `HEAD` is
read from the `.git` files rather than by running git.

### How a lookup is resolved

The script lexes C, C++ and Objective-C++, drops `#if 0` blocks, keeps every
other preprocessor branch, expands macros, and follows values through local
variables, namespace-level variables and helper functions. A lookup enters
`types` only when its class, name and descriptor are compile-time literals:

- `jclass` variables: `cls = env->NewGlobalRef(env->FindClass("..."))` and the
  later `GetMethodID(cls, ...)` in another function of the same namespace.
- Helper functions that take the class, name or descriptor as a parameter are
  summarised and resolved at each call site; both sites become evidence.
- A class taken with `GetObjectClass` from the receiver of a `Java_` function
  is accepted only when the jar proves the class: the native method must be
  an instance method of a final class. This is the one use of the jar during
  generation. It yields `MetalRedrawer.onOcclusionStateChanged(Z)V`
  (`skiko/src/awtMain/objectiveC/macos/MetalRedrawer.mm:112-113`, helper
  called from `Java_org_jetbrains_skiko_redrawer_MetalRedrawer_createMetalDevice`
  at `:121`).

Anything else goes to `unresolved` with its site, the reason and a
conservative instruction: a non-literal class, name or descriptor, a helper
without a call site, `RegisterNatives`, `DefineClass`, the `*Reflected*`
functions, a macro with conflicting definitions, and any string literal that
looks like a Java class name or a method descriptor but is not consumed by a
recognised lookup. A call on a `JNIEnv` of a function the script does not know
stops the run.

Lookups inside `#if 0` are reported and left out:
`skiko/src/jvmMain/cpp/common/jawt.cc:20`, `:21`, `:27`. Lookups under other
conditionals are kept (18 sites, listed by `--report`).

### Entries implied by JNI semantics

- `ThrowNew(cls, msg)` makes the VM look up `<init>(Ljava/lang/String;)V`
  (`svm.src.zip`, `JNIFunctions.java:924-926`), so
  `java.lang.RuntimeException.<init>(Ljava/lang/String;)V` is in the profile
  although no library spells that descriptor on macOS and Linux.
- `NewObjectArray(n, cls, init)` creates the array through
  `Array.newInstance` (`JNIFunctions.java:778-790`), so the array class is
  listed: `java.lang.String[]`, `org.jetbrains.skia.Point[]`,
  `org.jetbrains.skia.paragraph.LineMetrics[]`,
  `org.jetbrains.skia.paragraph.TextBox[]` and
  `org.jetbrains.skiko.windows.JumpListBuilder$JumpListInteropItem[]`.
- A member looked up through a subclass is registered on the class that
  declares it, because the dictionary lookup walks to the declaring class
  (`com/oracle/svm/core/jni/access/JNIReflectionDictionary.java:316-329` for
  methods, `:450-460` for fields). Four fields move: `left`, `top`, `right`, `bottom` are looked up
  through `org.jetbrains.skia.RRect` and declared in `org.jetbrains.skia.Rect`.

## Types outside the Skiko packages

Looked up by Skiko's own native code, so part of the profile:
`java.io.OutputStream` (`write([BII)V`, `flush()V`), `java.lang.Boolean`
(`booleanValue()Z`), `java.lang.Float` (`<init>(F)V`),
`java.lang.RuntimeException`, `java.lang.String`, `java.lang.String[]`,
`java.lang.System` (`getProperty`), `java.lang.Throwable`
(`printStackTrace()V`), `java.util.Iterator` (`hasNext`, `next`),
`kotlin.jvm.functions.Function0` (`invoke()Ljava/lang/Object;`) and, on macOS,
`sun.lwawt.macosx.CAccessible` (`getCAccessible`). Evidence is in
`skiko/src/jvmMain/cpp/common/interop.cc` and
`skiko/src/awtMain/objectiveC/macos/Accessibility.mm:9-16`.

## Per-platform differences

| Platform | Entries only this platform has |
|---|---|
| macOS | `org.jetbrains.skiko.redrawer.MetalRedrawer.onOcclusionStateChanged(Z)V`; `sun.lwawt.macosx.CAccessible.getCAccessible(Ljavax/accessibility/Accessible;)Lsun/lwawt/macosx/CAccessible;` (static) |
| Linux | none |
| Windows | `org.jetbrains.skiko.RenderExceptionsHandler.throwException(Ljava/lang/String;)V` (static); `org.jetbrains.skiko.graphicapi.InternalDirectXApi.isAdapterSupported(Ljava/lang/String;)Z`; `org.jetbrains.skiko.redrawer.Direct3DRedrawer.isAdapterSupported(Ljava/lang/String;)Z`; `org.jetbrains.skiko.windows.JumpListBuilder$JumpListInteropItem` (constructor and five getters) and its array class; `org.jetbrains.skiko.windows.JumpListException.<init>(Ljava/lang/String;I)V` |

## Cross-checks

### Against the jar (`--check-jar`)

Every non-array type exists, and every method and field is declared in that
exact class with that exact descriptor and static flag, according to
`javap -s -p`: 60 types, 65 methods, 33 fields, no mismatch. Run twice, with
the `javap` of Temurin 21.0.13.1 and with the `javap` of the pinned GraalVM
(JDK 25.0.4.1.1), both on macOS, with `kotlin-stdlib-2.4.21.jar` (sha256
`bd8250210584cb659847dce9cda660f8e9906e5def7fbebcea93dc6dcb6a88a3`) on the
class path. Inherited members are not accepted. A jar whose name or sha256 is
not in `artifacts` fails the check.

### Against the native libraries (`--check-lib`)

A byte scan of each library, in both directions. It also covers code that is
linked in but not scanned as source (Skia, ICU, HarfBuzz).

| Library (inside the runtime jar) | sha256 | Class-shaped strings | Profile types | Not Java | `Java_` symbols | Declarations with a symbol |
|---|---|---:|---:|---:|---:|---:|
| `libskiko-macos-arm64.dylib` | `680e40272519123174e97630c92549e2672a3f4deca1744f30f4a472af64b744` | 83 | 48 | 34 | 1,023 | 1,009 |
| `libskiko-macos-x64.dylib` | `c4392e16dddd1181e46ecf58cc55ec0564fe9deaeb03efa58ae778712a28d962` | 86 | 48 | 37 | 1,023 | 1,009 |
| `libskiko-linux-x64.so` | `c733456df0b83210d9e79b90a581c4e005c28d2ef2c4cd17d146d74f7a60f378` | 137 | 48 | 88 | 1,011 | 1,000 |
| `libskiko-linux-arm64.so` | `c7e4d2bbd25e1f0425927d86fd32b9105ccba1aab2bf8bebbea1edd47c97cb8b` | 132 | 48 | 83 | 1,011 | 1,000 |
| `skiko-windows-x64.dll` | `e90e2e5ae3d48c7694b6cf5948953f6d007fe40478b1040353040acef118dd41` | 113 | 53 | 59 | 1,068 | 1,048 |
| `skiko-windows-arm64.dll` | `68f26d57dd8332eec8d74ecbd7b59b56d504bc99daec799d99e696919bde42f8` | 72 | 53 | 18 | 1,068 | 1,048 |

Both macOS libraries are in `skiko-awt-runtime-macos-arm64-0.150.2.jar`. Each
library sha256 equals the `.sha256` file shipped beside it in its jar.

Library to profile, no failure in any library:

- Every NUL-terminated string under a Java package root (`java/`, `javax/`,
  `jdk/`, `sun/`, `com/sun/`, `com/apple/`, `kotlin/`, `kotlinx/`,
  `org/jetbrains/`, `android/`, `androidx/`, `dalvik/`) is a profile type of
  that platform. A profile type of another platform found in a library is a
  failure too.
- Every JNI method descriptor string is the descriptor of a profile method of
  that platform, and every object descriptor string is a profile field
  descriptor or names a profile type.
- The remaining class-shaped strings ("Not Java" above; the one string per
  library missing from the sum is the field descriptor
  `[Lorg/jetbrains/skia/FontFeature;`) are outside the Java package roots and
  `javap` finds no class of that name in the jar, the Kotlin stdlib or the
  JDK. They are time-zone IDs (`Europe/Moscow`), MIME types (`image/tiff`),
  date patterns, Skia trace categories and accidental byte runs; the full list
  is printed.
- One note: `(B)I` at offset 3054821 of `libskiko-macos-arm64.dylib` follows
  byte `0x08`. A string starts after a NUL or continues printable text, so
  this is machine code, not a descriptor. All 260 other descriptor-shaped
  strings in the six libraries follow a NUL.

Profile to library. A name a library never spells cannot be looked up by it;
such entries are reported and kept:

- `org.jetbrains.skia.FontMgr` is absent from both macOS libraries and present
  in the Linux and Windows ones. Its `FindClass` is in
  `skija::FontMgr::onLoad` (`skiko/src/jvmMain/cpp/common/interop.cc:383-386`),
  which is not in the `skija::onLoad` call list (`:884-905`) and has no other
  caller. The entry stays in the profile for all platforms: it is a real
  lookup site in the sources, and removing it would rest on a call-graph
  argument this script does not make.
- `org.jetbrains.skiko.redrawer.MetalRedrawer` is never spelled as a string;
  it is present through its `Java_org_jetbrains_skiko_redrawer_MetalRedrawer_`
  symbols, as expected for a class taken from a receiver.
- `java.lang.RuntimeException.<init>(Ljava/lang/String;)V`: see `ThrowNew`
  above.

The symbol counts in the table are strings found by the byte scan. On macOS
three of the 1,023 are local Objective-C block symbols
(`..._block_invoke`), which is why `nm -gU` reports 1,020 exported ones.

### Against the historical trace (`--check-trace`)

`docs/metadata/original-macos-arm64-trace.json` (sha256
`dbe85c0efb67bf703274d707bdc6940c55bc015063c8203a5ae6774f2782eb9e`) has 109
JNI-tagged records.

- 39 are Skiko/Skia types, with 44 methods and 33 fields. All 39 types and
  all 77 members are in the profile. Nothing traced in the replaced packages
  is missing.
- 10 are types outside the Skiko packages that the profile also lists (the
  non-array types of the previous section). Two of their traced members are
  not in the profile: `java.lang.Boolean.getBoolean(String)` and
  `java.lang.System.load(String)`. No Skiko source looks them up, and
  `getBoolean` is not a string in either macOS library. Which library does
  look them up was **not verified**. They are outside the two replaced
  packages, so the blanket rule never covered them either.
- 60 are JDK types the profile does not contain (AWT, Java2D and similar,
  194 types and members in total). They are lookups by JDK native code and
  are not affected by replacing the Skiko blanket rule.

Profile entries the trace never saw (22):

- `java.lang.RuntimeException.<init>(Ljava/lang/String;)V` (only reached when
  native code throws) and the five array classes;
- `org.jetbrains.skia.FontMgr` (see above);
- all Windows-only entries (the trace is from macOS).

## Unresolved

The list is empty for 0.150.2: every lookup in the scanned trees resolved to
literals. No conservative fallback is needed for this version.

When an entry does appear, `conservative` is
`keep all declared members of <type>` if the class is known and only the
member is not, and `keep all declared members of <package>` for each replaced
package if the class itself is unknown. A consumer must then keep the blanket
registration for that type or package.

## Known limits

- The profile is exact for Skiko 0.150.2 only. Any other Skiko version needs
  a regenerated profile; a version without a profile must fall back to the
  blanket rule. `--check-jar` refuses a jar that is not an artifact of the
  profile.
- The analysis is lexical, not a compiler front end. Its safety rests on
  three properties, not on understanding every C++ construct: a lookup with a
  non-literal argument is never dropped, a JNI-shaped literal that no lookup
  consumed is reported, and the library scan independently finds every class
  name and descriptor that reached the binary.
- The library scan sees strings, not calls. A name assembled at run time
  would be invisible to it; the source scan reports such a lookup as
  unresolved, and there is none.
- The library scan proves completeness for class names and method
  descriptors only. A member name (`x`) and a primitive field descriptor
  (`F`) are not distinctive strings, so a missing field or a missing method
  whose descriptor another profile method shares would not be noticed by it.
  Those rest on the source scan, and on the trace for what the trace
  exercised.
- Only Skiko's own lookups are covered. Lookups that JDK libraries (`libawt`,
  `libjawt`) perform on JDK classes while Skiko uses them are JDK metadata. A
  lookup on a Skiko subclass of a JDK class still finds a method registered
  on the JDK class, because an unregistered class yields no method and its
  superclass is searched next (`JNIReflectionDictionary.java:316-329` and
  `:352-371`).
- Skia, ICU and HarfBuzz sources were not scanned; they are covered by the
  library scan only.
- At run time the profile was exercised by the strict offscreen render on
  macOS arm64 only (see [Applied in an image](#applied-in-an-image-macos-arm64)).
  `MetalRedrawer.onOcclusionStateChanged` and `CAccessible`, which only a
  window uses, and every Linux and Windows entry are source-derived and were
  not executed in a native image.
- JDK-side entries were checked on macOS only. All of them except
  `sun.lwawt.macosx.CAccessible` are `java.base` classes present on every
  platform; a profile with a Linux- or Windows-only JDK class would report it
  as `NOT VERIFIED` on another host instead of passing it.
- Reflection is out of scope. The profile says nothing about which Skiko
  classes need reflection metadata.

## Reproduction

`$SKIKO` is a checkout of <https://github.com/JetBrains/skiko> at
`v0.150.2`; `$JARS` holds the jars named above. Python 3 standard library
only; `javap`, `nm` and `objdump` are needed only for the checks.

```bash
PROFILE=gradle-plugin/src/main/resources/dev/pyrlyn/kmpgraal/gradle/profiles/skiko-jni-0.150.2.json

# Generate (add --report for the scan summary)
python3 -I -B scripts/skiko-jni-inventory.py \
  --source "$SKIKO" --skiko 0.150.2 --ref v0.150.2 \
  --commit caed3841b8725429bb9b9805ff162a40eb7bce47 \
  --artifact "$JARS/skiko-awt-0.150.2.jar" \
  --artifact "$JARS/skiko-awt-runtime-macos-arm64-0.150.2.jar" \
  --artifact "$JARS/skiko-awt-runtime-linux-x64-0.150.2.jar" \
  --artifact "$JARS/skiko-awt-runtime-linux-arm64-0.150.2.jar" \
  --artifact "$JARS/skiko-awt-runtime-windows-x64-0.150.2.jar" \
  --artifact "$JARS/skiko-awt-runtime-windows-arm64-0.150.2.jar" \
  --classpath "$JARS/kotlin-stdlib-2.4.21.jar" \
  --output "$PROFILE"

# Check the committed profile without a checkout
python3 -I -B scripts/skiko-jni-inventory.py --profile "$PROFILE" \
  --check-jar "$JARS/skiko-awt-0.150.2.jar" \
  --classpath "$JARS/kotlin-stdlib-2.4.21.jar" \
  --check-lib "$JARS/skiko-awt-runtime-macos-arm64-0.150.2.jar" \
  --check-lib "$JARS/skiko-awt-runtime-linux-x64-0.150.2.jar" \
  --check-lib "$JARS/skiko-awt-runtime-linux-arm64-0.150.2.jar" \
  --check-lib "$JARS/skiko-awt-runtime-windows-x64-0.150.2.jar" \
  --check-lib "$JARS/skiko-awt-runtime-windows-arm64-0.150.2.jar" \
  --check-trace docs/metadata/original-macos-arm64-trace.json

# Scanner tests (no JDK, checkout or network)
python3 -B scripts/test-skiko-jni-inventory.py
```

Passing `--source` together with `--profile` also fails when the committed
file differs from what the checkout generates. Exit status: 0 on success, 1
when a check fails, 2 when the input cannot be analysed.

Exported-symbol counts quoted above:

```bash
nm -gU libskiko-macos-arm64.dylib | grep -c ' T _Java_'
nm -D --defined-only libskiko-linux-x64.so | grep -c ' T Java_'
objdump -p skiko-windows-x64.dll | grep -c 'Java_'
```
