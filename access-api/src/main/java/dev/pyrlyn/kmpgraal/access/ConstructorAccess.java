package dev.pyrlyn.kmpgraal.access;

import java.util.List;

/**
 * Generated typed call of one public constructor.
 *
 * @param <T> the constructed class
 */
public interface ConstructorAccess<T> {
    /**
     * Declared parameters, in order.
     *
     * @return an unmodifiable list
     */
    List<ParameterAccess> parameters();

    /**
     * Calls the constructor. Exceptions of the constructor propagate unwrapped.
     *
     * @param arguments one argument per parameter; {@link ParameterAccess#DEFAULT} for a default
     * @return the new instance
     * @throws IllegalArgumentException as {@link ParameterAccess#defaultMask} specifies
     * @throws NullPointerException on {@code null} for a non-nullable parameter
     * @throws ClassCastException when an argument is not of the declared parameter type
     */
    T newInstance(Object... arguments);
}
