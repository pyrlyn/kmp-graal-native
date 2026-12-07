package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSTypeArgument
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Nullability
import com.google.devtools.ksp.symbol.Variance

/**
 * Turns a Kotlin type in a signature into the cast and class constant the adapter needs, and
 * refuses every type for which either would be a guess.
 */
internal class TypeMapper(private val diagnostics: Diagnostics) {
    private class Primitive(val descriptor: String, val boxedDescriptor: String)

    private val primitives = mapOf(
        "kotlin.Boolean" to Primitive("Z", "Ljava/lang/Boolean;"),
        "kotlin.Byte" to Primitive("B", "Ljava/lang/Byte;"),
        "kotlin.Short" to Primitive("S", "Ljava/lang/Short;"),
        "kotlin.Char" to Primitive("C", "Ljava/lang/Character;"),
        "kotlin.Int" to Primitive("I", "Ljava/lang/Integer;"),
        "kotlin.Long" to Primitive("J", "Ljava/lang/Long;"),
        "kotlin.Float" to Primitive("F", "Ljava/lang/Float;"),
        "kotlin.Double" to Primitive("D", "Ljava/lang/Double;"),
    )
    private val primitiveArrays = mapOf(
        "kotlin.BooleanArray" to "[Z", "kotlin.ByteArray" to "[B", "kotlin.ShortArray" to "[S",
        "kotlin.CharArray" to "[C", "kotlin.IntArray" to "[I", "kotlin.LongArray" to "[J",
        "kotlin.FloatArray" to "[F", "kotlin.DoubleArray" to "[D",
    )

    // Type annotations a compiler plugin does not rewrite; any other may change the JVM shape.
    private val harmlessTypeAnnotations = setOf(
        "kotlin.ExtensionFunctionType", "kotlin.ParameterName", "kotlin.UnsafeVariance",
    )

    /** The wrapper descriptor of a primitive one; any other descriptor as it is. */
    fun boxed(descriptor: String): String =
        primitives.values.firstOrNull { it.descriptor == descriptor }?.boxedDescriptor ?: descriptor

    /**
     * @param descriptor JVM field descriptor KSP reports for this position
     * @return null after reporting why the type cannot be generated exactly
     */
    fun map(type: KSType, descriptor: String, at: KSNode, subject: String): MappedType? {
        val source = render(type, at, subject) ?: return null
        val expanded = expand(type)
        val declaration = expanded.declaration as KSClassDeclaration
        val qualified = declaration.qualifiedName!!.asString()
        val erasure = JvmDescriptors.typeName(descriptor)
        if (Modifier.VALUE in declaration.modifiers || Modifier.INLINE in declaration.modifiers) {
            diagnostics.error(
                Reason.VALUE_CLASS, at, subject,
                "$qualified is a value class, which the JVM signature replaces by its underlying type",
            )
            return null
        }
        val literal = when {
            erasure == null -> null
            qualified == "kotlin.Nothing" -> null
            qualified in primitives -> {
                val primitive = primitives.getValue(qualified)
                when (descriptor) {
                    primitive.descriptor -> "$qualified::class.java"
                    primitive.boxedDescriptor -> "$qualified::class.javaObjectType"
                    else -> null
                }
            }
            qualified in primitiveArrays ->
                if (descriptor == primitiveArrays.getValue(qualified)) "$qualified::class.java" else null
            qualified == "kotlin.Array" ->
                if (descriptor.startsWith("[")) arrayElement(expanded.arguments.single())?.let { "kotlin.Array<$it>::class.java" } else null
            // Kotlin's own class literal applies the Kotlin-to-Java type mapping (kotlin.String, kotlin.collections.List, ...).
            qualified.startsWith("kotlin.") ->
                if (descriptor.startsWith("L")) "${kotlinQualifiedName(qualified)}::class.java" else null
            else ->
                if (descriptor == "L" + declaration.binaryName().replace('.', '/') + ";") {
                    "${kotlinQualifiedName(qualified)}::class.java"
                } else {
                    null
                }
        }
        if (literal == null || erasure == null) {
            diagnostics.error(
                Reason.JVM_SIGNATURE, at, subject,
                "the JVM type '$descriptor' of Kotlin type $source cannot be named exactly",
            )
            return null
        }
        return MappedType(source, literal, expanded.isMarkedNullable, erasure)
    }

    /** Follows non-generic type aliases to the class type; [render] has already accepted the type. */
    private fun expand(type: KSType): KSType {
        var current = type
        while (true) {
            val alias = current.declaration as? KSTypeAlias ?: return current
            val target = alias.type.resolve()
            current = if (current.isMarkedNullable) target.makeNullable() else target
        }
    }

    private fun render(type: KSType, at: KSNode, subject: String): String? {
        fun refuse(problem: String): String? {
            diagnostics.error(Reason.UNSUPPORTED_TYPE, at, subject, problem)
            return null
        }
        if (type.isError) return refuse("unresolved type $type; types generated by other processors are not supported")
        if (type.nullability == Nullability.PLATFORM) {
            return refuse("platform type $type has no exact nullability; declare the type explicitly")
        }
        if (type.isSuspendFunctionType) return refuse("suspend function type $type has no source-level class name")
        for (annotation in type.annotations) {
            // KSP synthesizes these annotations on function types without a resolvable declaration.
            val resolved = annotation.annotationType.resolve()
            val name = resolved.declaration.qualifiedName?.asString()?.takeUnless { resolved.isError }
                ?: "kotlin.${annotation.shortName.asString()}"
            if (name !in harmlessTypeAnnotations) {
                return refuse("annotated type @${annotation.shortName.asString()} $type may be rewritten by a compiler plugin")
            }
        }
        return when (val declaration = type.declaration) {
            is KSTypeAlias -> {
                if (declaration.typeParameters.isNotEmpty()) {
                    return refuse("generic type alias ${declaration.simpleName.asString()} is not expanded")
                }
                val target = declaration.type.resolve()
                render(if (type.isMarkedNullable) target.makeNullable() else target, at, subject)
            }
            is KSClassDeclaration -> {
                val qualified = declaration.qualifiedName?.asString() ?: return refuse("local type $type has no qualified name")
                if (declaration.packageName.asString().isEmpty()) {
                    diagnostics.error(
                        Reason.DEFAULT_PACKAGE, at, subject,
                        "$qualified is in the root package, which generated code in a named package cannot reference",
                    )
                    return null
                }
                val arguments = type.arguments.map { renderArgument(it, at, subject) ?: return null }
                kotlinQualifiedName(qualified) +
                    (if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">")) +
                    (if (type.isMarkedNullable) "?" else "")
            }
            else -> refuse("type $type is a type parameter and has no single class")
        }
    }

    private fun renderArgument(argument: KSTypeArgument, at: KSNode, subject: String): String? {
        val type = argument.type?.resolve()
        if (argument.variance == Variance.STAR || type == null) return "*"
        val rendered = render(type, at, subject) ?: return null
        return when (argument.variance) {
            Variance.COVARIANT -> "out $rendered"
            Variance.CONTRAVARIANT -> "in $rendered"
            else -> rendered
        }
    }

    /** Element type of an `Array` class literal, erased to what the literal syntax accepts. */
    private fun arrayElement(argument: KSTypeArgument): String? {
        // An `in` projection erases to Object[], not to the element class.
        if (argument.variance == Variance.CONTRAVARIANT) return null
        val type = argument.type?.resolve()
        if (argument.variance == Variance.STAR || type == null) return "kotlin.Any?"
        val element = expand(type)
        val declaration = element.declaration as? KSClassDeclaration ?: return null
        val qualified = declaration.qualifiedName?.asString() ?: return null
        if (Modifier.VALUE in declaration.modifiers || Modifier.INLINE in declaration.modifiers) return null
        if (qualified == "kotlin.Array") {
            return arrayElement(element.arguments.single())?.let { "kotlin.Array<$it>" }
        }
        // Kotlin accepts no class literal for an array of a parameterized type.
        return if (declaration.typeParameters.isEmpty()) kotlinQualifiedName(qualified) else null
    }
}
