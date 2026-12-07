package dev.pyrlyn.kmpgraal.access;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Keeps one public constructor, property or function of a {@link StaticAccess} class out of the
 * generated adapter. It is the explicit answer to a diagnostic about a member whose shape cannot
 * be generated exactly: that member stays on whatever path it used before.
 *
 * <p>Deliberately without {@code @Target}: Java has no element type for a Kotlin property, and a
 * restricted target would force {@code @get:} use-site targets on computed properties. The
 * processor reports every misplaced use.
 */
@Retention(RetentionPolicy.SOURCE)
public @interface AccessExclude {
}
