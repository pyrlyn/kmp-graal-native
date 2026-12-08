package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner;

/**
 * Writes the reachability inventory of one Native Image binary: classpath entries with hashes,
 * every registration rule with its origin, and a summary, as JSON and Markdown. It only reads
 * its inputs; neither the classpath nor any metadata is modified.
 */
@CacheableTask
public abstract class ReachabilityInventoryTask extends DefaultTask {
    /**
     * Image classpath. Raw bytes matter (the report contains SHA-256 of each jar), so this is a
     * plain file input rather than a normalized runtime classpath.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getImageClasspath();

    /** File names of {@link #getImageClasspath()} in classpath order: file inputs are unordered. */
    @Input
    public abstract ListProperty<String> getClasspathOrder();

    /** {@code <file name>=<module or project identity>} for entries Gradle resolved. */
    @Input
    public abstract ListProperty<String> getCoordinates();

    /**
     * Native Image configuration directories of the binary. Native Build Tools puts both the
     * directories the build configured and the ones it matched in the GraalVM reachability
     * metadata repository here; the latter are recognized by living in the Gradle user home.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getConfigurationDirectories();

    /** Feature version of the target JDK, used to resolve multi-release jars. */
    @Input
    @Optional
    public abstract Property<Integer> getJavaRelease();

    /** Path-free description of the target tuple; part of the cache key. */
    @Input
    public abstract MapProperty<String, String> getTarget();

    /** Whether the hosted Compose Feature takes part in the image build. */
    @Input
    public abstract Property<Boolean> getFeatureEnabled();

    /** Registration report written by the hosted Feature during an image build. */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getFeatureReport();

    /** Native Image build-output JSON ({@code -H:BuildOutputJSONFile}) of the same build. */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getBuildOutput();

    /** Only used to print directory entries relative to the build instead of as absolute paths. */
    @Internal
    public abstract DirectoryProperty getRootDirectory();

    /** Only used to tell repository metadata directories from the build's own ones. */
    @Internal
    public abstract DirectoryProperty getGradleUserHome();

    @OutputFile
    public abstract RegularFileProperty getJsonFile();

    @OutputFile
    public abstract RegularFileProperty getMarkdownFile();

    @TaskAction
    void write() throws IOException {
        var coordinates = new LinkedHashMap<String, String>();
        for (String line : getCoordinates().get()) {
            int separator = line.indexOf('=');
            if (separator > 0) coordinates.putIfAbsent(line.substring(0, separator), line.substring(separator + 1));
        }
        var sources = new ArrayList<ClasspathScanner.Source>();
        for (File file : ordered(getImageClasspath().getFiles(), getClasspathOrder().get())) {
            sources.add(new ClasspathScanner.Source(file, label(file), coordinates.get(file.getName()), null, true));
        }
        for (File file : sorted(getConfigurationDirectories())) {
            String repository = repositoryLabel(file);
            sources.add(repository != null
                ? new ClasspathScanner.Source(file, "metadata-repository:" + repository, null, Owner.REPOSITORY, false)
                : new ClasspathScanner.Source(file, "configuration:" + label(file), null, Owner.APPLICATION, false));
        }
        var document = Inventory.build(new Inventory.Inputs(sources, getJavaRelease().getOrNull(),
            new TreeMap<>(getTarget().get()), getFeatureEnabled().get(), read(getFeatureReport()), read(getBuildOutput())));
        write(getJsonFile(), Json.write(document));
        write(getMarkdownFile(), Inventory.markdown(document));
    }

    /** Restores classpath order; a file missing from the order list keeps a stable position at the end. */
    private static List<File> ordered(Iterable<File> files, List<String> order) {
        var result = new ArrayList<File>();
        var remaining = sorted(files);
        for (String name : order) {
            for (var iterator = remaining.iterator(); iterator.hasNext();) {
                File file = iterator.next();
                if (file.getName().equals(name)) {
                    result.add(file);
                    iterator.remove();
                    break;
                }
            }
        }
        result.addAll(remaining);
        return result;
    }

    private static List<File> sorted(Iterable<File> files) {
        var result = new ArrayList<File>();
        files.forEach(result::add);
        result.sort((a, b) -> a.getPath().compareTo(b.getPath()));
        return result;
    }

    /** {@code group/artifact/version} of a repository metadata directory, null for any other directory. */
    private String repositoryLabel(File file) {
        if (!getGradleUserHome().isPresent()) return null;
        Path home = getGradleUserHome().get().getAsFile().toPath().toAbsolutePath().normalize();
        Path path = file.toPath().toAbsolutePath().normalize();
        int count = path.getNameCount();
        if (!path.startsWith(home) || count < 3) return null;
        return path.getName(count - 3) + "/" + path.getName(count - 2) + "/" + path.getName(count - 1);
    }

    /** Jars are named by file name; directories by their location inside the build when possible. */
    private String label(File file) {
        if (file.isDirectory() && getRootDirectory().isPresent()) {
            Path root = getRootDirectory().get().getAsFile().toPath().toAbsolutePath().normalize();
            Path path = file.toPath().toAbsolutePath().normalize();
            if (path.startsWith(root)) return root.relativize(path).toString().replace(File.separatorChar, '/');
        }
        return file.getName();
    }

    private static String read(RegularFileProperty file) throws IOException {
        return file.isPresent() ? Files.readString(file.get().getAsFile().toPath(), StandardCharsets.UTF_8) : null;
    }

    private static void write(RegularFileProperty file, String text) throws IOException {
        Path path = file.get().getAsFile().toPath();
        Files.createDirectories(path.getParent());
        Files.writeString(path, text, StandardCharsets.UTF_8);
    }
}
