package later

import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.KeepReflection
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class Late(val id: Int) {
    @get:KeepReflection(rationale = "Read by a serializer")
    val name: String = "late"
}

@AccessFactory
fun late(): Late = Late(1)
