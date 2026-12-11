package unsupported

import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class ErasureClash {
    fun pick(values: List<String>): Int = values.size

    @JvmName("pickInts")
    fun pick(values: List<Int>): Int = values.sum()
}

@StaticAccess(key = "same")
class FirstWithKey

@StaticAccess(key = "same")
class SecondWithKey

@AccessFactory(key = "factory")
fun firstFactory(value: Int): Int = value

@AccessFactory(key = "factory")
fun secondFactory(value: Int): Int = -value

@StaticAccess
class Clash_Name

class Clash {
    @StaticAccess
    class Name
}
