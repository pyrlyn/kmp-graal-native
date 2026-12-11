package unsupported

import dev.pyrlyn.kmpgraal.access.StaticAccess

@RequiresOptIn
annotation class Experimental

@StaticAccess
class NotCallable {
    @Deprecated("gone", level = DeprecationLevel.HIDDEN)
    fun hidden(): Int = 1

    @Deprecated("gone", level = DeprecationLevel.ERROR)
    val removed: Int get() = 2

    @Deprecated("still callable")
    fun warned(): Int = 3

    @Experimental
    fun experimental(): Int = 4
}

@Experimental
@StaticAccess
class ExperimentalClass
