package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration

private val HARD_KEYWORDS = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface",
    "is", "null", "object", "package", "return", "super", "this", "throw", "true", "try", "typealias",
    "typeof", "val", "var", "when", "while",
)
private val PLAIN_IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

/** One name segment as Kotlin source; backticks only where the bare name would not parse. */
internal fun kotlinIdentifier(name: String): String =
    if (PLAIN_IDENTIFIER.matches(name) && name !in HARD_KEYWORDS) name else "`$name`"

internal fun kotlinQualifiedName(name: String): String =
    name.split('.').joinToString(".", transform = ::kotlinIdentifier)

internal fun kotlinString(value: String): String = buildString {
    append('"')
    for (char in value) {
        when (char) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            // Generated sources must not interpolate: a key is data, never a template.
            '$' -> append("\\$")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char < ' ') append("\\u").append(char.code.toString(16).padStart(4, '0')) else append(char)
        }
    }
    append('"')
}

internal fun jsonString(value: String): String = buildString {
    append('"')
    for (char in value) {
        when (char) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char < ' ') append("\\u").append(char.code.toString(16).padStart(4, '0')) else append(char)
        }
    }
    append('"')
}

/** JVM binary class name, the form `Class.forName` and reachability metadata use. */
internal fun KSClassDeclaration.binaryName(): String {
    val nesting = generateSequence<KSDeclaration>(this) { it.parentDeclaration }
        .map { it.simpleName.asString() }.toList().asReversed()
    val packageName = packageName.asString()
    return (if (packageName.isEmpty()) "" else "$packageName.") + nesting.joinToString("$")
}

internal object JvmDescriptors {
    private val PRIMITIVES = mapOf(
        'Z' to "boolean", 'B' to "byte", 'S' to "short", 'C' to "char",
        'I' to "int", 'J' to "long", 'F' to "float", 'D' to "double",
    )

    /** Parameter field descriptors of a method descriptor, or null when it is not one. */
    fun parameters(methodDescriptor: String): List<String>? {
        if (!methodDescriptor.startsWith("(")) return null
        val end = methodDescriptor.indexOf(')')
        if (end < 0) return null
        val result = ArrayList<String>()
        var index = 1
        while (index < end) {
            val start = index
            while (index < end && methodDescriptor[index] == '[') index++
            if (index >= end) return null
            when (methodDescriptor[index]) {
                'L' -> {
                    val close = methodDescriptor.indexOf(';', index)
                    if (close < 0 || close > end) return null
                    index = close + 1
                }
                in PRIMITIVES.keys -> index++
                else -> return null
            }
            result += methodDescriptor.substring(start, index)
        }
        return result
    }

    /** Field descriptor as the type name reachability metadata expects, e.g. `java.lang.String[]`. */
    fun typeName(descriptor: String): String? {
        val dimensions = descriptor.indexOfFirst { it != '[' }
        if (dimensions < 0) return null
        val element = descriptor.substring(dimensions)
        val name = when {
            element.length == 1 -> PRIMITIVES[element[0]] ?: return null
            element.startsWith("L") && element.endsWith(";") && element.length > 2 ->
                element.substring(1, element.length - 1).replace('/', '.')
            else -> return null
        }
        return name + "[]".repeat(dimensions)
    }
}
