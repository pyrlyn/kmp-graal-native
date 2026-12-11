@file:JvmMultifileClass
@file:JvmName("LegacyParts")

package fixture.keep

import dev.pyrlyn.kmpgraal.access.KeepReflection

@KeepReflection(rationale = "Called through the facade by a script")
fun partEntry(code: Int): Int = code + partState

@get:KeepReflection(rationale = "Read through the facade")
@set:KeepReflection(rationale = "Written through the facade")
var partState: Int = 0

@field:KeepReflection(rationale = "Constant kept on the facade")
const val PART_LIMIT: Int = 3
