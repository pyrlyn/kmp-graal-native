package fixture

import dev.pyrlyn.kmpgraal.access.StaticAccess

/** Nullable and non-null parameters and properties; primitives box only where Kotlin boxes them. */
@StaticAccess
class Nullables(val required: String, val optional: String?, val boxed: Int?, val primitive: Long) {
    var text: String? = optional
    var number: Int = 0
    var locked: String = "locked"
        private set
    val size: Int get() = required.length

    fun echo(value: Any?): Any? = value
    fun length(value: String?): Int = value?.length ?: -1
    fun unlock(value: String) {
        locked = value
    }
}
