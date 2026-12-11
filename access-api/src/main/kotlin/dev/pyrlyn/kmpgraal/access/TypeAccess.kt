package dev.pyrlyn.kmpgraal.access

import java.util.NoSuchElementException
import java.util.Objects

/**
 * Generated reflection-free access to one [StaticAccess] type. Member lookups mirror
 * `java.lang.Class`: a name plus the exact erased parameter classes.
 *
 * @param T the described type
 */
interface TypeAccess<T> {
    /**
     * Registry lookup key.
     *
     * @return the key
     */
    fun key(): String

    /**
     * The described class, as a class constant.
     *
     * @return the class
     */
    fun type(): Class<T>

    /**
     * The single instance of a Kotlin `object`.
     *
     * @return the instance, or `null` for any other kind of type
     */
    fun objectInstance(): T?

    /**
     * Public constructors; empty for an abstract class, interface, enum or object.
     *
     * @return an unmodifiable list ordered by parameter classes
     */
    fun constructors(): List<ConstructorAccess<T>>

    /**
     * Public declared properties.
     *
     * @return an unmodifiable list ordered by name
     */
    fun properties(): List<PropertyAccess>

    /**
     * Public declared functions.
     *
     * @return an unmodifiable list ordered by name, then parameter classes
     */
    fun functions(): List<FunctionAccess>

    /**
     * Exact constructor lookup, like `Class.getConstructor`.
     *
     * @param parameterTypes exact erased parameter classes
     * @return the constructor adapter
     * @throws NoSuchElementException when no generated constructor has exactly these classes
     */
    fun constructor(vararg parameterTypes: Class<*>): ConstructorAccess<T> {
        for (candidate in constructors()) {
            if (ParameterAccess.matches(candidate.parameters(), *parameterTypes)) return candidate
        }
        throw NoSuchElementException("No generated constructor " + describe(key(), parameterTypes))
    }

    /**
     * Property lookup by Kotlin name.
     *
     * @param name the property name
     * @return the property adapter
     * @throws NoSuchElementException when no generated property has this name
     */
    fun property(name: String): PropertyAccess {
        Objects.requireNonNull(name, "name")
        for (candidate in properties()) {
            if (candidate.name() == name) return candidate
        }
        throw NoSuchElementException("No generated property ${key()}.$name")
    }

    /**
     * Exact function lookup, like `Class.getMethod` restricted to declared functions.
     *
     * @param name the Kotlin function name
     * @param parameterTypes exact erased parameter classes
     * @return the function adapter
     * @throws NoSuchElementException when no generated function has this name and exactly these
     *     classes
     */
    fun function(name: String, vararg parameterTypes: Class<*>): FunctionAccess {
        Objects.requireNonNull(name, "name")
        for (candidate in functions()) {
            if (candidate.name() == name && ParameterAccess.matches(candidate.parameters(), *parameterTypes)) {
                return candidate
            }
        }
        throw NoSuchElementException("No generated function " + describe("${key()}.$name", parameterTypes))
    }
}
