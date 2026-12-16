package dev.pyrlyn.kmpgraal.gradle.reachability

/**
 * One normalized registration: what is made reachable or accessible, under which condition, and
 * where the rule comes from. Identity ([key]) deliberately excludes the origin and the
 * reason so the same registration supplied by two sources is recognizable as a duplicate.
 */
internal data class Rule(
    val kind: Kind,
    val type: String,
    val member: String?,
    val module: String?,
    val condition: String?,
    val members: Int?,
    val reason: String?,
    val origin: Origin,
) {
    // condition is "typeReached=<type>" (or the legacy "typeReachable=<type>"), null when unconditional.
    // members is the number of concrete members a bulk rule covers when the source knows it.

    /**
     * Access kinds are kept apart on purpose: a member query retains reflection metadata only,
     * while invocation and JNI access make code reachable. One kind never stands in for another.
     */
    enum class Kind(val id: String) {
        REFLECTION_TYPE("reflection.type"),
        REFLECTION_QUERY("reflection.query"),
        REFLECTION_INVOKE("reflection.invoke"),
        REFLECTION_FIELD("reflection.field"),
        REFLECTION_UNSAFE_ALLOCATED("reflection.unsafe-allocated"),
        SERIALIZATION("serialization"),
        PROXY("proxy"),
        LAMBDA("lambda"),
        JNI_TYPE("jni.type"),
        JNI_INVOKE("jni.invoke"),
        JNI_FIELD("jni.field"),
        RESOURCE_GLOB("resource.glob"),
        RESOURCE_BUNDLE("resource.bundle"),
        FOREIGN_DOWNCALL("foreign.downcall"),
        FOREIGN_UPCALL("foreign.upcall"),
        FOREIGN_DIRECT_UPCALL("foreign.direct-upcall"),
        SERVICE_PROVIDER("service.provider"),

        /** Present in a source but not understood: always kept, never interpreted. */
        UNKNOWN("unknown"),
        ;

        /** Kinds that make executable code a reachability root rather than only metadata. */
        fun isRoot(): Boolean = this == REFLECTION_INVOKE || this == JNI_INVOKE || this == FOREIGN_DIRECT_UPCALL
    }

    enum class Owner(val id: String) {
        /** Registered programmatically by the hosted Feature. */
        FEATURE("feature"),

        /** Metadata in the application's own modules or explicitly configured directories. */
        APPLICATION("application"),

        /** Metadata shipped inside a third-party classpath artifact. */
        LIBRARY("library"),

        /** Matched from the shared GraalVM reachability metadata repository. */
        REPOSITORY("repository"),

        /** Derived from a tracing-agent run: evidence of one workload, not a complete contract. */
        TRACE("trace"),

        /** Emitted by a code generator together with its provenance. */
        GENERATED("generated"),
        ;

        companion object {
            fun parse(id: String): Owner? = entries.firstOrNull { it.id == id }
        }
    }

    /** Where a rule was read from. `sha256` is of the source document, not of the entry. */
    data class Origin(val owner: Owner, val entry: String, val source: String?, val sha256: String?)

    fun withMembers(count: Int?): Rule = copy(members = count)

    /** Covers every member of a group instead of naming exact signatures. */
    fun isBulk(): Boolean = member != null && member.startsWith("*")

    /** Stable identity of the registration itself, independent of who supplied it. */
    fun key(): String {
        val out = StringBuilder(kind.id).append(':')
        if (module != null) out.append(module).append('/')
        out.append(type)
        if (member != null) out.append('#').append(member)
        if (condition != null) out.append(" if ").append(condition)
        return out.toString()
    }

    fun toJson(): Map<String, Any?> {
        val json = LinkedHashMap<String, Any?>()
        json["kind"] = kind.id
        json["type"] = type
        if (member != null) json["member"] = member
        if (module != null) json["module"] = module
        if (condition != null) json["condition"] = condition
        if (members != null) json["members"] = members
        json["owner"] = origin.owner.id
        json["entry"] = origin.entry
        if (origin.source != null) json["source"] = origin.source
        if (origin.sha256 != null) json["sourceSha256"] = origin.sha256
        if (reason != null) json["reason"] = reason
        return json
    }

    companion object {
        const val DECLARED_CONSTRUCTORS = "*declared-constructors"
        const val PUBLIC_CONSTRUCTORS = "*public-constructors"
        const val DECLARED_METHODS = "*declared-methods"
        const val PUBLIC_METHODS = "*public-methods"
        const val DECLARED_FIELDS = "*declared-fields"
        const val PUBLIC_FIELDS = "*public-fields"

        /** Constructors and methods together, as the hosted Feature registers them. */
        const val DECLARED_EXECUTABLES = "*declared-executables"

        fun of(kind: Kind, type: String, member: String?, module: String?, condition: String?, reason: String?, origin: Origin): Rule =
            Rule(kind, type, member, module, condition, null, reason, origin)
    }
}
