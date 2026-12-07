package dev.pyrlyn.kmpgraal.gradle.reachability

import groovy.json.JsonSlurper
import java.math.BigDecimal

/**
 * JSON reading through the Groovy parser that ships with Gradle (no extra plugin dependency), and
 * a writer of our own because report bytes must not change with the Groovy version of the running
 * Gradle: reports are compared, hashed and cached.
 */
internal object Json {
    /** Maps, lists, strings, numbers, booleans and null, as produced by [JsonSlurper]. */
    fun parse(text: String): Any? = JsonSlurper().parseText(text)

    /** Two-space indentation, map entries in the given iteration order, trailing newline. */
    fun write(value: Any?): String {
        val out = StringBuilder()
        write(out, value, 0)
        return out.append('\n').toString()
    }

    private fun write(out: StringBuilder, value: Any?, depth: Int) {
        when (value) {
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    out.append("{}")
                    return
                }
                val inline = isFlat(value.values)
                out.append('{')
                var first = true
                for (entry in value.entries) {
                    separate(out, first, inline, depth + 1)
                    first = false
                    out.append(quote(entry.key.toString())).append(": ")
                    write(out, entry.value, depth + 1)
                }
                close(out, inline, depth, '}')
            }
            is Iterable<*> -> {
                if (!value.iterator().hasNext()) {
                    out.append("[]")
                    return
                }
                val inline = isScalars(value)
                out.append('[')
                var first = true
                for (item in value) {
                    separate(out, first, inline, depth + 1)
                    first = false
                    write(out, item, depth + 1)
                }
                close(out, inline, depth, ']')
            }
            is CharSequence -> out.append(quote(value.toString()))
            // The Groovy parser yields BigDecimal for fractions; toString may switch to an exponent.
            is BigDecimal -> out.append(value.toPlainString())
            null, is Boolean, is Number -> out.append(value)
            else -> throw IllegalArgumentException("Not a JSON value: " + value.javaClass.name)
        }
    }

    private fun separate(out: StringBuilder, first: Boolean, inline: Boolean, depth: Int) {
        if (inline) {
            if (!first) out.append(", ")
        } else {
            out.append(if (first) "\n" else ",\n").append("  ".repeat(depth))
        }
    }

    private fun close(out: StringBuilder, inline: Boolean, depth: Int, bracket: Char) {
        if (!inline) out.append('\n').append("  ".repeat(depth))
        out.append(bracket)
    }

    /** One record per line keeps large rule lists diffable without one line per scalar. */
    private fun isFlat(values: Iterable<*>): Boolean {
        for (value in values) {
            if (value is Map<*, *>) return false
            if (value is Iterable<*> && !isScalars(value)) return false
        }
        return true
    }

    private fun isScalars(items: Iterable<*>): Boolean {
        for (item in items) {
            if (item is Map<*, *> || item is Iterable<*>) return false
        }
        return true
    }

    fun quote(value: String): String {
        val out = StringBuilder(value.length + 2).append('"')
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c < ' ') out.append(String.format("\\u%04x", c.code)) else out.append(c)
            }
        }
        return out.append('"').toString()
    }

    @Suppress("UNCHECKED_CAST")
    fun asObject(value: Any?): Map<String, Any?>? = value as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun asArray(value: Any?): List<Any?>? = value as? List<Any?>

    // The plugin dereferenced these without a check; a missing object stays a NullPointerException
    // instead of a silent default, because the document is not one this plugin can interpret.
    fun requireObject(value: Any?): Map<String, Any?> = asObject(value) ?: throw NullPointerException("Not a JSON object")

    fun requireArray(value: Any?): List<Any?> = asArray(value) ?: throw NullPointerException("Not a JSON array")
}

/**
 * Java's `String.strip()`. Kotlin's `trim()` also removes the no-break spaces that `Character.isWhitespace`
 * keeps, which would change what the contract and metadata parsers accept.
 */
internal fun String.strip(): String = trim { Character.isWhitespace(it) }
