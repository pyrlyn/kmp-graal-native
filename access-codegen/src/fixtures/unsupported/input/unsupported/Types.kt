package unsupported

import RootPackageClass
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class TypeShapes {
    val platform = java.lang.String.valueOf(1)
    fun never(value: Nothing): Int = 1
    fun unresolved(value: MissingType): Int = 1
    fun genericArray(values: Array<List<String>>): Int = values.size
    fun contravariantArray(values: Array<in Int>): Int = values.size
    fun rootType(value: RootPackageClass): Int = value.hashCode()
}

@StaticAccess
actual class ActualClass
