package dev.pyrlyn.kmpgraal.access

import java.util.NoSuchElementException
import java.util.Objects

/**
 * Generated lookup of static access adapters by string key. The implementation is a Kotlin
 * `object` named by the processor option `accessCodegen.registry`; reference it
 * directly (`Name.INSTANCE` from Java), so no service loading or class lookup is involved.
 */
interface AccessRegistry {
    /**
     * Schema version of the generator that produced this registry.
     *
     * @return the generator schema version
     */
    fun schemaVersion(): Int

    /**
     * All generated type adapters.
     *
     * @return an unmodifiable list ordered by key
     */
    fun types(): List<TypeAccess<*>>

    /**
     * Type lookup that leaves the decision to the caller, e.g. to fall back to a path that
     * existed before.
     *
     * @param key the registry key
     * @return the adapter, or `null` when no type was generated under this key
     */
    fun find(key: String): TypeAccess<*>?

    /**
     * Type lookup for a key that must exist.
     *
     * @param key the registry key
     * @return the adapter
     * @throws NoSuchElementException when no type was generated under this key
     */
    fun require(key: String): TypeAccess<*> {
        Objects.requireNonNull(key, "key")
        return find(key) ?: throw NoSuchElementException("No generated static access for key $key")
    }

    /**
     * All generated factory adapters.
     *
     * @return an unmodifiable list ordered by key, then parameter classes
     */
    fun factories(): List<FactoryAccess>

    /**
     * Exact factory lookup.
     *
     * @param key the registry key
     * @param parameterTypes exact erased parameter classes
     * @return the factory adapter
     * @throws NoSuchElementException when no generated factory has this key and exactly these
     *     classes
     */
    fun factory(key: String, vararg parameterTypes: Class<*>): FactoryAccess {
        Objects.requireNonNull(key, "key")
        for (candidate in factories()) {
            if (candidate.key() == key && ParameterAccess.matches(candidate.parameters(), *parameterTypes)) {
                return candidate
            }
        }
        throw NoSuchElementException("No generated factory " + describe(key, parameterTypes))
    }
}
