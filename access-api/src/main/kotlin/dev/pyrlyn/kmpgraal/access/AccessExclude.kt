package dev.pyrlyn.kmpgraal.access

/**
 * Keeps one public constructor, property or function of a [StaticAccess] class out of the
 * generated adapter. It is the explicit answer to a diagnostic about a member whose shape cannot
 * be generated exactly: that member stays on whatever path it used before.
 *
 * Deliberately without `@Target`: Java has no element type for a Kotlin property, and a
 * restricted target would force `@get:` use-site targets on computed properties. The
 * processor reports every misplaced use.
 */
@Retention(AnnotationRetention.SOURCE)
annotation class AccessExclude
