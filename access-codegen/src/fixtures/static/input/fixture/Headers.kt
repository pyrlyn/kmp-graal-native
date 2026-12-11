package fixture

import dev.pyrlyn.kmpgraal.access.StaticAccess

fun context(value: Int): Int = value

// `context(` in the code before a declaration is a call, not a modifier of that declaration.
@StaticAccess
class Headers {
    val before: List<Int> = listOf(
        context(1),
    )

    fun after(): Int = before.size

    @Suppress(
        "unused",
    )
    fun annotated(): Int = context(2)
}
