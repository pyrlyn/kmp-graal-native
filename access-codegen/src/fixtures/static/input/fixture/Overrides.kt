package fixture

import dev.pyrlyn.kmpgraal.access.StaticAccess

interface Measured<T> {
    val value: T
    var latest: T
}

// A primitive property that overrides a generic one: the JVM getter has to return the wrapper,
// because a bridge returning Object delegates to it; the setter and the field stay primitive.
@StaticAccess
class IntMeasure(override val value: Int, override var latest: Int) : Measured<Int> {
    val plain: Int = value
}
