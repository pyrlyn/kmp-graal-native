package dev.pyrlyn.kmpgraal;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarFile;

/**
 * Walks classpath jars and collects the entries selected by a {@link RegistrationPolicy}.
 * Hosted registration itself stays in {@link ComposeNativeImageFeature}; this class only
 * decides which jar entries are resources or registration candidates, so it is testable
 * without the Native Image hosted environment.
 */
final class ClasspathJarScanner {
    private static final String JAR_SUFFIX = ".jar";

    /** What the policy selected for one jar entry. */
    enum Kind { RESOURCE, CLASS }

    /**
     * A selected entry. {@code className} and {@code selection} are set only for {@link Kind#CLASS};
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

    /** Selected entries in classpath order, and within each jar in jar-enumeration order. */
    static List<SelectedEntry> scan(List<Path> classPath, RegistrationPolicy policy, boolean composePresent) {
        Objects.requireNonNull(classPath, "classPath");
        Objects.requireNonNull(policy, "policy");
        var selected = new ArrayList<SelectedEntry>();
        for (var path : classPath) {
            var file = path.toFile();
            if (!file.isFile() || !file.getName().endsWith(JAR_SUFFIX)) continue;
            scanJar(file, policy, composePresent, selected);
        }
        return selected;
    }

    private static void scanJar(
        File file, RegistrationPolicy policy, boolean composePresent, List<SelectedEntry> selected
    ) {
        try (var jar = new JarFile(file)) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                if (policy.includeResource(name)) {
                    selected.add(SelectedEntry.resource(file.getName(), name));
                    continue;
                }
                String className = RegistrationPolicy.binaryClassName(name);
                if (className == null) continue;
                var selection = policy.classifyClass(file.getName(), className, composePresent);
                if (selection == RegistrationPolicy.ClassRegistration.NONE) continue;
                selected.add(SelectedEntry.classCandidate(file.getName(), name, className, selection));
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read application classpath jar: " + file, ex);
        }
    }
}
