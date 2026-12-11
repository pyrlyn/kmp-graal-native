package unsupported

import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class TooManyDefaults(
    val a: Int = 1, val b: Int = 2, val c: Int = 3, val d: Int = 4, val e: Int = 5, val f: Int = 6, val g: Int = 7,
)

@StaticAccess
class HijackedDefaults(val value: Int = 0) {
    constructor() : this(1)

    fun pick(value: String): String = "exact"
    fun pick(value: String, extra: Int = 0): String = "defaulted$extra"
}

open class HijackBase {
    fun load(key: String): String = "base"
}

@StaticAccess
class HijackedByInherited : HijackBase() {
    fun load(key: String, retries: Int = 3): String = "derived$retries"
}

@AccessFactory
fun build(name: String): String = name

@AccessFactory
fun build(name: String, suffix: String = "!"): String = name + suffix
