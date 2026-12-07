package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.KSDeclaration
import java.io.File

/**
 * KSP 2.3.15 reports an empty `contextParameters` list for source declarations (observed with
 * language versions 2.3 to 2.5; its configuration has no switch for the language feature), so the
 * modifier is read from the declaration header in the source text instead.
 */
internal class SourceHeaders {
    private val sources = HashMap<String, List<String>>()

    /**
     * Whether a `context(...)` modifier precedes the declaration keyword. Missing evidence reads as
     * "no": the generated call then does not compile, which is loud, never a different call.
     */
    fun hasContextModifier(declaration: KSDeclaration): Boolean {
        val location = declaration.location as? FileLocation ?: return false
        val source = sources.getOrPut(location.filePath) {
            runCatching { File(location.filePath).readLines() }.getOrDefault(emptyList())
        }
        val own = source.getOrNull(location.lineNumber - 1) ?: return false
        val header = StringBuilder(own.substring(0, DECLARATION_KEYWORD.find(own)?.range?.first ?: own.length))
        // Walking up, a lone ')' ends a parenthesized group that spans lines, e.g. a context list.
        var open = 0
        for (index in location.lineNumber - 2 downTo 0) {
            val line = source[index].trim()
            val wasInside = open > 0
            open += line.count { it == ')' } - line.count { it == '(' }
            val accepted = when {
                open < 0 -> false
                wasInside && open > 0 -> true
                wasInside -> startsModifier(line)
                open > 0 -> line == ")"
                else -> isHeaderLine(line)
            }
            // Anything else belongs to the previous declaration, whose modifiers are not ours.
            if (!accepted) break
            if (wasInside || open > 0 || !isComment(line)) header.insert(0, line + "\n")
        }
        return CONTEXT_MODIFIER.containsMatchIn(header)
    }

    private fun startsModifier(line: String): Boolean =
        (line.startsWith("@") || line.startsWith("context")) && !ANY_DECLARATION.containsMatchIn(line)

    private fun isComment(line: String): Boolean = line.startsWith("//") || line.startsWith("/*") || line.startsWith("*")

    private fun isHeaderLine(line: String): Boolean =
        line.isEmpty() || isComment(line) || startsModifier(line) || line.split(WHITESPACE).all { it in MODIFIERS }

    private companion object {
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
