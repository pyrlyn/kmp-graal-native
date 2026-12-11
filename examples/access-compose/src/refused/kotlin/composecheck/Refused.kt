package composecheck

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.KeepReflection
import dev.pyrlyn.kmpgraal.access.StaticAccess

// Each of these carries the real androidx.compose.runtime.Composable and must be refused.

@AccessFactory
@Composable
fun Card(title: String): String = remember(title) { title }

@StaticAccess
class Panel {
    @Composable
    fun Body(): Int = remember { 1 }

    val accent: Int
        @Composable get() = remember { 2 }

    fun slot(content: @Composable () -> Unit) = Unit
}

class Kept {
    @KeepReflection(rationale = "The JVM method takes a Composer and an int more than this")
    @Composable
    fun Painted(): Int = remember { 3 }
}
