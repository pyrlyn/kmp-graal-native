package fixture.keep

import dev.pyrlyn.kmpgraal.access.KeepReflection

class Table {
    inner class Row @KeepReflection(rationale = "Rows are created by the legacy grid") constructor(val index: Int, val label: String?) {
        @KeepReflection(rationale = "Rendered by name")
        fun render(): String = "$index:$label"
    }
}

enum class Level(@get:KeepReflection(rationale = "Read by the rules engine") val weight: Int) {
    LOW(1),
    HIGH(2);

    @KeepReflection(rationale = "Called by name from a rules file")
    fun twice(): Int = weight * 2
}

annotation class Tag(@get:KeepReflection(rationale = "Read through the annotation proxy") val label: String)

object Limits {
    @field:KeepReflection(rationale = "Constant read by a template")
    const val MAX: Int = 3

    @KeepReflection(rationale = "Renamed entry point")
    @JvmName("renamed")
    fun original(): Int = MAX
}

interface Sink<T> {
    var last: T

    fun put(value: T)
}

class IntSink : Sink<Int> {
    @get:KeepReflection(rationale = "Returns the wrapper on the JVM, under the same name")
    @set:KeepReflection(rationale = "Takes the primitive on the JVM")
    override var last: Int = 0

    @KeepReflection(rationale = "The typed override, not its bridge")
    override fun put(value: Int) {
        last = value
    }

    @KeepReflection(rationale = "Parameter types KSP has to erase")
    fun wide(
        callback: suspend (Int) -> String,
        nothing: Nothing?,
        entry: Map.Entry<String, Int>,
        cube: Array<Array<IntArray>>,
        letter: Char,
    ): Int = cube.size + letter.code
}
