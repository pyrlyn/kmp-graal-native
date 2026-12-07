package dev.pyrlyn.kmpgraal.gradle.reachability

import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap

/**
 * Writes the reachability inventory of one Native Image binary: classpath entries with hashes,
 * every registration rule with its origin, and a summary, as JSON and Markdown. It only reads
 * its inputs; neither the classpath nor any metadata is modified.
 */
@CacheableTask
abstract class ReachabilityInventoryTask : DefaultTask() {
    /**
     * Image classpath. Raw bytes matter (the report contains SHA-256 of each jar), so this is a
     * plain file input rather than a normalized runtime classpath.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val imageClasspath: ConfigurableFileCollection

    /** File names of [imageClasspath] in classpath order: file inputs are unordered. */
    @get:Input
    abstract val classpathOrder: ListProperty<String>

    /** `<file name>=<module or project identity>` for entries Gradle resolved. */
    @get:Input
    abstract val coordinates: ListProperty<String>

    /**
     * Native Image configuration directories of the binary. Native Build Tools puts both the
     * directories the build configured and the ones it matched in the GraalVM reachability
     * metadata repository here; the latter are recognized by living in the Gradle user home.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val configurationDirectories: ConfigurableFileCollection

    /** Feature version of the target JDK, used to resolve multi-release jars. */
    @get:Input
    @get:Optional
    abstract val javaRelease: Property<Int>

    /** Path-free description of the target tuple; part of the cache key. */
    @get:Input
    abstract val target: MapProperty<String, String>

    /** Whether the hosted Compose Feature takes part in the image build. */
    @get:Input
    abstract val featureEnabled: Property<Boolean>

    /** Registration report written by the hosted Feature during an image build. */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val featureReport: RegularFileProperty

    /** Native Image build-output JSON (`-H:BuildOutputJSONFile`) of the same build. */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val buildOutput: RegularFileProperty

    /** Only used to print directory entries relative to the build instead of as absolute paths. */
    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    /** Only used to tell repository metadata directories from the build's own ones. */
    @get:Internal
    abstract val gradleUserHome: DirectoryProperty

    @get:OutputFile
    abstract val jsonFile: RegularFileProperty

    @get:OutputFile
    abstract val markdownFile: RegularFileProperty

    @TaskAction
    internal fun write() {
        val coordinatesByFile = LinkedHashMap<String, String>()
        for (line in coordinates.get()) {
            val separator = line.indexOf('=')
            if (separator > 0) coordinatesByFile.putIfAbsent(line.substring(0, separator), line.substring(separator + 1))
        }
        val sources = ArrayList<ClasspathScanner.Source>()
        for (file in ordered(imageClasspath.files, classpathOrder.get())) {
            sources.add(ClasspathScanner.Source(file, label(file), coordinatesByFile[file.name], null, true))
        }
        for (file in sorted(configurationDirectories)) {
            val repository = repositoryLabel(file)
            sources.add(
                if (repository != null) {
                    ClasspathScanner.Source(file, "metadata-repository:$repository", null, Owner.REPOSITORY, false)
                } else {
                    ClasspathScanner.Source(file, "configuration:" + label(file), null, Owner.APPLICATION, false)
                },
            )
        }
        val document = Inventory.build(
            Inventory.Inputs(
                sources, javaRelease.orNull,
                TreeMap(target.get()), featureEnabled.get(), read(featureReport), read(buildOutput),
            ),
        )
        write(jsonFile, Json.write(document))
        write(markdownFile, Inventory.markdown(document))
    }

    /** Restores classpath order; a file missing from the order list keeps a stable position at the end. */
    private fun ordered(files: Iterable<File>, order: List<String>): List<File> {
        val result = ArrayList<File>()
        val remaining = sorted(files)
        for (name in order) {
            val iterator = remaining.iterator()
            while (iterator.hasNext()) {
                val file = iterator.next()
                if (file.name == name) {
                    result.add(file)
                    iterator.remove()
                    break
                }
            }
        }
        result.addAll(remaining)
        return result
    }

    private fun sorted(files: Iterable<File>): MutableList<File> {
        val result = ArrayList<File>()
        files.forEach { result.add(it) }
        result.sortBy { it.path }
        return result
    }

    /** `group/artifact/version` of a repository metadata directory, null for any other directory. */
    private fun repositoryLabel(file: File): String? {
        if (!gradleUserHome.isPresent) return null
        val home = gradleUserHome.get().asFile.toPath().toAbsolutePath().normalize()
        val path = file.toPath().toAbsolutePath().normalize()
        val count = path.nameCount
        if (!path.startsWith(home) || count < 3) return null
        return "${path.getName(count - 3)}/${path.getName(count - 2)}/${path.getName(count - 1)}"
    }

    /** Jars are named by file name; directories by their location inside the build when possible. */
    private fun label(file: File): String {
        if (file.isDirectory && rootDirectory.isPresent) {
            val root = rootDirectory.get().asFile.toPath().toAbsolutePath().normalize()
            val path = file.toPath().toAbsolutePath().normalize()
            if (path.startsWith(root)) return root.relativize(path).toString().replace(File.separatorChar, '/')
        }
        return file.name
    }

    private fun read(file: RegularFileProperty): String? =
        if (file.isPresent) Files.readString(file.get().asFile.toPath(), StandardCharsets.UTF_8) else null

    private fun write(file: RegularFileProperty, text: String) {
        val path: Path = file.get().asFile.toPath()
        Files.createDirectories(path.parent)
        Files.writeString(path, text, StandardCharsets.UTF_8)
    }
}
