package dev.pyrlyn.kmpgraal.access;

/** Generated typed read, and write where the source allows it, of one public declared property. */
public interface PropertyAccess {
    /**
     * Kotlin property name.
     *
     * @return the name
     */
    String name();

    /**
     * Erased JVM class the getter of the property returns: a primitive class for a non-null Kotlin
     * primitive, unless the property overrides one whose getter returns another class (a generic
     * one, say), in which case it is the wrapper class as on the JVM.
     *
     * @return the erased class
     */
    Class<?> type();

    /**
     * Whether the declared Kotlin type accepts {@code null}.
     *
     * @return true for a nullable property
     */
    boolean isNullable();

    /**
     * Whether the property is a {@code var} with a public setter.
     *
     * @return true when {@link #set} is supported
     */
    boolean isWritable();

    /**
     * Reads the property through its getter.
     *
     * @param receiver an instance of the declaring type
     * @return the property value
     * @throws ClassCastException when the receiver has the wrong type
     */
    Object get(Object receiver);

    /**
     * Writes the property through its setter.
     *
     * @param receiver an instance of the declaring type
     * @param value the new value
     * @throws UnsupportedOperationException when the property is not {@linkplain #isWritable()
     *     writable}; visibility of a non-public setter is never widened
     * @throws NullPointerException on {@code null} for a non-nullable property
     * @throws ClassCastException when the receiver or value has the wrong type
     */
    void set(Object receiver, Object value);
}
