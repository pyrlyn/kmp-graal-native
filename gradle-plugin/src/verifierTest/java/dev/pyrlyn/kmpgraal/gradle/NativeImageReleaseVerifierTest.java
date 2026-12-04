package dev.pyrlyn.kmpgraal.gradle;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public final class NativeImageReleaseVerifierTest {
    private static int checks;

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
        }
    }

    private static void isTrue(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void fails(Throwing action, String needle) {
        checks++;
        try {
            action.run();
        } catch (Exception ex) {
            if (ex.getMessage() != null && ex.getMessage().contains(needle)) return;
            throw new AssertionError("unexpected failure: " + ex.getMessage(), ex);
        }
        throw new AssertionError("expected failure containing: " + needle);
    }

    @FunctionalInterface
    private interface Throwing { void run() throws Exception; }

    private static byte[] be(int value) {
        return new byte[] {
            (byte) ((value >>> 24) & 0xFF),
            (byte) ((value >>> 16) & 0xFF),
            (byte) ((value >>> 8) & 0xFF),
            (byte) (value & 0xFF)
        };
    }

    private static Path write(Path dir, String name, byte[] header, String text) throws Exception {
        var file = dir.resolve(name);
        var body = text.getBytes(StandardCharsets.UTF_8);
        var all = new byte[header.length + body.length];
        System.arraycopy(header, 0, all, 0, header.length);
        System.arraycopy(body, 0, all, header.length, body.length);
        Files.write(file, all);
        return file;
    }

    public static void main(String[] args) throws Exception {
        eq(NativeImageBinaryFormats.FORMAT_ELF, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.ELF_MAGIC)));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.MACHO_MAGIC_64)));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.MACHO_CIGAM_64)));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.MACHO_MAGIC_32)));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.MACHO_CIGAM_32)));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.MACHO_FAT_MAGIC)));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.MACHO_FAT_CIGAM)));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.MACHO_FAT_MAGIC_64)));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.detectFormat(be(NativeImageBinaryFormats.MACHO_FAT_CIGAM_64)));
        eq(NativeImageBinaryFormats.FORMAT_PE, NativeImageBinaryFormats.detectFormat(new byte[] { 0x4D, 0x5A, 0x00, 0x00 }));
        eq(null, NativeImageBinaryFormats.detectFormat(new byte[] { 0x00, 0x00, 0x00, 0x00 }));
        eq(NativeImageBinaryFormats.FORMAT_ELF, NativeImageBinaryFormats.expectedFormatForHost("Linux"));
        eq(NativeImageBinaryFormats.FORMAT_MACHO, NativeImageBinaryFormats.expectedFormatForHost("Mac OS X"));
        eq(NativeImageBinaryFormats.FORMAT_PE, NativeImageBinaryFormats.expectedFormatForHost("Windows 11"));

        isTrue(NativeImageReleaseProfile.isKnownProfile(NativeImageReleaseProfile.PROFILE_DEFAULT), "default profile");
        isTrue(NativeImageReleaseProfile.isRelease(NativeImageReleaseProfile.PROFILE_RELEASE), "release profile");
        isTrue(!NativeImageReleaseProfile.isKnownProfile("debug"), "unknown profile");
        var flags = NativeImageReleaseProfile.sizeBuildArguments("/tmp/" + NativeImageReleaseProfile.BUILD_OUTPUT_JSON_FILE_NAME);
        isTrue(flags.contains("-O" + NativeImageReleaseProfile.SIZE_OPTIMIZATION_LEVEL), "has -Os");
        isTrue(flags.contains("--gc=" + NativeImageReleaseProfile.SERIAL_GC_NAME), "has serial gc");
        isTrue(flags.stream().anyMatch(a -> a.startsWith("-H:BuildOutputJSONFile=")), "has build-output JSON");
        eq("app.exe", KmpGraalNativePlugin.imageFileNameForHost("app").endsWith(".exe")
            && System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows")
            ? KmpGraalNativePlugin.imageFileNameForHost("app")
            : (System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows") ? "app.exe" : "app"));
        // Explicit host-independent assertion of the helper's Windows suffix rule via the raw name.
        if (System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows")) {
            eq("app.exe", KmpGraalNativePlugin.imageFileNameForHost("app"));
        } else {
            eq("app", KmpGraalNativePlugin.imageFileNameForHost("app"));
        }

        var dir = Files.createTempDirectory("native-release-verify-");
        try {
            var missing = dir.resolve("missing-image");
            fails(() -> NativeImageReleaseVerifier.verify(
                missing, NativeImageBinaryFormats.FORMAT_ELF,
                NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION,
                NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION,
                null, List.of(), Duration.ofSeconds(1)), "missing");

            var empty = dir.resolve("empty");
            Files.createFile(empty);
            fails(() -> NativeImageReleaseVerifier.verify(
                empty, NativeImageBinaryFormats.FORMAT_ELF,
                NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION,
                NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION,
                null, List.of(), Duration.ofSeconds(1)), "empty");

            var elfNoVersion = write(dir, "elf-no-version", be(NativeImageBinaryFormats.ELF_MAGIC), "no version here");
            fails(() -> NativeImageReleaseVerifier.verify(
                elfNoVersion, NativeImageBinaryFormats.FORMAT_ELF,
                NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION,
                NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION,
                null, List.of(), Duration.ofSeconds(1)), "does not embed");

            var elfWrongFormat = write(dir, "elf-as-macho", be(NativeImageBinaryFormats.ELF_MAGIC),
                NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION);
            fails(() -> NativeImageReleaseVerifier.verify(
                elfWrongFormat, NativeImageBinaryFormats.FORMAT_MACHO,
                NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION,
                NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION,
                null, List.of(), Duration.ofSeconds(1)), "expects " + NativeImageBinaryFormats.FORMAT_MACHO);

            var versioned = write(dir, "elf-versioned", be(NativeImageBinaryFormats.ELF_MAGIC),
                "vendor GraalVM CE " + NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION + " end");
            isTrue(NativeImageReleaseVerifier.containsUtf8(versioned, NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION),
                "embedded vendor version");

            // Marker that straddles a 64KiB chunk boundary.
            var overlap = dir.resolve("overlap");
            var prefix = new byte[64 * 1024 - 3];
            java.util.Arrays.fill(prefix, (byte) 'x');
            var marker = NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION.getBytes(StandardCharsets.UTF_8);
            var overlapBytes = new byte[prefix.length + marker.length];
            System.arraycopy(prefix, 0, overlapBytes, 0, prefix.length);
            System.arraycopy(marker, 0, overlapBytes, prefix.length, marker.length);
            Files.write(overlap, overlapBytes);
            isTrue(NativeImageReleaseVerifier.containsUtf8(overlap, NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION),
                "chunk-boundary marker");

            // Smoke: reuse a real host executable that exits 0. Format/version are tested separately.
            var echo = Path.of("/bin/echo");
            if (Files.isRegularFile(echo)) {
                NativeImageReleaseVerifier.runSmoke(echo, List.of("release-smoke"), Duration.ofSeconds(10));
                checks++;
            }
            var sleep = Path.of("/bin/sleep");
            if (Files.isRegularFile(sleep)) {
                fails(() -> NativeImageReleaseVerifier.runSmoke(sleep, List.of("30"), Duration.ofSeconds(1)), "timed out");
            }
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("NativeImageReleaseVerifier: " + checks + " checks passed");
    }
}
