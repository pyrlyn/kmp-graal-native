package dev.pyrlyn.kmpgraal.gradle

import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

/** Settings for a JVM application/launcher module, not a new KMP target. */
abstract class KmpGraalNativeExtension {
    /** Fully qualified JVM entry point class. Required. */
    abstract val mainClass: Property<String>

    /** Native executable filename, without platform extension. Defaults to project name. */
    abstract val imageName: Property<String>

    /** GraalVM optimization: default, 0, 1, 2, or 3. */
    abstract val optimization: Property<String>

    /** Optional KMP project path, e.g. :shared. Must be supplied with jvmTarget. */
    abstract val targetProject: Property<String>

    /** Exact existing Kotlin JVM target name, e.g. desktopEngine. */
    abstract val jvmTarget: Property<String>

    /** Hosted Feature class; application may subclass the supplied library feature. */
    abstract val featureClass: Property<String>

    /** Include the Compose/Skiko hosted library. Defaults true. */
    abstract val composeFeature: Property<Boolean>

    /**
     * Build profile: `default` (unchanged flags) or `release` (safe size flags).
     * Defaults to default. A CI job may override this with the `kmpGraalNativeProfile` property.
     */
    abstract val profile: Property<String>

    /** Arguments passed to the release executable during post-build verification. */
    abstract val releaseSmokeArguments: ListProperty<String>

    /** Timeout in seconds for the release smoke run. */
    abstract val releaseSmokeTimeoutSeconds: Property<Int>

    /** GraalVM CE vendor version expected to be embedded in the release image. */
    abstract val expectedGraalVmVersion: Property<String>
}
