package dev.pyrlyn.kmpgraal.access;

import java.util.List;
import java.util.Objects;

/** One declared parameter of a generated constructor, function or factory adapter. */
public final class ParameterAccess {
    /**
     * Placeholder argument: pass it for an {@linkplain #isOptional() optional} parameter to get the
     * default value declared in the source. Compared by identity, so it never collides with a
     * real argument.
     */
    public static final Object DEFAULT = new DefaultArgument();

    /** Limit that keeps the per-callable default mask, and the generated branch count, bounded. */
    static final int MAX_OPTIONAL = 6;

    private final String name;
    private final Class<?> type;
    private final boolean nullable;
    private final boolean optional;

    /**
     * Describes one parameter. Called by generated code.
     *
     * @param name the Kotlin parameter name
     * @param type the erased JVM parameter class, as {@code java.lang.reflect} reports it
     * @param nullable whether the declared Kotlin type accepts {@code null}
     * @param optional whether the source declares a default value
     */
    public ParameterAccess(String name, Class<?> type, boolean nullable, boolean optional) {
        this.name = Objects.requireNonNull(name, "name");
        this.type = Objects.requireNonNull(type, "type");
        this.nullable = nullable;
        this.optional = optional;
    }

    /**
     * Kotlin parameter name.
     *
     * @return the name
     */
    public String name() {
        return name;
    }

    /**
     * Erased JVM parameter class; a primitive class for a non-null Kotlin primitive.
     *
     * @return the erased class
     */
    public Class<?> type() {
        return type;
    }

    /**
     * Whether the declared Kotlin type accepts {@code null}.
     *
     * @return true for a nullable parameter
     */
    public boolean isNullable() {
        return nullable;
    }

    /**
     * Whether the source declares a default value, so {@link #DEFAULT} is accepted.
     *
     * @return true for a parameter with a default value
     */
    public boolean isOptional() {
        return optional;
    }

    /**
     * Exact overload test: the erased parameter classes equal {@code types}, in order. No
     * widening, boxing or subtype matching, so overloads never resolve to a different one.
     *
     * @param parameters declared parameters
     * @param types candidate erased classes
     * @return true when every class is identical
     */
    public static boolean matches(List<ParameterAccess> parameters, Class<?>... types) {
        Objects.requireNonNull(types, "types");
        if (parameters.size() != types.length) return false;
        for (int index = 0; index < types.length; index++) {
            if (parameters.get(index).type != types[index]) return false;
        }
        return true;
    }

    /**
     * Validates an argument array and reports which defaults were requested. Called by generated
     * code before the typed call, so every adapter rejects the same malformed input the same way.
     *
     * @param parameters declared parameters
     * @param arguments one argument per parameter, {@link #DEFAULT} for a requested default
     * @return bit {@code n} set when the n-th optional parameter, counting optional ones only,
     *     is {@link #DEFAULT}
     * @throws IllegalArgumentException on a wrong argument count or {@link #DEFAULT} for a
     *     parameter without a default value
     * @throws NullPointerException on {@code null} for a non-nullable parameter
     */
    public static int defaultMask(List<ParameterAccess> parameters, Object[] arguments) {
        Objects.requireNonNull(arguments, "arguments");
        if (parameters.size() != arguments.length) {
            throw new IllegalArgumentException(new StringBuilder("Expected ")
                .append(parameters.size()).append(" arguments, got ").append(arguments.length).toString());
        }
        int mask = 0;
        int optionalIndex = 0;
        for (int index = 0; index < arguments.length; index++) {
            ParameterAccess parameter = parameters.get(index);
            Object argument = arguments[index];
            if (argument == DEFAULT) {
                if (!parameter.optional) {
                    throw new IllegalArgumentException(
                        "Parameter has no default value: ".concat(parameter.name));
                }
                mask |= 1 << optionalIndex;
            } else if (argument == null && !parameter.nullable) {
                throw new NullPointerException("Parameter is not nullable: ".concat(parameter.name));
            }
            if (parameter.optional) {
                if (optionalIndex == MAX_OPTIONAL) {
                    throw new IllegalArgumentException("More optional parameters than a default mask holds");
                }
                optionalIndex++;
            }
        }
        return mask;
    }

    static String describe(String name, Class<?>[] types) {
        StringBuilder text = new StringBuilder(name).append('(');
        for (int index = 0; index < types.length; index++) {
            if (index > 0) text.append(", ");
            text.append(types[index] == null ? "null" : types[index].getTypeName());
        }
        return text.append(')').toString();
    }

    private static final class DefaultArgument {
        @Override
        public String toString() {
            return "ParameterAccess.DEFAULT";
        }
    }
}
