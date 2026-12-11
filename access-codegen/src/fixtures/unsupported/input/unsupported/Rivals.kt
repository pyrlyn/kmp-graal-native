package unsupported

import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess

// A call that omits `b` resolves to the function: Kotlin prefers the candidate that needs no default.
@StaticAccess
class RivalBox(val a: Int, val b: String = "constructor")

fun RivalBox(a: Int): RivalBox = RivalBox(a, "function")

class RivalMade(val a: Int)

@AccessFactory
fun RivalMade(a: Int, b: String = "function"): String = b

// Qualified by the object, a nested class wins over a member function even when every argument is passed.
object RivalRegistry {
    @AccessFactory
    fun make(a: Int, b: String): String = "function"

    class make(val a: Int, val b: CharSequence = "constructor")
}

class RivalHost {
    companion object {
        @AccessFactory
        fun make(a: Int, b: String = "function"): String = b

        class make(val a: Int)
    }
}

@StaticAccess
class RivalMembers {
    fun row(a: Int, b: Int = 0): String = "function$b"

    inner class row(val a: Int)
}
