package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Origin;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner;

/**
 * The reachability inventory document: classpath entries, every registration rule with its
 * origin, and a summary. It states what is known and lists what is not under {@code unknown};
 * it never infers a retention cause that no input proves.
 */
final class Inventory {
    static final int SCHEMA = 1;
    static final String UNKNOWN = "UNKNOWN";
    /** Entry name of rules the Feature registered for an exact contract instead of a jar scan. */
    static final String FEATURE_DIRECTIVES = "feature-directives";
    private static final int TOP = 10;
    private static final int MARKDOWN_LIST_LIMIT = 20;

    /**
     * @param target        path-free description of the build target (os, arch, versions, modes)
     * @param featureReport JSON written by the hosted Feature during an image build, or null
     * @param buildOutput   Native Image build-output JSON of the same build, or null
     */
    record Inputs(List<ClasspathScanner.Source> sources, Integer javaRelease, Map<String, Object> target,
                  boolean featureEnabled, String featureReport, String buildOutput) {}

    private Inventory() {}

    static Map<String, Object> build(Inputs inputs) {
        var scan = ClasspathScanner.scan(inputs.sources(), inputs.javaRelease());
        var rules = new ArrayList<>(scan.rules());
        var unknown = new ArrayList<String>();
        var document = new LinkedHashMap<String, Object>();
        document.put("schema", SCHEMA);
        document.put("target", inputs.target());

        var feature = featureRules(inputs, rules, unknown);
        if (inputs.javaRelease() == null) {
            unknown.add("target JDK feature version: multi-release resolution not evaluated");
        }
        for (var entry : scan.entries()) {
            if (UNKNOWN.equals(entry.get("coordinates"))) {
                unknown.add("coordinates of classpath entry " + entry.get("name"));
            }
        }
        for (Rule rule : rules) {
            if (rule.kind() == Kind.UNKNOWN) {
                unknown.add("rule in " + rule.origin().entry() + (rule.origin().source() == null ? "" : "!" + rule.origin().source())
                    + ": " + rule.type() + (rule.member() == null ? "" : "#" + rule.member()) + " (" + rule.reason() + ")");
            }
        }
        rules.sort(Comparator.comparing(Rule::key).thenComparing(r -> r.origin().owner().id)
            .thenComparing(r -> r.origin().entry()).thenComparing(r -> String.valueOf(r.origin().source())));

        var image = image(inputs.buildOutput(), rules, unknown);
        var summary = new LinkedHashMap<String, Object>();
        summary.put("classpath", classpathSummary(scan));
        summary.put("rules", ruleSummary(rules));
        summary.put("owners", ownerSummary(rules));
        summary.put("roots", roots(rules));
        summary.put("duplicateRules", duplicateRules(rules));
        summary.put("topEntries", topEntries(rules));
        summary.put("image", image == null ? UNKNOWN : image);
        summary.put("unknown", unknown.size());
        document.put("summary", summary);
        document.put("unknown", unknown);
        document.put("classpath", scan.entries());
        var duplicates = new LinkedHashMap<String, Object>();
        duplicates.put("classes", scan.duplicateClasses());
        duplicates.put("resources", scan.duplicateResources());
        document.put("duplicates", duplicates);
        document.put("feature", feature);
        document.put("rules", rules.stream().map(Rule::toJson).toList());
        return document;
    }

    /** Expands the Feature's own report into rules; without a report its rules are unknown, not empty. */
    private static Object featureRules(Inputs inputs, List<Rule> rules, List<String> unknown) {
        if (!inputs.featureEnabled()) return "disabled";
        var report = inputs.featureReport() == null ? null : Json.object(Json.parse(inputs.featureReport()));
        if (report == null) {
            unknown.add("registrations of the hosted Feature: no build-time report supplied "
                + "(build the image with -Ddev.pyrlyn.kmpgraal.report=<file>)");
            return UNKNOWN;
        }
        String source = String.valueOf(report.get("feature"));
        for (Object item : orEmpty(report.get("classes"))) {
            var entry = Json.object(item);
            var origin = new Origin(Owner.FEATURE, String.valueOf(entry.get("jar")), source, null);
            String type = String.valueOf(entry.get("type"));
            Integer executables = sum(entry.get("constructors"), entry.get("methods"));
            Integer fields = sum(entry.get("fields"), 0);
            // "none": an exact contract owns reflection for this class, the Feature registered JNI only.
            if (!"none".equals(entry.get("reflection"))) {
                rules.add(Rule.of(Kind.REFLECTION_TYPE, type, null, null, null, null, origin));
                rules.add(Rule.of(Kind.REFLECTION_QUERY, type, Rule.DECLARED_EXECUTABLES, null, null, null, origin).withMembers(executables));
                rules.add(Rule.of(Kind.REFLECTION_QUERY, type, Rule.DECLARED_FIELDS, null, null, null, origin).withMembers(fields));
            }
            if ("invoke".equals(entry.get("reflection"))) {
                rules.add(Rule.of(Kind.REFLECTION_INVOKE, type, Rule.DECLARED_EXECUTABLES, null, null, null, origin).withMembers(executables));
                rules.add(Rule.of(Kind.REFLECTION_FIELD, type, Rule.DECLARED_FIELDS, null, null, null, origin).withMembers(fields));
            }
            if (Boolean.TRUE.equals(entry.get("jni"))) {
                rules.add(Rule.of(Kind.JNI_TYPE, type, null, null, null, null, origin));
                rules.add(Rule.of(Kind.JNI_INVOKE, type, Rule.DECLARED_EXECUTABLES, null, null, null, origin).withMembers(executables));
                rules.add(Rule.of(Kind.JNI_FIELD, type, Rule.DECLARED_FIELDS, null, null, null, origin).withMembers(fields));
            }
        }
        for (Object item : orEmpty(report.get("resources"))) {
            var entry = Json.object(item);
            rules.add(Rule.of(Kind.RESOURCE_GLOB, String.valueOf(entry.get("name")), null, null, null, null,
                new Origin(Owner.FEATURE, String.valueOf(entry.get("jar")), source, null)));
        }
        var contracts = new ArrayList<Object>();
        for (Object item : orEmpty(report.get("contracts"))) {
            var contract = new LinkedHashMap<>(Json.object(item));
            // Exact members become rules like any other; the contract summary keeps only their number.
            var exact = orEmpty(contract.remove("exact"));
            for (Object member : exact) {
                var entry = Json.object(member);
                Kind kind = null;
                for (Kind candidate : Kind.values()) if (candidate.id.equals(entry.get("kind"))) kind = candidate;
                rules.add(Rule.of(kind == null ? Kind.UNKNOWN : kind, String.valueOf(entry.get("type")), (String) entry.get("member"), null, null,
                    "contract " + contract.get("id"), new Origin(Owner.FEATURE, FEATURE_DIRECTIVES, source, null)));
            }
            contract.put("exactRules", exact.size());
            contracts.add(contract);
        }
        for (Object problem : orEmpty(report.get("directiveProblems"))) unknown.add("Feature directives ignored: " + problem);
        var feature = new LinkedHashMap<String, Object>();
        feature.put("class", source);
        feature.put("composePresent", report.get("composePresent"));
        feature.put("policy", report.get("policy"));
        feature.put("summary", report.get("summary"));
        feature.put("unresolved", orEmpty(report.get("unresolved")));
        if (!contracts.isEmpty()) feature.put("contracts", contracts);
        return feature;
    }

    private static Map<String, Object> classpathSummary(ClasspathScanner.Result scan) {
        int entries = 0, jars = 0, directories = 0, classes = 0, multiRelease = 0, signed = 0;
        long bytes = 0;
        for (var entry : scan.entries()) {
            if (!entry.containsKey("index")) continue;
            entries++;
            if ("jar".equals(entry.get("kind"))) jars++;
            if ("directory".equals(entry.get("kind"))) directories++;
            if (entry.get("bytes") instanceof Long size) bytes += size;
            if (entry.get("classes") instanceof Integer count) classes += count;
            if (entry.containsKey("multiRelease")) multiRelease++;
            if (Boolean.TRUE.equals(entry.get("signed"))) signed++;
        }
        var json = new LinkedHashMap<String, Object>();
        json.put("entries", entries);
        json.put("jars", jars);
        json.put("directories", directories);
        json.put("jarBytes", bytes);
        json.put("classes", classes);
        json.put("multiReleaseJars", multiRelease);
        json.put("signedJars", signed);
        json.put("duplicateClasses", scan.duplicateClasses().size());
        json.put("duplicateResources", scan.duplicateResources().size());
        return json;
    }

    private static Map<String, Object> ruleSummary(List<Rule> rules) {
        var summary = new LinkedHashMap<String, Object>();
        for (Kind kind : Kind.values()) {
            int count = 0, bulk = 0;
            long bulkMembers = 0;
            boolean bulkUnknown = false;
            var distinct = new TreeSet<String>();
            for (Rule rule : rules) {
                if (rule.kind() != kind) continue;
                count++;
                distinct.add(rule.key());
                if (rule.isBulk()) {
                    bulk++;
                    if (rule.members() == null) bulkUnknown = true; else bulkMembers += rule.members();
                }
            }
            if (count == 0) continue;
            var json = new LinkedHashMap<String, Object>();
            json.put("rules", count);
            json.put("distinct", distinct.size());
            if (bulk > 0) {
                json.put("bulk", bulk);
                // A bulk rule from JSON does not say how many members it covers; do not guess.
                json.put("bulkMembers", bulkUnknown ? UNKNOWN : bulkMembers);
            }
            summary.put(kind.id, json);
        }
        return summary;
    }

    private static Map<String, Object> ownerSummary(List<Rule> rules) {
        var summary = new LinkedHashMap<String, Object>();
        for (Owner owner : Owner.values()) {
            var kinds = new LinkedHashMap<String, Object>();
            for (Kind kind : Kind.values()) {
                long count = rules.stream().filter(r -> r.origin().owner() == owner && r.kind() == kind).count();
                if (count > 0) kinds.put(kind.id, count);
            }
            if (!kinds.isEmpty()) summary.put(owner.id, kinds);
        }
        return summary;
    }

    /** Executable members registered for invocation: these, not queries, force code into the image. */
    private static Map<String, Object> roots(List<Rule> rules) {
        var exact = new TreeSet<String>();
        long bulkMembers = 0;
        boolean bulkUnknown = false;
        for (Rule rule : rules) {
            if (!rule.kind().isRoot()) continue;
            if (!rule.isBulk()) exact.add(rule.key());
            else if (rule.members() == null) bulkUnknown = true;
            else bulkMembers += rule.members();
        }
        var json = new LinkedHashMap<String, Object>();
        json.put("exactMembers", exact.size());
        json.put("bulkMembers", bulkUnknown ? UNKNOWN : bulkMembers);
        return json;
    }

    private static int duplicateRules(List<Rule> rules) {
        var counts = new TreeMap<String, Integer>();
        for (Rule rule : rules) counts.merge(rule.key(), 1, Integer::sum);
        return (int) counts.values().stream().filter(count -> count > 1).count();
    }

    private static List<Map<String, Object>> topEntries(List<Rule> rules) {
        var counts = new TreeMap<String, Integer>();
        for (Rule rule : rules) counts.merge(rule.origin().owner().id + ":" + rule.origin().entry(), 1, Integer::sum);
        var sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        var top = new ArrayList<Map<String, Object>>();
        for (var entry : sorted.subList(0, Math.min(TOP, sorted.size()))) {
            var json = new LinkedHashMap<String, Object>();
            json.put("source", entry.getKey());
            json.put("rules", entry.getValue());
            top.add(json);
        }
        return top;
    }

    /**
     * Copies the image totals of a real build and compares the registered type counts with what
     * the inventory can attribute. The remainder is registered by GraalVM itself or by something
     * this inventory does not see; which of the two is not knowable from these inputs.
     */
    private static Map<String, Object> image(String buildOutput, List<Rule> rules, List<String> unknown) {
        var output = buildOutput == null ? null : Json.object(Json.parse(buildOutput));
        if (output == null) {
            unknown.add("image totals: no Native Image build-output JSON supplied");
            return null;
        }
        var json = new LinkedHashMap<String, Object>();
        var details = Json.object(output.get("image_details"));
        var analysis = Json.object(output.get("analysis_results"));
        json.put("details", details == null ? UNKNOWN : details);
        json.put("analysis", analysis == null ? UNKNOWN : analysis);
        if (analysis != null) {
            var attribution = new LinkedHashMap<String, Object>();
            attribution.put("jniTypes", attribution(analysis, "types", "jni", distinctTypes(rules, Kind.JNI_TYPE)));
            attribution.put("reflectionTypes", attribution(analysis, "types", "reflection", distinctTypes(rules, Kind.REFLECTION_TYPE)));
            json.put("attribution", attribution);
            unknown.add("origin of registrations not attributed to a rule (GraalVM built-in or unseen): see summary.image.attribution");
        }
        return json;
    }

    private static Object attribution(Map<String, Object> analysis, String group, String key, int attributed) {
        var counts = Json.object(analysis.get(group));
        if (counts == null || !(counts.get(key) instanceof Number inImage)) return UNKNOWN;
        var json = new LinkedHashMap<String, Object>();
        json.put("inImage", inImage);
        json.put("attributedRules", attributed);
        // Rules can name types absent from the classpath, so this is a difference, not a count.
        json.put("builtInOrUnattributed", inImage.longValue() - attributed);
        return json;
    }

    private static int distinctTypes(List<Rule> rules, Kind kind) {
        var types = new TreeSet<String>();
        for (Rule rule : rules) if (rule.kind() == kind && rule.condition() == null) types.add(rule.type());
        return types.size();
    }

    private static Integer sum(Object first, Object second) {
        if (!(first instanceof Number a) || !(second instanceof Number b) || a.intValue() < 0 || b.intValue() < 0) return null;
        return a.intValue() + b.intValue();
    }

    private static List<Object> orEmpty(Object value) {
        var list = Json.array(value);
        return list == null ? List.of() : list;
    }

    static String markdown(Map<String, Object> document) {
        var out = new StringBuilder("# Reachability inventory\n\n");
        var summary = Json.object(document.get("summary"));
        out.append("Target: `").append(Json.write(document.get("target")).strip().replace("\n", " ")).append("`\n\n");
        out.append("## Classpath\n\n| Metric | Value |\n|---|---:|\n");
        Json.object(summary.get("classpath")).forEach((key, value) -> out.append("| ").append(key).append(" | ").append(value).append(" |\n"));
        out.append("\n| # | Entry | Coordinates | Kind | SHA-256 | Bytes | Classes | Metadata files |\n|---:|---|---|---|---|---:|---:|---:|\n");
        for (Object item : orEmpty(document.get("classpath"))) {
            var entry = Json.object(item);
            String hash = String.valueOf(entry.getOrDefault("sha256", ""));
            out.append("| ").append(entry.getOrDefault("index", "-")).append(" | `").append(entry.get("name")).append("` | ")
                .append(entry.getOrDefault("coordinates", "")).append(" | ").append(entry.get("kind")).append(" | ")
                .append(hash.isEmpty() ? "" : "`" + hash.substring(0, 12) + "…`").append(" | ")
                .append(entry.getOrDefault("bytes", "")).append(" | ").append(entry.getOrDefault("classes", "")).append(" | ")
                .append(orEmpty(entry.get("metadata")).size()).append(" |\n");
        }
        out.append("\n## Rules by kind\n\nQuery-only reflection keeps metadata; invocation and JNI access make code reachable.\n\n")
            .append("| Kind | Rules | Distinct | Bulk rules | Members covered by bulk rules |\n|---|---:|---:|---:|---:|\n");
        Json.object(summary.get("rules")).forEach((kind, value) -> {
            var counts = Json.object(value);
            out.append("| ").append(kind).append(" | ").append(counts.get("rules")).append(" | ").append(counts.get("distinct"))
                .append(" | ").append(counts.getOrDefault("bulk", 0)).append(" | ").append(counts.getOrDefault("bulkMembers", "")).append(" |\n");
        });
        out.append("\n## Rules by owner\n\n| Owner | Kind | Rules |\n|---|---|---:|\n");
        Json.object(summary.get("owners")).forEach((owner, kinds) -> Json.object(kinds).forEach((kind, count) ->
            out.append("| ").append(owner).append(" | ").append(kind).append(" | ").append(count).append(" |\n")));
        var roots = Json.object(summary.get("roots"));
        out.append("\nReachability roots (members registered for invocation): ").append(roots.get("exactMembers"))
            .append(" exact, ").append(roots.get("bulkMembers")).append(" through bulk rules. Rules supplied by more than one source: ")
            .append(summary.get("duplicateRules")).append(".\n");
        out.append("\n## Top rule sources\n\n| Source | Rules |\n|---|---:|\n");
        for (Object item : orEmpty(summary.get("topEntries"))) {
            var entry = Json.object(item);
            out.append("| `").append(entry.get("source")).append("` | ").append(entry.get("rules")).append(" |\n");
        }
        out.append("\n## Image\n\n");
        var image = Json.object(summary.get("image"));
        if (image == null) {
            out.append("UNKNOWN: no Native Image build-output JSON was supplied.\n");
        } else {
            out.append("```json\n").append(Json.write(image)).append("```\n");
        }
        list(out, "Duplicate classes (first classpath entry wins)", orEmpty(Json.object(document.get("duplicates")).get("classes")));
        list(out, "Duplicate resources (first classpath entry wins)", orEmpty(Json.object(document.get("duplicates")).get("resources")));
        list(out, "Unknown", orEmpty(document.get("unknown")));
        return out.toString();
    }

    private static void list(StringBuilder out, String title, List<Object> items) {
        out.append("\n## ").append(title).append("\n\n");
        if (items.isEmpty()) { out.append("None.\n"); return; }
        for (Object item : items.subList(0, Math.min(MARKDOWN_LIST_LIMIT, items.size()))) {
            out.append("- ").append(item instanceof Map ? "`" + Json.write(item).strip() + "`" : item).append('\n');
        }
        if (items.size() > MARKDOWN_LIST_LIMIT) {
            out.append("- … ").append(items.size() - MARKDOWN_LIST_LIMIT).append(" more in the JSON document\n");
        }
    }
}
