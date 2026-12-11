package unsupported

import dev.pyrlyn.kmpgraal.access.AccessExclude
import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess

class OuterOfInner {
    @StaticAccess
    inner class Inner
}

fun localHolder() {
    @StaticAccess
    class Local

    @AccessFactory
    fun localFactory(): Int = 1
}

@StaticAccess
annotation class Marker

class NeedsInstance {
    @AccessFactory
    fun make(): NeedsInstance = NeedsInstance()
}

class NotOptedIn {
    @AccessExclude
    fun misplaced(): Int = 1
}

@AccessExclude
fun misplacedTopLevel(): Int = 1

@StaticAccess
class ExcludeOnAccessor {
    @get:AccessExclude
    val value: Int get() = 1

    @AccessExclude
    private fun alreadyUnselected(): Int = 1
}
