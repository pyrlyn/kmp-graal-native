package unsupported

import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
private class PrivateClass

@StaticAccess
internal class InternalClass

private class PrivateOuter {
    @StaticAccess
    class NestedInPrivate
}

@AccessFactory
private fun privateFactory(): Int = 1

@AccessFactory
internal fun internalFactory(): Int = 2
