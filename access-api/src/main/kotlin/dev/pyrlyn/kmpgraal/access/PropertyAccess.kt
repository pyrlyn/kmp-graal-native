package dev.pyrlyn.kmpgraal.access

/** Generated typed read, and write where the source allows it, of one public declared property. */
interface PropertyAccess {
    /**
     * Kotlin property name.
     *
     * @return the name
     */
    fun name(): String

    /**
     * Erased JVM class the getter of the property returns: a primitive class for a non-null Kotlin
     * primitive, unless the property overrides one whose getter returns another class (a generic
     * one, say), in which case it is the wrapper class as on the JVM.
     *
     * @return the erased class
     */
    fun type(): Class<*>

    /**
     * Whether the declared Kotlin type accepts `null`.
     *
     * @return true for a nullable property
     */
    fun isNullable(): Boolean

    /**
     * Whether the property is a `var` with a public setter.
     *
     * @return true when [set] is supported
     */
    fun isWritable(): Boolean

    /**
     * Reads the property through its getter.
     *
     * @param receiver an instance of the declaring type
     * @return the property value
     * @throws ClassCastException when the receiver has the wrong type
     */
    fun get(receiver: Any?): Any?

    /**
     * Writes the property through its setter.
     *
     * @param receiver an instance of the declaring type
     * @param value the new value
     * @throws UnsupportedOperationException when the property is not [writable][isWritable];
     *     visibility of a non-public setter is never widened
     * @throws NullPointerException on `null` for a non-nullable property
     * @throws ClassCastException when the receiver or value has the wrong type
     */
    fun set(receiver: Any?, value: Any?)
}
