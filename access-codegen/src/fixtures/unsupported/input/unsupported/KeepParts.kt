@file:JvmMultifileClass
@file:JvmName("KeepFacade")

package unsupported

import dev.pyrlyn.kmpgraal.access.KeepReflection

@field:KeepReflection(rationale = "lives in the part class")
var partField: Int = 1

@KeepReflection(rationale = "lives in the part class")
private fun partPrivate(): Int = 2

fun partPublic(): Int = partPrivate()
