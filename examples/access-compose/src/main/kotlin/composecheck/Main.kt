package composecheck

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import composecheck.access.CheckAccess
import dev.pyrlyn.kmpgraal.access.AccessExclude
import dev.pyrlyn.kmpgraal.access.ParameterAccess
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class Greeting(val name: String = "Compose") {
    fun text(): String = "Hello, $name!"

    // Rewritten by the Compose compiler, so it has to be excluded for the class to keep its adapter.
    @AccessExclude
    @Composable
    fun Render(): String = remember(name) { text() }
}

/** Not opted in: it is here so that the Compose compiler has a top-level function to rewrite too. */
@Composable
fun Screen(greeting: Greeting): String = remember(greeting) { greeting.text() }

fun main() {
    val type = CheckAccess.require("composecheck.Greeting")
    val greeting = type.constructor(String::class.java).newInstance(ParameterAccess.DEFAULT)
    println(type.function("text").invoke(greeting))
    println(type.functions().map { it.name() })
}
