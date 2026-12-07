package dev.pyrlyn.kmpgraal.access;

import java.util.List;

/** Generated typed call of one public declared member function. */
public interface FunctionAccess {
    /**
     * Kotlin function name.
     *
     * @return the name
     */
    String name();

    /**
     * Declared parameters, in order.
     *
     * @return an unmodifiable list
     */
    List<ParameterAccess> parameters();

    /**
     * Calls the function with ordinary virtual dispatch. Exceptions of the function propagate
     * unwrapped. A {@code Unit} function returns {@code kotlin.Unit}, as {@code KCallable.call}
     * does.
     *
     * @param receiver an instance of the declaring type
     * @param arguments one argument per parameter; {@link ParameterAccess#DEFAULT} for a default
     * @return the function result
     * @throws IllegalArgumentException as {@link ParameterAccess#defaultMask} specifies
     * @throws NullPointerException on {@code null} for a non-nullable parameter
     * @throws ClassCastException when the receiver or an argument has the wrong type
     */
    Object invoke(Object receiver, Object... arguments);
}
