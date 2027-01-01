package dev.pyrlyn.kmpgraal.gradle

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Post-build checks for a release Native Image executable.
 *
 * GraalVM version is confirmed in two ways, both without the `strings` tool:
 *  1. The executable bytes must contain the UTF-8 encoding of both the pinned GraalVM CE
 *     vendor version and the matching JDK version
 *     ([NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION],
 *     [NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION]). SubstrateVM
 *     embeds the vendor string in the image heap, so this inspects the binary itself.
 *  2. If `GRAALVM_HOME` is set, `$GRAALVM_HOME/bin/native-image --version`
 *     must also mention both, so a mismatched toolchain is reported as such.
 *
 * Several GraalVM releases can share one JDK version, so the JDK version alone proves nothing. A
 * version matches only as a whole: `25.4.4.1.1` is found in `25.4.4.1.1+1.1`, not in `25.4.4.1.10`.
 *
 * The HTML `--emit build-report` / `-H:+BuildReport` output is not used:
 * it is not present in GraalVM Community Edition 25.4.4.1.1. The experimental
 * `-H:BuildOutputJSONFile` report is written next to the image for size
 * measurement, but is not the source of truth for the version check.
 */
object NativeImageReleaseVerifier {
    const val HEADER_BYTES_TO_READ: Int = 16

    /** Chunk size when scanning the executable for the embedded GraalVM version. */
    internal const val SCAN_CHUNK_BYTES: Int = 64 * 1024

    /** Upper bound for `native-image --version` when reading the toolchain pin. */
    internal const val TOOLCHAIN_VERSION_TIMEOUT_SECONDS: Long = 30

    /** CLI flag for [main] to skip the smoke run after format and version checks. */
    const val SKIP_SMOKE_ARGUMENT: String = "--skip-smoke"

    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class, InterruptedException::class)
    fun verify(
        imageFile: Path?,
        expectedFormat: String,
        pinnedCeVersion: String,
        pinnedJdkVersion: String,
        graalVmHome: Path?,
        smokeArguments: List<String>?,
        smokeTimeout: Duration,
        runSmoke: Boolean = true,
    ) {
        if (imageFile == null || !Files.isRegularFile(imageFile)) {
            throw IllegalStateException("Release native image is missing: $imageFile")
        }
        val size = Files.size(imageFile)
        if (size <= 0) {
            throw IllegalStateException("Release native image is empty: $imageFile")
        }
        val header = readPrefix(imageFile, HEADER_BYTES_TO_READ)
        val actualFormat = NativeImageBinaryFormats.detectFormat(header)
            ?: throw IllegalStateException(
                "Release native image is not a recognized executable (expected $expectedFormat): $imageFile",
            )
        if (expectedFormat != actualFormat) {
            throw IllegalStateException(
                "Release native image format is $actualFormat but this host expects $expectedFormat: $imageFile",
            )
        }
        if (!containsVersion(imageFile, pinnedCeVersion)) {
            throw IllegalStateException(
                "Release native image does not embed the pinned GraalVM version $pinnedCeVersion: $imageFile",
            )
        }
        if (!containsVersion(imageFile, pinnedJdkVersion)) {
            throw IllegalStateException(
                "Release native image does not embed the pinned JDK version $pinnedJdkVersion: $imageFile",
            )
        }
        if (graalVmHome != null) {
            assertToolchainVersion(graalVmHome, pinnedCeVersion, pinnedJdkVersion)
        }
        if (runSmoke) {
            runSmoke(imageFile, smokeArguments, smokeTimeout)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    internal fun readPrefix(file: Path, length: Int): ByteArray =
        Files.newInputStream(file).use { it.readNBytes(length) }

    /** Whether [file] contains [version] as a whole version, see [indexOfVersion]. */
    @JvmStatic
    @Throws(IOException::class)
    internal fun containsVersion(file: Path, version: String): Boolean {
        val needle = version.toByteArray(StandardCharsets.UTF_8)
        if (needle.isEmpty()) return false
        // Stream in overlapping chunks. The overlap keeps one byte more than the version, so a match
        // at the end of a chunk is seen again together with the bytes on both sides of it.
        var tail = ByteArray(0)
        var tailAtStart = true
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(SCAN_CHUNK_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                val window = tail + buffer.copyOf(read)
                if (indexOfVersion(window, needle, atStart = tailAtStart, atEnd = false) >= 0) return true
                val kept = minOf(needle.size + 1, window.size)
                tailAtStart = tailAtStart && kept == window.size
                tail = window.copyOfRange(window.size - kept, window.size)
            }
        }
        return indexOfVersion(tail, needle, atStart = tailAtStart, atEnd = true) >= 0
    }

    /** Whether [text] contains [version] as a whole version, see [indexOfVersion]. */
    @JvmStatic
    internal fun containsVersion(text: String, version: String): Boolean {
        val needle = version.toByteArray(StandardCharsets.UTF_8)
        if (needle.isEmpty()) return false
        return indexOfVersion(text.toByteArray(StandardCharsets.UTF_8), needle, atStart = true, atEnd = true) >= 0
    }

    /**
     * Index of the first [needle] in [haystack] that is not part of a longer version number, so the
     * bytes around it are neither digits nor dots. [atStart] and [atEnd] tell whether the haystack
     * begins and ends where the scanned data does; a match at any other edge is not decided here.
     */
    private fun indexOfVersion(haystack: ByteArray, needle: ByteArray, atStart: Boolean, atEnd: Boolean): Int {
        var i = 0
        while (i + needle.size <= haystack.size) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) {
                val end = i + needle.size
                val startsVersion = if (i == 0) atStart else !isVersionByte(haystack[i - 1])
                val endsVersion = if (end == haystack.size) atEnd else !isVersionByte(haystack[end])
                if (startsVersion && endsVersion) return i
            }
            i++
        }
        return -1
    }

    private fun isVersionByte(byte: Byte): Boolean = byte == '.'.code.toByte() || byte in '0'.code.toByte()..'9'.code.toByte()

    @JvmStatic
    @Throws(IOException::class, InterruptedException::class)
    internal fun assertToolchainVersion(
        graalVmHome: Path,
        pinnedCeVersion: String,
        pinnedJdkVersion: String,
        timeout: Duration = Duration.ofSeconds(TOOLCHAIN_VERSION_TIMEOUT_SECONDS),
    ) {
        val nativeImage = graalVmHome.resolve("bin").resolve(nativeImageExecutableName())
        if (!Files.isRegularFile(nativeImage)) {
            throw IllegalStateException("GRAALVM_HOME does not contain native-image: $nativeImage")
        }
        // Redirect output to a file: reading the pipe directly would block until the process exits,
        // so a hung native-image would never reach the timeout below.
        val log = Files.createTempFile("native-image-version-", ".log")
        try {
            val process = ProcessBuilder(nativeImage.toString(), "--version")
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start()
            if (!process.waitFor(maxOf(1L, timeout.toMillis()), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                process.waitFor()
                throw IllegalStateException("Timed out reading native-image --version from $nativeImage")
            }
            val output = Files.readString(log)
            if (process.exitValue() != 0) {
                throw IllegalStateException("native-image --version failed: $output")
            }
            if (!containsVersion(output, pinnedCeVersion)) {
                throw IllegalStateException(
                    "GRAALVM_HOME native-image --version does not mention the pinned GraalVM version $pinnedCeVersion:\n$output",
                )
            }
            if (!containsVersion(output, pinnedJdkVersion)) {
                throw IllegalStateException(
                    "GRAALVM_HOME native-image --version does not mention the pinned JDK version $pinnedJdkVersion:\n$output",
                )
            }
        } finally {
            Files.deleteIfExists(log)
        }
    }

    @JvmStatic
    internal fun nativeImageExecutableName(): String {
        val os = System.getProperty("os.name", "")
        return if (os.lowercase(Locale.ROOT).contains("windows")) "native-image.cmd" else "native-image"
    }

    @JvmStatic
    @Throws(IOException::class, InterruptedException::class)
    internal fun runSmoke(imageFile: Path, smokeArguments: List<String>?, smokeTimeout: Duration) {
        val command = ArrayList<String>()
        command.add(imageFile.toAbsolutePath().toString())
        if (smokeArguments != null) command.addAll(smokeArguments)
        // Redirect output to a file so a chatty offscreen render cannot fill the pipe and deadlock.
        val log = Files.createTempFile("native-release-smoke-", ".log")
        try {
            val process = ProcessBuilder(command)
                .directory(imageFile.toAbsolutePath().parent.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start()
            val millis = maxOf(1L, smokeTimeout.toMillis())
            if (!process.waitFor(millis, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                process.waitFor()
                throw IllegalStateException(
                    "Release smoke command timed out after ${smokeTimeout.toSeconds()}s: $command",
                )
            }
            val output = Files.readString(log)
            if (process.exitValue() != 0) {
                throw IllegalStateException("Release smoke command exited ${process.exitValue()}: $command\n$output")
            }
        } finally {
            Files.deleteIfExists(log)
        }
    }

    /** Command-line entry used by the chat sample's release smoke, without applying the plugin. */
    @JvmStatic
    @Throws(Exception::class)
    fun main(args: Array<String>) {
        val usage = "Usage: NativeImageReleaseVerifier [$SKIP_SMOKE_ARGUMENT] <image> [smoke-arg...]"
        if (args.isEmpty()) throw IllegalArgumentException(usage)
        var index = 0
        var runSmoke = true
        if (SKIP_SMOKE_ARGUMENT == args[0]) {
            runSmoke = false
            index = 1
        }
        if (args.size <= index) throw IllegalArgumentException(usage)
        val image = Path.of(args[index])
        val smoke = args.asList().subList(index + 1, args.size)
        val graalHome = System.getenv("GRAALVM_HOME")
        val home = if (graalHome == null) null else Path.of(graalHome)
        verify(
            image,
            NativeImageBinaryFormats.expectedFormatForHost(System.getProperty("os.name")),
            NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION,
            NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION,
            home,
            smoke,
            Duration.ofSeconds(NativeImageReleaseProfile.DEFAULT_SMOKE_TIMEOUT_SECONDS.toLong()),
            runSmoke,
        )
        println("PASS: release native image verification ${image.toAbsolutePath()}")
    }
}
