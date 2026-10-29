package kmpgraal

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import java.io.File

/** Pixel diff: prints per-file MATCH / DIFF(n pixels, max channel delta). Exit code 1 if any deterministic file differs. */
fun compareDirs(a: File, b: File) {
    var fail = false
    for (fa in a.listFiles { f -> f.name.endsWith(".png") }!!.sortedBy { it.name }) {
        val fb = File(b, fa.name)
        if (!fb.exists()) { println("MISSING ${fa.name}"); fail = true; continue }
        val ia = Image.makeFromEncoded(fa.readBytes()); val ib = Image.makeFromEncoded(fb.readBytes())
        if (ia.width != ib.width || ia.height != ib.height) { println("SIZE ${fa.name}"); fail = true; continue }
        val ba = Bitmap.makeFromImage(ia); val bb = Bitmap.makeFromImage(ib)
        var n = 0; var maxD = 0
        for (y in 0 until ia.height) for (x in 0 until ia.width) {
            val p = ba.getColor(x, y); val q = bb.getColor(x, y)
            if (p != q) {
                n++
                for (s in 0..24 step 8) maxD = maxOf(maxD, kotlin.math.abs(((p shr s) and 255) - ((q shr s) and 255)))
            }
        }
        val total = ia.width * ia.height
        println(if (n == 0) "MATCH ${fa.name}" else "DIFF ${fa.name} pixels=$n/$total maxDelta=$maxD")
        if (n != 0 && !fa.name.startsWith("sample_ChatAppWithScaffold")) fail = true
    }
    if (fail) kotlin.system.exitProcess(1)
}
