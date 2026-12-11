package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.symbol.KSFile

/** Version of everything this generator emits: sources, metadata layout and provenance. */
internal const val GENERATOR_SCHEMA_VERSION = 1

/** Must equal `ParameterAccess.MAX_OPTIONAL`: one generated branch per subset of defaults. */
internal const val MAX_OPTIONAL_PARAMETERS = 6

/**
 * A Kotlin type as the generated code needs it.
 *
 * @property source full Kotlin type for the typed cast, aliases expanded
 * @property classLiteral Kotlin expression of the erased JVM class
 * @property erasure erased JVM type name, the identity of an overload
 */
internal class MappedType(
    val source: String,
    val classLiteral: String,
    val nullable: Boolean,
    val erasure: String,
)

internal class ParameterModel(val name: String, val type: MappedType, val optional: Boolean)

internal class CallableModel(val name: String, val parameters: List<ParameterModel>) {
    val signature: String = parameters.joinToString(",") { it.type.erasure }
}

internal class PropertyModel(val name: String, val type: MappedType, val writable: Boolean)

internal class TypeModel(
    val key: String,
    /** Kotlin source name of the class. */
    val source: String,
    val binaryName: String,
    val isObject: Boolean,
    val constructors: List<CallableModel>,
    val properties: List<PropertyModel>,
    val functions: List<CallableModel>,
    val file: KSFile,
)

internal class FactoryModel(
    val key: String,
    /** Kotlin source expression of the function to call. */
    val callee: String,
    val callable: CallableModel,
    val file: KSFile,
)

internal enum class KeepAccess(val json: String) { TYPE("type"), INVOKE("invoke"), FIELD("field") }

/** One `@KeepReflection` use, already mapped to exactly one JVM element. */
internal class KeepRule(
    val type: String,
    val access: KeepAccess,
    val member: String?,
    /** JVM parameter type names; null unless [access] is [KeepAccess.INVOKE]. */
    val parameterTypes: List<String>?,
    val rationale: String,
    val file: KSFile,
)

internal class Analysis(
    val types: List<TypeModel>,
    val factories: List<FactoryModel>,
    val keepRules: List<KeepRule>,
)
