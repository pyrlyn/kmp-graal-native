package unsupported

import dev.pyrlyn.kmpgraal.access.KeepReflection

class KeepShapes {
    @KeepReflection(rationale = "which member?")
    val ambiguous: Int = 1

    @KeepReflection(rationale = " ")
    fun blankRationale() = Unit

    @KeepReflection(rationale = "array type unknown")
    fun spread(vararg values: Int) = Unit

    @KeepReflection(rationale = "continuation hidden")
    suspend fun later() = Unit

    @KeepReflection(rationale = "mangled")
    internal fun moduleMangled() = Unit

    @KeepReflection(rationale = "mangled")
    fun byId(id: Id) = Unit

    @KeepReflection(rationale = "receiver hidden")
    fun String.extended() = Unit

    @KeepReflection(rationale = "no JVM method")
    inline fun <reified T> reified(): String = T::class.toString()

    @KeepReflection(rationale = "several overloads")
    @JvmOverloads
    fun overloaded(a: Int = 1, b: Int = 2) = Unit

    @get:KeepReflection(rationale = "bare field")
    private val secret: Int = 1

    @get:KeepReflection(rationale = "mangled")
    internal val moduleProperty: Int = 1

    @field:KeepReflection(rationale = "no field")
    val computed: Int get() = 1

    fun parameter(@KeepReflection(rationale = "not a member") value: Int) = value

    fun local() {
        @KeepReflection(rationale = "local")
        fun inner() = Unit

        @KeepReflection(rationale = "local")
        class LocalClass
    }

    @KeepReflection(rationale = "context hidden")
    context(scope: StringBuilder)
    fun contextual(): Int = scope.length

    @KeepReflection(rationale = "rewritten by the Compose compiler")
    @androidx.compose.runtime.Composable
    fun Painted() = Unit

    @get:KeepReflection(rationale = "context hidden")
    context(scope: StringBuilder)
    val contextualProperty: Int get() = scope.length

    companion object {
        @KeepReflection(rationale = "two methods")
        @JvmStatic
        fun static() = Unit

        @field:KeepReflection(rationale = "field moves to the outer class")
        val shared: Int = 1
    }
}
