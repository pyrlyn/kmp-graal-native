package kmpgraal

import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.delay
import java.awt.GraphicsEnvironment

/**
 * Small self-closing Compose window for hosted GUI smoke.
 * The readiness marker is emitted only after the real AWT window reports showing.
 * This is not proof of user interaction, accessibility or first GPU presentation.
 */
fun windowSmoke() {
    check(!GraphicsEnvironment.isHeadless()) { "Desktop window smoke requires a display" }
    application {
        Window(onCloseRequest = ::exitApplication, title = "KMP Native Image smoke") {
            MaterialTheme { Text("KMP Native Image") }
            LaunchedEffect(window) {
                repeat(250) {
                    if (window.isShowing && window.width > 0 && window.height > 0) {
                        println("WINDOW_SHOWN")
                        // Exercise one short event-loop interval and dispose normally.
                        delay(250)
                        exitApplication()
                        return@LaunchedEffect
                    }
                    delay(20)
                }
                error("AWT window never became visible")
            }
        }
    }
}
