package unsupported

import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class Box<T>(val value: T)

@StaticAccess
class GenericMembers {
    fun <T> identity(value: T): T = value
    inline fun <reified T> isA(value: Any): Boolean = value is T
    val <T> List<T>.second: T get() = this[1]
}

@AccessFactory
fun <T> genericFactory(value: T): List<T> = listOf(value)

typealias Pairs<T> = List<Pair<T, T>>

@StaticAccess
class GenericAlias {
    fun take(pairs: Pairs<String>): Int = pairs.size
}
