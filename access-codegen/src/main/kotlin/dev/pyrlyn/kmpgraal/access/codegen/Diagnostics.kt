package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.KSNode

/** Stable identifiers of every reason the generator refuses a declaration. */
internal object Reason {
    const val MISSING_OPTION = "missing-option"
    const val UNSUPPORTED_TARGET = "unsupported-target"
    const val NOT_PUBLIC = "not-public"
    const val LOCAL_DECLARATION = "local-declaration"
    const val DEFAULT_PACKAGE = "default-package"
    const val INNER_CLASS = "inner-class"
    const val VALUE_CLASS = "value-class"
    const val TYPE_PARAMETERS = "type-parameters"
    const val EXPECT_ACTUAL = "expect-actual"
    const val NOT_CALLABLE = "not-callable"
    const val VARARG = "vararg"
    const val SUSPEND = "suspend"
    const val EXTENSION_RECEIVER = "extension-receiver"
    const val CONTEXT_PARAMETERS = "context-parameters"
    const val COMPOSABLE = "composable"
    const val UNSUPPORTED_TYPE = "unsupported-type"
    const val JVM_SIGNATURE = "jvm-signature"
    const val TOO_MANY_DEFAULTS = "too-many-defaults"
    const val AMBIGUOUS_OVERLOAD = "ambiguous-overload"
    const val AMBIGUOUS_DEFAULT = "ambiguous-default"
    const val SHADOWED_CALL = "shadowed-call"
    const val DUPLICATE_KEY = "duplicate-key"
    const val NAME_CLASH = "name-clash"
    const val FACTORY_OWNER = "factory-owner"
    const val MISPLACED_EXCLUDE = "misplaced-exclude"
    const val KEEP_TARGET = "keep-target"
    const val KEEP_RATIONALE = "keep-rationale"
    const val MANGLED_JVM_NAME = "mangled-jvm-name"
    const val AMBIGUOUS_JVM_MEMBER = "ambiguous-jvm-member"
    const val GENERATED_SOURCE = "generated-source"
    const val INVISIBLE_ANNOTATION = "invisible-annotation"
}

/**
 * Collects refusals and reports them in one stable order, so the same sources always produce the
 * same diagnostics whatever order the compiler frontend visits symbols in.
 */
internal class Diagnostics(private val logger: KSPLogger) {
    private class Entry(val file: String, val line: Int, val text: String, val symbol: KSNode?)

    private val entries = ArrayList<Entry>()

    fun error(reason: String, symbol: KSNode?, subject: String, problem: String) {
        val location = symbol?.location as? FileLocation
        entries += Entry(
            location?.filePath ?: "", location?.lineNumber ?: 0,
            "access-codegen [$reason] $subject: $problem", symbol,
        )
    }

    /**
     * Reports everything collected; true when generation must not happen.
     *
     * @param outcome what the errors mean for the outputs, closing the summary line
     */
    fun flush(outcome: String = NOTHING_GENERATED): Boolean {
        if (entries.isEmpty()) return false
        val ordered = entries.sortedWith(compareBy<Entry>({ it.file }, { it.line }, { it.text }))
            .distinctBy { Triple(it.file, it.line, it.text) }
        for (entry in ordered) logger.error(entry.text, entry.symbol)
        logger.error("access-codegen: ${ordered.size} problem(s), $outcome", null)
        return true
    }

    private companion object {
        const val NOTHING_GENERATED =
            "nothing was generated. Remove the annotation, or exclude the member with @AccessExclude, to leave it on its current path."
    }
}
