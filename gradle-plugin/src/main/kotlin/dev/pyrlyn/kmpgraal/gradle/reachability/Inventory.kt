package dev.pyrlyn.kmpgraal.gradle.reachability

import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Origin
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner
import java.util.TreeMap
import java.util.TreeSet

/**
 * The reachability inventory document: classpath entries, every registration rule with its
 * origin, and a summary. It states what is known and lists what is not under `unknown`;
 * it never infers a retention cause that no input proves.
 */
internal object Inventory {
    const val SCHEMA = 1
    const val UNKNOWN = "UNKNOWN"

    /** Entry name of rules the Feature registered for an exact contract instead of a jar scan. */
    const val FEATURE_DIRECTIVES = "feature-directives"
    private const val TOP = 10
    private const val MARKDOWN_LIST_LIMIT = 20

    /**
     * @param target        path-free description of the build target (os, arch, versions, modes)
     * @param featureReport JSON written by the hosted Feature during an image build, or null
     * @param buildOutput   Native Image build-output JSON of the same build, or null
     */
    data class Inputs(
        val sources: List<ClasspathScanner.Source>,
        val javaRelease: Int?,
        val target: Map<String, Any?>,
        val featureEnabled: Boolean,
        val featureReport: String?,
        val buildOutput: String?,
    )

    fun build(inputs: Inputs): Map<String, Any?> {
        val scan = ClasspathScanner.scan(inputs.sources, inputs.javaRelease)
        val rules = ArrayList(scan.rules)
        val unknown = ArrayList<String>()
        val document = LinkedHashMap<String, Any?>()
        document["schema"] = SCHEMA
        document["target"] = inputs.target

        val feature = featureRules(inputs, rules, unknown)
        if (inputs.javaRelease == null) {
            unknown.add("target JDK feature version: multi-release resolution not evaluated")
        }
        for (entry in scan.entries) {
            if (UNKNOWN == entry["coordinates"]) {
                unknown.add("coordinates of classpath entry " + entry["name"])
            }
        }
        for (rule in rules) {
            if (rule.kind == Kind.UNKNOWN) {
                unknown.add(
                    "rule in " + rule.origin.entry + (if (rule.origin.source == null) "" else "!" + rule.origin.source) +
                        ": " + rule.type + (if (rule.member == null) "" else "#" + rule.member) + " (" + rule.reason + ")",
                )
            }
        }
        rules.sortWith(
            compareBy<Rule> { it.key() }.thenBy { it.origin.owner.id }
                .thenBy { it.origin.entry }.thenBy { it.origin.source.toString() },
        )

        val image = image(inputs.buildOutput, rules, unknown)
        val summary = LinkedHashMap<String, Any?>()
        summary["classpath"] = classpathSummary(scan)
        summary["rules"] = ruleSummary(rules)
        summary["owners"] = ownerSummary(rules)
        summary["roots"] = roots(rules)
        summary["duplicateRules"] = duplicateRules(rules)
        summary["topEntries"] = topEntries(rules)
        summary["image"] = image ?: UNKNOWN
        summary["unknown"] = unknown.size
        document["summary"] = summary
        document["unknown"] = unknown
        document["classpath"] = scan.entries
        val duplicates = LinkedHashMap<String, Any?>()
        duplicates["classes"] = scan.duplicateClasses
        duplicates["resources"] = scan.duplicateResources
        document["duplicates"] = duplicates
        document["feature"] = feature
        document["rules"] = rules.map { it.toJson() }
        return document
    }

    /** Expands the Feature's own report into rules; without a report its rules are unknown, not empty. */
    private fun featureRules(inputs: Inputs, rules: MutableList<Rule>, unknown: MutableList<String>): Any {
        if (!inputs.featureEnabled) return "disabled"
        val report = if (inputs.featureReport == null) null else Json.asObject(Json.parse(inputs.featureReport))
        if (report == null) {
            unknown.add(
                "registrations of the hosted Feature: no build-time report supplied " +
                    "(build the image with -Ddev.pyrlyn.kmpgraal.report=<file>)",
            )
            return UNKNOWN
        }
        val source = report["feature"].toString()
        for (item in orEmpty(report["classes"])) {
            val entry = Json.requireObject(item)
            val origin = Origin(Owner.FEATURE, entry["jar"].toString(), source, null)
            val type = entry["type"].toString()
            val executables = sum(entry["constructors"], entry["methods"])
            val fields = sum(entry["fields"], 0)
            // "none": an exact contract owns reflection for this class, the Feature registered JNI only.
            if ("none" != entry["reflection"]) {
                rules.add(Rule.of(Kind.REFLECTION_TYPE, type, null, null, null, null, origin))
                rules.add(Rule.of(Kind.REFLECTION_QUERY, type, Rule.DECLARED_EXECUTABLES, null, null, null, origin).withMembers(executables))
                rules.add(Rule.of(Kind.REFLECTION_QUERY, type, Rule.DECLARED_FIELDS, null, null, null, origin).withMembers(fields))
            }
            if ("invoke" == entry["reflection"]) {
                rules.add(Rule.of(Kind.REFLECTION_INVOKE, type, Rule.DECLARED_EXECUTABLES, null, null, null, origin).withMembers(executables))
                rules.add(Rule.of(Kind.REFLECTION_FIELD, type, Rule.DECLARED_FIELDS, null, null, null, origin).withMembers(fields))
            }
            if (entry["jni"] == true) {
                rules.add(Rule.of(Kind.JNI_TYPE, type, null, null, null, null, origin))
                rules.add(Rule.of(Kind.JNI_INVOKE, type, Rule.DECLARED_EXECUTABLES, null, null, null, origin).withMembers(executables))
                rules.add(Rule.of(Kind.JNI_FIELD, type, Rule.DECLARED_FIELDS, null, null, null, origin).withMembers(fields))
            }
        }
        for (item in orEmpty(report["resources"])) {
            val entry = Json.requireObject(item)
            rules.add(
                Rule.of(
                    Kind.RESOURCE_GLOB, entry["name"].toString(), null, null, null, null,
                    Origin(Owner.FEATURE, entry["jar"].toString(), source, null),
                ),
            )
        }
        val contracts = ArrayList<Any?>()
        for (item in orEmpty(report["contracts"])) {
            val contract = LinkedHashMap(Json.requireObject(item))
            // Exact members become rules like any other; the contract summary keeps only their number.
            val exact = orEmpty(contract.remove("exact"))
            for (member in exact) {
                val entry = Json.requireObject(member)
                var kind: Kind? = null
                for (candidate in Kind.entries) if (candidate.id == entry["kind"]) kind = candidate
                rules.add(
                    Rule.of(
                        kind ?: Kind.UNKNOWN, entry["type"].toString(), entry["member"] as String?, null, null,
                        "contract " + contract["id"], Origin(Owner.FEATURE, FEATURE_DIRECTIVES, source, null),
                    ),
                )
            }
            contract["exactRules"] = exact.size
            contracts.add(contract)
        }
        for (problem in orEmpty(report["directiveProblems"])) unknown.add("Feature directives ignored: $problem")
        val feature = LinkedHashMap<String, Any?>()
        feature["class"] = source
        feature["composePresent"] = report["composePresent"]
        feature["policy"] = report["policy"]
        feature["summary"] = report["summary"]
        feature["unresolved"] = orEmpty(report["unresolved"])
        if (contracts.isNotEmpty()) feature["contracts"] = contracts
        return feature
    }

    private fun classpathSummary(scan: ClasspathScanner.Result): Map<String, Any?> {
        var entries = 0
        var jars = 0
        var directories = 0
        var classes = 0
        var multiRelease = 0
        var signed = 0
        var bytes = 0L
        for (entry in scan.entries) {
            if (!entry.containsKey("index")) continue
            entries++
            if ("jar" == entry["kind"]) jars++
            if ("directory" == entry["kind"]) directories++
            val size = entry["bytes"]
            if (size is Long) bytes += size
            val count = entry["classes"]
            if (count is Int) classes += count
            if (entry.containsKey("multiRelease")) multiRelease++
            if (entry["signed"] == true) signed++
        }
        val json = LinkedHashMap<String, Any?>()
        json["entries"] = entries
        json["jars"] = jars
        json["directories"] = directories
        json["jarBytes"] = bytes
        json["classes"] = classes
        json["multiReleaseJars"] = multiRelease
        json["signedJars"] = signed
        json["duplicateClasses"] = scan.duplicateClasses.size
        json["duplicateResources"] = scan.duplicateResources.size
        return json
    }

    private fun ruleSummary(rules: List<Rule>): Map<String, Any?> {
        val summary = LinkedHashMap<String, Any?>()
        for (kind in Kind.entries) {
            var count = 0
            var bulk = 0
            var bulkMembers = 0L
            var bulkUnknown = false
            val distinct = TreeSet<String>()
            for (rule in rules) {
                if (rule.kind != kind) continue
                count++
                distinct.add(rule.key())
                if (rule.isBulk()) {
                    bulk++
                    if (rule.members == null) bulkUnknown = true else bulkMembers += rule.members
                }
            }
            if (count == 0) continue
            val json = LinkedHashMap<String, Any?>()
            json["rules"] = count
            json["distinct"] = distinct.size
            if (bulk > 0) {
                json["bulk"] = bulk
                // A bulk rule from JSON does not say how many members it covers; do not guess.
                json["bulkMembers"] = if (bulkUnknown) UNKNOWN else bulkMembers
            }
            summary[kind.id] = json
        }
        return summary
    }

    private fun ownerSummary(rules: List<Rule>): Map<String, Any?> {
        val summary = LinkedHashMap<String, Any?>()
        for (owner in Owner.entries) {
            val kinds = LinkedHashMap<String, Any?>()
            for (kind in Kind.entries) {
                val count = rules.count { it.origin.owner == owner && it.kind == kind }.toLong()
                if (count > 0) kinds[kind.id] = count
            }
            if (kinds.isNotEmpty()) summary[owner.id] = kinds
        }
        return summary
    }

    /** Executable members registered for invocation: these, not queries, force code into the image. */
    private fun roots(rules: List<Rule>): Map<String, Any?> {
        val exact = TreeSet<String>()
        var bulkMembers = 0L
        var bulkUnknown = false
        for (rule in rules) {
            if (!rule.kind.isRoot()) continue
            if (!rule.isBulk()) exact.add(rule.key())
            else if (rule.members == null) bulkUnknown = true
            else bulkMembers += rule.members
        }
        val json = LinkedHashMap<String, Any?>()
        json["exactMembers"] = exact.size
        json["bulkMembers"] = if (bulkUnknown) UNKNOWN else bulkMembers
        return json
    }

    private fun duplicateRules(rules: List<Rule>): Int {
        val counts = TreeMap<String, Int>()
        for (rule in rules) counts.merge(rule.key(), 1) { a, b -> a + b }
        return counts.values.count { it > 1 }
    }

    private fun topEntries(rules: List<Rule>): List<Map<String, Any?>> {
        val counts = TreeMap<String, Int>()
        for (rule in rules) counts.merge(rule.origin.owner.id + ":" + rule.origin.entry, 1) { a, b -> a + b }
        val sorted = counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        val top = ArrayList<Map<String, Any?>>()
        for (entry in sorted.take(TOP)) {
            val json = LinkedHashMap<String, Any?>()
            json["source"] = entry.key
            json["rules"] = entry.value
            top.add(json)
        }
        return top
    }

    /**
     * Copies the image totals of a real build and compares the registered type counts with what
     * the inventory can attribute. The remainder is registered by GraalVM itself or by something
     * this inventory does not see; which of the two is not knowable from these inputs.
     */
    private fun image(buildOutput: String?, rules: List<Rule>, unknown: MutableList<String>): Map<String, Any?>? {
        val output = if (buildOutput == null) null else Json.asObject(Json.parse(buildOutput))
        if (output == null) {
            unknown.add("image totals: no Native Image build-output JSON supplied")
            return null
        }
        val json = LinkedHashMap<String, Any?>()
        val details = Json.asObject(output["image_details"])
        val analysis = Json.asObject(output["analysis_results"])
        json["details"] = details ?: UNKNOWN
        json["analysis"] = analysis ?: UNKNOWN
        if (analysis != null) {
            val attribution = LinkedHashMap<String, Any?>()
            attribution["jniTypes"] = attribution(analysis, "types", "jni", distinctTypes(rules, Kind.JNI_TYPE))
            attribution["reflectionTypes"] = attribution(analysis, "types", "reflection", distinctTypes(rules, Kind.REFLECTION_TYPE))
            json["attribution"] = attribution
            unknown.add("origin of registrations not attributed to a rule (GraalVM built-in or unseen): see summary.image.attribution")
        }
        return json
    }

    private fun attribution(analysis: Map<String, Any?>, group: String, key: String, attributed: Int): Any {
        val inImage = Json.asObject(analysis[group])?.get(key)
        if (inImage !is Number) return UNKNOWN
        val json = LinkedHashMap<String, Any?>()
        json["inImage"] = inImage
        json["attributedRules"] = attributed
        // Rules can name types absent from the classpath, so this is a difference, not a count.
        json["builtInOrUnattributed"] = inImage.toLong() - attributed
        return json
    }

    private fun distinctTypes(rules: List<Rule>, kind: Kind): Int {
        val types = TreeSet<String>()
        for (rule in rules) if (rule.kind == kind && rule.condition == null) types.add(rule.type)
        return types.size
    }

    private fun sum(first: Any?, second: Any?): Int? {
        if (first !is Number || second !is Number || first.toInt() < 0 || second.toInt() < 0) return null
        return first.toInt() + second.toInt()
    }

    private fun orEmpty(value: Any?): List<Any?> = Json.asArray(value) ?: emptyList()

    fun markdown(document: Map<String, Any?>): String {
        val out = StringBuilder("# Reachability inventory\n\n")
        val summary = Json.requireObject(document["summary"])
        out.append("Target: `").append(Json.write(document["target"]).strip().replace("\n", " ")).append("`\n\n")
        out.append("## Classpath\n\n| Metric | Value |\n|---|---:|\n")
        Json.requireObject(summary["classpath"]).forEach { (key, value) -> out.append("| ").append(key).append(" | ").append(value).append(" |\n") }
        out.append("\n| # | Entry | Coordinates | Kind | SHA-256 | Bytes | Classes | Metadata files |\n|---:|---|---|---|---|---:|---:|---:|\n")
        for (item in orEmpty(document["classpath"])) {
            val entry = Json.requireObject(item)
            val hash = entry.getOrDefault("sha256", "").toString()
            out.append("| ").append(entry.getOrDefault("index", "-")).append(" | `").append(entry["name"]).append("` | ")
                .append(entry.getOrDefault("coordinates", "")).append(" | ").append(entry["kind"]).append(" | ")
                .append(if (hash.isEmpty()) "" else "`" + hash.substring(0, 12) + "…`").append(" | ")
                .append(entry.getOrDefault("bytes", "")).append(" | ").append(entry.getOrDefault("classes", "")).append(" | ")
                .append(orEmpty(entry["metadata"]).size).append(" |\n")
        }
        out.append("\n## Rules by kind\n\nQuery-only reflection keeps metadata; invocation and JNI access make code reachable.\n\n")
            .append("| Kind | Rules | Distinct | Bulk rules | Members covered by bulk rules |\n|---|---:|---:|---:|---:|\n")
        Json.requireObject(summary["rules"]).forEach { (kind, value) ->
            val counts = Json.requireObject(value)
            out.append("| ").append(kind).append(" | ").append(counts["rules"]).append(" | ").append(counts["distinct"])
                .append(" | ").append(counts.getOrDefault("bulk", 0)).append(" | ").append(counts.getOrDefault("bulkMembers", "")).append(" |\n")
        }
        out.append("\n## Rules by owner\n\n| Owner | Kind | Rules |\n|---|---|---:|\n")
        Json.requireObject(summary["owners"]).forEach { (owner, kinds) ->
            Json.requireObject(kinds).forEach { (kind, count) ->
                out.append("| ").append(owner).append(" | ").append(kind).append(" | ").append(count).append(" |\n")
            }
        }
        val roots = Json.requireObject(summary["roots"])
        out.append("\nReachability roots (members registered for invocation): ").append(roots["exactMembers"])
            .append(" exact, ").append(roots["bulkMembers"]).append(" through bulk rules. Rules supplied by more than one source: ")
            .append(summary["duplicateRules"]).append(".\n")
        out.append("\n## Top rule sources\n\n| Source | Rules |\n|---|---:|\n")
        for (item in orEmpty(summary["topEntries"])) {
            val entry = Json.requireObject(item)
            out.append("| `").append(entry["source"]).append("` | ").append(entry["rules"]).append(" |\n")
        }
        out.append("\n## Image\n\n")
        val image = Json.asObject(summary["image"])
        if (image == null) {
            out.append("UNKNOWN: no Native Image build-output JSON was supplied.\n")
        } else {
            out.append("```json\n").append(Json.write(image)).append("```\n")
        }
        list(out, "Duplicate classes (first classpath entry wins)", orEmpty(Json.requireObject(document["duplicates"])["classes"]))
        list(out, "Duplicate resources (first classpath entry wins)", orEmpty(Json.requireObject(document["duplicates"])["resources"]))
        list(out, "Unknown", orEmpty(document["unknown"]))
        return out.toString()
    }

    private fun list(out: StringBuilder, title: String, items: List<Any?>) {
        out.append("\n## ").append(title).append("\n\n")
        if (items.isEmpty()) {
            out.append("None.\n")
            return
        }
        for (item in items.subList(0, minOf(MARKDOWN_LIST_LIMIT, items.size))) {
            out.append("- ").append(if (item is Map<*, *>) "`" + Json.write(item).strip() + "`" else item).append('\n')
        }
        if (items.size > MARKDOWN_LIST_LIMIT) {
            out.append("- … ").append(items.size - MARKDOWN_LIST_LIMIT).append(" more in the JSON document\n")
        }
    }
}
