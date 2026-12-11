package unsupported

import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class CallShapes {
    fun join(vararg parts: String): String = parts.joinToString()
    suspend fun load(): Int = 1
    fun later(block: suspend () -> Unit): Int = block.hashCode()
    fun String.shout(): String = uppercase()
    val Int.twice: Int get() = this * 2

    context(scope: StringBuilder)
    fun emit(text: String) {
        scope.append(text)
    }

    @Suppress("unused")
    context(
        scope: StringBuilder,
        other: CharSequence,
    )
    public val contextual: Int get() = scope.length + other.length

    context(scope: StringBuilder) fun sameLine(): Int = scope.length

    // Not refused: context(...) above belongs to other declarations, and this line is a comment.
    fun afterContext(): Int = 1

    context(scope: StringBuilder)
    fun multiLine(
        text: String,
    ): Int = scope.length + text.length

    fun afterMultiLine(): Int = 1
}
