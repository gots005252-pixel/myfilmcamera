package com.myfilmcamera.scan3d
import java.io.*
import kotlin.math.*
/** 曲がった軸：模擬の管・棒・輪など（雑音・片側だけ見える場合も）と、軸を出してはいけない物。引数に field.bin（-Ds3d.dumpfield）を渡すと、実物の面でも試す */
object SpineTest {
    @JvmStatic fun main(a: Array<String>) {
        val vox = 0.003
        /** 芯 f(s)（s は 0〜1）に、半径 r の丸（sq なら四角）の断面。see：見えている面の向きの条件 */
        fun tube(f: (Double) -> DoubleArray, L: Double, r: Double, noise: Double, seed: Int, sq: Boolean = false, see: (DoubleArray) -> Boolean = { true }): Pair<FloatArray, FloatArray> {
            val rnd = java.util.Random(seed.toLong()); val P = ArrayList<Float>(); val N = ArrayList<Float>(); val m = (L / vox).toInt()
            for (i in 0..m) { val s = i.toDouble() / m; val o = f(s); val u = f(min(1.0, s + 1e-3)); val v = f(max(0.0, s - 1e-3)); val t = ScanSurf.unit(DoubleArray(3) { u[it] - v[it] })
                val e = ScanSurf.unit(ScanSurf.crossD(t, if (abs(t[2]) < 0.9) doubleArrayOf(0.0, 0.0, 1.0) else doubleArrayOf(1.0, 0.0, 0.0))); val g = ScanSurf.crossD(t, e); val k = max(8, (2 * PI * r / vox).toInt())
                for (j in 0 until k) { val w = 2 * PI * (j + rnd.nextDouble()) / k; val c = cos(w); val d = sin(w); val z = if (sq) max(abs(c), abs(d)) else 1.0
                    val n = if (!sq) DoubleArray(3) { c * e[it] + d * g[it] } else if (abs(c) > abs(d)) DoubleArray(3) { sign(c) * e[it] } else DoubleArray(3) { sign(d) * g[it] }; if (!see(n)) continue
                    val nn = ScanSurf.unit(DoubleArray(3) { n[it] + rnd.nextGaussian() * 0.12 })
                    for (q in 0..2) { P += (o[q] + r / z * (c * e[q] + d * g[q]) + rnd.nextGaussian() * noise).toFloat(); N += nn[q].toFloat() } } }
            return P.toFloatArray() to N.toFloatArray() }
        fun arc(R: Double, deg: Double) = { s: Double -> val g = Math.toRadians(deg) * s; doubleArrayOf(R * cos(g), R * sin(g), 0.05) }
        val up = { n: DoubleArray -> n[2] > -0.1 }
        val good = listOf(
            Triple("まっすぐな棒 r8 L150", "直線", tube({ doubleArrayOf(it * 0.15, 0.02, 0.0) }, 0.15, 0.008, 0.0005, 1)),
            Triple("曲げた管 r8 曲げ60 120°", "円弧", tube(arc(0.06, 120.0), 0.126, 0.008, 0.0005, 2)),
            Triple("同 片側だけ見える", "円弧", tube(arc(0.06, 120.0), 0.126, 0.008, 0.0005, 3, see = up)),
            Triple("同 雑音 1.5 mm", "円弧", tube(arc(0.06, 120.0), 0.126, 0.008, 0.0015, 4)),
            Triple("四角い断面 曲げ80 90°", "円弧", tube(arc(0.08, 90.0), 0.126, 0.008, 0.0005, 5, sq = true)),
            Triple("コの字に近い取っ手 r6 曲げ40 180°", "円弧", tube(arc(0.04, 180.0), 0.126, 0.006, 0.0005, 6)),
            Triple("輪 r7 曲げ50", "輪", tube(arc(0.05, 360.0), 0.314, 0.007, 0.0005, 7)),
            Triple("S 字の管 r6", "曲線", tube({ doubleArrayOf(it * 0.18, 0.03 * sin(2 * PI * it), 0.0) }, 0.2, 0.006, 0.0005, 8)),
            Triple("らせん r5", "曲線", tube({ doubleArrayOf(0.04 * cos(3 * PI * it), 0.12 * it, 0.04 * sin(3 * PI * it)) }, 0.4, 0.005, 0.0005, 9)))
        for ((name, want, d) in good) { val t = System.nanoTime(); val r = ScanSpine.find(d.first, d.second, vox); val ms = (System.nanoTime() - t) / 1_000_000
            println("${if (r.size == 1 && r[0].kind.ja.startsWith(want)) "○" else "×"} $name（$ms ms）→ ${r.joinToString(" | ").take(230)}") }
        println("--- 軸を出してはいけない物")
        fun surf(f: (Double, Double) -> Pair<DoubleArray, DoubleArray>?, n: Int, seed: Int): Pair<FloatArray, FloatArray> { val rnd = java.util.Random(seed.toLong()); val P = ArrayList<Float>(); val N = ArrayList<Float>()
            repeat(n) { f(rnd.nextDouble(), rnd.nextDouble())?.let { (p, u) -> val m = ScanSurf.unit(DoubleArray(3) { u[it] + rnd.nextGaussian() * 0.12 }); for (k in 0..2) { P += (p[k] + rnd.nextGaussian() * 0.0005).toFloat(); N += m[k].toFloat() } } }; return P.toFloatArray() to N.toFloatArray() }
        fun boxy(x: Double, y: Double, z: Double, seed: Int = 3) = surf({ u, v -> val h = doubleArrayOf(x, y, z); val f = (u * 6).toInt(); val k = f / 2; val s = if (f % 2 == 0) -1.0 else 1.0; val w = (u * 6) % 1.0; val p = DoubleArray(3); p[k] = s * h[k]; p[(k + 1) % 3] = (2 * w - 1) * h[(k + 1) % 3]; p[(k + 2) % 3] = (2 * v - 1) * h[(k + 2) % 3]; p to DoubleArray(3) { if (it == k) s else 0.0 } }, 2500, seed)
        for ((name, d) in listOf("箱 136x190x115" to boxy(0.068, 0.095, 0.0575), "小さい箱 40x50x30" to boxy(0.02, 0.025, 0.015), "薄い板 120x80x8" to boxy(0.06, 0.04, 0.004),
            "球 r25" to surf({ u, v -> val z = 2 * u - 1; val r = sqrt(1 - z * z); val n = doubleArrayOf(r * cos(2 * PI * v), r * sin(2 * PI * v), z); DoubleArray(3) { 0.025 * n[it] } to n }, 1500, 4))) {
            val r = ScanSpine.find(d.first, d.second, vox); println("${if (r.isEmpty()) "○" else "×"} $name → ${r.joinToString(" | ").take(200)}") }
        // 乱数を変えて、板・箱・球で誤って出る回数と、管で見落とす回数
        var bad = 0; var miss = 0
        for (k in 10 until 30) { val sizes = listOf(doubleArrayOf(0.06, 0.04, 0.004), doubleArrayOf(0.05, 0.05, 0.007), doubleArrayOf(0.02, 0.025, 0.015), doubleArrayOf(0.068, 0.095, 0.0575)); for (z in sizes) { val d = boxy(z[0], z[1], z[2], k); if (ScanSpine.find(d.first, d.second, vox).isNotEmpty()) bad++ }
            for (sq in listOf(false, true)) { val d = tube(arc(0.05 + 0.002 * k, 100.0), 0.0017 * (50 + 2 * k), 0.007, 0.001, k, sq); if (ScanSpine.find(d.first, d.second, vox).none { it.kind == ScanSpine.Kind.ARC && abs(it.bend - 0.05 - 0.002 * k) < 0.1 * it.bend }) miss++ } }
        println("20 通り：板・箱での誤り $bad/80、曲がった管・角棒の見落とし $miss/40")
        for (f in a) { val inp = DataInputStream(File(f).inputStream().buffered()); val voxel = inp.readFloat(); val floorY = inp.readFloat(); val lo = IntArray(3) { inp.readInt() }; val n = IntArray(3) { inp.readInt() }; val fe = FloatArray(n[0] * n[1] * n[2]) { inp.readFloat() }
            val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = voxel, voxelMaxM = voxel, depthMaxM = 3f, maxVoxels = 8_000_000), floatArrayOf(0f, 0f, 0f), 0.3f); ScanRefine.writeField(t, fe, lo, n)
            val m = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT); println("実物 $f（床 $floorY）→ " + ScanSpine.find(m.positions, m.normals, 0.003).joinToString(" | ")) }
        println("--- 写真の弧から")
        fun edge(r: Double, z: Double, a0: Int, a1: Int, c: Double = 0.0) = ScanSpine.ArcEdge(doubleArrayOf(c, 0.0, z), doubleArrayOf(0.0, 0.0, 1.0), r, (a0..a1 step 11).map { doubleArrayOf(c + r * cos(Math.toRadians(it.toDouble())), r * sin(Math.toRadians(it.toDouble())), z) }, (a1 - a0) / 360.0, 10.0)
        println("曲がった棒の内外の縁 → " + ScanSpine.fromArcs(listOf(edge(0.05, 0.0, 10, 120), edge(0.065, 0.0, 12, 118)))); println("範囲の違う弧 → " + ScanSpine.fromArcs(listOf(edge(0.05, 0.0, 10, 120), edge(0.065, 0.0, 200, 320)))); println("ほぼ全周の同心円 → " + ScanSpine.fromArcs(listOf(edge(0.05, 0.0, 0, 330), edge(0.065, 0.0, 0, 340))))
    }
}
