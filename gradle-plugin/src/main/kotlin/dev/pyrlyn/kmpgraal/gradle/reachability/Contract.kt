package dev.pyrlyn.kmpgraal.gradle.reachability

/**
 * An exact access contract: for the packages it replaces, the complete list of types and members
 * that need JNI or reflective access, each with the evidence it was derived from. It is the proof
 * object that lets the optimizer drop a blanket registration. A contract that cannot be read
 * completely, or that still has unresolved lookups, is rejected as a whole and changes nothing.
 */
internal data class Contract(
    val id: String,
    val source: String,
    val sha256: String,
    val access: Access,
    val artifacts: List<Artifact>,
    val replaces: List<String>,
    val types: List<Type>,
    val resources: List<Resources>,
    val problems: List<String>,
) {
    enum class Access(val id: String) {
        JNI("jni"),
        REFLECTION("reflection"),
        RESOURCES("resources"),
    }

    /** A jar the contract was derived from. Without os/arch it is required on every platform. */
    data class Artifact(val name: String, val sha256: String, val os: String?, val arch: String?) {
        fun appliesTo(targetOs: String, targetArch: String): Boolean =
            (os == null || os == targetOs) && (arch == null || arch == targetArch)
    }

    /**
     * The entries of one pinned jar that the hosted Feature selects, for the one platform the
     * statement holds on: `keep` are requested there, `exclude` never are.
     */
    data class Resources(val artifact: String, val os: String, val arch: String, val keep: List<String>, val exclude: List<String>) {
        fun appliesTo(targetOs: String, targetArch: String): Boolean = os == targetOs && arch == targetArch
    }

    /** `callers` are the classes that perform the access; one of them must run first. */
    data class Type(val name: String, val platforms: List<String>, val callers: List<String>, val methods: List<Member>, val fields: List<Member>) {
        fun appliesTo(targetOs: String): Boolean = platforms.contains(ALL_PLATFORMS) || platforms.contains(targetOs)
    }

    /** `descriptor` is a JVM descriptor (null for a reflection field); `query` means lookup without invocation. */
    data class Member(val name: String, val descriptor: String?, val query: Boolean)

    fun accepted(): Boolean = problems.isEmpty()

    /** Problems that make the contract inapplicable to this image; empty means it matches. */
    fun mismatches(classpathHashes: Map<String, String>, targetOs: String, targetArch: String): List<String> {
        val result = ArrayList<String>()
        for (artifact in artifacts) {
            if (!artifact.appliesTo(targetOs, targetArch)) continue
            val actual = classpathHashes[artifact.name]
            if (actual == null) {
                result.add("artifact ${artifact.name} is not on the image classpath")
            } else if (actual != artifact.sha256) {
                result.add("artifact ${artifact.name} has sha256 $actual, contract expects ${artifact.sha256}")
            }
        }
        return result
    }

    companion object {
        const val SCHEMA = 1
        const val ALL_PLATFORMS = "all"
        private const val CHECKSUM_SUFFIX = ".sha256"

        private val PACKAGE = Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")
        private val TYPE = Regex(PACKAGE.pattern + "(\\[\\])*")
        private val MEMBER = Regex("<init>|[^\\s.;\\[/<>()#]+")
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val TOKEN = Regex("[^\\s]+")
        private val KEYS = setOf("schema", "profile", "access", "artifacts", "replaces", "types", "resources", "unresolved")

        fun parse(source: String, text: String): Contract {
            val problems = ArrayList<String>()
            val artifacts = ArrayList<Artifact>()
            val replaces = ArrayList<String>()
            val types = ArrayList<Type>()
            val resources = ArrayList<Resources>()
            var id: String? = null
            var access = Access.JNI
            var root: Map<String, Any?>? = null
            try {
                root = Json.asObject(Json.parse(text))
            } catch (malformed: RuntimeException) {
                problems.add("not a JSON document: " + malformed.message)
            }
            if (root == null) {
                if (problems.isEmpty()) problems.add("not a JSON object")
            } else {
                if (SCHEMA != root["schema"]) problems.add("unsupported schema ${root["schema"]}, expected $SCHEMA")
                for (entry in root.entries) {
                    // Descriptive scalars (a version, a description) cannot carry rules; structure this
                    // version does not know might, so it is rejected rather than skipped.
                    val descriptive = entry.value is String || entry.key == "source"
                    if (!KEYS.contains(entry.key) && !descriptive) problems.add("unknown key '${entry.key}'")
                }
                val profile = root["profile"]
                id = if (profile is String && TOKEN.matches(profile)) profile else null
                if (id == null) problems.add("'profile' must be an identifier without whitespace")
                val declared = root.getOrDefault("access", Access.JNI.id)
                if (Access.REFLECTION.id == declared) access = Access.REFLECTION
                else if (Access.RESOURCES.id == declared) access = Access.RESOURCES
                else if (Access.JNI.id != declared) problems.add("'access' must be jni, reflection or resources")
                for (item in list(root["artifacts"], "artifacts", problems)) artifact(item, artifacts, problems)
                for (item in list(root["replaces"], "replaces", problems)) {
                    if (item is String && PACKAGE.matches(item)) replaces.add(item)
                    else problems.add("'replaces' entry is not a package: $item")
                }
                for (item in list(root["types"], "types", problems)) type(item, access, types, problems)
                for (item in list(root["resources"], "resources", problems)) resources(item, artifacts, resources, problems)
                // Classes and jar entries are verified differently, so one contract describes one of them.
                val mixed = if (access == Access.RESOURCES) replaces.isNotEmpty() || types.isNotEmpty() else resources.isNotEmpty()
                if (mixed) {
                    problems.add("a resources contract lists 'resources' only, and no other contract lists them")
                }
                // An unresolved lookup means the list of members may be incomplete: never apply it.
                for (item in list(root["unresolved"], "unresolved", problems)) problems.add("unresolved lookup: " + Json.write(item).strip())
            }
            return Contract(
                id ?: source, source, ClasspathScanner.sha256(text.toByteArray(Charsets.UTF_8)),
                access, artifacts.toList(), replaces.toList(), types.toList(), resources.toList(), problems.toList(),
            )
        }

        private fun resources(item: Any?, artifacts: List<Artifact>, resources: MutableList<Resources>, problems: MutableList<String>) {
            val json = Json.asObject(item)
            val artifact = json?.get("artifact")
            val os = json?.get("os")
            val arch = json?.get("arch")
            if (json == null || artifact !is String || os !is String || arch !is String) {
                problems.add("resources entry needs 'artifact', 'os' and 'arch': " + Json.write(item).strip())
                return
            }
            // Pruning by jar name alone would also hit a jar that merely has the same entries.
            val platformOs = platformName(os, false, "resources of $artifact: 'os'", problems)
            val platformArch =
                platformName(arch, false, "resources of $artifact: 'arch'", problems, arch = true)
            if (platformOs == null || platformArch == null) return
            val pinnedHere = artifacts.any { pinned ->
                pinned.name == artifact && platformOs == pinned.os && platformArch == pinned.arch
            }
            if (!pinnedHere) {
                problems.add(
                    "resources of $artifact: the contract does not pin that artifact for $platformOs $platformArch",
                )
            }
            val keep = ArrayList<String>()
            for (entry in list(json["keep"], "keep", problems)) {
                if (entry is String && TOKEN.matches(entry)) keep.add(entry)
                else problems.add("$artifact: 'keep' entry is not a jar entry name: $entry")
            }
            val exclude = ArrayList<String>()
            for (entry in list(json["exclude"], "exclude", problems)) {
                val excluded = Json.asObject(entry)
                val name = excluded?.get("name")
                if (excluded == null || name !is String || !TOKEN.matches(name)) {
                    problems.add("$artifact: 'exclude' entry without a jar entry name: " + Json.write(entry).strip())
                } else if (keep.contains(name)) {
                    problems.add("$artifact: $name is both kept and excluded")
                } else if (Json.asArray(excluded["evidence"]).isNullOrEmpty()) {
                    // Dropping an entry is the one decision here that cannot be checked against the jar.
                    problems.add("$artifact: $name is excluded without 'evidence'")
                } else {
                    exclude.add(name)
                }
            }
            splitChecksums(keep, exclude).forEach { split -> problems.add("$artifact: $split") }
            resources.add(Resources(artifact, platformOs, platformArch, keep.toList(), exclude.toList()))
        }

        /**
         * A library and its `.sha256` file are requested together, so a contract that keeps one and
         * excludes the other is wrong about one of them. Keep in sync with FeatureDirectives, which
         * says the same about directives written by hand.
         */
        private fun splitChecksums(keep: List<String>, exclude: List<String>): List<String> =
            keep.filter { name -> exclude.contains(name + CHECKSUM_SUFFIX) }
                .map { name -> "$name is kept, but its checksum $name$CHECKSUM_SUFFIX is excluded" } +
                exclude.filter { name -> keep.contains(name + CHECKSUM_SUFFIX) }
                    .map { name -> "$name is excluded, but its checksum $name$CHECKSUM_SUFFIX is kept" }

        private fun list(value: Any?, key: String, problems: MutableList<String>): List<Any?> {
            if (value == null) return emptyList()
            val list = Json.asArray(value)
            if (list == null) problems.add("'$key' must be an array")
            return list ?: emptyList()
        }

        /** Present, but not a usable platform name; a problem was recorded for it. */
        private val INVALID = String()

        /**
         * Platform names are compared exactly with the target, which the plugin spells in lower
         * case (os names such as macos, architectures arm64 and x64). An alias such as macOS,
         * darwin or aarch64 would match no target, and the artifact pin or type it belongs to
         * would be skipped without a word: a pin silently stops checking its jar, and a type
         * silently drops out of the exact list while its package still loses the blanket
         * registration. Such names are rejected, so the contract is not applied.
         */
        private fun platformName(
            value: Any?,
            allowAll: Boolean,
            what: String,
            problems: MutableList<String>,
            arch: Boolean = false,
        ): String? {
            if (value is String && TOKEN.matches(value)) {
                if (allowAll && value == ALL_PLATFORMS) return value
                val canonical = if (arch) Targets.architecture(value) else Targets.operatingSystem(value)
                if (canonical == value && (allowAll || value != ALL_PLATFORMS)) return value
            }
            problems.add(
                "$what is not a lower-case platform name as the target spells it: " + Json.write(value).strip(),
            )
            return null
        }

        /** Optional os/arch of an artifact: null when absent, [INVALID] when unusable. */
        private fun platform(
            json: Map<String, Any?>, key: String, what: String, problems: MutableList<String>,
        ): String? {
            if (!json.containsKey(key) || json[key] == null) return null
            val name = platformName(json[key], false, "$what: '$key'", problems, arch = key == "arch")
            return name ?: INVALID
        }

        private fun artifact(item: Any?, artifacts: MutableList<Artifact>, problems: MutableList<String>) {
            val json = Json.asObject(item)
            val name = json?.get("name")
            val hash = json?.get("sha256")
            if (json == null || name !is String || !TOKEN.matches(name) || hash !is String || !SHA256.matches(hash)) {
                problems.add("artifact needs a file name without whitespace and a lowercase sha256: " + Json.write(item).strip())
                return
            }
            val os = platform(json, "os", "artifact $name", problems)
            val arch = platform(json, "arch", "artifact $name", problems)
            if (os === INVALID || arch === INVALID) return
            artifacts.add(Artifact(name, hash, os, arch))
        }

        private fun type(item: Any?, access: Access, types: MutableList<Type>, problems: MutableList<String>) {
            val json = Json.asObject(item)
            val name = json?.get("type")
            if (json == null || name !is String || !TYPE.matches(name)) {
                problems.add("type entry without a binary class name: " + Json.write(item).strip())
                return
            }
            val platforms = ArrayList<String>()
            for (item in list(json["platforms"], "platforms", problems)) {
                val platform = platformName(item, true, "$name: platform", problems) ?: continue
                platforms.add(platform)
            }
            if (platforms.isEmpty()) platforms.add(ALL_PLATFORMS)
            val callers = LinkedHashSet<String>()
            for (caller in list(json["callers"], "callers", problems)) {
                if (caller is String && PACKAGE.matches(caller)) callers.add(caller)
                else problems.add("$name: caller is not a class name: $caller")
            }
            val methods = ArrayList<Member>()
            for (method in list(json["methods"], "methods", problems)) {
                val member = member(name, method, true, access, problems)
                if (member != null) methods.add(member)
            }
            val fields = ArrayList<Member>()
            for (field in list(json["fields"], "fields", problems)) {
                val member = member(name, field, false, access, problems)
                if (member != null) fields.add(member)
            }
            types.add(Type(name, platforms.toList(), callers.toList(), methods.toList(), fields.toList()))
        }

        private fun member(type: String, item: Any?, method: Boolean, access: Access, problems: MutableList<String>): Member? {
            val json = Json.asObject(item)
            val where = "$type: " + (if (method) "method" else "field")
            val name = json?.get("name")
            if (json == null || name !is String || !MEMBER.matches(name)) {
                problems.add("$where without a valid name: " + Json.write(item).strip())
                return null
            }
            val descriptor = json["descriptor"]
            if (descriptor != null && descriptor !is String) {
                problems.add(
                    "$where $name has no valid JVM descriptor: " + Json.write(descriptor).strip(),
                )
                return null
            }
            // JNI looks members up by descriptor, so it is mandatory there; a reflection field has none.
            val required = method || access == Access.JNI
            val invalid = if (descriptor == null) {
                required
            } else {
                !(if (method) Descriptors.isMethod(descriptor as String) else Descriptors.isField(descriptor as String))
            }
            if (invalid) {
                problems.add("$where $name has no valid JVM descriptor: $descriptor")
                return null
            }
            val mode = json.getOrDefault("access", "invoke")
            if ("invoke" != mode && "query" != mode) {
                problems.add("$where $name: 'access' must be invoke or query")
                return null
            }
            return Member(name, descriptor as String?, "query" == mode)
        }
    }
}
