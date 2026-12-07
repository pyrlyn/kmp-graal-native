package dev.pyrlyn.kmpgraal.access;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * Generated lookup of static access adapters by string key. The implementation is a Kotlin
 * {@code object} named by the processor option {@code accessCodegen.registry}; reference it
 * directly ({@code Name.INSTANCE} from Java), so no service loading or class lookup is involved.
 */
public interface AccessRegistry {
    /**
     * Schema version of the generator that produced this registry.
     *
     * @return the generator schema version
     */
    int schemaVersion();

    /**
     * All generated type adapters.
     *
     * @return an unmodifiable list ordered by key
     */
    List<TypeAccess<?>> types();

    /**
     * Type lookup that leaves the decision to the caller, e.g. to fall back to a path that
     * existed before.
     *
     * @param key the registry key
     * @return the adapter, or {@code null} when no type was generated under this key
     */
    TypeAccess<?> find(String key);

    /**
     * Type lookup for a key that must exist.
     *
     * @param key the registry key
     * @return the adapter
     * @throws NoSuchElementException when no type was generated under this key
     */
    default TypeAccess<?> require(String key) {
        Objects.requireNonNull(key, "key");
        TypeAccess<?> found = find(key);
        if (found == null) throw new NoSuchElementException("No generated static access for key ".concat(key));
        return found;
    }

    /**
     * All generated factory adapters.
     *
     * @return an unmodifiable list ordered by key, then parameter classes
     */
    List<FactoryAccess> factories();

    /**
     * Exact factory lookup.
     *
     * @param key the registry key
     * @param parameterTypes exact erased parameter classes
     * @return the factory adapter
     * @throws NoSuchElementException when no generated factory has this key and exactly these
     *     classes
     */
    default FactoryAccess factory(String key, Class<?>... parameterTypes) {
        Objects.requireNonNull(key, "key");
        for (FactoryAccess candidate : factories()) {
            if (candidate.key().equals(key) && ParameterAccess.matches(candidate.parameters(), parameterTypes)) {
                return candidate;
            }
        }
        throw new NoSuchElementException("No generated factory "
            .concat(ParameterAccess.describe(key, parameterTypes)));
    }
}
