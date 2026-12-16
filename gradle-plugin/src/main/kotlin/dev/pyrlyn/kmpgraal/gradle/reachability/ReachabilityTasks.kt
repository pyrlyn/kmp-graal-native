package dev.pyrlyn.kmpgraal.gradle.reachability

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar
import org.graalvm.buildtools.gradle.dsl.GraalVMExtension
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.util.Properties

/**
 * Registers the reachability tasks for one Native Build Tools binary. The convention plugin uses
 * it, and a build that configures Native Build Tools directly can call it too, so both describe
 * their image with the same inventory.
 */
object ReachabilityTasks {
    const val INVENTORY_TASK = "kmpGraalNativeInventory"

    /** Gradle property: registration report written by the hosted Feature in an image build. */
    const val FEATURE_REPORT_PROPERTY = "kmpGraalNative.featureReport"

    /** Gradle property: Native Image build-output JSON of the same image build. */
    const val BUILD_OUTPUT_PROPERTY = "kmpGraalNative.buildOutput"
    const val PLAN_TASK = "kmpGraalNativePlan"

    /** Gradle property: inventory JSON the plan uses to list the rules it replaces. */
    const val INVENTORY_PROPERTY = "kmpGraalNative.inventory"

    /**
     * Gradle property that overrides `reachability.mode` of the build script, so any build can
     * be returned to compatibility, or audited, from the command line without editing it.
     */
    const val MODE_PROPERTY = "kmpGraalNative.reachability.mode"

    private const val GROUP = "kmp graal native"
    private const val UNKNOWN = Inventory.UNKNOWN

    /**
     * @param binaryName     Native Build Tools binary, normally `main`
     * @param featureEnabled whether the hosted Compose Feature is part of that image build
     */
    @JvmStatic
    fun registerInventory(
        project: Project,
        binaryName: String,
        featureEnabled: Provider<Boolean>,
    ): TaskProvider<ReachabilityInventoryTask> {
        val graal = project.extensions.getByType(GraalVMExtension::class.java)
        val binary = graal.binaries.named(binaryName)
        val providers = project.providers
        val layout = project.layout
        // Absent means UNKNOWN, never the JDK that happens to run Gradle.
        val release = Targets.release(project)
        return project.tasks.register(INVENTORY_TASK, ReachabilityInventoryTask::class.java) { task ->
            task.group = GROUP
            task.description = "Reports classpath entries and every Native Image registration rule with its origin."
            task.imageClasspath.from(binary.map { options -> options.classpath })
            task.classpathOrder.set(
                providers.provider { binary.get().classpath.files.map { it.name } },
            )
            val configuration = if (project.configurations.findByName("nativeImageClasspath") != null) {
                project.configurations.getByName("nativeImageClasspath")
            } else {
                project.configurations.getByName("runtimeClasspath")
            }
            task.coordinates.addAll(
                configuration.incoming.artifacts.resolvedArtifacts.map { artifacts ->
                    artifacts.map { artifact -> artifact.file.name + "=" + artifact.id.componentIdentifier.displayName }
                },
            )
            if (project.tasks.names.contains("jar")) {
                task.coordinates.add(
                    project.tasks.named("jar", Jar::class.java)
                        .flatMap { it.archiveFileName }.map { name -> "$name=project '${project.path}'" },
                )
            }
            task.configurationDirectories.from(binary.map { options -> options.configurationFileDirectories })
            task.javaRelease.set(release.map { properties -> Targets.javaFeatureVersion(properties.getProperty("JAVA_VERSION")) })
            task.target.put("os", Targets.operatingSystem(System.getProperty("os.name")))
            task.target.put("arch", Targets.architecture(System.getProperty("os.arch")))
            task.target.put("binary", binaryName)
            task.target.put("graalvm", release.map { properties -> Targets.unquote(properties.getProperty("GRAALVM_VERSION")) }.orElse(UNKNOWN))
            task.target.put("java", release.map { properties -> Targets.unquote(properties.getProperty("JAVA_VERSION")) }.orElse(UNKNOWN))
            task.featureEnabled.set(featureEnabled)
            task.featureReport.set(providers.gradleProperty(FEATURE_REPORT_PROPERTY).map { path -> layout.projectDirectory.file(path) })
            task.buildOutput.set(providers.gradleProperty(BUILD_OUTPUT_PROPERTY).map { path -> layout.projectDirectory.file(path) })
            task.rootDirectory.set(project.rootDir)
            task.gradleUserHome.set(project.gradle.gradleUserHomeDir)
            task.jsonFile.set(layout.buildDirectory.file("kmpGraalNative/inventory/inventory.json"))
            task.markdownFile.set(layout.buildDirectory.file("kmpGraalNative/inventory/inventory.md"))
        }
    }

    /**
     * Registers the plan task. In optimized mode its generated directory joins the image classpath,
     * which is decided once the build script has been evaluated; in the other modes the binary is
     * left untouched.
     */
    @JvmStatic
    fun registerPlan(
        project: Project,
        binaryName: String,
        featureEnabled: Provider<Boolean>,
        settings: ReachabilityExtension,
    ): TaskProvider<ReachabilityPlanTask> {
        settings.mode.convention(RegistrationPlan.Mode.COMPATIBILITY.id)
        settings.bundledProfiles.convention(true)
        settings.failOnMismatch.convention(false)
        val graal = project.extensions.getByType(GraalVMExtension::class.java)
        val binary = graal.binaries.named(binaryName)
        val providers = project.providers
        val layout = project.layout
        val release = Targets.release(project)
        val mode = providers.gradleProperty(MODE_PROPERTY).orElse(settings.mode)
        val plan = project.tasks.register(PLAN_TASK, ReachabilityPlanTask::class.java) { task ->
            task.group = GROUP
            task.description = "Plans which Native Image registrations exact contracts replace, and generates them in optimized mode."
            // Declared dependencies, not the binary's classpath: that one contains this task's own output.
            val configuration = if (project.configurations.findByName("nativeImageClasspath") != null) {
                project.configurations.getByName("nativeImageClasspath")
            } else {
                project.configurations.getByName("runtimeClasspath")
            }
            task.imageClasspath.from(configuration)
            if (project.tasks.names.contains("jar")) task.imageClasspath.from(project.tasks.named("jar"))
            task.contracts.from(settings.contracts)
            task.bundledProfiles.set(settings.bundledProfiles)
            task.mode.set(mode)
            task.failOnMismatch.set(settings.failOnMismatch)
            task.featureEnabled.set(featureEnabled)
            task.operatingSystem.set(Targets.operatingSystem(System.getProperty("os.name")))
            task.architecture.set(Targets.architecture(System.getProperty("os.arch")))
            task.javaRelease.set(release.map { properties -> Targets.javaFeatureVersion(properties.getProperty("JAVA_VERSION")) })
            task.inventory.set(providers.gradleProperty(INVENTORY_PROPERTY).map { path -> layout.projectDirectory.file(path) })
            task.jsonFile.set(layout.buildDirectory.file("kmpGraalNative/plan/plan.json"))
            task.markdownFile.set(layout.buildDirectory.file("kmpGraalNative/plan/plan.md"))
            task.generatedDirectory.set(layout.buildDirectory.dir("kmpGraalNative/plan/generated"))
        }
        project.afterEvaluate {
            val selected = RegistrationPlan.Mode.parse(mode.get())
                ?: throw GradleException("kmpGraalNative.reachability.mode must be compatibility, audit or optimized, not '${mode.get()}'.")
            if (selected == RegistrationPlan.Mode.OPTIMIZED) {
                binary.configure { options -> options.classpath(plan.flatMap { it.generatedDirectory }) }
            }
        }
        return plan
    }
}

/**
 * Descriptions of the build target. Kept apart from [ReachabilityTasks] so the lambdas that read
 * them do not need synthetic accessors on that public class.
 */
internal object Targets {
    private const val UNKNOWN = Inventory.UNKNOWN

    /** GRAALVM_HOME/release names the toolchain without running it; absent means unknown. */
    fun release(project: Project): Provider<Properties> {
        val providers = project.providers
        return providers.environmentVariable("GRAALVM_HOME")
            .flatMap { home -> providers.fileContents(project.layout.file(providers.provider { File(home, "release") })).asText }
            .map { properties(it) }
    }

    fun properties(text: String): Properties {
        val properties = Properties()
        try {
            properties.load(StringReader(text))
        } catch (impossible: IOException) {
            throw IllegalStateException(impossible)
        }
        return properties
    }

    fun unquote(value: String?): String {
        if (value == null) return UNKNOWN
        return if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) value.substring(1, value.length - 1) else value
    }

    /** "25.0.4.1.1" → 25. Null (unknown) rather than a guess when the release file is unusual. */
    fun javaFeatureVersion(javaVersion: String?): Int? {
        val version = Targets.unquote(javaVersion)
        var end = 0
        while (end < version.length && Character.isDigit(version[end])) end++
        return if (end == 0) null else Integer.valueOf(version.substring(0, end))
    }

    fun operatingSystem(name: String): String {
        val os = name.lowercase()
        if (os.contains("mac") || os.contains("darwin")) return "macos"
        if (os.contains("win")) return "windows"
        if (os.contains("linux")) return "linux"
        return os
    }

    fun architecture(name: String): String =
        when (name.lowercase()) {
            "aarch64", "arm64" -> "arm64"
            "x86_64", "amd64" -> "x64"
            else -> name.lowercase()
        }
}
