package dev.pyrlyn.kmpgraal.gradle.reachability;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.provider.Property;

/** {@code kmpGraalNative { reachability { ... } }}: how registrations of the image are planned. */
public abstract class ReachabilityExtension {
    public static final String NAME = "reachability";

    /**
     * {@code compatibility} (default) builds the image exactly as without a plan; {@code audit}
     * also reports what exact contracts would replace; {@code optimized} applies them. The Gradle
     * property {@code kmpGraalNative.reachability.mode} overrides this value.
     */
    public abstract Property<String> getMode();

    /** Exact access contracts of the application, in addition to the profiles shipped with the plugin. */
    public abstract ConfigurableFileCollection getContracts();

    /** Consider the versioned profiles shipped with the plugin. Defaults to true. */
    public abstract Property<Boolean> getBundledProfiles();

    /**
     * Fail the image build when an applied contract does not match the image, instead of keeping
     * the blanket registration with a diagnostic. Defaults to false.
     */
    public abstract Property<Boolean> getFailOnMismatch();
}
