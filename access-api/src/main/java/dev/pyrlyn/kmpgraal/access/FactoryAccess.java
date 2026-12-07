package dev.pyrlyn.kmpgraal.access;

import java.util.List;

/** Generated typed call of one {@link AccessFactory} function. */
public interface FactoryAccess {
    /**
     * Registry lookup key; overloads share it.
     *
     * @return the key
     */
    String key();

    /**
     * Declared parameters, in order.
     *
     * @return an unmodifiable list
     */
    List<ParameterAccess> parameters();

    /**
     * Calls the factory function. Exceptions of the function propagate unwrapped.
     *
     * @param arguments one argument per parameter; {@link ParameterAccess#DEFAULT} for a default
     * @return the function result
     * @throws IllegalArgumentException as {@link ParameterAccess#defaultMask} specifies
     * @throws NullPointerException on {@code null} for a non-nullable parameter
     * @throws ClassCastException when an argument is not of the declared parameter type
     */
    Object create(Object... arguments);
}
