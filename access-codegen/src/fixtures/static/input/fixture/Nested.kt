package fixture

import dev.pyrlyn.kmpgraal.access.StaticAccess

/** Not annotated itself: nested declarations are opted in one by one. */
class Outer(val id: Int) {
    @StaticAccess
    class Nested(val depth: Int) {
        @StaticAccess
        class Deep(val tag: String) {
            fun path(): String = "Outer.Nested.Deep($tag)"
        }

        @StaticAccess(key = "marker")
        object Marker {
            val name: String = "marker"
            var hits: Int = 0
            fun greet(who: String): String = "hi $who"
        }
    }

    @StaticAccess
    companion object {
        const val LIMIT: Int = 4
        fun create(): Outer = Outer(LIMIT)
    }
}
