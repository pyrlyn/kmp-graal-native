package fixture

import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class Dial(override val level: Int, val label: Label) : Gauge
