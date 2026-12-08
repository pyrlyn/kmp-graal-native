package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One normalized registration: what is made reachable or accessible, under which condition, and
 * where the rule comes from. Identity ({@link #key()}) deliberately excludes the origin and the
 * reason so the same registration supplied by two sources is recognizable as a duplicate.
 */
record Rule(Kind kind, String type, String member, String module, String condition,
            Integer members, String reason, Origin origin) {
    // condition is "typeReached=<type>" (or the legacy "typeReachable=<type>"), null when unconditional.
    // members is the number of concrete members a bulk rule covers when the source knows it.

    /**
     * Access kinds are kept apart on purpose: a member query retains reflection metadata only,
     * while invocation and JNI access make code reachable. One kind never stands in for another.
     */
    enum Kind {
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
        UNKNOWN("unknown");

        final String id;

        Kind(String id) { this.id = id; }

        /** Kinds that make executable code a reachability root rather than only metadata. */
        boolean isRoot() {
            return this == REFLECTION_INVOKE || this == JNI_INVOKE || this == FOREIGN_DIRECT_UPCALL;
        }
    }

    enum Owner {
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
        GENERATED("generated");

        final String id;

        Owner(String id) { this.id = id; }

        static Owner parse(String id) {
            for (Owner owner : values()) if (owner.id.equals(id)) return owner;
            return null;
        }
    }

    /** Where a rule was read from. {@code sha256} is of the source document, not of the entry. */
    record Origin(Owner owner, String entry, String source, String sha256) {}

    static final String DECLARED_CONSTRUCTORS = "*declared-constructors";
    static final String PUBLIC_CONSTRUCTORS = "*public-constructors";
    static final String DECLARED_METHODS = "*declared-methods";
    static final String PUBLIC_METHODS = "*public-methods";
    static final String DECLARED_FIELDS = "*declared-fields";
    static final String PUBLIC_FIELDS = "*public-fields";
    /** Constructors and methods together, as the hosted Feature registers them. */
    static final String DECLARED_EXECUTABLES = "*declared-executables";

    Rule {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(origin, "origin");
    }

    static Rule of(Kind kind, String type, String member, String module, String condition, String reason, Origin origin) {
        return new Rule(kind, type, member, module, condition, null, reason, origin);
    }

    Rule withMembers(Integer count) {
        return new Rule(kind, type, member, module, condition, count, reason, origin);
    }

    /** Covers every member of a group instead of naming exact signatures. */
    boolean isBulk() {
        return member != null && member.startsWith("*");
    }

    /** Stable identity of the registration itself, independent of who supplied it. */
    String key() {
        var out = new StringBuilder(kind.id).append(':');
        if (module != null) out.append(module).append('/');
        out.append(type);
        if (member != null) out.append('#').append(member);
        if (condition != null) out.append(" if ").append(condition);
        return out.toString();
    }

    Map<String, Object> toJson() {
        var json = new LinkedHashMap<String, Object>();
        json.put("kind", kind.id);
        json.put("type", type);
        if (member != null) json.put("member", member);
        if (module != null) json.put("module", module);
        if (condition != null) json.put("condition", condition);
        if (members != null) json.put("members", members);
        json.put("owner", origin.owner().id);
        json.put("entry", origin.entry());
        if (origin.source() != null) json.put("source", origin.source());
        if (origin.sha256() != null) json.put("sourceSha256", origin.sha256());
        if (reason != null) json.put("reason", reason);
        return json;
    }
}
