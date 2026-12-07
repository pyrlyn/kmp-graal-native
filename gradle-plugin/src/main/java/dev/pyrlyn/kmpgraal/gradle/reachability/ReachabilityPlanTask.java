package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Stream;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/**
 * Writes the registration plan of one binary and, in optimized mode, the files that apply it:
 * directives for the hosted Feature and generated reachability metadata. In the other modes the
 * generated directory is empty, so the image build cannot differ from one without a plan.
 */
@CacheableTask
public abstract class ReachabilityPlanTask extends DefaultTask {
    private static final String PROFILES = "/dev/pyrlyn/kmpgraal/gradle/profiles/";

    /** Jars of the image; contracts are pinned to their names and SHA-256. */
    @InputFiles
    @PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract ConfigurableFileCollection getImageClasspath();

    /** Contract files of the application. */
    @InputFiles
    @PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract ConfigurableFileCollection getContracts();

    @Input
    public abstract Property<Boolean> getBundledProfiles();

    /** compatibility, audit or optimized. */
    @Input
    public abstract Property<String> getMode();

    @Input
    public abstract Property<Boolean> getFailOnMismatch();

    @Input
    public abstract Property<Boolean> getFeatureEnabled();

    @Input
    public abstract Property<String> getOperatingSystem();

    @Input
    public abstract Property<String> getArchitecture();

    /** Feature version of the target JDK; decides whether conditions can be emitted. */
    @Input
    @Optional
    public abstract Property<Integer> getJavaRelease();

    /** Inventory of the same classpath; without it the plan cannot list the rules it replaces. */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getInventory();

    @OutputFile
    public abstract RegularFileProperty getJsonFile();

    @OutputFile
    public abstract RegularFileProperty getMarkdownFile();

    /** Put on the image classpath in optimized mode. */
    @OutputDirectory
    public abstract DirectoryProperty getGeneratedDirectory();

    @TaskAction
    void write() throws IOException {
        var mode = RegistrationPlan.Mode.parse(getMode().get());
        if (mode == null) {
            throw new GradleException("kmpGraalNative.reachability.mode must be compatibility, audit or optimized, not '" + getMode().get() + "'.");
        }
        var hashes = new LinkedHashMap<String, String>();
        for (File file : sorted(getImageClasspath())) {
            if (file.isFile() && file.getName().endsWith(".jar")) hashes.putIfAbsent(file.getName(), ClasspathScanner.sha256(Files.readAllBytes(file.toPath())));
        }
        var contracts = new ArrayList<Contract>();
        for (File file : sorted(getContracts())) contracts.add(Contract.parse(file.getName(), Files.readString(file.toPath(), StandardCharsets.UTF_8)));
        if (getBundledProfiles().get()) {
            for (String name : resource("index.txt").lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList()) {
                contracts.add(Contract.parse("bundled:" + name, resource(name)));
            }
        }
        var inventory = getInventory().isPresent()
            ? Json.object(Json.parse(Files.readString(getInventory().get().getAsFile().toPath(), StandardCharsets.UTF_8))) : null;
        var result = RegistrationPlan.build(new RegistrationPlan.Inputs(mode, getOperatingSystem().get(), getArchitecture().get(),
            getJavaRelease().getOrNull(), getFeatureEnabled().get(), getFailOnMismatch().get(), hashes, contracts, inventory));
        write(getJsonFile().get().getAsFile().toPath(), Json.write(result.document()));
        write(getMarkdownFile().get().getAsFile().toPath(), RegistrationPlan.markdown(result.document()));
        Path generated = getGeneratedDirectory().get().getAsFile().toPath();
        // A file left from an earlier optimized run must not survive a switch back to compatibility.
        if (Files.exists(generated)) {
            try (Stream<Path> paths = Files.walk(generated)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    if (!path.equals(generated)) Files.delete(path);
                }
            }
        }
        Files.createDirectories(generated);
        for (var file : result.generated().entrySet()) write(generated.resolve(file.getKey()), file.getValue());
    }

    /** A profile shipped with the plugin; the index lists them so none is picked up by accident. */
    private static String resource(String name) throws IOException {
        try (InputStream in = ReachabilityPlanTask.class.getResourceAsStream(PROFILES + name)) {
            if (in == null) {
                if (name.equals("index.txt")) return "";
                throw new GradleException("Bundled profile " + name + " is listed in the index but missing from the plugin.");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<File> sorted(Iterable<File> files) {
        var result = new ArrayList<File>();
        files.forEach(result::add);
        result.sort(Comparator.comparing(File::getPath));
        return result;
    }

    private static void write(Path path, String text) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, text, StandardCharsets.UTF_8);
    }
}
