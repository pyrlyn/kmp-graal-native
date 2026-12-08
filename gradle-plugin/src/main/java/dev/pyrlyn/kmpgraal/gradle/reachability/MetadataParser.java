package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Origin;

/**
 * Turns Native Image metadata documents into normalized {@link Rule}s. It reads the current
 * {@code reachability-metadata.json} (schema v1.2.0, GraalVM for JDK 25), its v1.1.0 predecessor
 * and the legacy split {@code *-config.json} files, because third-party artifacts still ship all
 * of them. Anything it does not understand becomes an {@link Kind#UNKNOWN} rule: a source is
 * never silently dropped or reinterpreted.
 */
final class MetadataParser {
    static final String REACHABILITY = "reachability-metadata.json";
    private static final List<String> LEGACY = List.of("reflect-config.json", "jni-config.json",
        "resource-config.json", "proxy-config.json", "serialization-config.json");

    private final Origin origin;
    private final List<Rule> rules = new ArrayList<>();

    private MetadataParser(Origin origin) { this.origin = origin; }

    static boolean isMetadataFile(String fileName) {
        return REACHABILITY.equals(fileName) || LEGACY.contains(fileName);
    }

    static List<Rule> parse(String fileName, String text, Origin origin) {
        var parser = new MetadataParser(origin);
        Object document;
        try {
            document = Json.parse(text);
        } catch (RuntimeException malformed) {
            parser.unknown("document", "unparseable JSON: " + malformed.getClass().getSimpleName());
            return parser.rules;
        }
        switch (fileName) {
            case REACHABILITY -> parser.reachability(document);
            case "reflect-config.json" -> parser.entries(document, false, "reflection");
            case "jni-config.json" -> parser.entries(document, true, "jni");
            case "resource-config.json" -> parser.resourceConfig(document);
            case "proxy-config.json" -> parser.proxies(document);
            case "serialization-config.json" -> parser.serialization(document);
            default -> parser.unknown("document", "unsupported metadata file " + fileName);
        }
        return parser.rules;
    }

    private void reachability(Object document) {
        var root = Json.object(document);
        if (root == null) { unknown("document", "expected a JSON object"); return; }
        for (var section : root.entrySet()) {
            Object value = section.getValue();
            switch (section.getKey()) {
                case "comment" -> { }
                case "reflection" -> entries(value, false, "reflection");
                case "jni" -> entries(value, true, "jni");
                case "resources" -> resources(value);
                case "bundles" -> bundles(value);
                case "serialization" -> serialization(value);
                case "foreign" -> foreign(value);
                default -> unknown(section.getKey(), "unknown top-level section");
            }
        }
    }

    private void entries(Object value, boolean jniSection, String section) {
        var list = Json.array(value);
        if (list == null) { unknown(section, "expected an array"); return; }
        for (Object item : list) {
            var entry = Json.object(item);
            if (entry == null) { unknown(section, "expected an object entry"); continue; }
            typeEntry(entry, jniSection, section);
        }
    }

    private void typeEntry(Map<String, Object> entry, boolean jniSection, String section) {
        Object rawType = entry.containsKey("type") ? entry.get("type") : entry.get("name");
        String condition = condition(entry);
        String reason = reason(entry);
        var special = Json.object(rawType);
        if (special != null) {
            if (special.get("proxy") instanceof List<?> interfaces) {
                add(Kind.PROXY, join(interfaces), null, null, condition, reason);
            } else if (special.containsKey("lambda")) {
                add(Kind.LAMBDA, Json.write(special.get("lambda")).strip(), null, null, condition, reason);
            } else {
                unknown(section, "unknown type descriptor");
            }
            return;
        }
        if (!(rawType instanceof String type)) { unknown(section, "entry without a type"); return; }
        // In the JDK 25 schema one entry carries both: listed members get reflective access, and
        // JNI access too when the entry is flagged. Emitting two rules keeps the kinds independent.
        boolean reflection = !jniSection;
        boolean jni = jniSection || Boolean.TRUE.equals(entry.get("jniAccessible"));
        if (reflection) add(Kind.REFLECTION_TYPE, type, null, null, condition, reason);
        if (jni) add(Kind.JNI_TYPE, type, null, null, condition, reason);
        for (var attribute : entry.entrySet()) {
            Object value = attribute.getValue();
            String key = attribute.getKey();
            switch (key) {
                case "type", "name", "condition", "reason", "jniAccessible" -> { }
                case "methods" -> executables(type, value, reflection, jni, false, condition, reason, section);
                case "queriedMethods" -> executables(type, value, reflection, false, true, condition, reason, section);
                case "fields" -> fields(type, value, reflection, jni, condition, reason, section);
                case "allDeclaredMethods" -> bulk(type, value, Rule.DECLARED_METHODS, false, reflection, jni, condition, reason);
                case "allPublicMethods" -> bulk(type, value, Rule.PUBLIC_METHODS, false, reflection, jni, condition, reason);
                case "allDeclaredConstructors" -> bulk(type, value, Rule.DECLARED_CONSTRUCTORS, false, reflection, jni, condition, reason);
                case "allPublicConstructors" -> bulk(type, value, Rule.PUBLIC_CONSTRUCTORS, false, reflection, jni, condition, reason);
                case "allDeclaredFields" -> bulkFields(type, value, Rule.DECLARED_FIELDS, reflection, jni, condition, reason);
                case "allPublicFields" -> bulkFields(type, value, Rule.PUBLIC_FIELDS, reflection, jni, condition, reason);
                case "queryAllDeclaredMethods" -> bulk(type, value, Rule.DECLARED_METHODS, true, reflection, false, condition, reason);
                case "queryAllPublicMethods" -> bulk(type, value, Rule.PUBLIC_METHODS, true, reflection, false, condition, reason);
                case "queryAllDeclaredConstructors" -> bulk(type, value, Rule.DECLARED_CONSTRUCTORS, true, reflection, false, condition, reason);
                case "queryAllPublicConstructors" -> bulk(type, value, Rule.PUBLIC_CONSTRUCTORS, true, reflection, false, condition, reason);
                case "unsafeAllocated" -> flag(value, Kind.REFLECTION_UNSAFE_ALLOCATED, type, condition, reason);
                case "serializable" -> flag(value, Kind.SERIALIZATION, type, condition, reason);
                default -> rules.add(Rule.of(Kind.UNKNOWN, type, key, null, condition, "unknown attribute in " + section, origin));
            }
        }
    }

    private void executables(String type, Object value, boolean reflection, boolean jni, boolean queryOnly,
                             String condition, String reason, String section) {
        var list = Json.array(value);
        if (list == null) { unknown(section, "methods of " + type + " is not an array"); return; }
        for (Object item : list) {
            var method = Json.object(item);
            if (method == null || !(method.get("name") instanceof String name)) {
                unknown(section, "method of " + type + " without a name");
                continue;
            }
            // Legacy files may omit parameterTypes, meaning every overload; that must stay
            // distinguishable from the exact no-argument signature "name()".
            String member = method.get("parameterTypes") instanceof List<?> parameters
                ? name + "(" + join(parameters) + ")" : name + "(*)";
            if (reflection) add(queryOnly ? Kind.REFLECTION_QUERY : Kind.REFLECTION_INVOKE, type, member, null, condition, reason);
            if (jni) add(Kind.JNI_INVOKE, type, member, null, condition, reason);
        }
    }

    private void fields(String type, Object value, boolean reflection, boolean jni,
                        String condition, String reason, String section) {
        var list = Json.array(value);
        if (list == null) { unknown(section, "fields of " + type + " is not an array"); return; }
        for (Object item : list) {
            var field = Json.object(item);
            if (field == null || !(field.get("name") instanceof String name)) {
                unknown(section, "field of " + type + " without a name");
                continue;
            }
            if (reflection) add(Kind.REFLECTION_FIELD, type, name, null, condition, reason);
            if (jni) add(Kind.JNI_FIELD, type, name, null, condition, reason);
        }
    }

    private void bulk(String type, Object value, String member, boolean queryOnly, boolean reflection, boolean jni,
                      String condition, String reason) {
        if (!Boolean.TRUE.equals(value)) return;
        if (reflection) add(queryOnly ? Kind.REFLECTION_QUERY : Kind.REFLECTION_INVOKE, type, member, null, condition, reason);
        if (jni) add(Kind.JNI_INVOKE, type, member, null, condition, reason);
    }

    private void bulkFields(String type, Object value, String member, boolean reflection, boolean jni,
                            String condition, String reason) {
        if (!Boolean.TRUE.equals(value)) return;
        if (reflection) add(Kind.REFLECTION_FIELD, type, member, null, condition, reason);
        if (jni) add(Kind.JNI_FIELD, type, member, null, condition, reason);
    }

    private void flag(Object value, Kind kind, String type, String condition, String reason) {
        if (Boolean.TRUE.equals(value)) add(kind, type, null, null, condition, reason);
    }

    private void resources(Object value) {
        var legacy = Json.object(value);
        if (legacy != null) {
            // resource-config.json nests regex includes/excludes; excludes change lookup results,
            // so they are kept verbatim as UNKNOWN instead of being modelled as an inclusion.
            patterns(legacy.get("includes"), false);
            patterns(legacy.get("excludes"), true);
            return;
        }
        var list = Json.array(value);
        if (list == null) { unknown("resources", "expected an array"); return; }
        for (Object item : list) {
            var entry = Json.object(item);
            if (entry == null) { unknown("resources", "expected an object entry"); continue; }
            String module = entry.get("module") instanceof String name ? name : null;
            if (entry.get("glob") instanceof String glob) {
                add(Kind.RESOURCE_GLOB, glob, null, module, condition(entry), reason(entry));
            } else if (entry.get("bundle") instanceof String bundle) {
                add(Kind.RESOURCE_BUNDLE, bundle, null, module, condition(entry), reason(entry));
            } else if (entry.get("pattern") instanceof String pattern) {
                add(Kind.RESOURCE_GLOB, "regex:" + pattern, null, module, condition(entry), reason(entry));
            } else {
                unknown("resources", "entry without glob, bundle or pattern");
            }
        }
    }

    private void patterns(Object value, boolean exclude) {
        var list = Json.array(value);
        if (list == null) return;
        for (Object item : list) {
            var entry = Json.object(item);
            if (entry == null || !(entry.get("pattern") instanceof String pattern)) {
                unknown("resources", "pattern entry without a pattern");
            } else if (exclude) {
                rules.add(Rule.of(Kind.UNKNOWN, "regex:" + pattern, "exclude", null, condition(entry), "resource exclusion pattern", origin));
            } else {
                add(Kind.RESOURCE_GLOB, "regex:" + pattern, null, null, condition(entry), reason(entry));
            }
        }
    }

    private void resourceConfig(Object document) {
        var root = Json.object(document);
        if (root == null) { unknown("document", "expected a JSON object"); return; }
        for (var section : root.entrySet()) {
            switch (section.getKey()) {
                case "resources", "globs" -> resources(section.getValue());
                case "bundles" -> bundles(section.getValue());
                default -> unknown(section.getKey(), "unknown resource-config section");
            }
        }
    }

    private void bundles(Object value) {
        var list = Json.array(value);
        if (list == null) { unknown("bundles", "expected an array"); return; }
        for (Object item : list) {
            var entry = Json.object(item);
            if (entry == null || !(entry.get("name") instanceof String name)) {
                unknown("bundles", "bundle without a name");
                continue;
            }
            String locales = entry.get("locales") instanceof List<?> selected ? "locales=" + join(selected) : null;
            add(Kind.RESOURCE_BUNDLE, name, locales, null, condition(entry), reason(entry));
        }
    }

    private void serialization(Object value) {
        var sections = Json.object(value);
        if (sections != null) {
            for (var section : sections.entrySet()) {
                if ("types".equals(section.getKey())) serialization(section.getValue());
                else unknown("serialization." + section.getKey(), "serialization section kept verbatim");
            }
            return;
        }
        var list = Json.array(value);
        if (list == null) { unknown("serialization", "expected an array"); return; }
        for (Object item : list) {
            var entry = Json.object(item);
            Object type = entry == null ? null : entry.containsKey("type") ? entry.get("type") : entry.get("name");
            if (type instanceof String name) add(Kind.SERIALIZATION, name, null, null, condition(entry), reason(entry));
            else unknown("serialization", "entry without a type");
        }
    }

    private void proxies(Object document) {
        var list = Json.array(document);
        if (list == null) { unknown("document", "expected an array"); return; }
        for (Object item : list) {
            var entry = Json.object(item);
            Object interfaces = entry == null ? item : entry.get("interfaces");
            if (interfaces instanceof List<?> names) {
                add(Kind.PROXY, join(names), null, null, entry == null ? null : condition(entry), entry == null ? null : reason(entry));
            } else {
                unknown("proxy", "entry without interfaces");
            }
        }
    }

    private void foreign(Object value) {
        var root = Json.object(value);
        if (root == null) { unknown("foreign", "expected an object"); return; }
        for (var section : root.entrySet()) {
            Kind kind = switch (section.getKey()) {
                case "downcalls" -> Kind.FOREIGN_DOWNCALL;
                case "upcalls" -> Kind.FOREIGN_UPCALL;
                case "directUpcalls" -> Kind.FOREIGN_DIRECT_UPCALL;
                default -> null;
            };
            var list = Json.array(section.getValue());
            if (kind == null || list == null) { unknown("foreign." + section.getKey(), "unknown foreign section"); continue; }
            for (Object item : list) {
                var entry = Json.object(item);
                if (entry == null) { unknown("foreign", "expected an object entry"); continue; }
                String signature = entry.get("returnType") + "(" +
                    (entry.get("parameterTypes") instanceof List<?> parameters ? join(parameters) : "") + ")";
                // Linker options change the generated stub, so they are part of the identity.
                String options = entry.get("options") == null ? "" : " " + Json.write(entry.get("options")).strip();
                if (kind == Kind.FOREIGN_DIRECT_UPCALL) {
                    add(kind, String.valueOf(entry.get("class")), entry.get("method") + ":" + signature + options, null, condition(entry), reason(entry));
                } else {
                    add(kind, signature + options, null, null, condition(entry), reason(entry));
                }
            }
        }
    }

    private void add(Kind kind, String type, String member, String module, String condition, String reason) {
        rules.add(Rule.of(kind, type, member, module, condition, reason, origin));
    }

    private void unknown(String where, String why) {
        rules.add(Rule.of(Kind.UNKNOWN, where, null, null, null, why, origin));
    }

    private static String condition(Map<String, Object> entry) {
        var condition = Json.object(entry.get("condition"));
        if (condition == null) return null;
        // typeReachable (legacy) triggers on static reachability, typeReached at run time: they are
        // different contracts and must not compare equal.
        if (condition.get("typeReached") instanceof String type) return "typeReached=" + type;
        if (condition.get("typeReachable") instanceof String type) return "typeReachable=" + type;
        return "unknown=" + Json.write(condition).strip();
    }

    private static String reason(Map<String, Object> entry) {
        Object reason = entry.get("reason");
        if (reason instanceof String text) return text;
        if (reason instanceof List<?> lines) return lines.stream().map(String::valueOf).collect(Collectors.joining(" "));
        return null;
    }

    private static String join(List<?> names) {
        return names.stream().map(String::valueOf).collect(Collectors.joining(","));
    }
}
