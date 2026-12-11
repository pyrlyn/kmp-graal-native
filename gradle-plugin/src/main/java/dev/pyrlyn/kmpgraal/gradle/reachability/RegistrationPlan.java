package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import dev.pyrlyn.kmpgraal.gradle.reachability.Contract.Access;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind;
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner;

/**
 * Decides, rule by rule, what an image build keeps. The only transformation is replacing a
 * blanket registration owned by the hosted Feature with the exact members of an accepted,
 * matching contract. Rules of every other owner are never changed: metadata of the application,
 * of libraries, of the metadata repository and of traces stays as it is, and so does everything
 * the plan does not understand. Each decision carries its reason.
 */
final class RegistrationPlan {
    static final int SCHEMA = 1;
    static final String METADATA_PATH = "META-INF/native-image/kmp-graal-native/generated/reachability-metadata.json";
    static final String PROVENANCE_PATH = "META-INF/native-image/kmp-graal-native/generated/" + ClasspathScanner.PROVENANCE;
    /** Read by the hosted Feature; keep in sync with FeatureDirectives.RESOURCE in compose-feature. */
    static final String DIRECTIVES_PATH = "META-INF/kmp-graal-native/feature-directives.txt";
    static final String DIRECTIVES_HEADER = "kmp-graal-native-directives 1";
    /** First JDK whose Native Image understands the run-time {@code typeReached} condition. */
    private static final int TYPE_REACHED_SINCE = 23;
    private static final int MARKDOWN_LIST_LIMIT = 40;

    enum Mode {
        /** Nothing is generated: the image is built exactly as without the plan. */
        COMPATIBILITY,
        /** The plan is computed and reported; the image is still built as in compatibility mode. */
        AUDIT,
        /** Accepted contracts are applied to the image build. */
        OPTIMIZED;

        final String id = name().toLowerCase(Locale.ROOT);

        static Mode parse(String id) {
            for (Mode mode : values()) if (mode.id.equals(id)) return mode;
            return null;
        }
    }

    /**
     * @param classpathHashes SHA-256 by jar file name of the image classpath
     * @param inventory       inventory document of the same classpath, null when not available
     */
    record Inputs(Mode mode, String os, String arch, Integer javaRelease, boolean featureEnabled, boolean failOnMismatch,
                  Map<String, String> classpathHashes, List<Contract> contracts, Map<String, Object> inventory) {}

    /** Files to put on the image classpath, by relative path; empty unless the mode is optimized. */
    record Result(Map<String, Object> document, Map<String, String> generated) {}

    private RegistrationPlan() {}

    static Result build(Inputs inputs) {
        var unknown = new ArrayList<String>();
        var contractReports = new ArrayList<Map<String, Object>>();
        var applicable = new ArrayList<Contract>();
        var seen = new LinkedHashSet<String>();
        for (Contract contract : inputs.contracts()) {
            var report = new LinkedHashMap<String, Object>();
            report.put("id", contract.id());
            report.put("access", contract.access().id);
            report.put("source", contract.source());
            report.put("sourceSha256", contract.sha256());
            report.put("replaces", contract.replaces());
            var problems = new ArrayList<>(contract.problems());
            if (problems.isEmpty()) problems.addAll(contract.mismatches(inputs.classpathHashes(), inputs.os(), inputs.arch()));
            if (problems.isEmpty() && !seen.add(contract.id())) problems.add("another contract with id " + contract.id() + " was read first");
            if (problems.isEmpty() && !inputs.featureEnabled()) {
                // Only the hosted Feature registers blanket rules and verifies exact members.
                problems.add("the hosted Feature is disabled, so there is no blanket registration to replace");
            }
            var resources = contract.resources().stream().filter(rule -> rule.appliesTo(inputs.os(), inputs.arch())).toList();
            if (problems.isEmpty() && contract.access() == Access.RESOURCES && resources.isEmpty()) {
                problems.add("no resources entry for " + inputs.os() + " " + inputs.arch());
            }
            String status;
            if (!problems.isEmpty()) status = contract.problems().isEmpty() ? "not-applicable" : "rejected";
            else {
                applicable.add(contract);
                status = switch (inputs.mode()) {
                    case OPTIMIZED -> "applied";
                    case AUDIT -> "would-apply";
                    case COMPATIBILITY -> "ignored";
                };
            }
            report.put("status", status);
            report.put("problems", problems);
            report.put("exact", exactCounts(contract, inputs.os()));
            if (contract.access() == Access.RESOURCES) {
                report.put("resources", resources.stream().map(rule -> {
                    var json = new LinkedHashMap<String, Object>();
                    json.put("artifact", rule.artifact());
                    json.put("keep", rule.keep());
                    json.put("exclude", rule.exclude());
                    return json;
                }).toList());
            }
            contractReports.add(report);
        }

        var document = new LinkedHashMap<String, Object>();
        document.put("schema", SCHEMA);
        document.put("mode", inputs.mode().id);
        var target = new LinkedHashMap<String, Object>();
        target.put("os", inputs.os());
        target.put("arch", inputs.arch());
        target.put("java", inputs.javaRelease() == null ? Inventory.UNKNOWN : inputs.javaRelease());
        document.put("target", target);
        document.put("contracts", contractReports);
        document.put("decisions", decisions(inputs, applicable, unknown));

        var generated = new LinkedHashMap<String, String>();
        var generatedReport = new LinkedHashMap<String, Object>();
        if (inputs.mode() == Mode.OPTIMIZED && !applicable.isEmpty()) {
            boolean conditions = inputs.javaRelease() != null && inputs.javaRelease() >= TYPE_REACHED_SINCE;
            if (!conditions && applicable.stream().anyMatch(contract -> contract.types().stream().anyMatch(type -> !type.callers().isEmpty()))) {
                unknown.add("typeReached conditions omitted: the target JDK is "
                    + (inputs.javaRelease() == null ? "unknown" : "older than " + TYPE_REACHED_SINCE) + ", so the rules are emitted unconditionally");
            }
            var metadata = metadata(applicable, inputs.os(), conditions);
            if (!metadata.isEmpty()) {
                var root = new LinkedHashMap<String, Object>();
                root.put("reflection", metadata);
                generated.put(METADATA_PATH, Json.write(root));
                var provenance = new LinkedHashMap<String, Object>();
                provenance.put("schema", 1);
                provenance.put("owner", Owner.GENERATED.id);
                provenance.put("generator", "kmpGraalNativePlan");
                provenance.put("contracts", applicable.stream().filter(contract -> contract.access() == Access.REFLECTION).map(Contract::id).toList());
                generated.put(PROVENANCE_PATH, Json.write(provenance));
            }
            generated.put(DIRECTIVES_PATH, directives(applicable, inputs));
            generatedReport.put("metadataEntries", metadata.size());
        }
        generatedReport.put("files", new ArrayList<>(generated.keySet()));
        document.put("generated", generatedReport);
        document.put("unknown", unknown);
        return new Result(document, generated);
    }

    private static Map<String, Object> exactCounts(Contract contract, String os) {
        int types = 0, methods = 0, fields = 0, otherPlatforms = 0;
        for (var type : contract.types()) {
            if (!type.appliesTo(os)) {
                otherPlatforms++;
                continue;
            }
            types++;
            methods += type.methods().size();
            fields += type.fields().size();
        }
        var json = new LinkedHashMap<String, Object>();
        json.put("types", types);
        json.put("methods", methods);
        json.put("fields", fields);
        json.put("typesOfOtherPlatforms", otherPlatforms);
        return json;
    }

    /**
     * Which contract owns a Feature rule of this kind and type, or null. For a resource the type is
     * the entry name and {@code jar} the classpath entry the Feature took it from.
     */
    private static Contract owner(List<Contract> applicable, Kind kind, String type, String jar, Inputs inputs) {
        if (kind == Kind.RESOURCE_GLOB) {
            for (Contract contract : applicable) {
                for (var rule : contract.resources()) {
                    if (rule.appliesTo(inputs.os(), inputs.arch()) && rule.artifact().equals(jar) && rule.exclude().contains(type)) return contract;
                }
            }
            return null;
        }
        Access access = switch (kind) {
            case JNI_TYPE, JNI_INVOKE, JNI_FIELD -> Access.JNI;
            case REFLECTION_TYPE, REFLECTION_QUERY, REFLECTION_INVOKE, REFLECTION_FIELD -> Access.REFLECTION;
            default -> null;
        };
        if (access == null) return null;
        for (Contract contract : applicable) {
            if (contract.access() != access) continue;
            for (String scope : contract.replaces()) {
                if (type.startsWith(scope + ".")) return contract;
            }
        }
        return null;
    }

    /**
     * Counts per status, owner and kind, plus every rule a contract replaces. Without an
     * inventory that includes the Feature report the affected rules are unknown, never assumed.
     */
    private static Object decisions(Inputs inputs, List<Contract> applicable, List<String> unknown) {
        if (inputs.inventory() == null || !(inputs.inventory().get("rules") instanceof List<?> rules)) {
            unknown.add("per-rule decisions: no inventory supplied");
            return Inventory.UNKNOWN;
        }
        if (inputs.featureEnabled() && !(inputs.inventory().get("feature") instanceof Map)) {
            unknown.add("rules of the hosted Feature: the inventory was built without a Feature report, so the rules a contract replaces cannot be listed");
        }
        String replaced = switch (inputs.mode()) {
            case OPTIMIZED -> "replaced";
            case AUDIT -> "replaceable";
            case COMPATIBILITY -> "retained";
        };
        var counts = new TreeMap<String, Integer>();
        var replacedRules = new ArrayList<Map<String, Object>>();
        var keys = new LinkedHashSet<String>();
        int duplicates = 0;
        for (Object item : rules) {
            var rule = Json.object(item);
            String owner = String.valueOf(rule.get("owner"));
            String kind = String.valueOf(rule.get("kind"));
            String key = kind + ":" + rule.get("type") + "#" + rule.get("member") + " if " + rule.get("condition");
            // The same rule from two sources is merged by Native Image; neither source is edited.
            if (!keys.add(key)) duplicates++;
            String status = "retained";
            Contract contract = null;
            // An exact rule the Feature registered for a contract is already the result, not an input.
            if (Owner.FEATURE.id.equals(owner) && !String.valueOf(rule.get("reason")).startsWith("contract ")) {
                Kind parsed = null;
                for (Kind candidate : Kind.values()) if (candidate.id.equals(kind)) parsed = candidate;
                contract = parsed == null ? null
                    : owner(applicable, parsed, String.valueOf(rule.get("type")), String.valueOf(rule.get("entry")), inputs);
                if (contract != null) status = replaced;
            }
            counts.merge(status + " " + owner + " " + kind, 1, Integer::sum);
            if (contract != null && inputs.mode() != Mode.COMPATIBILITY) {
                var json = new LinkedHashMap<String, Object>();
                json.put("kind", kind);
                json.put("type", rule.get("type"));
                if (rule.get("member") != null) json.put("member", rule.get("member"));
                if (rule.get("members") != null) json.put("members", rule.get("members"));
                json.put("status", status);
                json.put("contract", contract.id());
                replacedRules.add(json);
            }
        }
        var summary = new ArrayList<Map<String, Object>>();
        for (var entry : counts.entrySet()) {
            String[] parts = entry.getKey().split(" ");
            var json = new LinkedHashMap<String, Object>();
            json.put("status", parts[0]);
            json.put("owner", parts[1]);
            json.put("kind", parts[2]);
            json.put("rules", entry.getValue());
            json.put("reason", parts[0].equals("retained")
                ? (Owner.FEATURE.id.equals(parts[1]) ? "no applicable contract covers it" : "rules of this owner are never changed")
                : Kind.RESOURCE_GLOB.id.equals(parts[2]) ? "a contract shows that this image never requests the entry"
                : "an exact contract lists every member this package needs");
            summary.add(json);
        }
        var json = new LinkedHashMap<String, Object>();
        json.put("summary", summary);
        json.put("duplicateRules", duplicates);
        json.put("rules", replacedRules);
        return json;
    }

    /**
     * Reflection entries in the reachability-metadata.json schema. Listing a method grants
     * invocation; a queried member needs only its type entry, which already allows lookups.
     * One entry per caller carries that caller as condition: the caller runs, hence is reached,
     * before it can perform the access. A type without known callers is unconditional.
     */
    private static List<Map<String, Object>> metadata(List<Contract> applicable, String os, boolean conditions) {
        var entries = new LinkedHashMap<String, Map<String, Object>>();
        for (Contract contract : applicable) {
            if (contract.access() != Access.REFLECTION) continue;
            for (var type : contract.types()) {
                if (!type.appliesTo(os)) continue;
                List<String> callers = conditions && !type.callers().isEmpty() ? type.callers() : java.util.Collections.singletonList(null);
                for (String caller : callers) {
                    // Two contracts naming the same type under the same condition describe one entry.
                    var entry = entries.computeIfAbsent(type.name() + " if " + caller, ignored -> {
                        var json = new LinkedHashMap<String, Object>();
                        if (caller != null) json.put("condition", Map.of("typeReached", caller));
                        json.put("type", type.name());
                        return json;
                    });
                    merge(entry, "methods", type.methods().stream().filter(member -> !member.query()).map(member -> {
                        var json = new LinkedHashMap<String, Object>();
                        json.put("name", member.name());
                        json.put("parameterTypes", Descriptors.parameterTypes(member.descriptor()));
                        return (Map<String, Object>) json;
                    }).toList());
                    merge(entry, "fields", type.fields().stream().filter(member -> !member.query())
                        .map(member -> Map.<String, Object>of("name", member.name())).toList());
                }
            }
        }
        return new ArrayList<>(entries.values());
    }

    @SuppressWarnings("unchecked")
    private static void merge(Map<String, Object> entry, String key, List<Map<String, Object>> members) {
        if (members.isEmpty()) return;
        var existing = (List<Map<String, Object>>) entry.computeIfAbsent(key, ignored -> new ArrayList<Map<String, Object>>());
        for (var member : members) if (!existing.contains(member)) existing.add(member);
    }

    /** Statements for the hosted Feature; the format is documented on FeatureDirectives.parse. */
    private static String directives(List<Contract> applicable, Inputs inputs) {
        var out = new StringBuilder(DIRECTIVES_HEADER).append('\n');
        for (Contract contract : applicable) {
            out.append("contract ").append(contract.id()).append(inputs.failOnMismatch() ? " fail" : " fallback").append('\n');
            for (var artifact : contract.artifacts()) {
                if (artifact.appliesTo(inputs.os(), inputs.arch())) out.append("artifact ").append(artifact.name()).append(' ').append(artifact.sha256()).append('\n');
            }
            boolean jni = contract.access() == Access.JNI;
            for (var rule : contract.resources()) {
                if (!rule.appliesTo(inputs.os(), inputs.arch())) continue;
                out.append("platform ").append(rule.os()).append(' ').append(rule.arch()).append('\n');
                for (String name : rule.keep()) out.append("resource-keep ").append(rule.artifact()).append(' ').append(name).append('\n');
                for (String name : rule.exclude()) out.append("resource-exclude ").append(rule.artifact()).append(' ').append(name).append('\n');
            }
            for (String scope : contract.replaces()) out.append("scope ").append(contract.access().id).append(' ').append(scope).append('\n');
            for (var type : contract.types()) {
                if (!type.appliesTo(inputs.os())) continue;
                out.append(jni ? "jni-class " : "expect-class ").append(type.name()).append('\n');
                for (var method : type.methods()) {
                    out.append(jni ? "jni-method " : "expect-method ").append(type.name()).append(' ')
                        .append(method.name()).append(' ').append(method.descriptor()).append('\n');
                }
                for (var field : type.fields()) {
                    out.append(jni ? "jni-field " : "expect-field ").append(type.name()).append(' ').append(field.name());
                    if (jni) out.append(' ').append(field.descriptor());
                    out.append('\n');
                }
            }
        }
        return out.toString();
    }

    private static String names(Object list) {
        var names = Json.array(list).stream().map(name -> "`" + name + "`").toList();
        return names.isEmpty() ? "nothing" : String.join(", ", names);
    }

    static String markdown(Map<String, Object> document) {
        var out = new StringBuilder("# Registration plan\n\n");
        out.append("Mode: `").append(document.get("mode")).append("`. Target: `").append(Json.write(document.get("target")).strip()).append("`\n\n");
        out.append("## Contracts\n\n");
        var contracts = Json.array(document.get("contracts"));
        if (contracts.isEmpty()) out.append("None supplied: every registration is retained.\n");
        else out.append("| Contract | Access | Status | Replaces | Exact types | Methods | Fields |\n|---|---|---|---|---:|---:|---:|\n");
        for (Object item : contracts) {
            var contract = Json.object(item);
            var exact = Json.object(contract.get("exact"));
            out.append("| `").append(contract.get("id")).append("` | ").append(contract.get("access")).append(" | ").append(contract.get("status"))
                .append(" | ").append(String.join(", ", Json.array(contract.get("replaces")).stream().map(String::valueOf).toList()))
                .append(" | ").append(exact.get("types")).append(" | ").append(exact.get("methods")).append(" | ").append(exact.get("fields")).append(" |\n");
        }
        for (Object item : contracts) {
            var contract = Json.object(item);
            var problems = Json.array(contract.get("problems"));
            if (problems.isEmpty()) continue;
            out.append("\n`").append(contract.get("id")).append("` is ").append(contract.get("status")).append(", blanket registration stays:\n\n");
            for (Object problem : problems) out.append("- ").append(problem).append('\n');
        }
        for (Object item : contracts) {
            var contract = Json.object(item);
            for (Object rule : contract.get("resources") == null ? List.of() : Json.array(contract.get("resources"))) {
                var json = Json.object(rule);
                out.append("\n`").append(contract.get("id")).append("`, `").append(json.get("artifact")).append("`: keeps ")
                    .append(names(json.get("keep"))).append("; does not embed ").append(names(json.get("exclude"))).append(".\n");
            }
        }
        out.append("\n## Decisions\n\n");
        if (document.get("decisions") instanceof Map<?, ?> decisions) {
            out.append("| Status | Owner | Kind | Rules | Reason |\n|---|---|---|---:|---|\n");
            for (Object item : Json.array(decisions.get("summary"))) {
                var row = Json.object(item);
                out.append("| ").append(row.get("status")).append(" | ").append(row.get("owner")).append(" | ").append(row.get("kind"))
                    .append(" | ").append(row.get("rules")).append(" | ").append(row.get("reason")).append(" |\n");
            }
            out.append("\nRules supplied by more than one source: ").append(decisions.get("duplicateRules")).append(" (merged by Native Image, no source is edited).\n");
            var rules = Json.array(decisions.get("rules"));
            if (!rules.isEmpty()) {
                out.append("\nRules taken over by a contract (first ").append(Math.min(rules.size(), MARKDOWN_LIST_LIMIT)).append(" of ").append(rules.size()).append("):\n\n");
                for (Object item : rules.subList(0, Math.min(rules.size(), MARKDOWN_LIST_LIMIT))) {
                    var rule = Json.object(item);
                    out.append("- `").append(rule.get("kind")).append(' ').append(rule.get("type"))
                        .append(rule.get("member") == null ? "" : "#" + rule.get("member")).append("` → `").append(rule.get("contract")).append("`\n");
                }
            }
        } else {
            out.append("UNKNOWN: no inventory was supplied.\n");
        }
        out.append("\n## Generated\n\n");
        var files = Json.array(Json.object(document.get("generated")).get("files"));
        if (files.isEmpty()) out.append("Nothing: the image is built as in compatibility mode.\n");
        for (Object file : files) out.append("- `").append(file).append("`\n");
        var unknown = Json.array(document.get("unknown"));
        if (!unknown.isEmpty()) {
            out.append("\n## Unknown\n\n");
            for (Object item : unknown) out.append("- ").append(item).append('\n');
        }
        return out.toString();
    }
}
