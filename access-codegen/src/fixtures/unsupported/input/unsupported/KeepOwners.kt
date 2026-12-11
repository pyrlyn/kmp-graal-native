package unsupported

import dev.pyrlyn.kmpgraal.access.KeepReflection

class KeepOuter {
    inner class KeepInner(val n: Int) {
        @KeepReflection(rationale = "hidden marker parameter")
        constructor(id: Id) : this(0)
    }
}

enum class KeepLevel @KeepReflection(rationale = "name and ordinal hidden") constructor(val weight: Int) {
    @KeepReflection(rationale = "no class of its own")
    LOW(1),
    HIGH(2),
}

@JvmInline
value class KeepToken @KeepReflection(rationale = "private, callers use constructor-impl") constructor(
    @field:KeepReflection(rationale = "underlying value")
    val raw: Int,
) {
    @KeepReflection(rationale = "static and mangled")
    fun next(): Int = raw + 1

    @get:KeepReflection(rationale = "static and mangled")
    val doubled: Int get() = raw * 2
}

annotation class KeepMarker @KeepReflection(rationale = "an interface has no constructor") constructor(val label: String)

object KeepConstants {
    @get:KeepReflection(rationale = "no getter")
    const val LIMIT: Int = 3

    @get:KeepReflection(rationale = "no getter")
    @JvmField
    val exposed: Int = 4
}

class KeepSetters {
    @set:KeepReflection(rationale = "no setter method")
    var privateSet: Int = 0
        private set

    @set:KeepReflection(rationale = "mangled")
    var internalSet: Int = 0
        internal set

    @KeepReflection(rationale = "KSP reports void for the parameter")
    fun unit(value: Unit) = value
}
