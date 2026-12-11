package dev.pyrlyn.kmpgraal.access

/**
 * Opts a public Kotlin top-level, object or companion-object function into the generated
 * [AccessRegistry] as a [FactoryAccess]. Overloads may share a key; they stay
 * distinct by their exact erased parameter classes.
 */
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER)
annotation class AccessFactory(
    /**
     * Registry lookup key. Empty selects the Kotlin fully qualified function name, e.g.
     * `com.example.User.Companion.of` or `com.example.parseUser`.
     */
    val key: String = "",
)
