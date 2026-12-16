package dev.pyrlyn.kmpgraal.gradle

/**
 * The value a Java text block has: common indentation removed and a final newline, because the
 * closing delimiter sat on its own line. Expected texts are compared byte for byte.
 */
internal fun textBlock(raw: String): String = raw.trimIndent() + "\n"
