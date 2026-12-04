package dev.pyrlyn.kmpgraal.gradle;

import java.util.List;
import java.util.Objects;

/**
 * Named constants and the safe size-oriented Native Image flags used by the release profile.
 * Default and debug builds do not use these flags.
 */
public final class NativeImageReleaseProfile {
    /** Gradle property that overrides {@code kmpGraalNative.profile} for CI. */
    public static final String PROFILE_PROPERTY = "kmpGraalNativeProfile";
    /** Sample {@code native-image} module property, independent of the plugin extension. */
    public static final String SAMPLE_PROFILE_PROPERTY = "niProfile";

    public static final String PROFILE_DEFAULT = "default";
    public static final String PROFILE_RELEASE = "release";

    /** GraalVM {@code -O} value that optimizes for size ({@code -Os}). */
    public static final String SIZE_OPTIMIZATION_LEVEL = "s";
    public static final String SERIAL_GC_NAME = "serial";
    public static final String GENERATE_DEBUG_INFO_DISABLED = "0";
    public static final String BUILD_OUTPUT_JSON_FILE_NAME = "native-image-build-output.json";
    public static final String SAMPLE_RELEASE_IMAGE_NAME = "chat-native-release";
    public static final String VERIFY_TASK_NAME = "verifyNativeRelease";

    /**
     * Vendor version of the pinned GraalVM CE (mise.toml {@code GRAALVM_CE_RELEASE_TAG}
     * without the {@code graal-} prefix).
     */
    public static final String PINNED_GRAALVM_CE_VERSION = "25.4.4.1.1";
    /** JDK version printed by {@code native-image --version} for that pin. */
    public static final String PINNED_GRAALVM_JDK_VERSION = "25.0.4.1.1";

    public static final int DEFAULT_SMOKE_TIMEOUT_SECONDS = 120;

    private NativeImageReleaseProfile() {}

    public static boolean isKnownProfile(String profile) {
        return PROFILE_DEFAULT.equals(profile) || PROFILE_RELEASE.equals(profile);
    }

    public static boolean isRelease(String profile) {
        return PROFILE_RELEASE.equals(profile);
    }

    /**
     * Safe size flags verified against GraalVM CE 25.4.4.1.1 {@code native-image --help}
     * and {@code --expert-options-all}.
     */
    public static List<String> sizeBuildArguments(String buildOutputJsonPath) {
        Objects.requireNonNull(buildOutputJsonPath, "buildOutputJsonPath");
        return List.of(
            "-O" + SIZE_OPTIMIZATION_LEVEL,
            "-H:GenerateDebugInfo=" + GENERATE_DEBUG_INFO_DISABLED,
            // -H:+StripDebugInfo is rejected on macOS in GraalVM CE 25.4.4.1.1.
            "-H:+RemoveUnusedSymbols",
            "-H:+DeleteLocalSymbols",
            "-H:-IncludeAllLocales",
            "-H:-AddAllCharsets",
            "--gc=" + SERIAL_GC_NAME,
            "-H:+ReduceImplicitExceptionStackTraceInformation",
            "-H:+UnlockExperimentalVMOptions",
            "-H:BuildOutputJSONFile=" + buildOutputJsonPath
        );
    }
}
