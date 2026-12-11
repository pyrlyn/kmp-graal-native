package dev.pyrlyn.kmpgraal.access

/**
 * Generated typed call of one public constructor.
 *
 * @param T the constructed class
 */
interface ConstructorAccess<T> {
    /**
     * Declared parameters, in order.
     *
     * @return an unmodifiable list
     */
    fun parameters(): List<ParameterAccess>

    /**
     * Calls the constructor. Exceptions of the constructor propagate unwrapped.
     *
     * @param arguments one argument per parameter; [ParameterAccess.DEFAULT] for a default
     * @return the new instance
     * @throws IllegalArgumentException as [ParameterAccess.defaultMask] specifies
     * @throws NullPointerException on `null` for a non-nullable parameter
     * @throws ClassCastException when an argument is not of the declared parameter type
     */
    fun newInstance(vararg arguments: Any?): T
}
