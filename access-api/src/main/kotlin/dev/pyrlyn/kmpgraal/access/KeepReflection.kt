package dev.pyrlyn.kmpgraal.access

/**
 * Declares reflection that must stay: the access-codegen processor writes one exact
 * reachability-metadata entry for the annotated JVM element and nothing broader. On a class it
 * registers the type only; on a constructor or function, that one method with its exact parameter
 * types; on a property it must carry a use-site target (`@get:`, `@set:` or
 * `@field:`) naming the one JVM member meant.
 *
 * This is metadata generation, separate from [StaticAccess]: it removes no reflection.
 * Deliberately without `@Target` so Kotlin use-site targets select the JVM member; the
 * processor reports every use it cannot map to exactly one member.
 */
@Retention(AnnotationRetention.SOURCE)
annotation class KeepReflection(
    /**
     * Why this reflective access cannot be replaced by a static adapter. Copied verbatim into the
     * provenance sidecar next to the generated metadata.
     */
    val rationale: String,
)
