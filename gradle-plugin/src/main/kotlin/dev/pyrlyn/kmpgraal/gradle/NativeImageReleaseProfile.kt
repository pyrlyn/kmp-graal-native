package dev.pyrlyn.kmpgraal.gradle

/**
 * Named constants and the safe size-oriented Native Image flags used by the release profile.
 * Default and debug builds do not use these flags.
 */
object NativeImageReleaseProfile {
    /** Gradle property that overrides `kmpGraalNative.profile` for CI. */
    const val PROFILE_PROPERTY: String = "kmpGraalNativeProfile"

    /** Sample `native-image` module property, independent of the plugin extension. */
    const val SAMPLE_PROFILE_PROPERTY: String = "niProfile"

    const val PROFILE_DEFAULT: String = "default"
    const val PROFILE_RELEASE: String = "release"

    /** GraalVM `-O` value that optimizes for size (`-Os`). */
    const val SIZE_OPTIMIZATION_LEVEL: String = "s"
    const val SERIAL_GC_NAME: String = "serial"
    const val GENERATE_DEBUG_INFO_DISABLED: String = "0"
    const val BUILD_OUTPUT_JSON_FILE_NAME: String = "native-image-build-output.json"
    const val SAMPLE_RELEASE_IMAGE_NAME: String = "chat-native-release"
    const val VERIFY_TASK_NAME: String = "verifyNativeRelease"

    /**
     * Vendor version of the pinned GraalVM CE (mise.toml `GRAALVM_CE_RELEASE_TAG`
     * without the `graal-` prefix).
     */
    const val PINNED_GRAALVM_CE_VERSION: String = "25.4.4.1.1"

    /** JDK version printed by `native-image --version` for that pin. */
    const val PINNED_GRAALVM_JDK_VERSION: String = "25.0.4.1.1"

    const val DEFAULT_SMOKE_TIMEOUT_SECONDS: Int = 120

    @JvmStatic
    fun isKnownProfile(profile: String?): Boolean = PROFILE_DEFAULT == profile || PROFILE_RELEASE == profile

    @JvmStatic
    fun isRelease(profile: String?): Boolean = PROFILE_RELEASE == profile

    /**
     * Safe size flags verified against GraalVM CE 25.4.4.1.1 `native-image --help`
     * and `--expert-options-all`.
     */
    @JvmStatic
    fun sizeBuildArguments(buildOutputJsonPath: String): List<String> = listOf(
        "-O$SIZE_OPTIMIZATION_LEVEL",
        "-H:GenerateDebugInfo=$GENERATE_DEBUG_INFO_DISABLED",
        // -H:+StripDebugInfo is rejected on macOS in GraalVM CE 25.4.4.1.1.
        "-H:+RemoveUnusedSymbols",
        "-H:+DeleteLocalSymbols",
        "-H:-IncludeAllLocales",
        "-H:-AddAllCharsets",
        "--gc=$SERIAL_GC_NAME",
        "-H:+ReduceImplicitExceptionStackTraceInformation",
        "-H:+UnlockExperimentalVMOptions",
        "-H:BuildOutputJSONFile=$buildOutputJsonPath",
    )
}
