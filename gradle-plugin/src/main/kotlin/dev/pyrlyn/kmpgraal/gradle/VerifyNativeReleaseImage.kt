package dev.pyrlyn.kmpgraal.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Path
import java.time.Duration

/** Verifies a release-profile Native Image after `nativeCompile`. */
@DisableCachingByDefault(because = "Smoke-runs the release executable; the result must not be loaded from the build cache.")
abstract class VerifyNativeReleaseImage : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val imageFile: RegularFileProperty

    @get:Input
    abstract val expectedFormat: Property<String>

    @get:Input
    abstract val pinnedGraalVmCeVersion: Property<String>

    @get:Input
    abstract val pinnedGraalVmJdkVersion: Property<String>

    @get:Input
    @get:Optional
    abstract val graalVmHome: Property<String>

    @get:Input
    abstract val smokeArguments: ListProperty<String>

    @get:Input
    abstract val smokeTimeoutSeconds: Property<Int>

    init {
        description = "Verify the release Native Image executable, format, GraalVM pin and smoke run."
        group = "build"
        pinnedGraalVmCeVersion.convention(NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION)
        pinnedGraalVmJdkVersion.convention(NativeImageReleaseProfile.PINNED_GRAALVM_JDK_VERSION)
        smokeTimeoutSeconds.convention(NativeImageReleaseProfile.DEFAULT_SMOKE_TIMEOUT_SECONDS)
    }

    @TaskAction
    fun verify() {
        val image = imageFile.get().asFile.toPath()
        val homeValue = graalVmHome.orNull
        val home = if (homeValue == null || homeValue.isBlank()) null else Path.of(homeValue)
        try {
            NativeImageReleaseVerifier.verify(
                image,
                expectedFormat.get(),
                pinnedGraalVmCeVersion.get(),
                pinnedGraalVmJdkVersion.get(),
                home,
                smokeArguments.getOrElse(emptyList()),
                Duration.ofSeconds(smokeTimeoutSeconds.get().toLong()),
            )
        } catch (ex: Exception) {
            // GradleException takes a non-null message; a null one only ever carried no information.
            throw GradleException(ex.message.orEmpty(), ex)
        }
    }
}
