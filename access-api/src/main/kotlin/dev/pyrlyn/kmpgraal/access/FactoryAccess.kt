package dev.pyrlyn.kmpgraal.access

/** Generated typed call of one [AccessFactory] function. */
interface FactoryAccess {
    /**
     * Registry lookup key; overloads share it.
     *
     * @return the key
     */
    fun key(): String

    /**
     * Declared parameters, in order.
     *
     * @return an unmodifiable list
     */
    fun parameters(): List<ParameterAccess>

    /**
     * Calls the factory function. Exceptions of the function propagate unwrapped.
     *
     * @param arguments one argument per parameter; [ParameterAccess.DEFAULT] for a default
     * @return the function result
     * @throws IllegalArgumentException as [ParameterAccess.defaultMask] specifies
     * @throws NullPointerException on `null` for a non-nullable parameter
     * @throws ClassCastException when an argument is not of the declared parameter type
     */
    fun create(vararg arguments: Any?): Any?
}
