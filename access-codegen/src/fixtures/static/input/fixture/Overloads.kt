package fixture

import dev.pyrlyn.kmpgraal.access.StaticAccess

/** Overloads that only an exact erased-class lookup tells apart. */
@StaticAccess
class Overloads private constructor(val chosen: String, @Suppress("UNUSED_PARAMETER") marker: Unit) {
    constructor() : this("none", Unit)
    constructor(value: Int) : this("int", Unit)
    constructor(value: Int?) : this("Int?", Unit)
    constructor(value: String) : this("String", Unit)
    constructor(value: CharSequence) : this("CharSequence", Unit)

    fun pick(): String = "none"
    fun pick(value: Int): String = "int"
    fun pick(value: Int?): String = "Int?"
    fun pick(value: Long): String = "long"
    fun pick(value: Number): String = "Number"
    fun pick(value: Any): String = "Any"
    fun pick(value: String): String = "String"
    fun pick(value: CharSequence): String = "CharSequence"
    fun pick(first: String, second: Int = 7): String = "String,int=$second"
    fun pick(value: IntArray): String = "IntArray"
    fun pick(value: Array<Int>): String = "Array<Int>"
}
