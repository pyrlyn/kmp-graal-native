package dev.pyrlyn.kmpgraal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * What the hosted Feature actually registered in one image build, as provenance evidence for the
 * reachability inventory. Classpath scanning alone cannot tell which classes resolved, and an
 * application subclass can change the policy, so only the build itself knows the real rule set.
 */
final class RegistrationReport {
    /** System property naming the JSON file to write; unset means no report and no extra work. */
    static final String PROPERTY = "dev.pyrlyn.kmpgraal.report";
    static final int SCHEMA = 1;

    /** Reflection level granted to a class: member queries only, or invocation and field access too. */
    enum Reflection { QUERY, INVOKE }

    record ClassEntry(String jar, String type, Reflection reflection, boolean jni,
                      int constructors, int methods, int fields) {}

    record ResourceEntry(String jar, String name) {}

    record UnresolvedEntry(String jar, String type, String reason) {}

    private final String feature;
    private final boolean composePresent;
    private final RegistrationPolicy policy;
    private final List<ClassEntry> classes = new ArrayList<>();
    private final List<ResourceEntry> resources = new ArrayList<>();
    private final List<UnresolvedEntry> unresolved = new ArrayList<>();

    RegistrationReport(String feature, boolean composePresent, RegistrationPolicy policy) {
        this.feature = feature;
        this.composePresent = composePresent;
        this.policy = policy;
    }

    void add(ClassEntry entry) { classes.add(entry); }

    void add(ResourceEntry entry) { resources.add(entry); }

    void add(UnresolvedEntry entry) { unresolved.add(entry); }

    long jniClasses() { return classes.stream().filter(ClassEntry::jni).count(); }

    int reflectionClasses() { return classes.size(); }

    int resourceCount() { return resources.size(); }

    int unresolvedCount() { return unresolved.size(); }

    /** Entries keep registration order: classpath order, then jar-enumeration order. */
    String toJson() {
        var out = new StringBuilder(256 + 160 * classes.size());
        out.append("{\n  \"schema\": ").append(SCHEMA)
            .append(",\n  \"feature\": ").append(quote(feature))
            .append(",\n  \"composePresent\": ").append(composePresent)
            .append(",\n  \"policy\": {\"applicationPackages\": ").append(strings(policy.applicationPackages()))
            .append(", \"applicationJarStems\": ").append(strings(policy.applicationJarStems())).append("}")
            .append(",\n  \"summary\": {\"jni\": ").append(jniClasses())
            .append(", \"reflection\": ").append(reflectionClasses())
            .append(", \"resources\": ").append(resourceCount())
            .append(", \"unresolved\": ").append(unresolvedCount()).append("}")
            .append(",\n  \"classes\": [");
        for (int i = 0; i < classes.size(); i++) {
            var entry = classes.get(i);
            out.append(i == 0 ? "\n    " : ",\n    ")
                .append("{\"jar\": ").append(quote(entry.jar()))
                .append(", \"type\": ").append(quote(entry.type()))
                .append(", \"reflection\": ").append(quote(entry.reflection() == Reflection.INVOKE ? "invoke" : "query"))
                .append(", \"jni\": ").append(entry.jni())
                .append(", \"constructors\": ").append(entry.constructors())
                .append(", \"methods\": ").append(entry.methods())
                .append(", \"fields\": ").append(entry.fields()).append('}');
        }
        out.append(classes.isEmpty() ? "]" : "\n  ]").append(",\n  \"resources\": [");
        for (int i = 0; i < resources.size(); i++) {
            var entry = resources.get(i);
            out.append(i == 0 ? "\n    " : ",\n    ")
                .append("{\"jar\": ").append(quote(entry.jar()))
                .append(", \"name\": ").append(quote(entry.name())).append('}');
        }
        out.append(resources.isEmpty() ? "]" : "\n  ]").append(",\n  \"unresolved\": [");
        for (int i = 0; i < unresolved.size(); i++) {
            var entry = unresolved.get(i);
            out.append(i == 0 ? "\n    " : ",\n    ")
                .append("{\"jar\": ").append(quote(entry.jar()))
                .append(", \"type\": ").append(quote(entry.type()))
                .append(", \"reason\": ").append(quote(entry.reason())).append('}');
        }
        return out.append(unresolved.isEmpty() ? "]" : "\n  ]").append("\n}\n").toString();
    }

    void write(Path file) throws IOException {
        var parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(file, toJson(), StandardCharsets.UTF_8);
    }

    private static String strings(List<String> values) {
        var out = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) out.append(i == 0 ? "" : ", ").append(quote(values.get(i)));
        return out.append(']').toString();
    }

    // The hosted library stays dependency-free (it sits on every consumer's image classpath),
    // and it only ever writes this one flat document, so a JSON library is not warranted here.
    static String quote(String value) {
        var out = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
}
