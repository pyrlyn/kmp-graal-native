package fixture

import dev.pyrlyn.kmpgraal.access.AccessExclude
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
interface Shape {
    val sides: Int
    fun area(scale: Double): Double
}

class Square : Shape {
    override val sides: Int = 4
    override fun area(scale: Double): Double = scale * scale
}

@StaticAccess
enum class Color(val hex: String) {
    RED("f00"),
    GREEN("0f0");

    fun dark(): Boolean = this == RED
}

@StaticAccess
abstract class Base(val id: Int) {
    abstract fun kind(): String
    open fun label(): String = "base$id"
}

class Derived : Base(5) {
    override fun kind(): String = "derived"
    override fun label(): String = "derived$id"
}

/** Members the generator must leave alone: excluded on purpose, or simply not public. */
@StaticAccess
class Excluding(val kept: Int) {
    @AccessExclude
    constructor(text: String) : this(text.length)

    @AccessExclude
    val skipped: Int get() = kept * 2

    @AccessExclude
    fun <T> generic(value: T): T = value

    @AccessExclude
    suspend fun later(): Int = kept

    internal val hidden: Int = 1
    private fun secret(): Int = 0

    fun visible(): Int = kept + secret()
    override fun toString(): String = "Excluding($kept)"
}

/** Names that are Kotlin keywords stay callable. */
@StaticAccess
class Keywords(val `in`: Int) {
    var `object`: String = "o"
    fun `fun`(`val`: Int = 1, `class`: String = "c"): String = "$`in`:$`val`:$`class`"
}
