# Resource evidence (GNI11)

What the hosted Feature embeds into a Compose Desktop native image, what of it the
run-time code can ever ask for, and what is left unproven. This directory holds the
evidence only. The profile it justifies is
`gradle-plugin/src/main/resources/dev/pyrlyn/kmpgraal/gradle/profiles/skiko-resources-0.150.2.json`.

Two rules apply to every statement below:

- A resource that one run did not read is not thereby unused. Nothing is classified as
  removable because a trace or a smoke run did not touch it.
- A statement that could not be proven from a pinned source or a saved build artifact
  is marked **UNKNOWN**, with the proof that is missing.

## Sources

| Short form | What it is | Pinned at |
|---|---|---|
| `skiko:` | https://github.com/JetBrains/skiko | tag `v0.150.2`, commit `caed3841b8725429bb9b9805ff162a40eb7bce47` |
| `graal:` | https://github.com/oracle/graal | commit `95ce1499c8c96ab7d5a6697c5b4bf42160f3b68b`, the `substratevm` and `sdk` revision in the `release` file of GraalVM CE 25.4.4.1.1+1.1 |
| `cmp:` | https://github.com/JetBrains/compose-multiplatform | tag `v1.12.2`, commit `ab304f2538657d9f7077bdb40797f5db618b4c84` |
| `evidence/` | files in [`evidence/`](evidence) | produced on 2026-12-07 on macOS arm64 |

A citation such as `skiko:skiko/src/jvmMain/kotlin/org/jetbrains/skiko/LibraryLoader.kt:147-151`
is a path from the repository root and a line range at that commit. Skiko paths are
shortened below: `skiko:…/X.kt` stands for
`skiko:skiko/src/jvmMain/kotlin/org/jetbrains/skiko/X.kt`. GraalVM paths are shortened
the same way: `graal:…/hosted/X.java` stands for
`graal:substratevm/src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/X.java`.

| Evidence file | Content |
|---|---|
| `maven-central-sha256.txt` | Published SHA-256 of each Skiko 0.150.2 jar and whether the downloaded jar matches |
| `skiko-runtime-jars.inventory.json`, `.md` | `scripts/resource-inventory.py` over the nine Skiko 0.150.2 jars from Maven Central |
| `skiko-by-name-loads.grep.txt` | Every by-name resource or library load in the Skiko JVM sources |
| `chat-sample.native-image-build.txt` | Native Image output of `NI_STRICT=1 scripts/render-smoke.sh`, ending in `PASS: 15 deterministic screenshots` |
| `chat-sample.build-output.json` | The `-H:BuildOutputJSONFile` of that build, unchanged |
| `chat-sample.embedded-resources.json` | The `embedded-resources.json` of that build, host directories removed |
| `chat-sample.inventory.json`, `.md` | The inventory script over the 53 classpath jars of that build plus the two files above |
| `chat-sample-nonstrict.build-output.json` | Build output of `scripts/render-smoke.sh` without `NI_STRICT` |
| `chat-sample-excluderesources.build-output.json` | Build output of the strict build with `-H:ExcludeResources` (run E) |
| `loader-and-locale-runs.txt` | Run-time checks of the built executables: loader fallback paths, forced architecture, default locales |
| `native-image-options.txt` | The relevant lines of `native-image --expert-options-all` |

`chat-sample.embedded-resources.json` is not byte-identical to the builder's file. The
builder writes absolute jar paths; `resource-inventory.py --sanitized-embedded-out`
reduced each `origin` and `registration_origin` to the jar file name plus the path
inside the jar. Names, modules, flags and sizes are untouched. The original file has
SHA-256 `3ea85489cfd220ce41c7e0b27a3a70749f9da4235adac02c501dd36a8cc43d2b` and was not
committed because it names the build host's directories. The build log excerpt had
the same directories replaced by `<repo>`, `<tools>` and `<scratch>`.

## The starting point

The hosted Feature embeds every class-path jar entry that
`RegistrationPolicy.includeResource` selects
(`compose-feature/src/main/java/dev/pyrlyn/kmpgraal/RegistrationPolicy.java:16-17`, `:87-93`;
registration in `ComposeNativeImageFeature.java:35`; lines as of commit `97c7d95`):

- any entry matching `(.*/)?(?:lib)?skiko-[^/]+\.(dylib|so|dll)(\.sha256)?`,
- an entry named exactly `icudtl.dat`,
- everything under `composeResources/`.

The selection looks at names only. It does not know which operating system or
architecture the image is for. `scripts/resource-inventory.py` applies the same three
rules, and its test reads the Java source to make sure they have not drifted apart.

## What was verified by a real build, and what was not

Verified on macOS arm64 with GraalVM CE 25.4.4.1.1+1.1, the chat sample, Skiko 0.150.2:

- The strict image is 102,650,584 bytes; its image heap is 76,021,760 bytes, of which
  44,593,464 bytes are 17 embedded resources (`evidence/chat-sample.build-output.json`).
- Which 17 resources those are and who registered each (section c).
- The loader's lookup order, the role of the checksum file and the fallback paths
  (section a, `evidence/loader-and-locale-runs.txt`).
- The arm64 executable cannot load the embedded x64 library even when it is made to
  ask for it (run X).

Not verified:

- **No image was built without the excluded entries.** Removing them needs a change in
  the hosted Feature, which is outside this evidence work. `-H:ExcludeResources` was
  tried and does not remove them (section a, run E). The size of a pruned executable
  is therefore not measured; only the size of what would be left out is known.
- Nothing was built or run on macOS x64, Linux or Windows. Every statement about those
  platforms rests on the Skiko source and on the jar contents.
- The window path (`WindowSmoke`) was not exercised; all runs are offscreen renders.

## a. What Skiko requests by name

### The library name

Skiko has one loader for its own native library, `org.jetbrains.skiko.Library`:

- The library name is `"skiko-$hostId"` (`skiko:…/Library.kt:6`).
- `hostId` is `"${hostOs.id}-${hostArch.id}"` (`skiko:…/OsArch.jvm.kt:23-25`).
  `hostOs` comes from the `os.name` system property and `hostArch` from `os.arch`:
  `x86_64` and `amd64` give `x64`, `aarch64` gives `arm64`, anything else throws
  (`skiko:…/OsArch.jvm.kt:3-21`; the ids are in
  `skiko:skiko/src/commonMain/kotlin/org/jetbrains/skiko/OsArch.kt:3-11` and `:23-27`).
- The file name is `System.mapLibraryName(name)` (`skiko:…/LibraryLoader.kt:118`).

Nothing else feeds the name. In particular there is no loop over architectures and no
second attempt with another name: `findAndLoadLibrary` computes `platformName` once
and every later step uses it (`skiko:…/LibraryLoader.kt:117-173`).

| OS / arch | Library | Checksum | Additional file |
|---|---|---|---|
| macos / arm64 | `libskiko-macos-arm64.dylib` | `libskiko-macos-arm64.dylib.sha256` | none |
| macos / x64 | `libskiko-macos-x64.dylib` | `libskiko-macos-x64.dylib.sha256` | none |
| linux / x64 | `libskiko-linux-x64.so` | `libskiko-linux-x64.so.sha256` | none |
| linux / arm64 | `libskiko-linux-arm64.so` | `libskiko-linux-arm64.so.sha256` | none |
| windows / x64 | `skiko-windows-x64.dll` | `skiko-windows-x64.dll.sha256` | `icudtl.dat` |
| windows / arm64 | `skiko-windows-arm64.dll` | `skiko-windows-arm64.dll.sha256` | `icudtl.dat` |

The additional file is `icudtl.dat` on Windows and nothing elsewhere
(`skiko:…/Library.kt:10`). The macOS arm64 row was observed: run B unpacked exactly
`libskiko-macos-arm64.dylib` and nothing with `x64` in its name. The other rows follow
from the source and from the fact that each of those names is the only library in its
jar (section b); they were not run.

### Which value `os.arch` has in a native image

The exclusion is only as good as the claim that an image for one architecture reports
that architecture. The value of `os.arch` is fixed while the image is built: a
build-time-only constructor sets it
(`graal:substratevm/src/com.oracle.svm.core/src/com/oracle/svm/core/jdk/SystemPropertiesSupport.java:125-127`, `:185-193`)
to

- the `svm.targetArch` builder property, if set;
- otherwise on Darwin the builder JVM's own `os.arch`;
- otherwise the architecture of the target platform.

So on macOS the image reports the architecture of the JVM that built it. The pinned
GraalVM is an arm64 build and produced a thin arm64 Mach-O executable
(`evidence/loader-and-locale-runs.txt`, header; `evidence/chat-sample.build-output.json`
has `"c_compiler": "cc (apple, arm64, 21.0.0)"`).

The one way to make that executable request the other library is to override the
property on its command line. Run X did that with `-Dos.arch=x86_64` while the x64
library was still embedded: the loader unpacked `libskiko-macos-x64.dylib` and
`System.load` failed with `UnsatisfiedLinkError`. Leaving the x64 pair out changes
that failure into `LibraryLoadException: Cannot find libskiko-macos-x64.dylib.sha256`
(`skiko:…/LibraryLoader.kt:147-151`). It does not turn a working configuration into a
broken one.

### Lookup order and fallback

`findAndLoadLibrary` tries three places in this order and stops at the first that
applies (`skiko:…/LibraryLoader.kt:125-172`):

1. **`skiko.library.path`** (`skiko:…/SkikoProperties.kt:18-19`). If the property is
   set, the library is loaded from that directory and the function returns
   (`skiko:…/LibraryLoader.kt:126-133`). No resource is read. There is no fall-through:
   with the property pointing at a directory without the library the load fails
   (run C2), although the library is embedded.
2. **`<java.home>/lib`**, or `<java.home>/bin` on Windows
   (`skiko:…/LibraryLoader.kt:138-143`). On Windows the additional file must be there
   too (`:140`). No resource is read.
   In a native executable `java.home` is `null`
   (`graal:substratevm/src/com.oracle.svm.core/src/com/oracle/svm/core/jdk/SystemPropertiesSupport.java:379-382`),
   and `File(null, "lib")` is the relative path `lib`. The second step therefore looks
   for `lib/<library>` **in the current working directory**. Run D loaded the library
   from there; run D2 put an empty file there and the load failed, so this step wins
   over the embedded library. That is a property of Skiko on Native Image today,
   independent of any pruning, and it means a file in `./lib` of whatever directory
   the user starts the application from is loaded as code.
3. **Class-path resource, unpacked into a cache directory**
   (`skiko:…/LibraryLoader.kt:145-172`). The cache root is `skiko.data.path`, default
   `<user.home>/.skiko/` (`skiko:…/SkikoProperties.kt:33`). This is the only step that
   reads resources, and it reads them through `Library::class.java.getResourceAsStream`
   (`skiko:…/LibraryLoader.kt:62` and `:147-148`).

`java.library.path` is not part of this. The loader calls `System.loadLibrary` only on
Android (`skiko:…/LibraryLoader.kt:120-123`); on desktop it always calls `System.load`
with an absolute file (`:38`, `:46`).

### How the `.sha256` file is used

- It is read in step 3 only, as the resource `/<library>.sha256`. If the resource is
  missing the loader throws `LibraryLoadException("Cannot find <library>.sha256, proper
  native dependency missing.")` (`skiko:…/LibraryLoader.kt:147-151`).
- Its first line names the cache directory: `<data path>/<name>-<hash>`
  (`skiko:…/LibraryLoader.kt:152-155`). Run B created
  `skiko-macos-arm64-680e4027…b744/libskiko-macos-arm64.dylib`.
- **It is a cache key, not an integrity check.** `unpackIfNeeded` copies the library
  resource only when the target file does not exist and never hashes anything
  (`skiko:…/LibraryLoader.kt:54-69`). Run F placed an empty file under the correct
  hash; the loader tried to load that file and left it as it was.
- Only the checksum of the requested library is read. The loader never opens a second
  `.sha256`.
- In all six runtime jars the checksum file does contain the SHA-256 of the library
  next to it (`evidence/skiko-runtime-jars.inventory.md`, column *Note*). Upstream
  produces it from the signed library (`skiko:skiko/buildSrc/src/main/kotlin/tasks/configuration/JvmTasksConfiguration.kt:528-534`).

Old cache directories are deleted in the background when their last access is older
than `skiko.data.cleanup.days`, default 31 (`skiko:…/cleanup.kt:50-80`,
`skiko:…/SkikoProperties.kt:38`).

### Everything else Skiko loads by name

`evidence/skiko-by-name-loads.grep.txt` lists every match for resource and library
loading calls in `skiko/src/{jvmMain,awtMain,commonMain}`. Besides the loader above:

- **ANGLE, Windows only.** A second `LibraryLoader` with the fixed name `libEGL` and
  the additional file `libGLESv2.dll` (`skiko:…/AngleSupport.jvm.kt:7-13`), used only
  when `hostOs.isWindows` (`:22-27`) and only from
  `skiko:skiko/src/awtMain/kotlin/org/jetbrains/skiko/redrawer/AngleRedrawer.kt:15`.
  It requests `libEGL.dll.sha256`, `libEGL.dll` and `libGLESv2.dll`. These are in the
  separate `skiko-awt-runtime-angle-windows-*` jars. **The Feature pattern does not
  select them**, so they are never embedded. ANGLE is first in the Windows fallback
  queue (`skiko:…/SkikoProperties.kt:184-199`) and is the primary API only when
  `skiko.rendering.angle.enabled` is set (`:74`, `:174`) or the application asks for
  `ANGLE` by name (`:95-99`, `:151-154`). Whether a native image on
  Windows renders through ANGLE, or falls through to Direct3D when the ANGLE resources
  are absent, is **UNKNOWN**: no Windows build exists. The profile does not cover the
  ANGLE jars.
- **`skiko.properties`**, read through the class loader only when the system property
  `skiko.resource.properties.enabled` is true (`skiko:…/SkikoProperties.kt:127-133`).
  It is an application-supplied file; no Skiko jar contains one, and the Feature
  pattern does not select it.
- **Fonts.** No font is loaded as a class-path resource by Skiko. The only classes in
  `skiko-awt-0.150.2.jar` whose constant pool names `getResource`,
  `getResourceAsStream` or `getResources` are `LibraryLoader` and `SkikoProperties`
  (`evidence/chat-sample.inventory.md`, *Classes that name a lookup API*).
- **ICU data.** `icudtl.dat` is unpacked next to the Windows DLL
  (`skiko:…/LibraryLoader.kt:160-169`) and the native side calls `SkLoadICU()`
  (`skiko:skiko/src/jvmMain/cpp/common/shaper/interop.cc:207`). How Skia locates the
  file is in Skia `m150-a3f509bf52` (`skiko:skiko/gradle.properties:11`), which was
  not read: **UNKNOWN**. For the profile it does not matter, because the Kotlin
  loader itself requires the resource on Windows.

### What the profile excludes, and how it must be applied

On macOS the runtime jar carries both architectures. Upstream adds the x64 library to
the arm64 build "for compatibility" and publishes the same file list under both
artifact names (`skiko:skiko/buildSrc/src/main/kotlin/tasks/configuration/JvmTasksConfiguration.kt:540-556`).

| Artifact | Target | Excluded entry | Bytes |
|---|---|---|---:|
| `skiko-awt-runtime-macos-arm64-0.150.2.jar` | macos / arm64 | `libskiko-macos-x64.dylib` | 22,205,600 |
| | | `libskiko-macos-x64.dylib.sha256` | 64 |
| `skiko-awt-runtime-macos-x64-0.150.2.jar` | macos / x64 | `libskiko-macos-arm64.dylib` | 21,463,520 |
| | | `libskiko-macos-arm64.dylib.sha256` | 64 |
| the two Linux and two Windows runtime jars | | nothing | 0 |

The proof for each excluded entry is the chain above: the name is built from `os.arch`
once, the library is fetched under that name only, the checksum under that name plus
`.sha256` only. The binary headers agree with the names: the excluded library in the
arm64 jar is a thin x86-64 Mach-O file and the kept one a thin arm64 file
(`evidence/skiko-runtime-jars.inventory.md`, column *Binary header*).

In the measured image the two entries excluded for macOS arm64 are 22,205,664 bytes of
resource data, held as 22,205,696 bytes of byte arrays in the image heap. How much
smaller the executable becomes was not measured.

Conditions the consumer of the profile has to keep, because the proof depends on them:

1. Apply a `resources` entry only to a jar whose file name **and SHA-256** equal the
   listed artifact. A different build of Skiko may package differently.
2. Apply it only when the image's OS and architecture equal the entry's `os` and
   `arch`, determined the way the image will determine them (previous subsection). The
   arm64 jar on an x64 target, or the reverse, must be left alone. Both macOS jars
   hold both libraries, so a mismatched pair is a usable configuration today and
   pruning by artifact name alone would break it.
3. `keep` and `exclude` together list every entry of the jar that the Feature pattern
   selects. If the jar has a selected entry that the profile does not list, do not
   prune. `META-INF/MANIFEST.MF`, the only other entry of each runtime jar, is not
   selected by the pattern and is not listed.
4. `unresolved` is empty. A profile with a non-empty `unresolved` must not be applied.

`-H:ExcludeResources` cannot stand in for the Feature change. The Feature registers
through `RuntimeResourceAccess.addResource`
(`graal:sdk/src/org.graalvm.nativeimage/src/org/graalvm/nativeimage/hosted/RuntimeResourceAccess.java:72-76`),
which goes straight to `addResourceEntry` and from there to the class path
(`graal:…/hosted/ResourcesFeature.java:266-299`). The exclude patterns are consulted
only by the pattern collector (`graal:…/hosted/ResourcesFeature.java:744-747`,
`:837-843`). A third strict build with
`-H:ExcludeResources=libskiko-macos-x64[.]dylib.*` confirmed it: the builder accepted
the option, the smoke passed, and the image still embeds both x64 entries and has the
same 102,650,584 bytes (run E, `evidence/chat-sample-excluderesources.build-output.json`).

## b. The Skiko 0.150.2 jars on Maven Central

All SHA-256 values equal the `.sha256` files published next to the jars
(`evidence/maven-central-sha256.txt`). `skiko-awt-runtime-all` is not published for
this version. Entry-level SHA-256 values are in
`evidence/skiko-runtime-jars.inventory.md`.

| Jar | Bytes | SHA-256 | Entry | Bytes | Header | Class |
|---|---:|---|---|---:|---|---|
| `skiko-awt-0.150.2.jar` | 1,261,677 | `6b36a9d9…0e0171` | 707 entries, none selected | | | not a resource carrier |
| `skiko-awt-runtime-macos-arm64-0.150.2.jar` | 18,326,608 | `abea519f…6c7bec` | `libskiko-macos-arm64.dylib` | 21,463,520 | Mach-O arm64 | keep |
| | | | `libskiko-macos-arm64.dylib.sha256` | 64 | | keep |
| | | | `libskiko-macos-x64.dylib` | 22,205,600 | Mach-O x64 | **exclude** |
| | | | `libskiko-macos-x64.dylib.sha256` | 64 | | **exclude** |
| `skiko-awt-runtime-macos-x64-0.150.2.jar` | 18,326,614 | `f77b1f3a…cdff96` | `libskiko-macos-x64.dylib` | 22,205,600 | Mach-O x64 | keep |
| | | | `libskiko-macos-x64.dylib.sha256` | 64 | | keep |
| | | | `libskiko-macos-arm64.dylib` | 21,463,520 | Mach-O arm64 | **exclude** |
| | | | `libskiko-macos-arm64.dylib.sha256` | 64 | | **exclude** |
| `skiko-awt-runtime-linux-x64-0.150.2.jar` | 12,352,403 | `c6c1f9fa…e1c5c2` | `libskiko-linux-x64.so` | 29,640,320 | ELF x64 | keep |
| | | | `libskiko-linux-x64.so.sha256` | 64 | | keep |
| `skiko-awt-runtime-linux-arm64-0.150.2.jar` | 12,016,273 | `aa124057…dfba59` | `libskiko-linux-arm64.so` | 28,650,808 | ELF arm64 | keep |
| | | | `libskiko-linux-arm64.so.sha256` | 64 | | keep |
| `skiko-awt-runtime-windows-x64-0.150.2.jar` | 10,630,483 | `eebad490…099c0a` | `skiko-windows-x64.dll` | 14,119,424 | PE x64 | keep |
| | | | `skiko-windows-x64.dll.sha256` | 64 | | keep |
| | | | `icudtl.dat` | 10,468,208 | | keep |
| `skiko-awt-runtime-windows-arm64-0.150.2.jar` | 9,792,267 | `17109a3d…fad78d` | `skiko-windows-arm64.dll` | 11,747,840 | PE arm64 | keep |
| | | | `skiko-windows-arm64.dll.sha256` | 64 | | keep |
| | | | `icudtl.dat` | 10,468,208 | | keep |
| `skiko-awt-runtime-angle-windows-x64-0.150.2.jar` | 2,352,739 | `8b09a0b9…ddebbf` | `libEGL.dll`, `libEGL.dll.sha256`, `libGLESv2.dll`, `libGLESv2.dll.sha256` | 6,140,032 | PE x64 | not selected by the Feature; outside the profile |
| `skiko-awt-runtime-angle-windows-arm64-0.150.2.jar` | 2,149,907 | `b4a4c23d…24c87f` | the same four names | 5,735,552 | PE arm64 | not selected by the Feature; outside the profile |

Each runtime jar also holds `META-INF/MANIFEST.MF` (25 bytes), which the Feature does
not select.

Three observations that the profile does not depend on:

- The two macOS jars hold libraries of the same sizes but different content: the arm64
  library is `680e4027…` in one jar and `50823911…` in the other. Each jar's checksum
  files match its own libraries. An image must therefore take library and checksum
  from the same jar.
- `icudtl.dat` is the same file in both Windows jars (`9ae98c06…`).
- `libGLESv2.dll.sha256` is in the ANGLE jars but the loader never requests it: the
  additional file is unpacked without a checksum (`skiko:…/LibraryLoader.kt:160-169`).
  It was left unclassified because the ANGLE jars are outside the profile.

## c. The 17 embedded resources of the chat sample image

Build: `NI_STRICT=1 scripts/render-smoke.sh` with

```
NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:+GenerateEmbeddedResourcesFile -H:BuildOutputJSONFile=<file>"
```

and no change to any build file. The builder lists both options as experimental
(`evidence/chat-sample.native-image-build.txt`); `-H:+GenerateEmbeddedResourcesFile`
writes `embedded-resources.json` next to the executable
(`evidence/native-image-options.txt`, line 426).

The file has 83 records. 66 are negative lookups with no data (section d). The other
17 are the resources the build output counts
(`graal:…/hosted/ProgressReporter.java:622-628` skips the negative ones).

| # | Resource | Bytes | Taken from | Registered by | Feature pattern |
|---:|---|---:|---|---|---|
| 1 | `libskiko-macos-x64.dylib` | 22,205,600 | `skiko-awt-runtime-macos-arm64-0.150.2.jar` | hosted Feature | yes |
| 2 | `libskiko-macos-arm64.dylib` | 21,463,520 | same jar | hosted Feature | yes |
| 3 | `composeResources/chat_mpp.shared.generated.resources/drawable/background.jpg` | 643,175 | `shared-desktop-1.0-SNAPSHOT.jar` | application metadata | yes |
| 4 | `java/lang/uniName.dat` | 175,216 | `jrt:/java.base` | GraalVM built-in | no |
| 5 | `jdk/internal/icu/impl/data/icudt76b/nfc.nrm` | 36,224 | `jrt:/java.base` | platform metadata | no |
| 6 | `composeResources/…/drawable/stock3.jpg` | 19,759 | `shared-desktop-1.0-SNAPSHOT.jar` | hosted Feature | yes |
| 7 | `composeResources/…/drawable/stock4.jpg` | 17,549 | same jar | hosted Feature | yes |
| 8 | `composeResources/…/drawable/stock1.jpg` | 15,479 | same jar | application metadata | yes |
| 9 | `composeResources/…/drawable/stock2.jpg` | 12,211 | same jar | application metadata | yes |
| 10 | `sun/datatransfer/resources/flavormap.properties` | 4,052 | `jrt:/java.datatransfer` | GraalVM built-in | no |
| 11 | `META-INF/services/java.nio.file.spi.FileSystemProvider` | 107 | generated by the builder | GraalVM built-in | no |
| 12 | `libskiko-macos-arm64.dylib.sha256` | 64 | `skiko-awt-runtime-macos-arm64-0.150.2.jar` | platform metadata | yes |
| 13 | `libskiko-macos-x64.dylib.sha256` | 64 | same jar | hosted Feature | yes |
| 14 | `META-INF/services/sun.datatransfer.DesktopDatatransferService` | 51 | generated by the builder | GraalVM built-in | no |
| 15 | `META-INF/services/sun.util.resources.LocaleData$CommonResourceBundleProvider` | 46 | generated by the builder | GraalVM built-in | no |
| 16 | `META-INF/services/jdk.internal.logger.DefaultLoggerFinder` | 45 | generated by the builder | GraalVM built-in | no |
| 17 | `META-INF/services/java.nio.charset.spi.CharsetProvider` | 31 | generated by the builder | GraalVM built-in | no |
| | **Sum of the data** | **44,593,193** | | | |

"Application metadata" is `native-image/src/main/resources/META-INF/native-image/kmpgraal/kmp-compose/reachability-metadata.json`;
"platform metadata" is the `compose-macos-arm64-metadata` artifact. Both appear in the
`registration_origin` field of the evidence file by jar and path.

| Registered by | Files | Bytes |
|---|---:|---:|
| hosted Feature | 5 | 43,706,492 |
| application metadata | 3 | 670,865 |
| platform metadata | 2 | 36,288 |
| GraalVM built-in, JDK module resources | 2 | 179,268 |
| GraalVM built-in, generated service files | 5 | 280 |
| GraalVM reachability metadata repository | 0 | 0 |

How to read this table:

- The build output reports 44,593,464 bytes, 271 more than the sum above. The metric
  is the size of the byte arrays, not of their content
  (`graal:…/hosted/HeapBreakdownProvider.java:188-202`); with a 12-byte array header
  and 8-byte alignment the 17 arrays come to exactly 44,593,464.
- "Hosted Feature" is an inference, not a label. The builder records every call to
  `RuntimeResourceAccess.addResource` as `Manually added via RuntimeResourceAccess`
  (`graal:sdk/src/org.graalvm.nativeimage/src/org/graalvm/nativeimage/hosted/RuntimeResourceAccess.java:72-76`),
  for its own features as well. A row is attributed to the Feature when that label
  meets a class-path jar and a name the Feature pattern selects. The build log agrees
  on the count: `[ComposeNativeImageFeature] … resources=9`, which is the four Skiko
  entries and the five images.
- Only the first registration of a class-path resource is recorded
  (`graal:…/hosted/ResourcesFeature.java:343-361`). Rows 3, 8, 9 and 12 are selected
  by the Feature pattern too; metadata simply came first. Removing those metadata
  records would not remove the resources.
- Rows 6 and 7 are the reason trace metadata cannot drive pruning. `stock3.jpg` is
  referenced by the sample (`sample/shared/src/commonMain/kotlin/ChatApp.kt:36`), yet
  the traced application metadata lists only `background.jpg`, `stock1.jpg` and
  `stock2.jpg`. The image contains `stock3.jpg` only because the Feature embeds the
  whole `composeResources/` tree.
- The metadata repository is enabled in the sample build (version 1.0.20 per the build
  log) and contributed no embedded resource.

## d. Locales, resource bundles and services

### Locales

- Without options the builder includes exactly `Locale.ROOT`, `Locale.ENGLISH` and
  `Locale.US` (`graal:…/hosted/jdk/localization/LocalizationFeature.java:120`,
  `:346-365`). `-H:IncludeLocales` defaults to an empty list (`:153-155`) and only
  adds to that set; `-H:+IncludeAllLocales` replaces it with every locale of the build
  JDK (`:348-349`).
- The option help says the default locale "is included in the list automatically"
  (`evidence/native-image-options.txt`, lines 479-480). The code at this commit does
  not do that, and `-H:DefaultLocale` is reported as having no effect because the
  default locale is determined at run time (`:237-241`). The build agrees with the
  code: all 66 negative lookups are for the root, `en` and `en_US` variants of 22
  bundle names (`evidence/chat-sample.embedded-resources.json`), on a host whose
  default locale is `en_UA`.
- **Not removable.** The three locales are the builder's floor; no option goes below.
- **Not sufficient either, in a strict image.** Run L started the strict executable
  with other default locales: `en_US` and `en_UA` pass, `de_DE` and `ja_JP` stop with
  `MissingReflectionRegistrationError` for `sun.text.resources.cldr.ext.FormatData_de`
  (`_ja`) at the first locale-sensitive `String.format`
  (`native-image/src/main/kotlin/kmpgraal/Tetris.kt:72`). The executable built without
  `--exact-reachability-metadata` passes under all three (run N). For this topic that
  means locales are something an application may have to add, with
  `-H:IncludeLocales=…`, not something to prune. Why `en_UA` passes was not traced:
  **UNKNOWN**.

### Resource bundles

No jar on the sample class path contains a `.properties` file, and no class in those
jars names `java.util.ResourceBundle` (`evidence/chat-sample.inventory.md` has no
*.properties families* section and no `bundle` row). All bundles in the image are JDK
bundles. The 22 names behind the negative lookups:

| Bundles | Count | Registered by | Class |
|---|---:|---|---|
| `sun.text.resources.{BreakIteratorInfo,BreakIteratorResources,CollationData,FormatData}` and the same four under `sun.text.resources.cldr`; `sun.util.resources.{CalendarData,CurrencyNames,LocaleNames,TimeZoneNames}` and the same four under `sun.util.resources.cldr` | 16 | builder, locale data of every included locale (`graal:…/hosted/jdk/localization/LocalizationFeature.java:420-440`) | **UNKNOWN** |
| `sun.util.logging.resources.logging` | 1 | builder, always (`:461-466`) | **UNKNOWN** |
| `com.apple.laf.resources.aqua`, `com.sun.accessibility.internal.resources.accessibility`, `com.sun.swing.internal.plaf.basic.resources.basic`, `sun.awt.resources.awt`, `sun.awt.resources.awtosx` | 5 | platform metadata, `bundle` records | **UNKNOWN** |

These bundles are classes in the JDK, so their content lives in the image heap as
ordinary objects. They occupy **zero** bytes of the 44.6 MB of embedded resources; the
embedded-resources file shows only their `.properties` probes, registered as missing.
What they cost elsewhere in the heap is not measured by any file here. Proof that is
missing before any of them could be called removable: a heap-level attribution of
their size, and a strict build without them that passes both the render and the
window smoke. The five metadata bundles are AWT, Swing and Aqua look-and-feel texts
recorded by a trace; trace metadata is not removed on the strength of a run.

### The other resource records of the platform metadata

| Record | In the image | Class |
|---|---|---|
| `libskiko-macos-arm64.dylib.sha256` | 64 bytes, row 12 | **required**: the loader throws without it (`skiko:…/LibraryLoader.kt:147-151`). Also selected by the Feature pattern. |
| `jdk/internal/icu/impl/data/icudt76b/nfc.nrm` (`java.base`) | 36,224 bytes, row 5 | **UNKNOWN**. JDK normalisation data recorded by the trace; which call needs it was not traced back. Missing proof: a strict build without the record that passes render and window smoke, plus the call site. |
| nine `java.desktop` globs for `aqua`, `accessibility`, `basic`, `awt`, `awtosx` with `_en` and `_en_UA` suffixes | no record of any kind: no such `.properties` file exists in the JDK | **UNKNOWN**. They embed nothing. They may be what makes a failed probe legal under `--exact-reachability-metadata` on a host with that locale. Missing proof: a strict build without them, run under `en_UA`, on the window path. |
| `META-INF/services/java.time.zone.ZoneRulesProvider`, `META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory` | no record of any kind | **UNKNOWN**, same reasoning. No jar on the class path contains either file (next subsection). |

### `META-INF/services`

- **On the class path: none.** None of the 53 jars has a `META-INF/services` entry
  (`evidence/chat-sample.inventory.md` has no *META-INF/services* section).
- **In the image: five files the builder generates** (rows 11, 14-17, 280 bytes). When
  a service interface is reachable, the builder registers its providers for reflection
  and writes one combined service file as a resource
  (`graal:…/hosted/ServiceLoaderFeature.java:204-218`, `:290-296`), which the report
  shows with the origin `INJECTED` (`graal:…/hosted/ResourcesFeature.java:303-306`).
  All five are JDK services.
- Class: **required as far as the builder can tell**, since it adds them because the
  interface is reachable. They could be suppressed with
  `-H:ServiceLoaderFeatureExcludeServices` (`evidence/native-image-options.txt`, line
  1113), but nothing here proves any of the five unused, and together they are 280
  bytes. **UNKNOWN** whether removable; missing proof: for each service, that no
  reachable code path loads it.
- The only classes on the class path that name `java.util.ServiceLoader` are three in
  `kotlinx-coroutines-core-jvm-1.9.0.jar` (`evidence/chat-sample.inventory.md`). No
  jar provides an implementation file for them, so there is nothing to register and
  nothing to remove.

## e. Compose resources (`composeResources/**`)

How lookup works:

1. The Compose Gradle plugin copies the `composeResources` source directory into the
   jar under `composeResources/<package>/` (`cmp:gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/resources/ComposeResources.kt:14`,
   `cmp:gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/resources/ResourcesDSL.kt:70`)
   and generates accessors that carry the full path of every variant of a resource.
   In the sample the generated `Drawable0.commonMain.kt` holds
   `ResourceItem(setOf(), "${MD}drawable/stock3.jpg", -1, -1)` with
   `MD = "composeResources/chat_mpp.shared.generated.resources/"` (build output under
   `sample/shared/build/generated/compose/resourceGenerator/`, lines 13 and 39).
2. At run time one variant is chosen by language, script, region, theme and density
   (`cmp:components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/ResourceEnvironment.kt:94-110`).
   On desktop these come from `Locale.getDefault()`, the system theme and the screen
   resolution of the machine the application runs on
   (`cmp:components/resources/library/src/desktopMain/kotlin/org/jetbrains/compose/resources/ResourceEnvironment.desktop.kt:9-26`).
3. The chosen path is read with `ClassLoader.getResourceAsStream`; a missing resource
   throws `MissingResourceException`
   (`cmp:components/resources/library/src/desktopMain/kotlin/org/jetbrains/compose/resources/ResourceReader.desktop.kt:15`, `:48-50`).
4. The generated `Res.readBytes(path)` and `Res.getUri(path)` prepend the package
   directory to **any string the application passes**
   (`cmp:gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/resources/GeneratedResClassSpec.kt:212-240`).

Why the library cannot prune them:

- The variant is selected on the user's machine. The build host's locale, theme and
  density say nothing about which `values-fr`, `drawable-dark` or `drawable-xxhdpi`
  file a user will need.
- `Res.readBytes` takes a run-time string, so the set of files an application reads
  is not derivable from its class files.
- A trace under-reports even the simple case (section c, rows 6 and 7).

A missing file is not a degraded picture; it is an exception at the point of use
(step 3). The Feature therefore embeds the whole tree, 708,173 bytes in five files for
the sample (`evidence/chat-sample.inventory.md`, *Compose resource groups*).

What an application can do safely, because the result is checked at compile time or
is a deliberate product decision:

- delete unused files from its own `composeResources` directory, so that they are in
  neither the jar nor the generated accessors;
- decide which qualifier variants to ship at all;
- re-encode large images. In the sample one file, `background.jpg`, is 643,175 of the
  708,173 bytes.

What it should not do is exclude Compose resources by name from the image on the
basis of a trace.

## f. A sidecar library shrinks the executable, not the distribution

The Skiko library can live outside the executable: `skiko.library.path` (run C) and
`lib/` relative to the working directory (run D) both load it without reading a
resource. An executable built without the embedded library would be smaller by about
the size of that library, 21,463,520 bytes on macOS arm64. Such an executable was not
built here.

That is not a saving for whoever downloads the application. The same library then
ships as a separate file of the same size, and the unit of distribution is already a
directory: the executable needs twelve JDK libraries next to it, 4,949,376 bytes in
the measured build (`evidence/chat-sample.native-image-build.txt`, *Build
artifacts*). What a sidecar does change:

- nothing is unpacked at first start. With the embedded library the loader writes a
  second copy into `<user.home>/.skiko/` (run B), so the user's disk holds the
  library twice;
- the library becomes a file that can be signed and notarised on its own;
- the application must then set `skiko.library.path` itself, because step 2 resolves
  against the working directory rather than the executable's directory, and a missing
  or wrong path is a hard failure with no fall-through (run C2).

Excluding the foreign-architecture library (section a) is different in kind: those
bytes leave the distribution entirely.

## g. Applied in an image (macOS arm64)

The chat sample, strict metadata in both modes, built from one commit
(`0de3435`): three cold and three warm builds per mode, five runs per build.
`optimized` applies both shipped profiles, `skiko-jni` and `skiko-resources`.
Medians of the cold builds; every metric, the warm builds and the raw samples are in
[measurements/macos-arm64](measurements/macos-arm64/compare.md).

| | compatibility | optimized | Delta |
|---|---:|---:|---:|
| Embedded resources, bytes (files) | 44,593,464 (17) | 22,387,768 (15) | -22,205,696 (-2) |
| Image heap, bytes | 76,021,760 | 51,642,368 | -24,379,392 |
| Code area, bytes | 25,558,112 | 23,279,840 | -2,278,272 |
| Executable, bytes | 102,650,584 | 75,773,240 | -26,877,344 |
| Sidecar files, bytes | 4,949,376 | 4,949,376 | 0 |
| Distribution (13 files), bytes | 107,599,960 | 80,722,616 | -26,877,344 |
| `native-image` total time, s | 47.381 | 44.898 | -2.483 |
| Builder peak RSS, bytes | 3,537,502,208 | 3,209,347,072 | -328,155,136 |
| Run wall time, s | 1.352 | 1.333 | -0.018 |
| Run peak RSS, bytes | 292,225,024 | 290,029,568 | -2,195,456 |

What belongs to which profile: the resources profile removes exactly the two entries
it names, 22,205,600 bytes of `libskiko-macos-x64.dylib` and 96 bytes of its
checksum, which is the whole change of the embedded resources. Code area and the JNI
counts are the JNI profile's; they equal the JNI-only series in
[skiko-jni](../skiko-jni/README.md) (code area 23,279,904, executable 98,163,512).
The run time and the memory of the running application do not change beyond the
spread of the samples: the excluded library was never loaded. The first run after a
build takes 2.8 to 4.3 s across the series and the ranges of the two modes overlap
(warm builds: 2.860 to 3.128 s in compatibility, 2.775 to 3.544 s in optimized), so
its difference is not counted as a result.

One host and one application. On Linux, Windows and macOS x64 no resources profile
exists, so there `optimized` embeds the same resources as `compatibility`.

## Every UNKNOWN in one place

| # | Open question | Proof that is missing |
|---:|---|---|
| 1 | Size of the executable once the excluded entries are gone | A build with the Feature change |
| 2 | Behaviour on macOS x64, Linux and Windows, including that a pruned image starts | Builds and smoke runs on those hosts |
| 3 | Whether ANGLE works, or falls through cleanly, in a native image on Windows | A Windows build with and without the ANGLE jars |
| 4 | How Skia locates `icudtl.dat` | Reading Skia `m150-a3f509bf52` |
| 5 | Heap cost of the 22 JDK bundles and of locale data | A heap-level size report |
| 6 | Whether the 16 locale-data bundles and the logging bundle can be dropped | A supported switch, and a strict build without them |
| 7 | Whether the five look-and-feel bundles of the platform metadata are needed | Strict build without them, render and window smoke |
| 8 | Whether `nfc.nrm` is needed, and by which call | The call site, and a strict build without the record |
| 9 | Whether the nine `java.desktop` `.properties` globs and the two service globs are needed | Strict build without them under `en_UA`, window path |
| 10 | Whether any of the five generated service files is unused | Per service, proof that no reachable path loads it |
| 11 | Why the strict image passes under `en_UA` but not under `de_DE` or `ja_JP` | Tracing the locale-provider lookups |

None of these blocks the two macOS exclusions in the profile; all of them block
anything beyond those.

## Reproducing

```bash
# The inventory of the Maven Central jars (download each jar into its own empty directory first)
python3 -I -B scripts/resource-inventory.py <dir-with-jar>... \
    --json-out docs/metadata/resources/evidence/skiko-runtime-jars.inventory.json \
    --markdown-out docs/metadata/resources/evidence/skiko-runtime-jars.inventory.md

# The strict build with the two evidence files, no build file changed
export GRAALVM_HOME=<GraalVM CE 25.4.4.1.1>
NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:+GenerateEmbeddedResourcesFile -H:BuildOutputJSONFile=$PWD/out/build-output.json" \
    NI_STRICT=1 scripts/render-smoke.sh

# The inventory of that build
python3 -B scripts/resource-inventory.py native-image/build/install/nativeImage/lib \
    --embedded-resources native-image/build/native/nativeCompile/embedded-resources.json \
    --build-output out/build-output.json \
    --json-out docs/metadata/resources/evidence/chat-sample.inventory.json \
    --markdown-out docs/metadata/resources/evidence/chat-sample.inventory.md \
    --sanitized-embedded-out docs/metadata/resources/evidence/chat-sample.embedded-resources.json

# Tests: no JDK, network or GraalVM needed
python3 -B scripts/test-resource-inventory.py
```

`native-image/build/install/nativeImage/lib` is the `installDist` copy of the run-time
class path. The jars the builder actually read are the same files by name and, for
the Skiko runtime jar, by SHA-256 (`abea519f…`, which is also the Maven Central
value); the builder's own paths are in the unsanitised `embedded-resources.json`.
`test-resource-inventory.py` also checks the profile against
`skiko-runtime-jars.inventory.json`: artifact hashes, that every selected entry is
classified exactly once, the byte counts, and that an excluded library's header never
names the target architecture.
