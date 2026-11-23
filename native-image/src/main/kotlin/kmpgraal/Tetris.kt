package kmpgraal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Minimal deterministic Tetris: seeded LCG, one tick per frame, fixed frame clock. */
class Tetris(seed: Long) {
    val w = 10; val h = 20
    val board = Array(h) { IntArray(w) }
    private var rnd = seed
    private fun next(n: Int): Int { rnd = (rnd * 6364136223846793005L + 1442695040888963407L); return ((rnd ushr 33) % n).toInt() }
    private val shapes = listOf(
        listOf(0 to 0, 1 to 0, 2 to 0, 3 to 0), listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1),
        listOf(0 to 0, 1 to 0, 2 to 0, 1 to 1), listOf(0 to 0, 0 to 1, 1 to 1, 2 to 1),
        listOf(2 to 0, 0 to 1, 1 to 1, 2 to 1), listOf(1 to 0, 2 to 0, 0 to 1, 1 to 1), listOf(0 to 0, 1 to 0, 1 to 1, 2 to 1))
    var piece = 0; var px = 0; var py = 0; var linesCleared = 0
    init {
        // bottom two rows filled except columns 0..3 so the first (I) piece clears a line
        for (y in h - 2 until h) for (x in 4 until w) board[y][x] = 1 + (x % 7)
        board[h - 2][0] = 0; spawn(0, 0)
    }
    private fun spawn(s: Int, x: Int) { piece = s; px = x; py = 0 }
    private fun cells(dy: Int = 0) = shapes[piece].map { (x, y) -> px + x to py + y + dy }
    private fun fits(dy: Int) = cells(dy).all { (x, y) -> x in 0 until w && y < h && (y < 0 || board[y][x] == 0) }
    fun tick() {
        if (fits(1)) { py++; return }
        cells().forEach { (x, y) -> board[y][x] = piece + 1 }
        val keep = board.filter { r -> r.any { it == 0 } }
        val cleared = h - keep.size
        linesCleared += cleared
        for (y in 0 until h) board[y] = if (y < cleared) IntArray(w) else keep[y - cleared]
        spawn(next(shapes.size), next(w - 3))
    }
    fun active() = cells().toSet()
}

private val palette = listOf(Color.Black, Color.Cyan, Color.Yellow, Color.Magenta, Color.Blue, Color(0xFFFF8800), Color.Green, Color.Red)

fun renderTetris(dir: File) {
    val game = Tetris(seed = 42)
    var frame by mutableStateOf(0)
    val scene = ImageComposeScene(200, 400, Density(1f)) {
        val f = frame // read state => recomposition + redraw every frame
        Canvas(Modifier.size(200.dp, 400.dp)) {
            drawRect(Color(0xFF101018))
            val c = size.width / game.w
            val act = game.active()
            for (y in 0 until game.h) for (x in 0 until game.w) {
                val v = if ((x to y) in act) game.piece + 1 else game.board[y][x]
                if (v != 0) drawRect(palette[v], Offset(x * c + 1, y * c + 1), Size(c - 2, c - 2))
            }
            drawCircle(Color.White.copy(alpha = 0.3f), radius = 5f + (f % 10), center = Offset(190f, 10f)) // animated element
        }
    }
    val capture = setOf(0, 10, 19, 20, 40, 80)
    var clearFrame = -1
    for (i in 0..80) {
        if (i > 0) { game.tick(); frame = i }
        val img = scene.render(i * 16_666_667L)
        if (game.linesCleared > 0 && clearFrame < 0) clearFrame = i
        if (i in capture || i == clearFrame) {
            File(dir, "tetris_f%02d.png".format(i)).writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            println("RENDERED tetris frame $i lines=${game.linesCleared}")
        }
    }
    println("TETRIS line clear at frame $clearFrame")
    scene.close()
}
