package dev.pyrlyn.kmpgraal.gradle

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Locale

object NativeImageReleaseVerifierTest {
    private var checks = 0

    private fun eq(expected: Any?, actual: Any?) {
        checks++
        if (expected != actual) {
            throw AssertionError("expected=$expected actual=$actual")
        }
    }

    private fun isTrue(value: Boolean, message: String) {
        checks++
        if (!value) throw AssertionError(message)
    }

    private fun fails(needle: String, action: () -> Unit) {
        checks++
        try {
            action()
        } catch (ex: Exception) {
            if (ex.message?.contains(needle) == true) return
            throw AssertionError("unexpected failure: ${ex.message}", ex)
        }
        throw AssertionError("expected failure containing: $needle")
    }

    private fun be(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    private fun write(dir: Path, name: String, header: ByteArray, text: String): Path {
        val file = dir.resolve(name)
        Files.write(file, header + text.toByteArray(StandardCharsets.UTF_8))
        return file
    }

    private fun fakeNativeImage(home: Path, body: String): Path {
        val bin = Files.createDirectories(home.resolve("bin"))
        val script = bin.resolve("native-image")
        Files.writeString(script, "#!/bin/sh\n$body\n")
        isTrue(script.toFile().setExecutable(true), "fake native-image is executable")
        return home
    }

    private fun verify(image: Path, format: String) = NativeImageReleaseVerifier.verify(
        image, format,
        NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION,
        NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION,
        null, emptyList(), Duration.ofSeconds(1),
    )

    @JvmStatic
    @Throws(Exception::class)
    fun main(args: Array<String>) {
        val formats = NativeImageBinaryFormats
        eq(formats.FORMAT_ELF, formats.detectFormat(be(formats.ELF_MAGIC)))
        eq(formats.FORMAT_MACHO, formats.detectFormat(be(formats.MACHO_MAGIC_64)))
        eq(formats.FORMAT_MACHO, formats.detectFormat(be(formats.MACHO_CIGAM_64)))
        eq(formats.FORMAT_MACHO, formats.detectFormat(be(formats.MACHO_MAGIC_32)))
        eq(formats.FORMAT_MACHO, formats.detectFormat(be(formats.MACHO_CIGAM_32)))
        eq(formats.FORMAT_MACHO, formats.detectFormat(be(formats.MACHO_FAT_MAGIC)))
        eq(formats.FORMAT_MACHO, formats.detectFormat(be(formats.MACHO_FAT_CIGAM)))
        eq(formats.FORMAT_MACHO, formats.detectFormat(be(formats.MACHO_FAT_MAGIC_64)))
        eq(formats.FORMAT_MACHO, formats.detectFormat(be(formats.MACHO_FAT_CIGAM_64)))
        eq(formats.FORMAT_PE, formats.detectFormat(byteArrayOf(0x4D, 0x5A, 0x00, 0x00)))
        eq(null, formats.detectFormat(byteArrayOf(0x00, 0x00, 0x00, 0x00)))
        eq(formats.FORMAT_ELF, formats.expectedFormatForHost("Linux"))
        eq(formats.FORMAT_MACHO, formats.expectedFormatForHost("Mac OS X"))
        eq(formats.FORMAT_PE, formats.expectedFormatForHost("Windows 11"))

        val profile = NativeImageReleaseProfile
        isTrue(profile.isKnownProfile(profile.PROFILE_DEFAULT), "default profile")
        isTrue(profile.isRelease(profile.PROFILE_RELEASE), "release profile")
        isTrue(!profile.isKnownProfile("debug"), "unknown profile")
        val flags = profile.sizeBuildArguments("/tmp/" + profile.BUILD_OUTPUT_JSON_FILE_NAME)
        isTrue(flags.contains("-O" + profile.SIZE_OPTIMIZATION_LEVEL), "has -Os")
        isTrue(flags.contains("--gc=" + profile.SERIAL_GC_NAME), "has serial gc")
        isTrue(flags.any { it.startsWith("-H:BuildOutputJSONFile=") }, "has build-output JSON")
        if (System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")) {
            eq("app.exe", imageFileNameForHost("app"))
        } else {
            eq("app", imageFileNameForHost("app"))
        }

        val dir = Files.createTempDirectory("native-release-verify-")
        try {
            val missing = dir.resolve("missing-image")
            fails("missing") { verify(missing, formats.FORMAT_ELF) }

            val empty = dir.resolve("empty")
            Files.createFile(empty)
            fails("empty") { verify(empty, formats.FORMAT_ELF) }

            val elfNoVersion = write(dir, "elf-no-version", be(formats.ELF_MAGIC), "no version here")
            fails("does not embed") { verify(elfNoVersion, formats.FORMAT_ELF) }

            val elfWrongFormat = write(dir, "elf-as-macho", be(formats.ELF_MAGIC), profile.PINNED_GRAALVM_CE_VERSION)
            fails("expects " + formats.FORMAT_MACHO) { verify(elfWrongFormat, formats.FORMAT_MACHO) }

            // The strings a real image of the pinned release embeds.
            val ce = profile.PINNED_GRAALVM_CE_VERSION
            val jdk = profile.PINNED_GRAALVM_JDK_VERSION
            val versioned = write(
                dir, "elf-versioned", be(formats.ELF_MAGIC), "com.oracle.svm.core.VM=GraalVM CE $ce+1.1\u0000$jdk\u0000",
            )
            NativeImageReleaseVerifier.verify(
                versioned, formats.FORMAT_ELF, ce, jdk, null, emptyList(), Duration.ofSeconds(1), runSmoke = false,
            )
            checks++

            // Another GraalVM release on the same JDK, and one whose version only starts or ends like the pin.
            val jdkOnly = write(dir, "elf-jdk-only", be(formats.ELF_MAGIC), "GraalVM CE 0.0.0+1.1\u0000$jdk\u0000")
            fails("pinned GraalVM version $ce") { verify(jdkOnly, formats.FORMAT_ELF) }
            for (other in listOf("${ce}0", "$ce.2", "1$ce", "1.$ce")) {
                val longer = write(dir, "elf-$other", be(formats.ELF_MAGIC), "GraalVM CE $other+1.1\u0000$jdk\u0000")
                fails("pinned GraalVM version $ce") { verify(longer, formats.FORMAT_ELF) }
            }
            val otherJdk = write(dir, "elf-other-jdk", be(formats.ELF_MAGIC), "GraalVM CE $ce+1.1\u0000${jdk}0\u0000")
            fails("pinned JDK version $jdk") { verify(otherJdk, formats.FORMAT_ELF) }

            // A version is found, and its neighbours are respected, wherever the 64KiB chunks split it.
            val chunk = NativeImageReleaseVerifier.SCAN_CHUNK_BYTES
            val split = dir.resolve("split")
            for (start in chunk - ce.length - 2..chunk + 2) {
                val filler = "x".repeat(start)
                for ((text, expected) in listOf(
                    ce to true, "$ce+1.1" to true, "${ce}0" to false, "$ce." to false, "1$ce" to false, "$ce.0 $ce" to true,
                )) {
                    Files.writeString(split, filler + text)
                    eq(expected, NativeImageReleaseVerifier.containsVersion(split, ce))
                }
            }
            Files.writeString(split, ce)
            isTrue(NativeImageReleaseVerifier.containsVersion(split, ce), "the version is the whole file")

            // Smoke: reuse a real host executable that exits 0. Format/version are tested separately.
            val echo = Path.of("/bin/echo")
            if (Files.isRegularFile(echo)) {
                NativeImageReleaseVerifier.runSmoke(echo, listOf("release-smoke"), Duration.ofSeconds(10))
                checks++
            }
            val sleep = Path.of("/bin/sleep")
            if (Files.isRegularFile(sleep)) {
                fails("timed out") { NativeImageReleaseVerifier.runSmoke(sleep, listOf("30"), Duration.ofSeconds(1)) }
            }

            // Toolchain check: a native-image that never exits must hit the timeout, not hang the build.
            if (Files.isRegularFile(Path.of("/bin/sh")) && !System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")) {
                val goodHome = fakeNativeImage(
                    dir.resolve("graal-good"), "echo 'native-image $jdk'; echo 'Substrate VM GraalVM CE $ce+1.1 (build $jdk+1, serial gc)'",
                )
                NativeImageReleaseVerifier.assertToolchainVersion(
                    goodHome, profile.PINNED_GRAALVM_CE_VERSION, profile.PINNED_GRAALVM_JDK_VERSION,
                )
                checks++
                val wrongHome = fakeNativeImage(dir.resolve("graal-wrong"), "echo 'native-image 0.0.0'")
                fails("does not mention") {
                    NativeImageReleaseVerifier.assertToolchainVersion(
                        wrongHome, profile.PINNED_GRAALVM_CE_VERSION, profile.PINNED_GRAALVM_JDK_VERSION,
                    )
                }
                val sameJdkHome = fakeNativeImage(
                    dir.resolve("graal-same-jdk"), "echo 'native-image $jdk'; echo 'Substrate VM GraalVM CE ${ce}0+1.1 (build $jdk+1, serial gc)'",
                )
                fails("pinned GraalVM version $ce") {
                    NativeImageReleaseVerifier.assertToolchainVersion(sameJdkHome, ce, jdk)
                }
                val hungHome = fakeNativeImage(dir.resolve("graal-hung"), "exec sleep 30")
                val started = System.nanoTime()
                fails("Timed out") {
                    NativeImageReleaseVerifier.assertToolchainVersion(
                        hungHome, profile.PINNED_GRAALVM_CE_VERSION, profile.PINNED_GRAALVM_JDK_VERSION,
                        Duration.ofSeconds(1),
                    )
                }
                isTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(20), "version check honours its timeout")
            }
        } finally {
            Files.walk(dir).use { walk ->
                walk.sorted(Comparator.reverseOrder()).forEach { path ->
                    try {
                        Files.deleteIfExists(path)
                    } catch (_: Exception) {
                    }
                }
            }
        }
        println("NativeImageReleaseVerifier: $checks checks passed")
    }
}
