package dev.pyrlyn.kmpgraal.gradle.reachability

import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Kind
import dev.pyrlyn.kmpgraal.gradle.reachability.Rule.Origin

/**
 * Turns Native Image metadata documents into normalized [Rule]s. It reads the current
 * `reachability-metadata.json` (schema v1.2.0, GraalVM for JDK 25), its v1.1.0 predecessor
 * and the legacy split `*-config.json` files, because third-party artifacts still ship all
 * of them. Anything it does not understand becomes an [Kind.UNKNOWN] rule: a source is
 * never silently dropped or reinterpreted.
 */
internal class MetadataParser private constructor(private val origin: Origin) {
    private val rules = ArrayList<Rule>()

    private fun reachability(document: Any?) {
        val root = Json.asObject(document)
        if (root == null) {
            unknown("document", "expected a JSON object")
            return
        }
        for (section in root.entries) {
            val value = section.value
            when (section.key) {
                "comment" -> {}
                "reflection" -> entries(value, false, "reflection")
                "jni" -> entries(value, true, "jni")
                "resources" -> resources(value)
                "bundles" -> bundles(value)
                "serialization" -> serialization(value)
                "foreign" -> foreign(value)
                else -> unknown(section.key, "unknown top-level section")
            }
        }
    }

    private fun entries(value: Any?, jniSection: Boolean, section: String) {
        val list = Json.asArray(value)
        if (list == null) {
            unknown(section, "expected an array")
            return
        }
        for (item in list) {
            val entry = Json.asObject(item)
            if (entry == null) {
                unknown(section, "expected an object entry")
                continue
            }
            typeEntry(entry, jniSection, section)
        }
    }

    private fun typeEntry(entry: Map<String, Any?>, jniSection: Boolean, section: String) {
        val rawType = if (entry.containsKey("type")) entry["type"] else entry["name"]
        val condition = condition(entry)
        val reason = reason(entry)
        val special = Json.asObject(rawType)
        if (special != null) {
            val interfaces = special["proxy"]
            if (interfaces is List<*>) {
                add(Kind.PROXY, join(interfaces), null, null, condition, reason)
            } else if (special.containsKey("lambda")) {
                add(Kind.LAMBDA, Json.write(special["lambda"]).strip(), null, null, condition, reason)
            } else {
                unknown(section, "unknown type descriptor")
            }
            return
        }
        if (rawType !is String) {
            unknown(section, "entry without a type")
            return
        }
        val type: String = rawType
        // In the JDK 25 schema one entry carries both: listed members get reflective access, and
        // JNI access too when the entry is flagged. Emitting two rules keeps the kinds independent.
        val reflection = !jniSection
        val jni = jniSection || entry["jniAccessible"] == true
        if (reflection) add(Kind.REFLECTION_TYPE, type, null, null, condition, reason)
        if (jni) add(Kind.JNI_TYPE, type, null, null, condition, reason)
        for (attribute in entry.entries) {
            val value = attribute.value
            val key = attribute.key
            when (key) {
                "type", "name", "condition", "reason", "jniAccessible" -> {}
                "methods" -> executables(type, value, reflection, jni, false, condition, reason, section)
                "queriedMethods" -> executables(type, value, reflection, false, true, condition, reason, section)
                "fields" -> fields(type, value, reflection, jni, condition, reason, section)
                "allDeclaredMethods" -> bulk(type, value, Rule.DECLARED_METHODS, false, reflection, jni, condition, reason)
                "allPublicMethods" -> bulk(type, value, Rule.PUBLIC_METHODS, false, reflection, jni, condition, reason)
                "allDeclaredConstructors" -> bulk(type, value, Rule.DECLARED_CONSTRUCTORS, false, reflection, jni, condition, reason)
                "allPublicConstructors" -> bulk(type, value, Rule.PUBLIC_CONSTRUCTORS, false, reflection, jni, condition, reason)
                "allDeclaredFields" -> bulkFields(type, value, Rule.DECLARED_FIELDS, reflection, jni, condition, reason)
                "allPublicFields" -> bulkFields(type, value, Rule.PUBLIC_FIELDS, reflection, jni, condition, reason)
                "queryAllDeclaredMethods" -> bulk(type, value, Rule.DECLARED_METHODS, true, reflection, false, condition, reason)
                "queryAllPublicMethods" -> bulk(type, value, Rule.PUBLIC_METHODS, true, reflection, false, condition, reason)
                "queryAllDeclaredConstructors" -> bulk(type, value, Rule.DECLARED_CONSTRUCTORS, true, reflection, false, condition, reason)
                "queryAllPublicConstructors" -> bulk(type, value, Rule.PUBLIC_CONSTRUCTORS, true, reflection, false, condition, reason)
                "unsafeAllocated" -> flag(value, Kind.REFLECTION_UNSAFE_ALLOCATED, type, condition, reason)
                "serializable" -> flag(value, Kind.SERIALIZATION, type, condition, reason)
                else -> rules.add(Rule.of(Kind.UNKNOWN, type, key, null, condition, "unknown attribute in $section", origin))
            }
        }
    }

    private fun executables(
        type: String, value: Any?, reflection: Boolean, jni: Boolean, queryOnly: Boolean,
        condition: String?, reason: String?, section: String,
    ) {
        val list = Json.asArray(value)
        if (list == null) {
            unknown(section, "methods of $type is not an array")
            return
        }
        for (item in list) {
            val method = Json.asObject(item)
            val name = method?.get("name")
            if (method == null || name !is String) {
                unknown(section, "method of $type without a name")
                continue
            }
            // Legacy files may omit parameterTypes, meaning every overload; that must stay
            // distinguishable from the exact no-argument signature "name()".
            val parameters = method["parameterTypes"]
            val member = if (parameters is List<*>) "$name(${join(parameters)})" else "$name(*)"
            if (reflection) add(if (queryOnly) Kind.REFLECTION_QUERY else Kind.REFLECTION_INVOKE, type, member, null, condition, reason)
            if (jni) add(Kind.JNI_INVOKE, type, member, null, condition, reason)
        }
    }

    private fun fields(
        type: String, value: Any?, reflection: Boolean, jni: Boolean,
        condition: String?, reason: String?, section: String,
    ) {
        val list = Json.asArray(value)
        if (list == null) {
            unknown(section, "fields of $type is not an array")
            return
        }
        for (item in list) {
            val field = Json.asObject(item)
            val name = field?.get("name")
            if (name !is String) {
                unknown(section, "field of $type without a name")
                continue
            }
            if (reflection) add(Kind.REFLECTION_FIELD, type, name, null, condition, reason)
            if (jni) add(Kind.JNI_FIELD, type, name, null, condition, reason)
        }
    }

    private fun bulk(
        type: String, value: Any?, member: String, queryOnly: Boolean, reflection: Boolean, jni: Boolean,
        condition: String?, reason: String?,
    ) {
        if (value != true) return
        if (reflection) add(if (queryOnly) Kind.REFLECTION_QUERY else Kind.REFLECTION_INVOKE, type, member, null, condition, reason)
        if (jni) add(Kind.JNI_INVOKE, type, member, null, condition, reason)
    }

    private fun bulkFields(
        type: String, value: Any?, member: String, reflection: Boolean, jni: Boolean,
        condition: String?, reason: String?,
    ) {
        if (value != true) return
        if (reflection) add(Kind.REFLECTION_FIELD, type, member, null, condition, reason)
        if (jni) add(Kind.JNI_FIELD, type, member, null, condition, reason)
    }

    private fun flag(value: Any?, kind: Kind, type: String, condition: String?, reason: String?) {
        if (value == true) add(kind, type, null, null, condition, reason)
    }

    private fun resources(value: Any?) {
        val legacy = Json.asObject(value)
        if (legacy != null) {
            // resource-config.json nests regex includes/excludes; excludes change lookup results,
            // so they are kept verbatim as UNKNOWN instead of being modelled as an inclusion.
            patterns(legacy["includes"], false)
            patterns(legacy["excludes"], true)
            return
        }
        val list = Json.asArray(value)
        if (list == null) {
            unknown("resources", "expected an array")
            return
        }
        for (item in list) {
            val entry = Json.asObject(item)
            if (entry == null) {
                unknown("resources", "expected an object entry")
                continue
            }
            val module = entry["module"] as? String
            val glob = entry["glob"]
            val bundle = entry["bundle"]
            val pattern = entry["pattern"]
            if (glob is String) {
                add(Kind.RESOURCE_GLOB, glob, null, module, condition(entry), reason(entry))
            } else if (bundle is String) {
                add(Kind.RESOURCE_BUNDLE, bundle, null, module, condition(entry), reason(entry))
            } else if (pattern is String) {
                add(Kind.RESOURCE_GLOB, "regex:$pattern", null, module, condition(entry), reason(entry))
            } else {
                unknown("resources", "entry without glob, bundle or pattern")
            }
        }
    }

    private fun patterns(value: Any?, exclude: Boolean) {
        val list = Json.asArray(value) ?: return
        for (item in list) {
            val entry = Json.asObject(item)
            val pattern = entry?.get("pattern")
            if (entry == null || pattern !is String) {
                unknown("resources", "pattern entry without a pattern")
            } else if (exclude) {
                rules.add(Rule.of(Kind.UNKNOWN, "regex:$pattern", "exclude", null, condition(entry), "resource exclusion pattern", origin))
            } else {
                add(Kind.RESOURCE_GLOB, "regex:$pattern", null, null, condition(entry), reason(entry))
            }
        }
    }

    private fun resourceConfig(document: Any?) {
        val root = Json.asObject(document)
        if (root == null) {
            unknown("document", "expected a JSON object")
            return
        }
        for (section in root.entries) {
            when (section.key) {
                "resources", "globs" -> resources(section.value)
                "bundles" -> bundles(section.value)
                else -> unknown(section.key, "unknown resource-config section")
            }
        }
    }

    private fun bundles(value: Any?) {
        val list = Json.asArray(value)
        if (list == null) {
            unknown("bundles", "expected an array")
            return
        }
        for (item in list) {
            val entry = Json.asObject(item)
            val name = entry?.get("name")
            if (entry == null || name !is String) {
                unknown("bundles", "bundle without a name")
                continue
            }
            val selected = entry["locales"]
            val locales = if (selected is List<*>) "locales=${join(selected)}" else null
            add(Kind.RESOURCE_BUNDLE, name, locales, null, condition(entry), reason(entry))
        }
    }

    private fun serialization(value: Any?) {
        val sections = Json.asObject(value)
        if (sections != null) {
            for (section in sections.entries) {
                if ("types" == section.key) serialization(section.value)
                else unknown("serialization." + section.key, "serialization section kept verbatim")
            }
            return
        }
        val list = Json.asArray(value)
        if (list == null) {
            unknown("serialization", "expected an array")
            return
        }
        for (item in list) {
            val entry = Json.asObject(item)
            val type = if (entry == null) null else if (entry.containsKey("type")) entry["type"] else entry["name"]
            if (type is String && entry != null) add(Kind.SERIALIZATION, type, null, null, condition(entry), reason(entry))
            else unknown("serialization", "entry without a type")
        }
    }

    private fun proxies(document: Any?) {
        val list = Json.asArray(document)
        if (list == null) {
            unknown("document", "expected an array")
            return
        }
        for (item in list) {
            val entry = Json.asObject(item)
            val interfaces = if (entry == null) item else entry["interfaces"]
            if (interfaces is List<*>) {
                add(Kind.PROXY, join(interfaces), null, null, if (entry == null) null else condition(entry), if (entry == null) null else reason(entry))
            } else {
                unknown("proxy", "entry without interfaces")
            }
        }
    }

    private fun foreign(value: Any?) {
        val root = Json.asObject(value)
        if (root == null) {
            unknown("foreign", "expected an object")
            return
        }
        for (section in root.entries) {
            val kind = when (section.key) {
                "downcalls" -> Kind.FOREIGN_DOWNCALL
                "upcalls" -> Kind.FOREIGN_UPCALL
                "directUpcalls" -> Kind.FOREIGN_DIRECT_UPCALL
                else -> null
            }
            val list = Json.asArray(section.value)
            if (kind == null || list == null) {
                unknown("foreign." + section.key, "unknown foreign section")
                continue
            }
            for (item in list) {
                val entry = Json.asObject(item)
                if (entry == null) {
                    unknown("foreign", "expected an object entry")
                    continue
                }
                val parameters = entry["parameterTypes"]
                val signature = "${entry["returnType"]}(${if (parameters is List<*>) join(parameters) else ""})"
                // Linker options change the generated stub, so they are part of the identity.
                val options = if (entry["options"] == null) "" else " " + Json.write(entry["options"]).strip()
                if (kind == Kind.FOREIGN_DIRECT_UPCALL) {
                    add(kind, entry["class"].toString(), "${entry["method"]}:$signature$options", null, condition(entry), reason(entry))
                } else {
                    add(kind, signature + options, null, null, condition(entry), reason(entry))
                }
            }
        }
    }

    private fun add(kind: Kind, type: String, member: String?, module: String?, condition: String?, reason: String?) {
        rules.add(Rule.of(kind, type, member, module, condition, reason, origin))
    }

    private fun unknown(where: String, why: String) {
        rules.add(Rule.of(Kind.UNKNOWN, where, null, null, null, why, origin))
    }

    companion object {
        const val REACHABILITY = "reachability-metadata.json"
        private val LEGACY = listOf(
            "reflect-config.json", "jni-config.json",
            "resource-config.json", "proxy-config.json", "serialization-config.json",
        )

        fun isMetadataFile(fileName: String): Boolean = REACHABILITY == fileName || LEGACY.contains(fileName)

        fun parse(fileName: String, text: String, origin: Origin): List<Rule> {
            val parser = MetadataParser(origin)
            val document = try {
                Json.parse(text)
            } catch (malformed: RuntimeException) {
                parser.unknown("document", "unparseable JSON: " + malformed.javaClass.simpleName)
                return parser.rules
            }
            when (fileName) {
                REACHABILITY -> parser.reachability(document)
                "reflect-config.json" -> parser.entries(document, false, "reflection")
                "jni-config.json" -> parser.entries(document, true, "jni")
                "resource-config.json" -> parser.resourceConfig(document)
                "proxy-config.json" -> parser.proxies(document)
                "serialization-config.json" -> parser.serialization(document)
                else -> parser.unknown("document", "unsupported metadata file $fileName")
            }
            return parser.rules
        }

        private fun condition(entry: Map<String, Any?>): String? {
            val condition = Json.asObject(entry["condition"]) ?: return null
            // typeReachable (legacy) triggers on static reachability, typeReached at run time: they are
            // different contracts and must not compare equal.
            val reached = condition["typeReached"]
            if (reached is String) return "typeReached=$reached"
            val reachable = condition["typeReachable"]
            if (reachable is String) return "typeReachable=$reachable"
            return "unknown=" + Json.write(condition).strip()
        }

        private fun reason(entry: Map<String, Any?>): String? {
            val reason = entry["reason"]
            if (reason is String) return reason
            if (reason is List<*>) return reason.joinToString(" ") { it.toString() }
            return null
        }

        private fun join(names: List<*>): String = names.joinToString(",") { it.toString() }
    }
}
