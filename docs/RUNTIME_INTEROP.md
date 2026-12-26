---
title: "Optional runtime API and native interop"
tags:
  - kmp-graal-native
  - reference
---

# Optional runtime API and native interop (GNI05)

This milestone is intentionally independent of the Compose GUI and the blocked
macOS window work (#6 / PR #13). It does not make any GUI or cross-platform
native support claim. Existing Feature and executable convention-plugin APIs
remain unchanged. Three distinct boundaries are tested.

## Runtime library for JVM / Native Image application code

Maven candidate (not published): `io.github.pyrlyn:runtime:0.1.0-SNAPSHOT`.

Include the source build with `includeBuild("/path/to/repo/runtime")` and add
the dependency to the relevant Kotlin JVM source set; it has no dependencies
on Graal SDK, Compose, Skiko or JDK 22 FFM. Java target is 21.

- `RuntimeEnvironment.isNativeImageRuntime()`, `isNativeImageBuildTime()`,
  `isNativeExecutable()`, `isNativeSharedLibrary()`: advisory context checks
  using [documented stable ImageInfo properties](https://www.graalvm.org/sdk/javadoc/org/graalvm/nativeimage/ImageInfo.html).
  They are not a security boundary. Do not use a static initialization value
  captured at image build time to infer later execution context.
- `NativeResources.open(anchor, "/assets/foo")`: stream, not a filesystem URL.
  The caller closes it. Missing resource is FileNotFoundException.
- `NativeResources.materialize(anchor, "/assets/foo", maxBytes)`: bounded
  resource copy to a uniquely owned temporary file, for native APIs that
  require a path. Missing/oversize/copy failures throw; partial files are
  deleted where the filesystem permits. The explicit nonnegative byte budget
  prevents unbounded copying. The returned `MaterializedResource` is
  AutoCloseable. Use its path only before close; do not move the file or use it
  concurrently with close. Close is idempotent, with retry after a deletion
  error. No global cache or shutdown-hook ownership.

The app still owns precise reachability metadata for dynamically named
resources; the library does not indiscriminately include classpath files.
The independent KMP consumer tests real JVM/native executable context, embedded
resource contents and actual deletion. Standalone unit checks cover failure
and cleanup, not just happy path.

```kotlin
NativeResources.materialize(MyApp::class.java, "/assets/foo", 1024L * 1024).use { resource ->
    callFileBasedNativeApi(resource.path())
} // file deleted
```

## External C host -> GraalVM shared library

Separate example, not a change to the executable Gradle plugin:
`examples/interop`. Common Kotlin checked arithmetic is compiled through a
named JVM target; a Java hosted C entrypoint adapter uses the public
[Graal native shared library API](https://www.graalvm.org/jdk25/reference-manual/native-image/guides/build-native-shared-library/).
Native Image generates the actual C header and shared library. A stock C
compiler builds an external host against that header, then the directory is
moved and the host runs without a builder-path dependency.

ABI v1 (the generated header is authoritative):

| Export | Semantics |
|---|---|
| kmp_abi_version(thread) | returns 1 |
| kmp_is_native_shared_library(thread) | verifies shared-library runtime context, returns 1 |
| kmp_checked_add_i32(thread, a, b, out) | status, writes signed 32-bit result only on success |

Stable status integers: 0 success, 1 null output pointer, 2 arithmetic overflow,
3 unexpected recoverable Java runtime exception. The C caller owns a valid,
aligned, writable result pointer for the duration of the call; null is checked,
arbitrary invalid addresses cannot be validated safely. No Java objects,
strings, exceptions or buffers are handed across the boundary. Fatal VM errors
are not converted into recoverable status codes. No concurrency beyond
independent attached calls is claimed.

The host creates an isolate and receives its attached thread token. Each
external worker attaches to the same isolate, uses **its own** thread token,
detaches after its calls, and is joined before isolate teardown. Neither
token nor result pointer may outlive their owner. The exact fixture checks
normal/edge sums, no writes on overflow, null output, worker attach/call/detach
and clean isolate teardown.

## JVM/Native Image -> C (FFM, JDK 22+)

Separate JDK 25 example under `examples/interop/ffm`: tiny conventional C
shared library, Java FFM downcalls with canonical C layouts, synchronous
Java callback through a direct upcall stub, and a confined arena that owns
the looked-up library, native output memory and callback stub. No pointer is
retained by C after the call; no invocation after arena close. The Java
21 runtime artifact does not expose FFM types or require JDK 25.

Per [Graal FFM configuration](https://www.graalvm.org/jdk25/reference-manual/native-image/native-code-interoperability/ffm-api/),
the exact downcall descriptors and one specific static direct-upcall target
are provided in reachability-metadata.json rather than a broad registration.
Build opts into native access for the unnamed example module. JVM and Native
Image executions separately check results, overflow/error sentinel, null
output/callback and arena lifetime; the native executable uses strict
missing-registration behavior.

## Tested scope

Hosted proof requires a real Linux x64 host, exact GraalVM CE 25.4.4.1.1
(JDK 25.0.4.1.1), Kotlin 2.4.21, Gradle 9.8.2, native C compiler. C ABI and
FFM are **separate** from all GUI and packaging support claims. FFM descriptors,
calling conventions, library naming and thread behavior need actual tests
before other platforms are supported. No ABI release, C string/object
marshalling, general Kotlin/Native interop or implicit library loading is claimed.

```bash
./sample/gradlew -p runtime check jar
GRAALVM_HOME=/path/to/exact/graalvm scripts/consumer-smoke.sh native
GRAALVM_HOME=/path/to/exact/graalvm scripts/interop-smoke.sh
```

The C ABI and FFM native proofs are pending hosted CI at introduction. There
is no installation or local Native Image build required for source/unit checks.
