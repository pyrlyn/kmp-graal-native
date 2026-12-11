package dev.pyrlyn.kmpgraal.access

/**
 * Opts a Kotlin class, interface, enum or object into generated static access: the optional
 * access-codegen KSP processor emits a [TypeAccess] with typed calls for its public
 * constructors and its public declared properties and functions, and lists it in the generated
 * [AccessRegistry]. Nothing is generated without the processor; the annotation is
 * source-only and leaves the class file unchanged.
 */
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.CLASS)
annotation class StaticAccess(
    /**
     * Registry lookup key. Empty selects the JVM binary class name, the string
     * `Class.forName` takes, e.g. `com.example.Outer$Nested`.
     */
    val key: String = "",
)
