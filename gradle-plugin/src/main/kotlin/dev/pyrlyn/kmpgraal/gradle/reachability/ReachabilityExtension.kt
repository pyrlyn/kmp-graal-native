package dev.pyrlyn.kmpgraal.gradle.reachability

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property

/** `kmpGraalNative { reachability { ... } }`: how registrations of the image are planned. */
abstract class ReachabilityExtension {
    /**
     * `compatibility` (default) builds the image exactly as without a plan; `audit`
     * also reports what exact contracts would replace; `optimized` applies them. The Gradle
     * property `kmpGraalNative.reachability.mode` overrides this value.
     */
    abstract val mode: Property<String>

    /** Exact access contracts of the application, in addition to the profiles shipped with the plugin. */
    abstract val contracts: ConfigurableFileCollection

    /** Consider the versioned profiles shipped with the plugin. Defaults to true. */
    abstract val bundledProfiles: Property<Boolean>

    /**
     * Fail the image build when an applied contract does not match the image, instead of keeping
     * the blanket registration with a diagnostic. Defaults to false.
     */
    abstract val failOnMismatch: Property<Boolean>

    companion object {
        const val NAME = "reachability"
    }
}
