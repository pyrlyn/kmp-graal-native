package dev.pyrlyn.kmpgraal.gradle

import dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityExtension
import dev.pyrlyn.kmpgraal.gradle.reachability.ReachabilityTasks
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.plugins.JavaApplication
import org.graalvm.buildtools.gradle.dsl.GraalVMExtension
import java.util.Locale

/** Wires a separate JVM launcher (or Java application) to Native Build Tools. */
class KmpGraalNativePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        // Applying Java/application in a KMP module conflicts with KMP's own JVM compilation model.
        if (project.pluginManager.hasPlugin("org.jetbrains.kotlin.multiplatform")) failKmp()
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") { failKmp() }
        project.pluginManager.apply("application")
        project.pluginManager.apply("org.graalvm.buildtools.native")

        val settings = project.extensions.create("kmpGraalNative", KmpGraalNativeExtension::class.java)
        settings.imageName.convention(project.name)
        settings.optimization.convention("default")
        settings.composeFeature.convention(true)
        settings.featureClass.convention(FEATURE)
        settings.profile.convention(NativeImageReleaseProfile.PROFILE_DEFAULT)
        settings.releaseSmokeTimeoutSeconds.convention(NativeImageReleaseProfile.DEFAULT_SMOKE_TIMEOUT_SECONDS)
        settings.expectedGraalVmVersion.convention(NativeImageReleaseProfile.PINNED_GRAALVM_CE_VERSION)

        val application = project.extensions.getByType(JavaApplication::class.java)
        application.mainClass.convention(settings.mainClass)

        val graal = project.extensions.getByType(GraalVMExtension::class.java)
        // Require an installed/pinned GraalVM; the plugin does not provision a toolchain.
        graal.toolchainDetection.set(false)
        graal.testSupport.convention(false)
        val binary = graal.binaries.named("main")
        binary.configure { options ->
            options.mainClass.convention(settings.mainClass)
            options.imageName.convention(settings.imageName)
            options.fallback.set(false)
            options.sharedLibrary.set(false)
        }

        ReachabilityTasks.registerInventory(project, "main", settings.composeFeature)
        // A nested extension keeps the reachability settings out of the stable top-level API surface.
        val reachability = (settings as ExtensionAware).extensions.create(ReachabilityExtension.NAME, ReachabilityExtension::class.java)
        ReachabilityTasks.registerPlan(project, "main", settings.composeFeature, reachability)

        project.afterEvaluate {
            val main = settings.mainClass.orNull
            if (main == null || !main.matches(Regex("[A-Za-z_\$][A-Za-z0-9_\$]*(\\.[A-Za-z_\$][A-Za-z0-9_\$]*)*"))) {
                throw GradleException("kmpGraalNative.mainClass must be a JVM binary class name.")
            }
            val image = settings.imageName.get()
            if (!image.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*"))) {
                throw GradleException("kmpGraalNative.imageName must be a single filename.")
            }
            val opt = settings.optimization.get()
            if (opt !in listOf("default", "0", "1", "2", "3")) {
                throw GradleException("kmpGraalNative.optimization must be default or 0–3.")
            }
            val profile = project.providers
                .gradleProperty(NativeImageReleaseProfile.PROFILE_PROPERTY)
                .orElse(settings.profile)
                .get()
            if (!NativeImageReleaseProfile.isKnownProfile(profile)) {
                throw GradleException("kmpGraalNative.profile must be default or release.")
            }
            val release = NativeImageReleaseProfile.isRelease(profile)
            val targetProject = settings.targetProject.orNull
            val target = settings.jvmTarget.orNull
            if ((targetProject == null) != (target == null)) {
                throw GradleException("Set both kmpGraalNative.targetProject and jvmTarget, or neither.")
            }
            if (target != null && targetProject != null) {
                if (!targetProject.startsWith(":") || targetProject == project.path ||
                    !target.matches(Regex("[A-Za-z][A-Za-z0-9_]*"))
                ) {
                    throw GradleException("Select a distinct KMP project path and exact JVM target name.")
                }
                // Explicit existing consumable JVM runtime variant, not the KMP metadata/root variant.
                val dependency = project.dependencies.project(
                    mapOf("path" to targetProject, "configuration" to target + "RuntimeElements"),
                )
                project.dependencies.add("implementation", dependency)
            }

            val compose = settings.composeFeature.get()
            val feature = settings.featureClass.get()
            if (compose && !feature.matches(Regex("[A-Za-z_\$][A-Za-z0-9_\$]*(\\.[A-Za-z_\$][A-Za-z0-9_\$]*)*"))) {
                throw GradleException("kmpGraalNative.featureClass must be a JVM binary class name.")
            }
            if (!compose && FEATURE != feature) {
                throw GradleException("A custom kmpGraalNative.featureClass requires composeFeature=true.")
            }
            if (compose) {
                project.dependencies.add("implementation", FEATURE_LIBRARY)
                project.dependencies.add("compileOnly", SDK)
            }

            // Validate rather than silently choosing one of two separately configured entry points.
            if (main != application.mainClass.get()) {
                throw GradleException("application.mainClass conflicts with kmpGraalNative.mainClass.")
            }
            if (graal.toolchainDetection.get()) {
                throw GradleException("Use a preinstalled GraalVM (GRAALVM_HOME); automatic toolchain detection is disabled.")
            }
            binary.configure { options ->
                if (options.fallback.get() || options.sharedLibrary.get()) {
                    throw GradleException("The kmpGraalNative integration builds a no-fallback executable only.")
                }
                if (main != options.mainClass.get() || image != options.imageName.get()) {
                    throw GradleException("graalvmNative mainClass/imageName conflict with kmpGraalNative.")
                }
                for (arg in options.buildArgs.get()) {
                    if (arg.startsWith("--features=") || arg == "--features" ||
                        arg.matches(Regex("-O.*")) || arg == "--fallback" || arg == "--shared"
                    ) {
                        throw GradleException("Configure Feature/optimization/executable settings through kmpGraalNative, not conflicting buildArgs: $arg")
                    }
                }
                if (compose) options.buildArgs.add("--features=$feature")
                if (release) {
                    // Release uses -Os and the safe size flags, and ignores optimization.
                    val json = project.layout.buildDirectory
                        .file("native/nativeCompile/" + NativeImageReleaseProfile.BUILD_OUTPUT_JSON_FILE_NAME)
                        .get().asFile.absolutePath
                    options.buildArgs.addAll(NativeImageReleaseProfile.sizeBuildArguments(json))
                } else if ("default" != opt) {
                    options.buildArgs.add("-O$opt")
                }
                options.buildArgs.add("--no-fallback")
            }

            if (release) {
                val imageFileName = imageFileNameForHost(image)
                val verify = project.tasks.register(
                    NativeImageReleaseProfile.VERIFY_TASK_NAME,
                    VerifyNativeReleaseImage::class.java,
                ) { task ->
                    task.imageFile.set(project.layout.buildDirectory.file("native/nativeCompile/$imageFileName"))
                    task.expectedFormat.set(NativeImageBinaryFormats.expectedFormatForHost(System.getProperty("os.name")))
                    task.pinnedGraalVmCeVersion.set(settings.expectedGraalVmVersion)
                    task.smokeArguments.set(settings.releaseSmokeArguments)
                    task.smokeTimeoutSeconds.set(settings.releaseSmokeTimeoutSeconds)
                    task.graalVmHome.set(project.providers.environmentVariable("GRAALVM_HOME"))
                    task.dependsOn("nativeCompile")
                }
                project.tasks.named("nativeCompile").configure { task -> task.finalizedBy(verify) }
            }
        }
    }

    companion object {
        private const val FEATURE = "dev.pyrlyn.kmpgraal.ComposeNativeImageFeature"
        const val FEATURE_LIBRARY = LibraryCoordinates.FEATURE_LIBRARY
        const val SDK = LibraryCoordinates.SDK
    }
}

private fun failKmp(): Nothing {
    throw GradleException("Apply dev.pyrlyn.kmp-graal-native in a separate JVM launcher module, then select the KMP JVM target explicitly.")
}

internal fun imageFileNameForHost(imageName: String): String {
    val os = System.getProperty("os.name", "").lowercase(Locale.ROOT)
    return if (os.contains("windows")) "$imageName.exe" else imageName
}
