package dev.pyrlyn.kmpgraal.access;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Opts a public Kotlin top-level, object or companion-object function into the generated
 * {@link AccessRegistry} as a {@link FactoryAccess}. Overloads may share a key; they stay
 * distinct by their exact erased parameter classes.
 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.METHOD)
public @interface AccessFactory {
    /**
     * Registry lookup key. Empty selects the Kotlin fully qualified function name, e.g.
     * {@code com.example.User.Companion.of} or {@code com.example.parseUser}.
     *
     * @return the lookup key, or empty for the qualified function name
     */
    String key() default "";
}
