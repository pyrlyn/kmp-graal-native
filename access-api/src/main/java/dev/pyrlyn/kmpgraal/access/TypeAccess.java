package dev.pyrlyn.kmpgraal.access;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * Generated reflection-free access to one {@link StaticAccess} type. Member lookups mirror
 * {@code java.lang.Class}: a name plus the exact erased parameter classes.
 *
 * @param <T> the described type
 */
public interface TypeAccess<T> {
    /**
     * Registry lookup key.
     *
     * @return the key
     */
    String key();

    /**
     * The described class, as a class constant.
     *
     * @return the class
     */
    Class<T> type();

    /**
     * The single instance of a Kotlin {@code object}.
     *
     * @return the instance, or {@code null} for any other kind of type
     */
    T objectInstance();

    /**
     * Public constructors; empty for an abstract class, interface, enum or object.
     *
     * @return an unmodifiable list ordered by parameter classes
     */
    List<ConstructorAccess<T>> constructors();

    /**
     * Public declared properties.
     *
     * @return an unmodifiable list ordered by name
     */
    List<PropertyAccess> properties();

    /**
     * Public declared functions.
     *
     * @return an unmodifiable list ordered by name, then parameter classes
     */
    List<FunctionAccess> functions();

    /**
     * Exact constructor lookup, like {@code Class.getConstructor}.
     *
     * @param parameterTypes exact erased parameter classes
     * @return the constructor adapter
     * @throws NoSuchElementException when no generated constructor has exactly these classes
     */
    default ConstructorAccess<T> constructor(Class<?>... parameterTypes) {
        for (ConstructorAccess<T> candidate : constructors()) {
            if (ParameterAccess.matches(candidate.parameters(), parameterTypes)) return candidate;
        }
        throw new NoSuchElementException("No generated constructor "
            .concat(ParameterAccess.describe(key(), parameterTypes)));
    }

    /**
     * Property lookup by Kotlin name.
     *
     * @param name the property name
     * @return the property adapter
     * @throws NoSuchElementException when no generated property has this name
     */
    default PropertyAccess property(String name) {
        Objects.requireNonNull(name, "name");
        for (PropertyAccess candidate : properties()) {
            if (candidate.name().equals(name)) return candidate;
        }
        throw new NoSuchElementException("No generated property ".concat(key()).concat(".").concat(name));
    }

    /**
     * Exact function lookup, like {@code Class.getMethod} restricted to declared functions.
     *
     * @param name the Kotlin function name
     * @param parameterTypes exact erased parameter classes
     * @return the function adapter
     * @throws NoSuchElementException when no generated function has this name and exactly these
     *     classes
     */
    default FunctionAccess function(String name, Class<?>... parameterTypes) {
        Objects.requireNonNull(name, "name");
        for (FunctionAccess candidate : functions()) {
            if (candidate.name().equals(name) && ParameterAccess.matches(candidate.parameters(), parameterTypes)) {
                return candidate;
            }
        }
        throw new NoSuchElementException("No generated function "
            .concat(ParameterAccess.describe(key().concat(".").concat(name), parameterTypes)));
    }
}
