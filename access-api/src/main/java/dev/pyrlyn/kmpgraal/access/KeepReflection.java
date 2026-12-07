package dev.pyrlyn.kmpgraal.access;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Declares reflection that must stay: the access-codegen processor writes one exact
 * reachability-metadata entry for the annotated JVM element and nothing broader. On a class it
 * registers the type only; on a constructor or function, that one method with its exact parameter
 * types; on a property it must carry a use-site target ({@code @get:}, {@code @set:} or
 * {@code @field:}) naming the one JVM member meant.
 *
 * <p>This is metadata generation, separate from {@link StaticAccess}: it removes no reflection.
 * Deliberately without {@code @Target} so Kotlin use-site targets select the JVM member; the
 * processor reports every use it cannot map to exactly one member.
 */
@Retention(RetentionPolicy.SOURCE)
public @interface KeepReflection {
    /**
     * Why this reflective access cannot be replaced by a static adapter. Copied verbatim into the
     * provenance sidecar next to the generated metadata.
     *
     * @return the non-blank justification
     */
    String rationale();
}
