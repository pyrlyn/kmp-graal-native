package dev.pyrlyn.kmpgraal.gradle;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Post-build checks for a release Native Image executable.
 *
 * <p>GraalVM version is confirmed in two ways, both without the {@code strings} tool:
 * <ol>
 *   <li>The preferred check scans the executable bytes for the UTF-8 encoding of the
 *       pinned GraalVM CE vendor version and the matching JDK version
 *       ({@link NativeImageReleaseProfile#PINNED_GRAALVM_CE_VERSION},
 *       {@link NativeImageReleaseProfile#PINNED_GRAALVM_JDK_VERSION}). SubstrateVM
 *       embeds the vendor string in the image heap, so this inspects the binary itself.</li>
 *   <li>If {@code GRAALVM_HOME} is set, {@code $GRAALVM_HOME/bin/native-image --version}
 *       must also mention the same pin, so a mismatched toolchain cannot slip through
 *       if the embedded marker were ever absent.</li>
 * </ol>
 * The HTML {@code --emit build-report} / {@code -H:+BuildReport} output is not used:
 * it is not present in GraalVM Community Edition 25.4.4.1.1. The experimental
 * {@code -H:BuildOutputJSONFile} report is written next to the image for size
 * measurement, but is not the source of truth for the version check.
 */
public final class NativeImageReleaseVerifier {
    public static final int HEADER_BYTES_TO_READ = 16;
    /** Chunk size when scanning the executable for the embedded GraalVM version. */
    static final int SCAN_CHUNK_BYTES = 64 * 1024;
    /** Upper bound for {@code native-image --version} when reading the toolchain pin. */
    static final long TOOLCHAIN_VERSION_TIMEOUT_SECONDS = 30;
    /** CLI flag for {@link #main} to skip the smoke run after format and version checks. */
    public static final String SKIP_SMOKE_ARGUMENT = "--skip-smoke";

    private NativeImageReleaseVerifier() {}

    public static void verify(
        Path imageFile,
        String expectedFormat,
        String pinnedCeVersion,
        String pinnedJdkVersion,
        Path graalVmHome,
        List<String> smokeArguments,
        Duration smokeTimeout,
        boolean runSmoke
    ) throws IOException, InterruptedException {
        if (imageFile == null || !Files.isRegularFile(imageFile)) {
            throw new IllegalStateException("Release native image is missing: " + imageFile);
        }
        long size = Files.size(imageFile);
        if (size <= 0) {
            throw new IllegalStateException("Release native image is empty: " + imageFile);
        }
        byte[] header = readPrefix(imageFile, HEADER_BYTES_TO_READ);
        String actualFormat = NativeImageBinaryFormats.detectFormat(header);
        if (actualFormat == null) {
            throw new IllegalStateException(
                "Release native image is not a recognized executable (expected " + expectedFormat + "): " + imageFile);
        }
        if (!expectedFormat.equals(actualFormat)) {
            throw new IllegalStateException(
                "Release native image format is " + actualFormat + " but this host expects " + expectedFormat + ": " + imageFile);
        }
        if (!containsUtf8(imageFile, pinnedCeVersion) && !containsUtf8(imageFile, pinnedJdkVersion)) {
            throw new IllegalStateException(
                "Release native image does not embed the pinned GraalVM version ("
                    + pinnedCeVersion + " or " + pinnedJdkVersion + "): " + imageFile);
        }
        if (graalVmHome != null) {
            assertToolchainVersion(graalVmHome, pinnedCeVersion, pinnedJdkVersion);
        }
        if (runSmoke) {
            runSmoke(imageFile, smokeArguments, smokeTimeout);
        }
    }

    public static void verify(
        Path imageFile,
        String expectedFormat,
        String pinnedCeVersion,
        String pinnedJdkVersion,
        Path graalVmHome,
        List<String> smokeArguments,
        Duration smokeTimeout
    ) throws IOException, InterruptedException {
        verify(imageFile, expectedFormat, pinnedCeVersion, pinnedJdkVersion, graalVmHome, smokeArguments, smokeTimeout, true);
    }

    static byte[] readPrefix(Path file, int length) throws IOException {
        try (var in = Files.newInputStream(file)) {
            return in.readNBytes(length);
        }
    }

    static boolean containsUtf8(Path file, String marker) throws IOException {
        byte[] needle = marker.getBytes(StandardCharsets.UTF_8);
        if (needle.length == 0) return false;
        // Stream in overlapping chunks so a marker that spans a boundary is still found.
        int overlap = needle.length - 1;
        byte[] previousTail = new byte[0];
        try (var in = Files.newInputStream(file)) {
            byte[] buffer = new byte[SCAN_CHUNK_BYTES];
            int read;
            while ((read = in.read(buffer)) != -1) {
                byte[] window = new byte[previousTail.length + read];
                System.arraycopy(previousTail, 0, window, 0, previousTail.length);
                System.arraycopy(buffer, 0, window, previousTail.length, read);
                if (indexOf(window, needle) >= 0) return true;
                int tail = Math.min(overlap, window.length);
                previousTail = new byte[tail];
                System.arraycopy(window, window.length - tail, previousTail, 0, tail);
            }
        }
        return false;
    }

    static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    static void assertToolchainVersion(Path graalVmHome, String pinnedCeVersion, String pinnedJdkVersion)
        throws IOException, InterruptedException {
        Path nativeImage = graalVmHome.resolve("bin").resolve(nativeImageExecutableName());
        if (!Files.isRegularFile(nativeImage)) {
            throw new IllegalStateException("GRAALVM_HOME does not contain native-image: " + nativeImage);
        }
        var process = new ProcessBuilder(nativeImage.toString(), "--version")
            .redirectErrorStream(true)
            .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(TOOLCHAIN_VERSION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Timed out reading native-image --version from " + nativeImage);
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException("native-image --version failed: " + output);
        }
        if (!output.contains(pinnedCeVersion) && !output.contains(pinnedJdkVersion)) {
            throw new IllegalStateException(
                "GRAALVM_HOME native-image --version does not mention the pinned version "
                    + pinnedCeVersion + " or " + pinnedJdkVersion + ":\n" + output);
        }
    }

    static String nativeImageExecutableName() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(java.util.Locale.ROOT).contains("windows") ? "native-image.cmd" : "native-image";
    }

    static void runSmoke(Path imageFile, List<String> smokeArguments, Duration smokeTimeout)
        throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(imageFile.toAbsolutePath().toString());
        if (smokeArguments != null) command.addAll(smokeArguments);
        // Redirect output to a file so a chatty offscreen render cannot fill the pipe and deadlock.
        Path log = Files.createTempFile("native-release-smoke-", ".log");
        try {
            var process = new ProcessBuilder(command)
                .directory(imageFile.toAbsolutePath().getParent().toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
            long millis = Math.max(1, smokeTimeout.toMillis());
            if (!process.waitFor(millis, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                process.waitFor();
                throw new IllegalStateException(
                    "Release smoke command timed out after " + smokeTimeout.toSeconds() + "s: " + command);
            }
            String output = Files.readString(log);
            if (process.exitValue() != 0) {
                throw new IllegalStateException(
                    "Release smoke command exited " + process.exitValue() + ": " + command + "\n" + output);
            }
        } finally {
            Files.deleteIfExists(log);
        }
    }

    /** Command-line entry used by the chat sample's release smoke, without applying the plugin. */
    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException(
                "Usage: NativeImageReleaseVerifier [" + SKIP_SMOKE_ARGUMENT + "] <image> [smoke-arg...]");
        }
        int index = 0;
        boolean runSmoke = true;
        if (SKIP_SMOKE_ARGUMENT.equals(args[0])) {
            runSmoke = false;
            index = 1;
        }
        if (args.length <= index) {
            throw new IllegalArgumentException(
                "Usage: NativeImageReleaseVerifier [" + SKIP_SMOKE_ARGUMENT + "] <image> [smoke-arg...]");
        }
        Path image = Path.of(args[index]);
        List<String> smoke = List.of(args).subList(index + 1, args.length);
        Path home = System.getenv("GRAALVM_HOME") == null ? null : Path.of(System.getenv("GRAALVM_HOME"));
        verify(
            image,
            NativeImageBinaryFormats.expectedFormatForHost(System.getProperty("os.name")),
            NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION,
            NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION,
            home,
            smoke,
            Duration.ofSeconds(NativeImageReleaseProfile.DEFAULT_SMOKE_TIMEOUT_SECONDS),
            runSmoke
        );
        System.out.println("PASS: release native image verification " + image.toAbsolutePath());
    }
}
