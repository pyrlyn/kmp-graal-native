package dev.pyrlyn.kmpgraal.access;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Opts a Kotlin class, interface, enum or object into generated static access: the optional
 * access-codegen KSP processor emits a {@link TypeAccess} with typed calls for its public
 * constructors and its public declared properties and functions, and lists it in the generated
 * {@link AccessRegistry}. Nothing is generated without the processor; the annotation is
 * source-only and leaves the class file unchanged.
 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface StaticAccess {
    /**
     * Registry lookup key. Empty selects the JVM binary class name, the string
     * {@code Class.forName} takes, e.g. {@code com.example.Outer$Nested}.
     *
     * @return the lookup key, or empty for the binary class name
     */
    String key() default "";
}
