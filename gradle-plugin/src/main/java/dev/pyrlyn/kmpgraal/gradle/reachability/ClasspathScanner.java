package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Origin;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner;

/**
 * Reads classpath entries without modifying them and reports what each one contributes: bytes,
 * classes, multi-release overrides for the target JDK, embedded Native Image metadata and
 * service descriptors. Jars and exploded class directories go through the same code path.
 */
final class ClasspathScanner {
    /**
     * @param label       path-free display name (never an absolute path: reports are shared and cached)
     * @param coordinates resolved module or project identity, null when Gradle did not resolve it
     * @param owner       forces the owner of contained metadata (configured directories), else derived
     * @param classpath   false for metadata-only directories that are not on the image classpath
     */
    record Source(File file, String label, String coordinates, Owner owner, boolean classpath) {}

    record Result(List<Map<String, Object>> entries, List<Rule> rules,
                  List<Map<String, Object>> duplicateClasses, List<Map<String, Object>> duplicateResources) {}

    private static final String METADATA_ROOT = "META-INF/native-image/";
    private static final String SERVICES_ROOT = "META-INF/services/";
    private static final String VERSIONS_ROOT = "META-INF/versions/";
    static final String PROVENANCE = "reachability-provenance.json";

    private interface Content { byte[] read() throws IOException; }

    private record Item(String path, long size, Content content) {}

    private final Integer javaRelease;
    private final List<Map<String, Object>> entries = new ArrayList<>();
    private final List<Rule> rules = new ArrayList<>();
    private final Map<String, List<String>> classOwners = new TreeMap<>();
    private final Map<String, List<String>> resourceOwners = new TreeMap<>();

    private ClasspathScanner(Integer javaRelease) { this.javaRelease = javaRelease; }

    /** @param javaRelease feature version of the target JDK for multi-release resolution, null if unknown */
    static Result scan(List<Source> sources, Integer javaRelease) {
        var scanner = new ClasspathScanner(javaRelease);
        int index = 0;
        for (Source source : sources) {
            try {
                scanner.entry(source, source.classpath() ? index++ : -1);
            } catch (IOException ex) {
                throw new UncheckedIOException("Cannot read " + source.label(), ex);
            }
        }
        return new Result(scanner.entries, scanner.rules,
            duplicates(scanner.classOwners, "class"), duplicates(scanner.resourceOwners, "resource"));
    }

    private void entry(Source source, int index) throws IOException {
        File file = source.file();
        var json = new LinkedHashMap<String, Object>();
        if (index >= 0) json.put("index", index);
        json.put("name", source.label());
        if (source.classpath()) json.put("coordinates", source.coordinates() == null ? "UNKNOWN" : source.coordinates());
        if (file.isDirectory()) {
            json.put("kind", source.classpath() ? "directory" : "metadata-directory");
            contents(source, json, directoryItems(file.toPath()), false, null);
        } else if (file.isFile() && file.getName().endsWith(".jar")) {
            json.put("kind", "jar");
            json.put("sha256", sha256(Files.readAllBytes(file.toPath())));
            json.put("bytes", file.length());
            try (var jar = new JarFile(file)) {
                var manifest = jar.getManifest();
                boolean multiRelease = manifest != null
                    && "true".equalsIgnoreCase(manifest.getMainAttributes().getValue("Multi-Release"));
                var items = new ArrayList<Item>();
                for (var jarEntry : jar.stream().filter(e -> !e.isDirectory()).toList()) {
                    items.add(new Item(jarEntry.getName(), jarEntry.getSize(), () -> {
                        try (InputStream in = jar.getInputStream(jarEntry)) { return in.readAllBytes(); }
                    }));
                }
                items.sort((a, b) -> a.path().compareTo(b.path()));
                contents(source, json, items, true, multiRelease);
            }
        } else {
            // Native Image ignores such entries too; listing them keeps classpath order auditable.
            json.put("kind", file.exists() ? "file" : "missing");
        }
        entries.add(json);
    }

    private void contents(Source source, Map<String, Object> json, List<Item> items, boolean jar, Boolean multiRelease)
        throws IOException {
        int classes = 0, resources = 0, providers = 0;
        long resourceBytes = 0;
        boolean signed = false;
        var versions = new TreeSet<Integer>();
        var overridden = new TreeSet<String>();
        var metadata = new ArrayList<Map<String, Object>>();
        var digest = jar ? null : newDigest();
        Owner fallbackOwner = defaultOwner(source);
        for (Item item : items) {
            String path = item.path();
            if (digest != null) {
                // Directory identity is its sorted (path, content hash) list: stable across checkouts.
                digest.update((path + '\0' + sha256(item.content().read()) + '\n').getBytes(StandardCharsets.UTF_8));
            }
            if (path.startsWith(VERSIONS_ROOT)) {
                int slash = path.indexOf('/', VERSIONS_ROOT.length());
                Integer version = slash < 0 ? null : parseVersion(path.substring(VERSIONS_ROOT.length(), slash));
                if (version != null) {
                    versions.add(version);
                    if (javaRelease != null && version <= javaRelease) overridden.add(path.substring(slash + 1));
                }
                continue;
            }
            if (path.startsWith(SERVICES_ROOT) && path.indexOf('/', SERVICES_ROOT.length()) < 0) {
                providers += services(source, path, item);
                continue;
            }
            if (!source.classpath() || path.startsWith(METADATA_ROOT)) {
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (MetadataParser.isMetadataFile(name)) metadata.add(metadata(source, items, item, fallbackOwner));
                else if (path.startsWith(METADATA_ROOT) && !PROVENANCE.equals(name)) metadata.add(opaque(source, item, fallbackOwner));
                continue;
            }
            if (path.startsWith("META-INF/")) {
                signed |= path.matches("META-INF/[^/]+\\.(SF|RSA|DSA|EC)");
                continue;
            }
            if (path.endsWith(".class")) {
                if (path.equals("module-info.class")) continue;
                classes++;
                classOwners.computeIfAbsent(path.substring(0, path.length() - 6).replace('/', '.'), k -> new ArrayList<>())
                    .add(source.label());
            } else {
                resources++;
                resourceBytes += Math.max(item.size(), 0);
                resourceOwners.computeIfAbsent(path, k -> new ArrayList<>()).add(source.label());
            }
        }
        if (digest != null) json.put("sha256", HexFormat.of().formatHex(digest.digest()));
        if (source.classpath()) {
            json.put("classes", classes);
            var resourceTotals = new LinkedHashMap<String, Object>();
            resourceTotals.put("count", resources);
            resourceTotals.put("bytes", resourceBytes);
            json.put("resources", resourceTotals);
            if (jar) json.put("signed", signed);
            if (providers > 0) json.put("serviceProviders", providers);
        }
        if (Boolean.TRUE.equals(multiRelease)) {
            var mr = new LinkedHashMap<String, Object>();
            mr.put("versions", new ArrayList<>(versions));
            mr.put("target", javaRelease == null ? "UNKNOWN" : javaRelease);
            mr.put("overriddenEntries", javaRelease == null ? "UNKNOWN" : overridden.size());
            json.put("multiRelease", mr);
        } else if (!versions.isEmpty()) {
            // Versioned entries without the manifest attribute are inert at run time.
            json.put("inertVersionedEntries", new ArrayList<>(versions));
        }
        if (!metadata.isEmpty()) json.put("metadata", metadata);
    }

    private Map<String, Object> metadata(Source source, List<Item> items, Item item, Owner fallbackOwner) throws IOException {
        byte[] bytes = item.content().read();
        String hash = sha256(bytes);
        String directory = item.path().substring(0, item.path().lastIndexOf('/') + 1);
        Owner owner = fallbackOwner;
        String generator = null;
        for (Item sibling : items) {
            if (!sibling.path().equals(directory + PROVENANCE)) continue;
            // The sidecar lets a metadata producer say what the JSON schema cannot: that the rules
            // are a trace of one workload, or generator output. An unreadable sidecar changes nothing.
            try {
                var provenance = Json.object(Json.parse(new String(sibling.content().read(), StandardCharsets.UTF_8)));
                if (provenance != null) {
                    Owner declared = Owner.parse(String.valueOf(provenance.get("owner")));
                    if (declared != null) owner = declared;
                    if (provenance.get("generator") instanceof String name) generator = name;
                }
            } catch (RuntimeException malformed) {
                rules.add(Rule.of(Kind.UNKNOWN, directory + PROVENANCE, null, null, null, "unparseable provenance sidecar",
                    new Origin(fallbackOwner, source.label(), directory + PROVENANCE, null)));
            }
        }
        var origin = new Origin(owner, source.label(), item.path(), hash);
        var parsed = MetadataParser.parse(item.path().substring(item.path().lastIndexOf('/') + 1),
            new String(bytes, StandardCharsets.UTF_8), origin);
        rules.addAll(parsed);
        var json = new LinkedHashMap<String, Object>();
        json.put("path", item.path());
        json.put("sha256", hash);
        json.put("owner", owner.id);
        if (generator != null) json.put("generator", generator);
        json.put("rules", parsed.size());
        return json;
    }

    /** Files such as native-image.properties carry build arguments, not rules: listed, not parsed. */
    private Map<String, Object> opaque(Source source, Item item, Owner owner) throws IOException {
        String hash = sha256(item.content().read());
        rules.add(Rule.of(Kind.UNKNOWN, item.path(), null, null, null, "Native Image configuration file that is not rule metadata",
            new Origin(owner, source.label(), item.path(), hash)));
        var json = new LinkedHashMap<String, Object>();
        json.put("path", item.path());
        json.put("sha256", hash);
        json.put("owner", owner.id);
        json.put("rules", "UNKNOWN");
        return json;
    }

    private int services(Source source, String path, Item item) throws IOException {
        String service = path.substring(SERVICES_ROOT.length());
        byte[] bytes = item.content().read();
        var origin = new Origin(defaultOwner(source), source.label(), path, sha256(bytes));
        int count = 0;
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\R")) {
            int comment = line.indexOf('#');
            String provider = (comment < 0 ? line : line.substring(0, comment)).strip();
            if (provider.isEmpty()) continue;
            rules.add(Rule.of(Kind.SERVICE_PROVIDER, service, provider, null, null, null, origin));
            count++;
        }
        return count;
    }

    /**
     * Resolved external modules are third-party libraries; project outputs and files Gradle did
     * not resolve from a repository were put on the classpath by the build itself.
     */
    private static Owner defaultOwner(Source source) {
        if (source.owner() != null) return source.owner();
        return source.coordinates() != null && !source.coordinates().startsWith("project ") ? Owner.LIBRARY : Owner.APPLICATION;
    }

    private static List<Item> directoryItems(Path root) throws IOException {
        var items = new ArrayList<Item>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String relative = root.relativize(path).toString().replace(File.separatorChar, '/');
                items.add(new Item(relative, Files.size(path), () -> Files.readAllBytes(path)));
            }
        }
        items.sort((a, b) -> a.path().compareTo(b.path()));
        return items;
    }

    /** First classpath entry wins at run time, so the report names it explicitly. */
    private static List<Map<String, Object>> duplicates(Map<String, List<String>> owners, String what) {
        var result = new ArrayList<Map<String, Object>>();
        for (var entry : owners.entrySet()) {
            if (entry.getValue().size() < 2) continue;
            var json = new LinkedHashMap<String, Object>();
            json.put(what, entry.getKey());
            json.put("winner", entry.getValue().get(0));
            json.put("entries", entry.getValue());
            result.add(json);
        }
        return result;
    }

    private static Integer parseVersion(String text) {
        try {
            return Integer.valueOf(text);
        } catch (NumberFormatException notVersioned) {
            return null;
        }
    }

    static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(newDigest().digest(bytes));
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
