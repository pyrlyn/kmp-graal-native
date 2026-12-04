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
    println("WINDOW_START")
    System.out.flush()
    check(!GraphicsEnvironment.isHeadless()) { "Desktop window smoke requires a display" }
    println("WINDOW_DISPLAY_READY")
    System.out.flush()
    val os = System.getProperty("os.name")
    if (os.startsWith("Linux") || os.startsWith("Windows")) {
        // Graal's literal loadLibrary analysis emits the matching JDK jawt sidecar.
        // Skiko subsequently uses java.home/lib or java.home/bin to load that same sidecar.
        System.loadLibrary("jawt")
        println("WINDOW_JAWT_LOADED")
        System.out.flush()
    }
    println("WINDOW_APPLICATION_ENTER")
    System.out.flush()
    application {
        Window(onCloseRequest = ::exitApplication, title = "KMP Native Image smoke") {
            MaterialTheme { Text("KMP Native Image") }
            LaunchedEffect(window) {
                println("WINDOW_CONTENT")
                System.out.flush()
                repeat(250) {
                    if (window.isShowing && window.width > 0 && window.height > 0) {
                        println("WINDOW_SHOWN")
                        System.out.flush()
                        // Exercise one short event-loop interval and dispose normally.
                        delay(250)
                        println("WINDOW_DISPOSE")
                        System.out.flush()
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
