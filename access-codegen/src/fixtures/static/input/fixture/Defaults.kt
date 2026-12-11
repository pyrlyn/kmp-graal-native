package fixture

import dev.pyrlyn.kmpgraal.access.StaticAccess

/** Default values, including one computed from earlier parameters. */
@StaticAccess
data class Defaults(
    val name: String,
    val count: Int = 3,
    val label: String = "$name#$count",
    val note: String? = null,
) {
    fun describe(prefix: String = "<", suffix: String = ">"): String = "$prefix$name:$count:$label:$note$suffix"
}
