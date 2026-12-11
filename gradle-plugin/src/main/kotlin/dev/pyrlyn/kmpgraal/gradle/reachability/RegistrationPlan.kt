package dev.pyrlyn.kmpgraal.gradle.reachability

import dev.pyrlyn.kmpgraal.gradle.reachability.Contract.Access
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Owner
import java.util.TreeMap

/**
 * Decides, rule by rule, what an image build keeps. The only transformation is replacing a
 * blanket registration owned by the hosted Feature with the exact members of an accepted,
 * matching contract. Rules of every other owner are never changed: metadata of the application,
 * of libraries, of the metadata repository and of traces stays as it is, and so does everything
 * the plan does not understand. Each decision carries its reason.
 */
internal object RegistrationPlan {
    const val SCHEMA = 1
    const val METADATA_PATH = "META-INF/native-image/kmp-graal-native/generated/reachability-metadata.json"
    const val PROVENANCE_PATH = "META-INF/native-image/kmp-graal-native/generated/" + ClasspathScanner.PROVENANCE

    /** Read by the hosted Feature; keep in sync with FeatureDirectives.RESOURCE in compose-feature. */
    const val DIRECTIVES_PATH = "META-INF/kmp-graal-native/feature-directives.txt"
    const val DIRECTIVES_HEADER = "kmp-graal-native-directives 1"

    /** First JDK whose Native Image understands the run-time `typeReached` condition. */
    private const val TYPE_REACHED_SINCE = 23
    private const val MARKDOWN_LIST_LIMIT = 40

    enum class Mode {
        /** Nothing is generated: the image is built exactly as without the plan. */
        COMPATIBILITY,

        /** The plan is computed and reported; the image is still built as in compatibility mode. */
        AUDIT,

        /** Accepted contracts are applied to the image build. */
        OPTIMIZED,
        ;

        val id = name.lowercase()

        companion object {
            fun parse(id: String): Mode? = entries.firstOrNull { it.id == id }
        }
    }

    /**
     * @param classpathHashes SHA-256 by jar file name of the image classpath
     * @param inventory       inventory document of the same classpath, null when not available
     */
    data class Inputs(
        val mode: Mode,
        val os: String,
        val arch: String,
        val javaRelease: Int?,
        val featureEnabled: Boolean,
        val failOnMismatch: Boolean,
        val classpathHashes: Map<String, String>,
        val contracts: List<Contract>,
        val inventory: Map<String, Any?>?,
    )

    /** Files to put on the image classpath, by relative path; empty unless the mode is optimized. */
    data class Result(val document: Map<String, Any?>, val generated: Map<String, String>)

    fun build(inputs: Inputs): Result {
        val unknown = ArrayList<String>()
        val contractReports = ArrayList<Map<String, Any?>>()
        val applicable = ArrayList<Contract>()
        val seen = LinkedHashSet<String>()
        for (contract in inputs.contracts) {
            val report = LinkedHashMap<String, Any?>()
            report["id"] = contract.id
            report["access"] = contract.access.id
            report["source"] = contract.source
            report["sourceSha256"] = contract.sha256
            report["replaces"] = contract.replaces
            val problems = ArrayList(contract.problems)
            if (problems.isEmpty()) problems.addAll(contract.mismatches(inputs.classpathHashes, inputs.os, inputs.arch))
            if (problems.isEmpty() && !seen.add(contract.id)) problems.add("another contract with id ${contract.id} was read first")
            if (problems.isEmpty() && !inputs.featureEnabled) {
                // Only the hosted Feature registers blanket rules and verifies exact members.
                problems.add("the hosted Feature is disabled, so there is no blanket registration to replace")
            }
            val resources = contract.resources.filter { rule -> rule.appliesTo(inputs.os, inputs.arch) }
            if (problems.isEmpty() && contract.access == Access.RESOURCES && resources.isEmpty()) {
                problems.add("no resources entry for ${inputs.os} ${inputs.arch}")
            }
            val status: String
            if (problems.isNotEmpty()) {
                status = if (contract.problems.isEmpty()) "not-applicable" else "rejected"
            } else {
                applicable.add(contract)
                status = when (inputs.mode) {
                    Mode.OPTIMIZED -> "applied"
                    Mode.AUDIT -> "would-apply"
                    Mode.COMPATIBILITY -> "ignored"
                }
            }
            report["status"] = status
            report["problems"] = problems
            report["exact"] = exactCounts(contract, inputs.os)
            if (contract.access == Access.RESOURCES) {
                report["resources"] = resources.map { rule ->
                    val json = LinkedHashMap<String, Any?>()
                    json["artifact"] = rule.artifact
                    json["keep"] = rule.keep
                    json["exclude"] = rule.exclude
                    json
                }
            }
            contractReports.add(report)
        }

        val document = LinkedHashMap<String, Any?>()
        document["schema"] = SCHEMA
        document["mode"] = inputs.mode.id
        val target = LinkedHashMap<String, Any?>()
        target["os"] = inputs.os
        target["arch"] = inputs.arch
        target["java"] = inputs.javaRelease ?: Inventory.UNKNOWN
        document["target"] = target
        document["contracts"] = contractReports
        document["decisions"] = decisions(inputs, applicable, unknown)

        val generated = LinkedHashMap<String, String>()
        val generatedReport = LinkedHashMap<String, Any?>()
        if (inputs.mode == Mode.OPTIMIZED && applicable.isNotEmpty()) {
            val conditions = inputs.javaRelease != null && inputs.javaRelease >= TYPE_REACHED_SINCE
            if (!conditions && applicable.any { contract -> contract.types.any { type -> type.callers.isNotEmpty() } }) {
                unknown.add(
                    "typeReached conditions omitted: the target JDK is " +
                        (if (inputs.javaRelease == null) "unknown" else "older than $TYPE_REACHED_SINCE") +
                        ", so the rules are emitted unconditionally",
                )
            }
            val metadata = metadata(applicable, inputs.os, conditions)
            if (metadata.isNotEmpty()) {
                val root = LinkedHashMap<String, Any?>()
                root["reflection"] = metadata
                generated[METADATA_PATH] = Json.write(root)
                val provenance = LinkedHashMap<String, Any?>()
                provenance["schema"] = 1
                provenance["owner"] = Owner.GENERATED.id
                provenance["generator"] = "kmpGraalNativePlan"
                provenance["contracts"] = applicable.filter { contract -> contract.access == Access.REFLECTION }.map { it.id }
                generated[PROVENANCE_PATH] = Json.write(provenance)
            }
            generated[DIRECTIVES_PATH] = directives(applicable, inputs)
            generatedReport["metadataEntries"] = metadata.size
        }
        generatedReport["files"] = ArrayList(generated.keys)
        document["generated"] = generatedReport
        document["unknown"] = unknown
        return Result(document, generated)
    }

    private fun exactCounts(contract: Contract, os: String): Map<String, Any?> {
        var types = 0
        var methods = 0
        var fields = 0
        var otherPlatforms = 0
        for (type in contract.types) {
            if (!type.appliesTo(os)) {
                otherPlatforms++
                continue
            }
            types++
            methods += type.methods.size
            fields += type.fields.size
        }
        val json = LinkedHashMap<String, Any?>()
        json["types"] = types
        json["methods"] = methods
        json["fields"] = fields
        json["typesOfOtherPlatforms"] = otherPlatforms
        return json
    }

    /**
     * Which contract owns a Feature rule of this kind and type, or null. For a resource the type is
     * the entry name and `jar` the classpath entry the Feature took it from.
     */
    private fun owner(applicable: List<Contract>, kind: Kind, type: String, jar: String, inputs: Inputs): Contract? {
        if (kind == Kind.RESOURCE_GLOB) {
            for (contract in applicable) {
                for (rule in contract.resources) {
                    if (rule.appliesTo(inputs.os, inputs.arch) && rule.artifact == jar && rule.exclude.contains(type)) return contract
                }
            }
            return null
        }
        val access = when (kind) {
            Kind.JNI_TYPE, Kind.JNI_INVOKE, Kind.JNI_FIELD -> Access.JNI
            Kind.REFLECTION_TYPE, Kind.REFLECTION_QUERY, Kind.REFLECTION_INVOKE, Kind.REFLECTION_FIELD -> Access.REFLECTION
            else -> null
        } ?: return null
        for (contract in applicable) {
            if (contract.access != access) continue
            for (scope in contract.replaces) {
                if (type.startsWith("$scope.")) return contract
            }
        }
        return null
    }

    /**
     * Counts per status, owner and kind, plus every rule a contract replaces. Without an
     * inventory that includes the Feature report the affected rules are unknown, never assumed.
     */
    private fun decisions(inputs: Inputs, applicable: List<Contract>, unknown: MutableList<String>): Any {
        val inventory = inputs.inventory
        val rules = inventory?.get("rules")
        if (inventory == null || rules !is List<*>) {
            unknown.add("per-rule decisions: no inventory supplied")
            return Inventory.UNKNOWN
        }
        if (inputs.featureEnabled && inventory["feature"] !is Map<*, *>) {
            unknown.add("rules of the hosted Feature: the inventory was built without a Feature report, so the rules a contract replaces cannot be listed")
        }
        val replaced = when (inputs.mode) {
            Mode.OPTIMIZED -> "replaced"
            Mode.AUDIT -> "replaceable"
            Mode.COMPATIBILITY -> "retained"
        }
        val counts = TreeMap<String, Int>()
        val replacedRules = ArrayList<Map<String, Any?>>()
        val keys = LinkedHashSet<String>()
        var duplicates = 0
        for (item in rules) {
            val rule = Json.requireObject(item)
            val owner = rule["owner"].toString()
            val kind = rule["kind"].toString()
            val key = "$kind:${rule["type"]}#${rule["member"]} if ${rule["condition"]}"
            // The same rule from two sources is merged by Native Image; neither source is edited.
            if (!keys.add(key)) duplicates++
            var status = "retained"
            var contract: Contract? = null
            // An exact rule the Feature registered for a contract is already the result, not an input.
            if (Owner.FEATURE.id == owner && !rule["reason"].toString().startsWith("contract ")) {
                var parsed: Kind? = null
                for (candidate in Kind.entries) if (candidate.id == kind) parsed = candidate
                contract = if (parsed == null) null
                else owner(applicable, parsed, rule["type"].toString(), rule["entry"].toString(), inputs)
                if (contract != null) status = replaced
            }
            counts.merge("$status $owner $kind", 1) { a, b -> a + b }
            if (contract != null && inputs.mode != Mode.COMPATIBILITY) {
                val json = LinkedHashMap<String, Any?>()
                json["kind"] = kind
                json["type"] = rule["type"]
                if (rule["member"] != null) json["member"] = rule["member"]
                if (rule["members"] != null) json["members"] = rule["members"]
                json["status"] = status
                json["contract"] = contract.id
                replacedRules.add(json)
            }
        }
        val summary = ArrayList<Map<String, Any?>>()
        for (entry in counts.entries) {
            val parts = entry.key.split(" ")
            val json = LinkedHashMap<String, Any?>()
            json["status"] = parts[0]
            json["owner"] = parts[1]
            json["kind"] = parts[2]
            json["rules"] = entry.value
            json["reason"] = if (parts[0] == "retained") {
                if (Owner.FEATURE.id == parts[1]) "no applicable contract covers it" else "rules of this owner are never changed"
            } else if (Kind.RESOURCE_GLOB.id == parts[2]) {
                "a contract shows that this image never requests the entry"
            } else {
                "an exact contract lists every member this package needs"
            }
            summary.add(json)
        }
        val json = LinkedHashMap<String, Any?>()
        json["summary"] = summary
        json["duplicateRules"] = duplicates
        json["rules"] = replacedRules
        return json
    }

    /**
     * Reflection entries in the reachability-metadata.json schema. Listing a method grants
     * invocation; a queried member needs only its type entry, which already allows lookups.
     * One entry per caller carries that caller as condition: the caller runs, hence is reached,
     * before it can perform the access. A type without known callers is unconditional.
     */
    private fun metadata(applicable: List<Contract>, os: String, conditions: Boolean): List<Map<String, Any?>> {
        val entries = LinkedHashMap<String, MutableMap<String, Any?>>()
        for (contract in applicable) {
            if (contract.access != Access.REFLECTION) continue
            for (type in contract.types) {
                if (!type.appliesTo(os)) continue
                val callers: List<String?> = if (conditions && type.callers.isNotEmpty()) type.callers else listOf(null)
                for (caller in callers) {
                    // Two contracts naming the same type under the same condition describe one entry.
                    val entry = entries.getOrPut("${type.name} if $caller") {
                        val json = LinkedHashMap<String, Any?>()
                        if (caller != null) json["condition"] = mapOf("typeReached" to caller)
                        json["type"] = type.name
                        json
                    }
                    merge(
                        entry, "methods",
                        type.methods.filter { member -> !member.query }.map { member ->
                            val json = LinkedHashMap<String, Any?>()
                            json["name"] = member.name
                            json["parameterTypes"] = Descriptors.parameterTypes(member.descriptor)
                            json
                        },
                    )
                    merge(
                        entry, "fields",
                        type.fields.filter { member -> !member.query }.map { member -> mapOf<String, Any?>("name" to member.name) },
                    )
                }
            }
        }
        return ArrayList(entries.values)
    }

    @Suppress("UNCHECKED_CAST")
    private fun merge(entry: MutableMap<String, Any?>, key: String, members: List<Map<String, Any?>>) {
        if (members.isEmpty()) return
        val existing = entry.getOrPut(key) { ArrayList<Map<String, Any?>>() } as MutableList<Map<String, Any?>>
        for (member in members) if (!existing.contains(member)) existing.add(member)
    }

    /** Statements for the hosted Feature; the format is documented on FeatureDirectives.parse. */
    private fun directives(applicable: List<Contract>, inputs: Inputs): String {
        val out = StringBuilder(DIRECTIVES_HEADER).append('\n')
        for (contract in applicable) {
            out.append("contract ").append(contract.id).append(if (inputs.failOnMismatch) " fail" else " fallback").append('\n')
            for (artifact in contract.artifacts) {
                if (artifact.appliesTo(inputs.os, inputs.arch)) out.append("artifact ").append(artifact.name).append(' ').append(artifact.sha256).append('\n')
            }
            val jni = contract.access == Access.JNI
            for (rule in contract.resources) {
                if (!rule.appliesTo(inputs.os, inputs.arch)) continue
                out.append("platform ").append(rule.os).append(' ').append(rule.arch).append('\n')
                for (name in rule.keep) out.append("resource-keep ").append(rule.artifact).append(' ').append(name).append('\n')
                for (name in rule.exclude) out.append("resource-exclude ").append(rule.artifact).append(' ').append(name).append('\n')
            }
            for (scope in contract.replaces) out.append("scope ").append(contract.access.id).append(' ').append(scope).append('\n')
            for (type in contract.types) {
                if (!type.appliesTo(inputs.os)) continue
                out.append(if (jni) "jni-class " else "expect-class ").append(type.name).append('\n')
                for (method in type.methods) {
                    out.append(if (jni) "jni-method " else "expect-method ").append(type.name).append(' ')
                        .append(method.name).append(' ').append(method.descriptor).append('\n')
                }
                for (field in type.fields) {
                    out.append(if (jni) "jni-field " else "expect-field ").append(type.name).append(' ').append(field.name)
                    if (jni) out.append(' ').append(field.descriptor)
                    out.append('\n')
                }
            }
        }
        return out.toString()
    }

    private fun names(list: Any?): String {
        val names = Json.requireArray(list).map { name -> "`$name`" }
        return if (names.isEmpty()) "nothing" else names.joinToString(", ")
    }

    fun markdown(document: Map<String, Any?>): String {
        val out = StringBuilder("# Registration plan\n\n")
        out.append("Mode: `").append(document["mode"]).append("`. Target: `").append(Json.write(document["target"]).strip()).append("`\n\n")
        out.append("## Contracts\n\n")
        val contracts = Json.requireArray(document["contracts"])
        if (contracts.isEmpty()) out.append("None supplied: every registration is retained.\n")
        else out.append("| Contract | Access | Status | Replaces | Exact types | Methods | Fields |\n|---|---|---|---|---:|---:|---:|\n")
        for (item in contracts) {
            val contract = Json.requireObject(item)
            val exact = Json.requireObject(contract["exact"])
            out.append("| `").append(contract["id"]).append("` | ").append(contract["access"]).append(" | ").append(contract["status"])
                .append(" | ").append(Json.requireArray(contract["replaces"]).joinToString(", ") { it.toString() })
                .append(" | ").append(exact["types"]).append(" | ").append(exact["methods"]).append(" | ").append(exact["fields"]).append(" |\n")
        }
        for (item in contracts) {
            val contract = Json.requireObject(item)
            val problems = Json.requireArray(contract["problems"])
            if (problems.isEmpty()) continue
            out.append("\n`").append(contract["id"]).append("` is ").append(contract["status"]).append(", blanket registration stays:\n\n")
            for (problem in problems) out.append("- ").append(problem).append('\n')
        }
        for (item in contracts) {
            val contract = Json.requireObject(item)
            for (rule in if (contract["resources"] == null) emptyList() else Json.requireArray(contract["resources"])) {
                val json = Json.requireObject(rule)
                out.append("\n`").append(contract["id"]).append("`, `").append(json["artifact"]).append("`: keeps ")
                    .append(names(json["keep"])).append("; does not embed ").append(names(json["exclude"])).append(".\n")
            }
        }
        out.append("\n## Decisions\n\n")
        val decisions = document["decisions"]
        if (decisions is Map<*, *>) {
            out.append("| Status | Owner | Kind | Rules | Reason |\n|---|---|---|---:|---|\n")
            for (item in Json.requireArray(decisions["summary"])) {
                val row = Json.requireObject(item)
                out.append("| ").append(row["status"]).append(" | ").append(row["owner"]).append(" | ").append(row["kind"])
                    .append(" | ").append(row["rules"]).append(" | ").append(row["reason"]).append(" |\n")
            }
            out.append("\nRules supplied by more than one source: ").append(decisions["duplicateRules"]).append(" (merged by Native Image, no source is edited).\n")
            val rules = Json.requireArray(decisions["rules"])
            if (rules.isNotEmpty()) {
                out.append("\nRules taken over by a contract (first ").append(minOf(rules.size, MARKDOWN_LIST_LIMIT)).append(" of ").append(rules.size).append("):\n\n")
                for (item in rules.subList(0, minOf(rules.size, MARKDOWN_LIST_LIMIT))) {
                    val rule = Json.requireObject(item)
                    out.append("- `").append(rule["kind"]).append(' ').append(rule["type"])
                        .append(if (rule["member"] == null) "" else "#" + rule["member"]).append("` → `").append(rule["contract"]).append("`\n")
                }
            }
        } else {
            out.append("UNKNOWN: no inventory was supplied.\n")
        }
        out.append("\n## Generated\n\n")
        val files = Json.requireArray(Json.requireObject(document["generated"])["files"])
        if (files.isEmpty()) out.append("Nothing: the image is built as in compatibility mode.\n")
        for (file in files) out.append("- `").append(file).append("`\n")
        val unknown = Json.requireArray(document["unknown"])
        if (unknown.isNotEmpty()) {
            out.append("\n## Unknown\n\n")
            for (item in unknown) out.append("- ").append(item).append('\n')
        }
        return out.toString()
    }
}
