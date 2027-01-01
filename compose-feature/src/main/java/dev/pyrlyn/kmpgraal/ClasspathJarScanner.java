package dev.pyrlyn.kmpgraal;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.jar.JarFile;
import java.util.zip.ZipFile;

/**
 * Walks the classpath, jars and exploded directories alike, and collects the entries selected by a
 * {@link RegistrationPolicy}. Multi-release jars are read as the target JDK sees them.
 * Hosted registration itself stays in {@link ComposeNativeImageFeature}; this class only
 * decides which entries are resources or registration candidates, so it is testable
 * without the Native Image hosted environment.
 */
final class ClasspathJarScanner {
    private static final String JAR_SUFFIX = ".jar";

    /** Classes that show where the libraries the Feature serves were loaded from. */
    private static final List<String> LIBRARY_CLASSES = List.of(
        "androidx.compose.runtime.Composable", "org.jetbrains.skiko.SkiaLayer", "org.jetbrains.skia.Canvas");

    /** What the policy selected for one classpath entry. */
    enum Kind { RESOURCE, CLASS }

    /**
     * A selected entry. {@code jarName} is the jar file name, or the name of an exploded directory
     * followed by '/', which no jar name and no jar stem can equal. {@code className} and {@code selection} are set only for {@link Kind#CLASS};
     * for resources {@code name} is the resource entry name.
     */
    record SelectedEntry(
        Kind kind,
        String jarName,
        String name,
        String className,
        RegistrationPolicy.ClassRegistration selection
    ) {
        static SelectedEntry resource(String jarName, String entryName) {
            return new SelectedEntry(Kind.RESOURCE, jarName, entryName, null, null);
        }

        static SelectedEntry classCandidate(
            String jarName, String entryName, String className, RegistrationPolicy.ClassRegistration selection
        ) {
            return new SelectedEntry(Kind.CLASS, jarName, entryName, className, selection);
        }
    }

    private ClasspathJarScanner() {}

    /**
     * Fails when Compose or Skiko was loaded from a named module. The module path is not part of the
     * application classpath, so the scan would find nothing there and the image would lack its
     * registrations without a word.
     */
    static void requireClasspath(Function<String, Class<?>> finder) {
        for (String name : LIBRARY_CLASSES) {
            Class<?> type;
            try {
                type = finder.apply(name);
            } catch (LinkageError unresolved) {
                continue;
            }
            if (type != null) requireUnnamedModule(type);
        }
    }

    static void requireUnnamedModule(Class<?> type) {
        if (!type.getModule().isNamed()) return;
        throw new IllegalStateException("[ComposeNativeImageFeature] " + type.getName() + " is in the named module "
            + type.getModule().getName() + ". Named modules are not supported: put Compose, Skiko, the application and"
            + " this Feature on the classpath (-cp) instead of the module path (-p).");
    }

    /**
     * Opted-in application packages of which the scan selected no class: a misspelled package, or one
     * that is only on the module path.
     */
    static List<String> unmatchedPackages(List<SelectedEntry> selection, RegistrationPolicy policy) {
        return policy.applicationPackages().stream()
            .filter(name -> selection.stream().noneMatch(
                entry -> entry.kind() == Kind.CLASS && entry.className().startsWith(name + ".")))
            .toList();
    }

    /**
     * Selected entries in classpath order; within a jar in jar-enumeration order, within a directory
     * sorted by path.
     */
    static List<SelectedEntry> scan(List<Path> classPath, RegistrationPolicy policy, boolean composePresent) {
        Objects.requireNonNull(classPath, "classPath");
        Objects.requireNonNull(policy, "policy");
        var selected = new ArrayList<SelectedEntry>();
        for (var path : classPath) {
            var file = path.toFile();
            if (file.isDirectory()) {
                scanDirectory(path, policy, composePresent, selected);
            } else if (file.isFile() && file.getName().endsWith(JAR_SUFFIX)) {
                scanJar(file, policy, composePresent, selected);
            }
        }
        return selected;
    }

    private static void scanJar(
        File file, RegistrationPolicy policy, boolean composePresent, List<SelectedEntry> selected
    ) {
        // The builder runs on the target JDK, so its version picks the multi-release entries the image
        // will see. They carry their base name; for any other jar this is every entry as stored.
        try (var jar = new JarFile(file, true, ZipFile.OPEN_READ, Runtime.version())) {
            var entries = jar.versionedStream().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                if (entry.isDirectory()) continue;
                select(file.getName(), entry.getName(), policy, composePresent, selected);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read application classpath jar: " + file, ex);
        }
    }

    private static void scanDirectory(
        Path directory, RegistrationPolicy policy, boolean composePresent, List<SelectedEntry> selected
    ) {
        // META-INF/versions is inert in a directory, and the policy selects nothing below META-INF.
        String label = directory.getFileName() + "/";
        try (var paths = Files.walk(directory, FileVisitOption.FOLLOW_LINKS)) {
            paths.filter(Files::isRegularFile)
                .map(path -> directory.relativize(path).toString().replace(File.separatorChar, '/'))
                .sorted()
                .forEach(name -> select(label, name, policy, composePresent, selected));
        } catch (IOException | UncheckedIOException ex) {
            throw new IllegalStateException("Cannot read application classpath directory: " + directory, ex);
        }
    }

    private static void select(
        String source, String name, RegistrationPolicy policy, boolean composePresent, List<SelectedEntry> selected
    ) {
        if (policy.includeResource(name)) {
            selected.add(SelectedEntry.resource(source, name));
            return;
        }
        String className = RegistrationPolicy.binaryClassName(name);
        if (className == null) return;
        var selection = policy.classifyClass(source, className, composePresent);
        if (selection == RegistrationPolicy.ClassRegistration.NONE) return;
        selected.add(SelectedEntry.classCandidate(source, name, className, selection));
    }
}
