package fixture.keep

import dev.pyrlyn.kmpgraal.access.KeepReflection

@KeepReflection(rationale = "Loaded by name from a plugin descriptor")
class Legacy @KeepReflection(rationale = "Instantiated by the plugin loader") constructor(val name: String, count: Int) {
    @KeepReflection(rationale = "Instantiated by the plugin loader without arguments")
    constructor() : this("", 0)

    @get:KeepReflection(rationale = "Read by the legacy serializer")
    @set:KeepReflection(rationale = "Written by the legacy serializer")
    @field:KeepReflection(rationale = "Patched by the legacy migration")
    var state: Long = count.toLong()

    @KeepReflection(rationale = "Dispatched by event name")
    fun handle(event: String, payload: Array<String>, flags: IntArray, part: Part?): Boolean =
        event.isNotEmpty() && payload.size + flags.size >= 0 && part == null

    @KeepReflection(rationale = "Dispatched by event name, numeric variant")
    fun handle(code: Int, boxed: Int?): Boolean = code == boxed

    @KeepReflection(rationale = "Private hook invoked by the test harness of the plugin host")
    private fun hook(code: Int): Int = code + 1

    @KeepReflection(rationale = "Erased generic entry point")
    fun <T : Number> generic(value: T, list: List<T>, table: Map<String, T>): T = list.firstOrNull() ?: table.values.firstOrNull() ?: value

    fun untouched(): Int = hook(0)

    class Part {
        @field:KeepReflection(rationale = "Public field read by a template engine")
        @JvmField
        var raw: Int = 0
    }

    object Hooks {
        @KeepReflection(rationale = "Installed by name")
        fun install(target: Legacy, parts: List<Part>): Int = parts.size + target.name.length
    }

    @KeepReflection(rationale = "Looked up as a nested type")
    interface Listener
}
