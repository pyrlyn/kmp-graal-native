package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.KSDeclaration
import java.io.File

/**
 * The two things KSP 2.3.15 does not tell a processor and the source text does. Both readings are
 * approximate on purpose in one direction only: what they miss fails later and loudly, never as
 * a different call or a missing registration.
 */
internal class SourceText {
    private val sources = HashMap<String, List<String>>()

    private fun lines(filePath: String): List<String> =
        sources.getOrPut(filePath) { runCatching { File(filePath).readLines() }.getOrDefault(emptyList()) }

    /**
     * How often the text of a file uses an access annotation. KSP shows no declaration inside the
     * body of an enum entry or of an anonymous object, so an annotation there never reaches the
     * processor; comparing with this count is how such a use is noticed. Comments and string
     * literals are skipped. A use under an import alias is not counted.
     *
     * @param simpleName simple name of an annotation of [ACCESS_PACKAGE]
     */
    fun annotationUses(filePath: String, simpleName: String): Int {
        val text = lines(filePath).joinToString("\n")
        if (simpleName !in text) return 0
        val imported = Regex("""(?m)^\s*import\s+${Regex.escape(ACCESS_PACKAGE)}\.(?:\*|$simpleName)\s*;?\s*$""").containsMatchIn(text)
        val use = Regex("""$NOT_CODE|@(?:[a-z]+:)?\[?\s*(${Regex.escape(ACCESS_PACKAGE)}\.)?$simpleName\b""")
        return use.findAll(text).count { it.value.startsWith("@") && (it.groups[1] != null || imported) }
    }

    /**
     * Whether a `context(...)` modifier precedes the declaration keyword. KSP reports an empty
     * `contextParameters` list for source declarations (observed with language versions 2.3 to
     * 2.5; its configuration has no switch for the language feature). Missing evidence reads as
     * "no": the generated call then does not compile.
     */
    fun hasContextModifier(declaration: KSDeclaration): Boolean {
        val location = declaration.location as? FileLocation ?: return false
        val source = lines(location.filePath)
        val own = source.getOrNull(location.lineNumber - 1) ?: return false
        val header = StringBuilder(own.substring(0, DECLARATION_KEYWORD.find(own)?.range?.first ?: own.length))
        // Walking up, a lone ')' ends a parenthesized group that spans lines, e.g. a context list.
        // Whether the group is a modifier of this declaration or the end of the code before it
        // only shows at its opening line, so its lines wait in `group` until then.
        var open = 0
        val group = StringBuilder()
        for (index in location.lineNumber - 2 downTo 0) {
            val line = source[index].trim()
            val wasInside = open > 0
            open += line.count { it == ')' } - line.count { it == '(' }
            if (wasInside || open > 0) {
                val opensGroup = wasInside && open == 0
                if (open < 0 || !wasInside && line != ")" || opensGroup && !startsModifier(line)) break
                group.insert(0, line + "\n")
                if (opensGroup) {
                    header.insert(0, group)
                    group.clear()
                }
                continue
            }
            // Anything else belongs to the previous declaration, whose modifiers are not ours.
            if (!isHeaderLine(line)) break
            if (!isComment(line)) header.insert(0, line + "\n")
        }
        return CONTEXT_MODIFIER.containsMatchIn(header)
    }

    private fun startsModifier(line: String): Boolean =
        (line.startsWith("@") || line.startsWith("context")) && !ANY_DECLARATION.containsMatchIn(line)

    private fun isComment(line: String): Boolean = line.startsWith("//") || line.startsWith("/*") || line.startsWith("*")

    private fun isHeaderLine(line: String): Boolean =
        line.isEmpty() || isComment(line) || startsModifier(line) || line.split(WHITESPACE).all { it in MODIFIERS }

    private companion object {
        // Raw strings, strings, character literals, block comments and line comments.
        const val NOT_CODE = "\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'|/\\*[\\s\\S]*?\\*/|//[^\\n]*"
        val DECLARATION_KEYWORD = Regex("\\b(fun|val|var)\\b")
        val ANY_DECLARATION = Regex("\\b(fun|val|var|class|interface|object|typealias|constructor)\\b")
        val CONTEXT_MODIFIER = Regex("(?<![\\w.@`])context\\s*\\(")
        val WHITESPACE = Regex("\\s+")
        val MODIFIERS = setOf(
            "public", "private", "protected", "internal", "open", "final", "abstract", "override",
            "inline", "infix", "operator", "tailrec", "external", "suspend", "lateinit", "const",
            "expect", "actual",
        )
    }
}
