package unsupported

import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess
import kotlin.time.Duration

@StaticAccess
@JvmInline
value class Id(val raw: String)

@StaticAccess
class UsesValueClasses(val id: Id) {
    fun find(id: Id?): Int = id.hashCode()
    fun unsigned(value: UInt): Int = value.toInt()
    fun result(value: Result<String>): Int = value.hashCode()
    fun duration(value: Duration): Long = value.inWholeSeconds
    fun ids(values: Array<Id>): Int = values.size
    fun made(): Id = id
    fun maybe(): Id? = null
    fun aliased(): IdAlias = id
    fun outcome(): Result<String> = Result.success("")
}

typealias IdAlias = Id

@AccessFactory
fun newId(): Id = Id("")
