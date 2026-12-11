package unsupported

import androidx.compose.runtime.Composable
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class ComposeShapes {
    @Composable
    fun Content() = Unit

    fun slot(content: @Composable () -> Unit): Int = content.hashCode()

    val title: String
        @Composable get() = "title"
}
