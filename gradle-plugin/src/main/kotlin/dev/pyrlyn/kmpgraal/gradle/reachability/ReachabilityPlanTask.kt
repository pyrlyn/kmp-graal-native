package dev.pyrlyn.kmpgraal.gradle.reachability

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

private const val PROFILES = "/dev/pyrlyn/kmpgraal/gradle/profiles/"

/**
 * Writes the registration plan of one binary and, in optimized mode, the files that apply it:
 * directives for the hosted Feature and generated reachability metadata. In the other modes the
 * generated directory is empty, so the image build cannot differ from one without a plan.
 */
@CacheableTask
abstract class ReachabilityPlanTask : DefaultTask() {
    /** Jars of the image; contracts are pinned to their names and SHA-256. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val imageClasspath: ConfigurableFileCollection

    /** Contract files of the application. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val contracts: ConfigurableFileCollection

    @get:Input
    abstract val bundledProfiles: Property<Boolean>

    /** compatibility, audit or optimized. */
    @get:Input
    abstract val mode: Property<String>

    @get:Input
    abstract val failOnMismatch: Property<Boolean>

    @get:Input
    abstract val featureEnabled: Property<Boolean>

    @get:Input
    abstract val operatingSystem: Property<String>

    @get:Input
    abstract val architecture: Property<String>

    /** Feature version of the target JDK; decides whether conditions can be emitted. */
    @get:Input
    @get:Optional
    abstract val javaRelease: Property<Int>

    /** Inventory of the same classpath; without it the plan cannot list the rules it replaces. */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inventory: RegularFileProperty

    @get:OutputFile
    abstract val jsonFile: RegularFileProperty

    @get:OutputFile
    abstract val markdownFile: RegularFileProperty

    /** Put on the image classpath in optimized mode. */
    @get:OutputDirectory
    abstract val generatedDirectory: DirectoryProperty

    @TaskAction
    internal fun write() {
        val selected = RegistrationPlan.Mode.parse(mode.get())
            ?: throw GradleException("kmpGraalNative.reachability.mode must be compatibility, audit or optimized, not '${mode.get()}'.")
        val hashes = LinkedHashMap<String, String>()
        for (file in sorted(imageClasspath)) {
            if (file.isFile && file.name.endsWith(".jar")) hashes.putIfAbsent(file.name, ClasspathScanner.sha256(Files.readAllBytes(file.toPath())))
        }
        val contractList = ArrayList<Contract>()
        for (file in sorted(contracts)) contractList.add(Contract.parse(file.name, Files.readString(file.toPath(), StandardCharsets.UTF_8)))
        if (bundledProfiles.get()) {
            for (name in resource("index.txt").lines().map { it.strip() }.filter { it.isNotEmpty() && !it.startsWith("#") }) {
                contractList.add(Contract.parse("bundled:$name", resource(name)))
            }
        }
        val inventoryDocument = if (inventory.isPresent) {
            Json.asObject(Json.parse(Files.readString(inventory.get().asFile.toPath(), StandardCharsets.UTF_8)))
        } else {
            null
        }
        val result = RegistrationPlan.build(
            RegistrationPlan.Inputs(
                selected, operatingSystem.get(), architecture.get(),
                javaRelease.orNull, featureEnabled.get(), failOnMismatch.get(), hashes, contractList, inventoryDocument,
            ),
        )
        write(jsonFile.get().asFile.toPath(), Json.write(result.document))
        write(markdownFile.get().asFile.toPath(), RegistrationPlan.markdown(result.document))
        val generated = generatedDirectory.get().asFile.toPath()
        // A file left from an earlier optimized run must not survive a switch back to compatibility.
        if (Files.exists(generated)) {
            Files.walk(generated).use { paths ->
                for (path in paths.sorted(Comparator.reverseOrder()).toList()) {
                    if (path != generated) Files.delete(path)
                }
            }
        }
        Files.createDirectories(generated)
        for (file in result.generated.entries) write(generated.resolve(file.key), file.value)
    }

    /** A profile shipped with the plugin; the index lists them so none is picked up by accident. */
    private fun resource(name: String): String =
        ReachabilityPlanTask::class.java.getResourceAsStream(PROFILES + name).use { input ->
            if (input == null) {
                if (name == "index.txt") return ""
                throw GradleException("Bundled profile $name is listed in the index but missing from the plugin.")
            }
            String(input.readAllBytes(), StandardCharsets.UTF_8)
        }

    private fun sorted(files: Iterable<File>): List<File> {
        val result = ArrayList<File>()
        files.forEach { result.add(it) }
        result.sortWith(compareBy { it.path })
        return result
    }

    private fun write(path: Path, text: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, text, StandardCharsets.UTF_8)
    }
}
