package dev.pyrlyn.kmpgraal.gradle;

import java.time.Duration;
import java.util.List;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.DisableCachingByDefault;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/** Verifies a release-profile Native Image after {@code nativeCompile}. */
@DisableCachingByDefault(because = "Smoke-runs the release executable; the result must not be loaded from the build cache.")
public abstract class VerifyNativeReleaseImage extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getImageFile();

    @Input
    public abstract Property<String> getExpectedFormat();

    @Input
    public abstract Property<String> getPinnedGraalVmCeVersion();

    @Input
    public abstract Property<String> getPinnedGraalVmJdkVersion();

    @Input
    @Optional
    public abstract Property<String> getGraalVmHome();

    @Input
    public abstract ListProperty<String> getSmokeArguments();

    @Input
    public abstract Property<Integer> getSmokeTimeoutSeconds();

    public VerifyNativeReleaseImage() {
        setDescription("Verify the release Native Image executable, format, GraalVM pin and smoke run.");
        setGroup("build");
        getPinnedGraalVmCeVersion().convention(NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION);
        getPinnedGraalVmJdkVersion().convention(NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION);
        getSmokeTimeoutSeconds().convention(NativeImageReleaseProfile.DEFAULT_SMOKE_TIMEOUT_SECONDS);
    }

    @TaskAction
    public void verify() {
        var image = getImageFile().get().getAsFile().toPath();
        var homeValue = getGraalVmHome().getOrNull();
        var home = (homeValue == null || homeValue.isBlank()) ? null : java.nio.file.Path.of(homeValue);
        try {
            NativeImageReleaseVerifier.verify(
                image,
                getExpectedFormat().get(),
                getPinnedGraalVmCeVersion().get(),
                getPinnedGraalVmJdkVersion().get(),
                home,
                getSmokeArguments().getOrElse(List.of()),
                Duration.ofSeconds(getSmokeTimeoutSeconds().get())
            );
        } catch (Exception ex) {
            throw new GradleException(ex.getMessage(), ex);
        }
    }
}
