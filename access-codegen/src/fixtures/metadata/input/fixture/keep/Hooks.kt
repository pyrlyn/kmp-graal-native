@file:JvmName("LegacyHooks")

package fixture.keep

import dev.pyrlyn.kmpgraal.access.KeepReflection

@KeepReflection(rationale = "Static entry point named in a configuration file")
fun topLevelHook(value: Double, enabled: Boolean): Int = if (enabled) value.toInt() else 0

@field:KeepReflection(rationale = "Static field toggled by a debugger script")
var topLevelFlag: Boolean = false
