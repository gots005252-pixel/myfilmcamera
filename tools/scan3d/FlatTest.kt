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

/** 黒い箱の深度：角が丸くふくらんだ箱。直線から面・軸が分かっているとき、曲面が残らないか。前面の本物の円柱（軸の裏づけあり）は残るか */
object BlobTest {
    @JvmStatic fun main(a: Array<String>) {
        val hx = 0.066; val hy = 0.096; val hz = 0.059
        fun mesh(seed: Int): Mesh {
            val rnd = java.util.Random(seed.toLong()); val P = ArrayList<Float>(); val N = ArrayList<Float>(); val e = 4.0
            for (i in 1 until 60) for (j in 0 until 120) { val th = PI * i / 60; val ph = 2 * PI * j / 120
                val d = doubleArrayOf(sin(th) * cos(ph), cos(th), sin(th) * sin(ph)); val r = (abs(d[0] / hx).pow(e) + abs(d[1] / hy).pow(e) + abs(d[2] / hz).pow(e)).pow(-1 / e)
                val p = DoubleArray(3) { d[it] * r }; val n = ScanSurf.unit(DoubleArray(3) { val h = doubleArrayOf(hx, hy, hz)[it]; sign(p[it]) * abs(p[it] / h).pow(e - 1) / h + rnd.nextGaussian() })
                for (k in 0..2) P += (p[k] + (if (k == 1) hy else 0.0) + rnd.nextGaussian() * 0.001).toFloat(); for (k in 0..2) N += n[k].toFloat() }
            for (i in 0 until 60) for (j in 0..8) { val g = 2 * PI * i / 60; P += (0.03 * cos(g)).toFloat(); P += (0.07 + 0.03 * sin(g)).toFloat(); P += (hz + 0.003 * j).toFloat(); N += cos(g).toFloat(); N += sin(g).toFloat(); N += 0f }
            val c = P.size / 3; return Mesh(P.toFloatArray(), N.toFloatArray(), IntArray(c), FloatArray(c) { 10f }, IntArray(0))
        }
        fun face(vararg c: Double) = ScanFace.Seg(doubleArrayOf(c[0], c[1], c[2]), doubleArrayOf(c[3], c[4], c[5]))
        val H = 2 * hy; val segs = ArrayList<ScanFace.Seg>()
        for (y in listOf(0.0, H)) for (s in listOf(-1, 1)) { segs += face(-hx, y, s * hz, hx, y, s * hz); segs += face(s * hx, y, -hz, s * hx, y, hz) }
        for (s in listOf(-1, 1)) for (t in listOf(-1, 1)) segs += face(s * hx, 0.0, t * hz, s * hx, H, t * hz)
        val faces = ScanFace.find(segs); val axes = ScanAxis.find(segs, faces, listOf(ScanAxis.Circle(doubleArrayOf(0.0, 0.07, hz), doubleArrayOf(0.1, 0.0, 0.995), 0.03, 10.0)))
        println("面 ${faces.size}、軸 ${axes.size}"); axes.forEach { println("  $it") }
        for (use in listOf(false, true)) { var bad = 0; var real = 0
            for (seed in 1..8) { val s = ScanSurf(); for (k in 0 until 6) s.update(mesh(seed * 10 + k), -1f, 0.003f, if (use) faces else emptyList(), if (use) axes else emptyList())
                val c = s.confirmed().filter { it.type != ScanSurf.Type.PLANE }; val r = c.filter { abs(it.ez[2]) > 0.95 && hypot(it.o[0], it.o[1] - 0.07) < 0.01 && it.type != ScanSurf.Type.SPHERE }; real += min(1, r.size); bad += c.size - r.size; if (use && seed < 3) (c - r.toSet()).forEach { println("    残り ${it.type} n=${it.n} o=${it.o.map { v -> (v * 1000).toInt() }} 軸 ${it.ez.map { v -> (v * 100).toInt() }} c=${it.c.map { v -> (v * 1000).toInt() }}") } }
            println("面と軸を${if (use) "使う" else "使わない"}：箱の上の曲面 $bad、本物の円柱 $real/8") }
        // 角錐・角錐台・六角の鉛筆・円錐・円柱
        fun poly(n: Int, r0: Double, r1: Double, h: Double): List<ScanFace.Seg> { val o = ArrayList<ScanFace.Seg>(); fun p(i: Int, r: Double, y: Double) = doubleArrayOf(r * cos(2 * PI * i / n), y, r * sin(2 * PI * i / n))
            for (i in 0 until n) { o += ScanFace.Seg(p(i, r0, 0.0), p(i, r1, h)); o += ScanFace.Seg(p(i, r0, 0.0), p(i + 1, r0, 0.0)); if (r1 > 0) o += ScanFace.Seg(p(i, r1, h), p(i + 1, r1, h)) }; return o }
        for ((name, s) in listOf("四角錐" to poly(4, 0.06, 0.0, 0.12), "四角錐台" to poly(4, 0.06, 0.03, 0.08), "三角柱" to poly(3, 0.04, 0.04, 0.12), "六角柱" to poly(6, 0.03, 0.03, 0.12), "鉛筆の稜だけ" to poly(6, 0.004, 0.004, 0.15).filter { abs(it.p[1] - it.q[1]) > 0.01 }.take(4)))
            println("$name → " + ScanAxis.find(s, ScanFace.find(s), emptyList()).joinToString(" | "))
        fun cs(vararg r: Pair<Double, Double>) = r.map { ScanAxis.Circle(doubleArrayOf(0.001, it.first, -0.001), doubleArrayOf(0.05, 0.99, 0.08), it.second, 10.0) }
        println("円錐 → " + ScanAxis.find(emptyList(), emptyList(), cs(0.0 to 0.04, 0.05 to 0.025, 0.1 to 0.01))); println("円柱 → " + ScanAxis.find(emptyList(), emptyList(), cs(0.0 to 0.03, 0.1 to 0.03)))
    }
}

/** 直方体への置き換えが、直方体でない物（円柱・L 字・角錐・球）で起きず、直方体では寸法が合うか */
object BoxTest {
    @JvmStatic fun main(a: Array<String>) {
        val vox = 0.002f; val n = intArrayOf(120, 120, 120); val lo = intArrayOf(-60, -5, -60)
        fun box(x: Double, y: Double, z: Double, a: Double, b: Double, c: Double) = -max(abs(x) - a, max(abs(y - b) - b, abs(z) - c))
        for ((name, f) in listOf<Pair<String, (Double, Double, Double) -> Double>>(
            "直方体 120x180x100" to { x, y, z -> box(x, y, z, 0.06, 0.09, 0.05) }, "円柱" to { x, y, z -> min(0.05 - hypot(x, z), min(y, 0.18 - y)) },
            "L 字" to { x, y, z -> max(box(x, y, z, 0.06, 0.04, 0.05), min(box(x, y, z, 0.06, 0.09, 0.05), -x)) }, "角錐" to { x, y, z -> min(y, 0.06 - 0.35 * y - max(abs(x), abs(z))) },
            "球" to { x, y, z -> 0.06 - sqrt(x * x + (y - 0.07).pow(2) + z * z) }, "六角柱" to { x, y, z -> min(min(y, 0.18 - y), (0..5).minOf { 0.05 - (x * cos(it * PI / 3) + z * sin(it * PI / 3)) }) })) {
            val fe = FloatArray(n[0] * n[1] * n[2]) { (f((it % n[0] + lo[0]) * vox.toDouble(), (it / n[0] % n[1] + lo[1]) * vox.toDouble(), (it / n[0] / n[1] + lo[2]) * vox.toDouble()) * 1000).toFloat() }
            val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = vox, voxelMaxM = vox, depthMaxM = 3f, maxVoxels = 8_000_000), floatArrayOf(0f, 0f, 0f), 0.3f); ScanRefine.writeField(t, fe, lo, n)
            val m = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT); ScanRefine.smoothMesh(m); val sp = ScanPlanes.run(ScanSimplify.run(m)); val r = ScanBox.fit(sp.mesh, sp.plane, sp.planes)
            println("$name → ${if (r == null) "置き換えない" else "置き換え ${r.size.joinToString("x") { "%.0f".format(it * 1000) }}"}  ${ScanBox.lastLog.trim()}") }
    }
}
