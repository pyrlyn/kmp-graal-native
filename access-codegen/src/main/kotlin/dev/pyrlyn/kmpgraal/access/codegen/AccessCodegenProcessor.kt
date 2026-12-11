package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSFile

/** KSP entry point; registered through `META-INF/services`. */
public class AccessCodegenProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor = AccessCodegenProcessor(environment)
}

internal const val OPTION_REGISTRY = "accessCodegen.registry"
internal const val OPTION_METADATA_GROUP = "accessCodegen.metadataGroup"
internal const val OPTION_METADATA_MODULE = "accessCodegen.metadataModule"

private val QUALIFIED_CLASS_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
private val METADATA_PATH_SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

internal class AccessCodegenProcessor(private val environment: SymbolProcessorEnvironment) : SymbolProcessor {
    private var processed = false

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val diagnostics = Diagnostics(environment.logger)
        if (processed) {
            // KSP now shows the files generated in the previous round only. Its own carry none of
            // the annotations; another processor's may, and the registry and the metadata are
            // aggregates that were written in round one and cannot be written again.
            Analyzer(resolver, diagnostics).refuseGeneratedSources()
            diagnostics.flush(
                "the registry and the metadata were written before these declarations existed and lack them. " +
                    "Annotate hand-written sources only.",
            )
            return emptyList()
        }
        processed = true
        val analysis = Analyzer(resolver, diagnostics).analyze()
        val registry = registryOption(analysis, diagnostics)
        val metadataDirectory = metadataDirectory(analysis, diagnostics)
        // All or nothing: a partial registry would silently drop the refused declarations.
        if (diagnostics.flush()) return emptyList()
        if (registry != null) writeSources(registry, analysis)
        if (metadataDirectory != null) writeMetadata(metadataDirectory, analysis.keepRules)
        return emptyList()
    }

    private fun registryOption(analysis: Analysis, diagnostics: Diagnostics): String? {
        if (analysis.types.isEmpty() && analysis.factories.isEmpty()) return null
        val value = environment.options[OPTION_REGISTRY]
        if (value == null || !QUALIFIED_CLASS_NAME.matches(value)) {
            diagnostics.error(
                Reason.MISSING_OPTION, null, "KSP option $OPTION_REGISTRY",
                "set it to the qualified name of the registry object to generate, in a named package (got ${value ?: "nothing"})",
            )
            return null
        }
        val renderer = Renderer(value.substringBeforeLast('.'), value.substringAfterLast('.'))
        for ((name, group) in analysis.types.groupBy(renderer::adapterName)) {
            if (group.size > 1) {
                diagnostics.error(
                    Reason.DUPLICATE_KEY, null, "adapter class $name",
                    "needed by ${group.map { it.binaryName }.sorted().joinToString(" and ")}; rename one of the classes",
                )
            }
        }
        // The first segment of a qualified name in an expression is looked up as a declaration
        // before it is taken for a package.
        val declared = renderer.declaredNames(analysis.types)
        val references = analysis.types.flatMap { type ->
            val callables = type.constructors + type.functions
            listOf(type.source) + type.properties.map { it.type.classLiteral } + callables.flatMap { it.classLiterals() }
        } + analysis.factories.flatMap { listOf(it.callee) + it.callable.classLiterals() }
        for (root in references.map { it.substringBefore('.').removeSurrounding("`") }.filter { it in declared }.toSortedSet()) {
            diagnostics.error(
                Reason.NAME_CLASH, null, "package $root",
                "the generated sources declare the name $root themselves, which hides the package in their code; " +
                    "rename the package, or the registry if the name comes from $OPTION_REGISTRY",
            )
        }
        return value
    }

    private fun CallableModel.classLiterals(): List<String> = parameters.map { it.type.classLiteral }

    private fun metadataDirectory(analysis: Analysis, diagnostics: Diagnostics): String? {
        if (analysis.keepRules.isEmpty()) return null
        val segments = listOf(OPTION_METADATA_GROUP, OPTION_METADATA_MODULE).map { option ->
            val value = environment.options[option]
            if (value == null || !METADATA_PATH_SEGMENT.matches(value) || value.endsWith(".")) {
                diagnostics.error(
                    Reason.MISSING_OPTION, null, "KSP option $option",
                    "@KeepReflection needs it to place META-INF/native-image/<group>/<module>/access-codegen (got ${value ?: "nothing"})",
                )
                null
            } else {
                value
            }
        }
        if (segments.any { it == null }) return null
        return "META-INF/native-image/${segments[0]}/${segments[1]}/access-codegen"
    }

    private fun writeSources(registry: String, analysis: Analysis) {
        val packageName = registry.substringBeforeLast('.')
        val renderer = Renderer(packageName, registry.substringAfterLast('.'))
        val generator = environment.codeGenerator
        for (type in analysis.types) {
            // Isolating: an adapter is a function of its declaring file alone.
            generator.write(Dependencies(false, type.file), packageName, renderer.adapterName(type), "kt", renderer.adapter(type))
        }
        // Aggregating: the key table changes when any annotated declaration appears or goes.
        val sources = (analysis.types.map { it.file } + analysis.factories.map { it.file }).distinctAndOrdered()
        generator.write(
            Dependencies(true, *sources), packageName, registry.substringAfterLast('.'), "kt",
            renderer.registry(analysis.types, analysis.factories),
        )
    }

    private fun writeMetadata(directory: String, rules: List<KeepRule>) {
        val dependencies = Dependencies(true, *rules.map { it.file }.distinctAndOrdered())
        val generator = environment.codeGenerator
        generator.createNewFileByPath(dependencies, "$directory/reachability-metadata", "json")
            .use { it.write(MetadataRenderer.reachabilityMetadata(rules).toByteArray(Charsets.UTF_8)) }
        generator.createNewFileByPath(dependencies, "$directory/reachability-provenance", "json")
            .use { it.write(MetadataRenderer.provenance(rules).toByteArray(Charsets.UTF_8)) }
    }

    private fun CodeGenerator.write(dependencies: Dependencies, packageName: String, name: String, extension: String, text: String) {
        createNewFile(dependencies, packageName, name, extension).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    private fun List<KSFile>.distinctAndOrdered(): Array<KSFile> =
        distinctBy { it.filePath }.sortedBy { it.filePath }.toTypedArray()
}
