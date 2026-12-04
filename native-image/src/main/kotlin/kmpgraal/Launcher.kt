package kmpgraal

import java.io.File

/**
 * Entry point for both the JVM and the native image.
 *  app                 -> runs the official sample's own main() (MainKt, unmodified) and opens the window
 *  window-smoke        -> self-closing, real AWT window showing marker
 *  render <dir>        -> renders component + Tetris screenshots offscreen with Skia (ImageComposeScene)
 *  compare <a> <b>     -> pixel-diffs two screenshot dirs (run on JVM)
 */
fun main(args: Array<String>) {
    when (args.firstOrNull() ?: "app") {
        "app" -> {
            println("KMP_ENTRY: launching official sample MainKt.main() on ${System.getProperty("java.vm.name")}")
            Class.forName("MainKt").getMethod("main").invoke(null)
        }
        "window-smoke" -> windowSmoke()
        "render" -> renderAll(File(args[1]))
        "compare" -> compareDirs(File(args[1]), File(args[2]))
        else -> error("unknown mode ${args[0]}")
    }
}
