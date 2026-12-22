package com.myfilmcamera.scan3d
import kotlin.math.*
/** 模擬：映り込みで波打った平面（箱の 5 面、へこみ・ふくらみ 最大 dent）＋本物の曲面（円柱・円錐・球）。曲面の誤認・見落とし・間違いからの立ち直りを数える */
fun main() {
    val vox = 0.003f; val hx = 0.068; val hy = 0.19; val hz = 0.057
    fun mesh(seed: Int, dent: Double, real: Boolean): Mesh {
        val rnd = java.util.Random(seed.toLong()); val P = ArrayList<Float>(); val N = ArrayList<Float>()
        fun put(p: DoubleArray, n: DoubleArray) { for (k in 0..2) P += (p[k] + rnd.nextGaussian() * 0.0005).toFloat(); val m = ScanSurf.unit(DoubleArray(3) { n[it] + rnd.nextGaussian() * 0.12 }); for (k in 0..2) N += m[k].toFloat() }
        for (f in 0 until 5) {
            val o = arrayOf(doubleArrayOf(0.0, hy / 2, hz), doubleArrayOf(0.0, hy / 2, -hz), doubleArrayOf(hx, hy / 2, 0.0), doubleArrayOf(-hx, hy / 2, 0.0), doubleArrayOf(0.0, hy, 0.0))[f]
            val u = if (f == 2 || f == 3) doubleArrayOf(0.0, 0.0, 1.0) else doubleArrayOf(1.0, 0.0, 0.0); val v = if (f == 4) doubleArrayOf(0.0, 0.0, 1.0) else doubleArrayOf(0.0, 1.0, 0.0)
            val n = ScanSurf.unit(DoubleArray(3) { o[it] - doubleArrayOf(0.0, hy / 2, 0.0)[it] }); val a = if (f == 2 || f == 3) hz else hx; val b = if (f == 4) hz else hy / 2
            val g = List(3) { doubleArrayOf((rnd.nextDouble() * 2 - 1) * a, (rnd.nextDouble() * 2 - 1) * b, (0.5 + rnd.nextDouble() / 2) * dent * (if (rnd.nextBoolean()) 1 else -1), 0.02 + 0.02 * rnd.nextDouble()) }
            var s = -a + 0.003; while (s < a - 0.003) { var t = -b + 0.003; while (t < b - 0.003) { var h = 0.0; var gs = 0.0; var gt = 0.0
                for (e in g) { val z = e[2] * exp(-((s - e[0]).pow(2) + (t - e[1]).pow(2)) / 2 / e[3].pow(2)); h += z; gs -= z * (s - e[0]) / e[3].pow(2); gt -= z * (t - e[1]) / e[3].pow(2) }
                put(DoubleArray(3) { o[it] + s * u[it] + t * v[it] + h * n[it] }, DoubleArray(3) { n[it] - gs * u[it] - gt * v[it] }); t += vox }; s += vox }
        }
        if (real) for (k in 0 until 3) { var y = 0.02; while (y < 0.12) { val r = when (k) { 0 -> 0.025; 1 -> 0.045 - 0.3 * (y - 0.02); else -> sqrt(max(0.0, 0.05 * 0.05 - (y - 0.07).pow(2))) }
            if (r > 0.004) for (j in 0 until (2 * PI * r / vox).toInt()) { val g = j * vox / r; val ny = when (k) { 0 -> 0.0; 1 -> 0.3; else -> (y - 0.07) / r }; put(doubleArrayOf(0.2 + 0.12 * k + r * cos(g), y, r * sin(g)), doubleArrayOf(cos(g), ny, sin(g))) }; y += vox } }
        val c = P.size / 3; return Mesh(P.toFloatArray(), N.toFloatArray(), IntArray(c), FloatArray(c) { 10f }, IntArray(0))
    }
    fun curvedOn(s: ScanSurf, lo: Double, hi: Double) = s.confirmed().count { it.type != ScanSurf.Type.PLANE && it.pts.isNotEmpty() && (0 until it.pts.size / 6).map { i -> it.pts[i * 6].toDouble() }.average() in lo..hi }
    for (dent in listOf(0.0, 0.004, 0.008, 0.012)) { var bad = 0; var real = 0; var planes = 0; val types = HashMap<String, Int>(); var ms = 0L
        for (seed in 1..8) { val s = ScanSurf(); for (k in 0 until 6) { val m = mesh(seed * 100 + k / 2, dent, true); val t = System.nanoTime(); s.update(m, -1f, vox); ms += System.nanoTime() - t }
            bad += curvedOn(s, -0.1, 0.1); real += (0..2).count { curvedOn(s, 0.15 + 0.12 * it, 0.25 + 0.12 * it) > 0 }; planes += s.confirmed().count { it.type == ScanSurf.Type.PLANE && it.o[0] < 0.1 } }
        println("波 %.0f mm：平面上の曲面 $bad、平面 $planes/40、本物の曲面 $real/24、%d ms/回".format(dent * 1000, ms / 48 / 1_000_000)) }
    // 立ち直り：最初の 5 回は大きく波打ち（曲面に見える）、その後は同じ波が浅くなる（コマが増えて深度がならされる）
    val left = IntArray(9); val none = IntArray(9)
    for (seed in 1..8) { val s = ScanSurf(); for (k in 0 until 5) s.update(mesh(seed, 0.02, false), -1f, vox)
        for (k in 0..8) { left[k] += curvedOn(s, -0.1, 0.1); none[k] += 5 - min(5, s.confirmed().count { it.type == ScanSurf.Type.PLANE }); s.update(mesh(seed, 0.02 * max(0, 5 - k) / 6, false), -1f, vox) } }
    println("立ち直り（1 回ごと）：曲面の誤認 ${left.toList()}、出ていない平面 ${none.toList()}")
}
