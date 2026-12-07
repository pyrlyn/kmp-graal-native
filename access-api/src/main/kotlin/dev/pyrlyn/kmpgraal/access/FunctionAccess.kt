package dev.pyrlyn.kmpgraal.access

/** Generated typed call of one public declared member function. */
interface FunctionAccess {
    /**
     * Kotlin function name.
     *
     * @return the name
     */
    fun name(): String

    /**
     * Declared parameters, in order.
     *
     * @return an unmodifiable list
     */
    fun parameters(): List<ParameterAccess>

    /**
     * Calls the function with ordinary virtual dispatch. Exceptions of the function propagate
     * unwrapped. A `Unit` function returns `kotlin.Unit`, as `KCallable.call`
     * does.
     *
     * @param receiver an instance of the declaring type
     * @param arguments one argument per parameter; [ParameterAccess.DEFAULT] for a default
     * @return the function result
     * @throws IllegalArgumentException as [ParameterAccess.defaultMask] specifies
     * @throws NullPointerException on `null` for a non-nullable parameter
     * @throws ClassCastException when the receiver or an argument has the wrong type
     */
    fun invoke(receiver: Any?, vararg arguments: Any?): Any?
}
