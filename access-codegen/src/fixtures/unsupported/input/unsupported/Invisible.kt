package unsupported

import dev.pyrlyn.kmpgraal.access.KeepReflection

/** Mentions @KeepReflection(rationale = "in a comment") without using it. */
enum class InvisibleLevel {
    PLAIN,
    BODY {
        @KeepReflection(rationale = "KSP shows nothing of an enum entry body")
        override fun twice(): Int = 0
    }, ;

    open fun twice(): Int = 2

    val text: String = "@KeepReflection(rationale = \"in a string\")"
    val raw: String = """@KeepReflection(rationale = "in a raw string")"""
}

val invisibleObject: Runnable = object : Runnable {
    @dev.pyrlyn.kmpgraal.access.StaticAccess
    inner class Local

    @KeepReflection(rationale = "KSP shows nothing of an anonymous object") @Suppress("unused")
    override fun run() = Unit
}
