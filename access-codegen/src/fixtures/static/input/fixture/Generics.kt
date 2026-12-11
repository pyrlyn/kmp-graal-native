package fixture

import dev.pyrlyn.kmpgraal.access.StaticAccess

typealias Tags = List<String>

/** Parameterized types in signatures: the cast keeps the full type, the lookup uses the erasure. */
@StaticAccess
class Generics(val tags: Tags, val scores: Map<String, List<Int>?>, val transform: (Int) -> String) {
    var matrix: Array<IntArray> = emptyArray()

    fun join(items: List<String>, separator: CharSequence = ","): String = items.joinToString(separator)
    fun sum(values: IntArray, extra: Array<Int>, names: Array<String>): Int = values.sum() + extra.sum() + names.size
    fun apply(block: String.() -> Int, input: String): Int = input.block()
    fun count(map: MutableMap<in String, out Number>, any: List<*>, grid: Array<Array<String>>): Int = map.size + any.size + grid.size
    fun compare(left: Comparable<String>, right: String): Int = left.compareTo(right)
    fun first(entry: Map.Entry<String, Int>?): String? = entry?.key
}

/** A generic class cannot be annotated; a non-generic factory names one instantiation exactly. */
class Holder<T>(val value: T)
