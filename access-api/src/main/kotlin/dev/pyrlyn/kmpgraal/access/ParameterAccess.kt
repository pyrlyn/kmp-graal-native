package dev.pyrlyn.kmpgraal.access

import java.util.Objects

/** Limit that keeps the per-callable default mask, and the generated branch count, bounded. */
internal const val MAX_OPTIONAL: Int = 6

// A top-level function, not a member of ParameterAccess: Kotlin has no package-private, and an
// internal member would add a public method to the published class.
internal fun describe(name: String, types: Array<out Class<*>?>): String {
    val text = StringBuilder(name).append('(')
    for (index in types.indices) {
        if (index > 0) text.append(", ")
        text.append(types[index]?.typeName ?: "null")
    }
    return text.append(')').toString()
}

// The members are `open` only to keep the JVM descriptor baseline of the Java version unchanged:
// Kotlin would add the `final` flag to each of them, which javap prints, and in a final class it
// has no other effect.
/**
 * One declared parameter of a generated constructor, function or factory adapter. Instances are
 * created by generated code.
 *
 * @param name the Kotlin parameter name
 * @param type the erased JVM parameter class, as `java.lang.reflect` reports it
 * @param nullable whether the declared Kotlin type accepts `null`
 * @param optional whether the source declares a default value
 */
@Suppress("NON_FINAL_MEMBER_IN_FINAL_CLASS")
class ParameterAccess(name: String, type: Class<*>, nullable: Boolean, optional: Boolean) {
    private val name: String = Objects.requireNonNull(name, "name")
    private val type: Class<*> = Objects.requireNonNull(type, "type")

    /**
     * Kotlin parameter name.
     *
     * @return the name
     */
    open fun name(): String = name

    /**
     * Erased JVM parameter class; a primitive class for a non-null Kotlin primitive.
     *
     * @return the erased class
     */
    open fun type(): Class<*> = type

    /** Whether the declared Kotlin type accepts `null`; true for a nullable parameter. */
    open val isNullable: Boolean = nullable

    /** Whether the source declares a default value, so [DEFAULT] is accepted. */
    open val isOptional: Boolean = optional

    @Suppress("NON_FINAL_MEMBER_IN_OBJECT")
    companion object {
        /**
         * Placeholder argument: pass it for an [optional][isOptional] parameter to get the
         * default value declared in the source. Compared by identity, so it never collides with a
         * real argument.
         */
        @JvmField
        val DEFAULT: Any = DefaultArgument

        /**
         * Exact overload test: the erased parameter classes equal `types`, in order. No
         * widening, boxing or subtype matching, so overloads never resolve to a different one.
         *
         * @param parameters declared parameters
         * @param types candidate erased classes
         * @return true when every class is identical
         */
        @JvmStatic
        open fun matches(parameters: List<ParameterAccess>, vararg types: Class<*>): Boolean {
            Objects.requireNonNull(types, "types")
            if (parameters.size != types.size) return false
            for (index in types.indices) {
                if (parameters[index].type() !== types[index]) return false
            }
            return true
        }

        /**
         * Validates an argument array and reports which defaults were requested. Called by generated
         * code before the typed call, so every adapter rejects the same malformed input the same way.
         *
         * @param parameters declared parameters
         * @param arguments one argument per parameter, [DEFAULT] for a requested default
         * @return bit `n` set when the n-th optional parameter, counting optional ones only,
         *     is [DEFAULT]
         * @throws IllegalArgumentException on a wrong argument count or [DEFAULT] for a
         *     parameter without a default value
         * @throws NullPointerException on `null` for a non-nullable parameter
         */
        @JvmStatic
        open fun defaultMask(parameters: List<ParameterAccess>, arguments: Array<out Any?>): Int {
            Objects.requireNonNull(arguments, "arguments")
            if (parameters.size != arguments.size) {
                throw IllegalArgumentException("Expected ${parameters.size} arguments, got ${arguments.size}")
            }
            var mask = 0
            var optionalIndex = 0
            for (index in arguments.indices) {
                val parameter = parameters[index]
                val argument = arguments[index]
                if (argument === DEFAULT) {
                    if (!parameter.isOptional) {
                        throw IllegalArgumentException("Parameter has no default value: " + parameter.name())
                    }
                    mask = mask or (1 shl optionalIndex)
                } else if (argument == null && !parameter.isNullable) {
                    throw NullPointerException("Parameter is not nullable: " + parameter.name())
                }
                if (parameter.isOptional) {
                    if (optionalIndex == MAX_OPTIONAL) {
                        throw IllegalArgumentException("More optional parameters than a default mask holds")
                    }
                    optionalIndex++
                }
            }
            return mask
        }
    }

    private object DefaultArgument {
        override fun toString(): String = "ParameterAccess.DEFAULT"
    }
}
