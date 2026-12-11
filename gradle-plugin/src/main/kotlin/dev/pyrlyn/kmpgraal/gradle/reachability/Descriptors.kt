package dev.pyrlyn.kmpgraal.gradle.reachability

/**
 * JVM descriptors to the type spelling of reachability metadata ("int", "java.lang.String[]",
 * "a.Outer$Inner"). Contracts use descriptors because JNI lookups do; metadata uses type names.
 */
internal object Descriptors {
    fun isMethod(descriptor: String?): Boolean = parameterTypes(descriptor) != null

    fun isField(descriptor: String?): Boolean {
        val types = ArrayList<String>()
        return descriptor != null && type(descriptor, 0, types, false) == descriptor.length
    }

    /** Parameter types of a method descriptor, or null when it is not a valid one. */
    fun parameterTypes(descriptor: String?): List<String>? {
        if (descriptor == null || !descriptor.startsWith("(")) return null
        val types = ArrayList<String>()
        var position = 1
        while (position < descriptor.length && descriptor[position] != ')') {
            position = type(descriptor, position, types, false)
            if (position < 0) return null
        }
        if (position >= descriptor.length) return null
        val returnType = ArrayList<String>()
        return if (type(descriptor, position + 1, returnType, true) == descriptor.length) types else null
    }

    /** Appends the type starting at `start` and returns the position after it, or -1. */
    private fun type(descriptor: String, start: Int, out: MutableList<String>, voidAllowed: Boolean): Int {
        var position = start
        var dimensions = 0
        while (position < descriptor.length && descriptor[position] == '[') {
            dimensions++
            position++
        }
        if (position >= descriptor.length) return -1
        val name = when (descriptor[position]) {
            'Z' -> "boolean"
            'B' -> "byte"
            'C' -> "char"
            'S' -> "short"
            'I' -> "int"
            'J' -> "long"
            'F' -> "float"
            'D' -> "double"
            'V' -> {
                if (!voidAllowed || dimensions > 0) return -1
                "void"
            }
            'L' -> {
                val end = descriptor.indexOf(';', position)
                if (end <= position + 1) return -1
                val className = descriptor.substring(position + 1, end).replace('/', '.')
                position = end
                className
            }
            else -> return -1
        }
        out.add(name + "[]".repeat(dimensions))
        return position + 1
    }
}
