package dev.pyrlyn.kmpgraal.gradle;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/** Settings for a JVM application/launcher module, not a new KMP target. */
public abstract class KmpGraalNativeExtension {
    /** Fully qualified JVM entry point class. Required. */
    public abstract Property<String> getMainClass();
    /** Native executable filename, without platform extension. Defaults to project name. */
    public abstract Property<String> getImageName();
    /** GraalVM optimization: default, 0, 1, 2, or 3. */
    public abstract Property<String> getOptimization();
    /** Optional KMP project path, e.g. :shared. Must be supplied with jvmTarget. */
    public abstract Property<String> getTargetProject();
    /** Exact existing Kotlin JVM target name, e.g. desktopEngine. */
    public abstract Property<String> getJvmTarget();
    /** Hosted Feature class; application may subclass the supplied library feature. */
    public abstract Property<String> getFeatureClass();
    /** Include the Compose/Skiko hosted library. Defaults true. */
    public abstract Property<Boolean> getComposeFeature();
    /**
     * Build profile: {@code default} (unchanged flags) or {@code release} (safe size flags).
     * Defaults to default. A CI job may override this with the {@code kmpGraalNativeProfile} property.
     */
    public abstract Property<String> getProfile();
    /** Arguments passed to the release executable during post-build verification. */
    public abstract ListProperty<String> getReleaseSmokeArguments();
    /** Timeout in seconds for the release smoke run. */
    public abstract Property<Integer> getReleaseSmokeTimeoutSeconds();
    /** GraalVM CE vendor version expected to be embedded in the release image. */
    public abstract Property<String> getExpectedGraalVmVersion();
}

