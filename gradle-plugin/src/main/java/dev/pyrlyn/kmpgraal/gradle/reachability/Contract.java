package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An exact access contract: for the packages it replaces, the complete list of types and members
 * that need JNI or reflective access, each with the evidence it was derived from. It is the proof
 * object that lets the optimizer drop a blanket registration. A contract that cannot be read
 * completely, or that still has unresolved lookups, is rejected as a whole and changes nothing.
 */
record Contract(String id, String source, String sha256, Access access, List<Artifact> artifacts, List<String> replaces,
                List<Type> types, List<Resources> resources, List<String> problems) {
    static final int SCHEMA = 1;
    static final String ALL_PLATFORMS = "all";

    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Pattern TYPE = Pattern.compile(PACKAGE.pattern() + "(\\[\\])*");
    private static final Pattern MEMBER = Pattern.compile("<init>|[^\\s.;\\[/<>()#]+");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern TOKEN = Pattern.compile("[^\\s]+");
    private static final Set<String> KEYS = Set.of("schema", "profile", "access", "artifacts", "replaces", "types", "resources", "unresolved");

    enum Access {
        JNI("jni"), REFLECTION("reflection"), RESOURCES("resources");

        final String id;

        Access(String id) { this.id = id; }
    }

    /** A jar the contract was derived from. Without os/arch it is required on every platform. */
    record Artifact(String name, String sha256, String os, String arch) {
        boolean appliesTo(String targetOs, String targetArch) {
            return (os == null || os.equals(targetOs)) && (arch == null || arch.equals(targetArch));
        }
    }

    /**
     * The entries of one pinned jar that the hosted Feature selects, for the one platform the
     * statement holds on: {@code keep} are requested there, {@code exclude} never are.
     */
    record Resources(String artifact, String os, String arch, List<String> keep, List<String> exclude) {
        boolean appliesTo(String targetOs, String targetArch) {
            return os.equals(targetOs) && arch.equals(targetArch);
        }
    }

    /** {@code callers} are the classes that perform the access; one of them must run first. */
    record Type(String name, List<String> platforms, List<String> callers, List<Member> methods, List<Member> fields) {
        boolean appliesTo(String targetOs) {
            return platforms.contains(ALL_PLATFORMS) || platforms.contains(targetOs);
        }
    }

    /** {@code descriptor} is a JVM descriptor (null for a reflection field); {@code query} means lookup without invocation. */
    record Member(String name, String descriptor, boolean query) {}

    boolean accepted() { return problems.isEmpty(); }

    /** Problems that make the contract inapplicable to this image; empty means it matches. */
    List<String> mismatches(Map<String, String> classpathHashes, String targetOs, String targetArch) {
        var result = new ArrayList<String>();
        for (Artifact artifact : artifacts) {
            if (!artifact.appliesTo(targetOs, targetArch)) continue;
            String actual = classpathHashes.get(artifact.name());
            if (actual == null) result.add("artifact " + artifact.name() + " is not on the image classpath");
            else if (!actual.equals(artifact.sha256())) {
                result.add("artifact " + artifact.name() + " has sha256 " + actual + ", contract expects " + artifact.sha256());
            }
        }
        return result;
    }

    static Contract parse(String source, String text) {
        var problems = new ArrayList<String>();
        var artifacts = new ArrayList<Artifact>();
        var replaces = new ArrayList<String>();
        var types = new ArrayList<Type>();
        var resources = new ArrayList<Resources>();
        String id = null;
        Access access = Access.JNI;
        Map<String, Object> root = null;
        try {
            root = Json.object(Json.parse(text));
        } catch (RuntimeException malformed) {
            problems.add("not a JSON document: " + malformed.getMessage());
        }
        if (root == null) {
            if (problems.isEmpty()) problems.add("not a JSON object");
        } else {
            if (!Integer.valueOf(SCHEMA).equals(root.get("schema"))) problems.add("unsupported schema " + root.get("schema") + ", expected " + SCHEMA);
            for (var entry : root.entrySet()) {
                // Descriptive scalars (a version, a description) cannot carry rules; structure this
                // version does not know might, so it is rejected rather than skipped.
                boolean descriptive = entry.getValue() instanceof String || entry.getKey().equals("source");
                if (!KEYS.contains(entry.getKey()) && !descriptive) problems.add("unknown key '" + entry.getKey() + "'");
            }
            id = root.get("profile") instanceof String name && TOKEN.matcher(name).matches() ? name : null;
            if (id == null) problems.add("'profile' must be an identifier without whitespace");
            Object declared = root.getOrDefault("access", Access.JNI.id);
            if (Access.REFLECTION.id.equals(declared)) access = Access.REFLECTION;
            else if (Access.RESOURCES.id.equals(declared)) access = Access.RESOURCES;
            else if (!Access.JNI.id.equals(declared)) problems.add("'access' must be jni, reflection or resources");
            for (Object item : list(root.get("artifacts"), "artifacts", problems)) artifact(item, artifacts, problems);
            for (Object item : list(root.get("replaces"), "replaces", problems)) {
                if (item instanceof String name && PACKAGE.matcher(name).matches()) replaces.add(name);
                else problems.add("'replaces' entry is not a package: " + item);
            }
            for (Object item : list(root.get("types"), "types", problems)) type(item, access, types, problems);
            for (Object item : list(root.get("resources"), "resources", problems)) resources(item, artifacts, resources, problems);
            // Classes and jar entries are verified differently, so one contract describes one of them.
            if (access == Access.RESOURCES ? !replaces.isEmpty() || !types.isEmpty() : !resources.isEmpty()) {
                problems.add("a resources contract lists 'resources' only, and no other contract lists them");
            }
            // An unresolved lookup means the list of members may be incomplete: never apply it.
            for (Object item : list(root.get("unresolved"), "unresolved", problems)) problems.add("unresolved lookup: " + Json.write(item).strip());
        }
        return new Contract(id == null ? source : id, source, ClasspathScanner.sha256(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            access, List.copyOf(artifacts), List.copyOf(replaces), List.copyOf(types), List.copyOf(resources), List.copyOf(problems));
    }

    private static void resources(Object item, List<Artifact> artifacts, List<Resources> resources, List<String> problems) {
        var json = Json.object(item);
        if (json == null || !(json.get("artifact") instanceof String artifact) || !(json.get("os") instanceof String os)
            || !(json.get("arch") instanceof String arch)) {
            problems.add("resources entry needs 'artifact', 'os' and 'arch': " + Json.write(item).strip());
            return;
        }
        // Pruning by jar name alone would also hit a jar that merely has the same entries.
        if (artifacts.stream().noneMatch(pinned -> pinned.name().equals(artifact) && os.equals(pinned.os()) && arch.equals(pinned.arch()))) {
            problems.add("resources of " + artifact + ": the contract does not pin that artifact for " + os + " " + arch);
        }
        var keep = new ArrayList<String>();
        for (Object entry : list(json.get("keep"), "keep", problems)) {
            if (entry instanceof String name && TOKEN.matcher(name).matches()) keep.add(name);
            else problems.add(artifact + ": 'keep' entry is not a jar entry name: " + entry);
        }
        var exclude = new ArrayList<String>();
        for (Object entry : list(json.get("exclude"), "exclude", problems)) {
            var excluded = Json.object(entry);
            if (excluded == null || !(excluded.get("name") instanceof String name) || !TOKEN.matcher(name).matches()) {
                problems.add(artifact + ": 'exclude' entry without a jar entry name: " + Json.write(entry).strip());
            } else if (keep.contains(name)) {
                problems.add(artifact + ": " + name + " is both kept and excluded");
            } else if (Json.array(excluded.get("evidence")) == null || Json.array(excluded.get("evidence")).isEmpty()) {
                // Dropping an entry is the one decision here that cannot be checked against the jar.
                problems.add(artifact + ": " + name + " is excluded without 'evidence'");
            } else exclude.add(name);
        }
        resources.add(new Resources(artifact, os, arch, List.copyOf(keep), List.copyOf(exclude)));
    }

    private static List<Object> list(Object value, String key, List<String> problems) {
        if (value == null) return List.of();
        List<Object> list = Json.array(value);
        if (list == null) problems.add("'" + key + "' must be an array");
        return list == null ? List.of() : list;
    }

    private static void artifact(Object item, List<Artifact> artifacts, List<String> problems) {
        var json = Json.object(item);
        if (json == null || !(json.get("name") instanceof String name) || !TOKEN.matcher(name).matches()
            || !(json.get("sha256") instanceof String hash) || !SHA256.matcher(hash).matches()) {
            problems.add("artifact needs a file name without whitespace and a lowercase sha256: " + Json.write(item).strip());
            return;
        }
        artifacts.add(new Artifact(name, hash, (String) json.get("os"), (String) json.get("arch")));
    }

    private static void type(Object item, Access access, List<Type> types, List<String> problems) {
        var json = Json.object(item);
        if (json == null || !(json.get("type") instanceof String name) || !TYPE.matcher(name).matches()) {
            problems.add("type entry without a binary class name: " + Json.write(item).strip());
            return;
        }
        var platforms = new ArrayList<String>();
        for (Object platform : list(json.get("platforms"), "platforms", problems)) platforms.add(String.valueOf(platform));
        if (platforms.isEmpty()) platforms.add(ALL_PLATFORMS);
        var callers = new LinkedHashSet<String>();
        for (Object caller : list(json.get("callers"), "callers", problems)) {
            if (caller instanceof String callerName && PACKAGE.matcher(callerName).matches()) callers.add(callerName);
            else problems.add(name + ": caller is not a class name: " + caller);
        }
        var methods = new ArrayList<Member>();
        for (Object method : list(json.get("methods"), "methods", problems)) {
            var member = member(name, method, true, access, problems);
            if (member != null) methods.add(member);
        }
        var fields = new ArrayList<Member>();
        for (Object field : list(json.get("fields"), "fields", problems)) {
            var member = member(name, field, false, access, problems);
            if (member != null) fields.add(member);
        }
        types.add(new Type(name, List.copyOf(platforms), List.copyOf(callers), List.copyOf(methods), List.copyOf(fields)));
    }

    private static Member member(String type, Object item, boolean method, Access access, List<String> problems) {
        var json = Json.object(item);
        String where = type + ": " + (method ? "method" : "field");
        if (json == null || !(json.get("name") instanceof String name) || !MEMBER.matcher(name).matches()) {
            problems.add(where + " without a valid name: " + Json.write(item).strip());
            return null;
        }
        String descriptor = (String) json.get("descriptor");
        // JNI looks members up by descriptor, so it is mandatory there; a reflection field has none.
        boolean required = method || access == Access.JNI;
        if (descriptor == null ? required : !(method ? Descriptors.isMethod(descriptor) : Descriptors.isField(descriptor))) {
            problems.add(where + " " + name + " has no valid JVM descriptor: " + descriptor);
            return null;
        }
        Object mode = json.getOrDefault("access", "invoke");
        if (!"invoke".equals(mode) && !"query".equals(mode)) {
            problems.add(where + " " + name + ": 'access' must be invoke or query");
            return null;
        }
        return new Member(name, descriptor, "query".equals(mode));
    }
}
