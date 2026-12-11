package fixture

import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess

// Callables that share a name with a callable of the other kind, where Kotlin still resolves every
// generated call to the annotated one. `origin` records which of them ran.

@StaticAccess
class Crate(val size: Int, val origin: String = "constructor") {
    // A qualified `Crate(...)` finds the class before the `invoke` of its companion.
    companion object {
        operator fun invoke(size: Int): Crate = Crate(size, "companion invoke")
    }
}

// Shares no parameter name with the constructor, so neither fits a call of the other.
@AccessFactory
fun Crate(label: String, sealed: Boolean = false): Crate = Crate(label.length, "function, sealed=$sealed")

object Depot {
    @StaticAccess
    class Pallet(val size: Int, val origin: String = "constructor")

    // Qualified by the object, the nested class is found before this function.
    fun Pallet(size: Int): Pallet = Pallet(size, "object function")
}
