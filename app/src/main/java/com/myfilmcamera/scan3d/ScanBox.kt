package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * v0.102.0：仕上げの面が直方体とみなせるとき、三角形の寄せ集めを捨てて直方体そのもの（6 面・共有する稜）に置き換える（Android に依存しない）。
 * Scan_20261222_231505：側面・天面・背面は平面に合っていたが、前面と側面の間に平面に入らない三角形が残り、折れて前面の縁が破れて見えた。
 * 平面の三角形を 1 枚ずつ直すのでなく、軸（向かい合う平面の組 3 つ）と寸法を決めて作り直すので、縁の破れ・段・とげは原理的に出ない。
 * 稜の丸み（スピーカーの前の縦の稜など）は、減らした面が角からどれだけ引っ込んでいるかで稜ごとに半径を決める（角張らせると縁に背景が貼られた）。
 * 凹凸（ホーン・ユニット）は後の ScanRelief が付ける。直方体でない物は何もしない（null）。
 */
object ScanBox {
    const val AXIS_DEG = 6.0        // 平面の向きの直角からのずれ
    const val NEAR = 0.012          // 面から この距離以内なら直方体の表面とみなす [m]
    const val MIN_NEAR = 0.93       // 面積のこの割合以上が表面とみなせること
    const val MAYBE_NEAR = 0.75     // これ以上なら、写真の輪郭で確かめて決める（seen があるとき）
    const val MIN_FACE = 0.45       // 直方体の面の面積に対して、平面として見つかっている割合
    const val MIN_FACES = 5
    const val CELL = 0.02
    const val ROUND_MIN = 0.003     // これより小さい丸みは角のまま
    const val ROUND_MAX = 0.025

    class Fit(val mesh: Mesh, val plane: IntArray, val planes: List<DoubleArray>, val size: DoubleArray, val log: String)
    var lastLog = ""

    /** 直方体かもしれないか（写真の輪郭を用意する前の、粗い面だけでの判定） */
    internal fun maybe(m: Mesh, plane: IntArray, planes: List<DoubleArray>): Boolean { probe = true; try { fit(m, plane, planes) } finally { probe = false }; return probed }
    private var probe = false; private var probed = false

    internal fun fit(m: Mesh, plane: IntArray, planes: List<DoubleArray>, raw: Mesh = m, seen: List<ScanRound.Seen> = emptyList()): Fit? {
        lastLog = ""; probed = false
        val p = m.positions; val F = m.indices; val nt = m.triangleCount; if (nt == 0 || planes.size < 4) return null
        val area = DoubleArray(nt); val c = DoubleArray(nt * 3); val pa = DoubleArray(planes.size); var total = 0.0
        for (t in 0 until nt) {
            val a = F[t * 3]; val b = F[t * 3 + 1]; val e = F[t * 3 + 2]
            val x = ScanSurf.crossD(DoubleArray(3) { (p[b * 3 + it] - p[a * 3 + it]).toDouble() }, DoubleArray(3) { (p[e * 3 + it] - p[a * 3 + it]).toDouble() })
            area[t] = sqrt(x[0] * x[0] + x[1] * x[1] + x[2] * x[2]) / 2; total += area[t]; if (plane[t] >= 0) pa[plane[t]] += area[t]
            for (k in 0..2) c[t * 3 + k] = (p[a * 3 + k] + p[b * 3 + k] + p[e * 3 + k]) / 3.0
        }
        fun n(i: Int) = doubleArrayOf(planes[i][0], planes[i][1], planes[i][2])
        fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        val cosA = kotlin.math.cos(Math.toRadians(AXIS_DEG)); val sinA = kotlin.math.sin(Math.toRadians(AXIS_DEG))
        val order = planes.indices.sortedByDescending { pa[it] }
        // 軸：いちばん広い面と、それに直角ないちばん広い面から始め、同じ向きの面の平均（面積の重み）で直し、直交させる
        val i0 = order[0]; val i1 = order.firstOrNull { abs(dot(n(it), n(i0))) < sinA } ?: return null
        val ax = arrayOf(n(i0), n(i1), ScanSurf.unit(ScanSurf.crossD(n(i0), n(i1))))
        repeat(3) {
            for (k in 0..2) { val s = DoubleArray(3); for (i in planes.indices) { val g = dot(n(i), ax[k]); if (abs(g) > cosA) for (q in 0..2) s[q] += (if (g < 0) -1 else 1) * pa[i] * n(i)[q] }; if (dot(s, s) > 0) ax[k] = ScanSurf.unit(s) }
            val g = dot(ax[0], ax[1]); ax[1] = ScanSurf.unit(DoubleArray(3) { ax[1][it] - g * ax[0][it] }); ax[2] = ScanSurf.unit(ScanSurf.crossD(ax[0], ax[1])) }
        // 面の位置：向きごとにいちばん広い平面。見つからない面（床に接する底）は頂点の端
        val pos = Array(3) { DoubleArray(2) }; val found = Array(3) { IntArray(2) { -1 } }
        for (k in 0..2) for (s in 0..1) {
            val sg = if (s == 0) -1.0 else 1.0
            val i = order.firstOrNull { dot(n(it), ax[k]) * sg > cosA }
            if (i != null) { var w = 0.0; var v = 0.0; for (t in 0 until nt) if (plane[t] == i) { w += area[t]; v += area[t] * (0..2).sumOf { c[t * 3 + it] * ax[k][it] } }; pos[k][s] = v / w; found[k][s] = i }
            else { val v = (0 until m.vertexCount).map { j -> (0..2).sumOf { p[j * 3 + it] * ax[k][it] } }.sorted(); pos[k][s] = if (s == 0) v[v.size / 200] else v[v.size - 1 - v.size / 200] }
        }
        val size = DoubleArray(3) { pos[it][1] - pos[it][0] }
        if (size.any { it < 0.02 }) return null
        var nf = 0
        for (k in 0..2) for (s in 0..1) { val i = found[k][s]; val fa = size[(k + 1) % 3] * size[(k + 2) % 3]; if (i >= 0 && pa[i] > MIN_FACE * fa) nf++ }
        var near = 0.0; var far = 0.0
        for (t in 0 until nt) {
            val q = DoubleArray(3) { k -> (0..2).sumOf { c[t * 3 + it] * ax[k][it] } }
            val out = (0..2).maxOf { max(pos[it][0] - q[it], q[it] - pos[it][1]) } // 外なら正、中なら表面までの距離の負
            if (abs(out) < NEAR) near += area[t] else far += area[t]
        }
        val r = near / total
        lastLog = "box axes %s size %.1f x %.1f x %.1f mm faces $nf near %.3f".format(java.util.Locale.US, ax.joinToString(" ") { a -> "(%.3f,%.3f,%.3f)".format(java.util.Locale.US, a[0], a[1], a[2]) }, size[0] * 1000, size[1] * 1000, size[2] * 1000, r)
        // v0.113.0：背面のケーブル・床の影の切れ端が付くと（写真 60 枚の仕上げで表面 0.89）、直方体なのに外れて全体が崩れていた。惜しいときは写真の輪郭で確かめる
        val sure = nf >= MIN_FACES && r >= MIN_NEAR
        if (probe) { probed = nf >= MIN_FACES - 1 && r >= MAYBE_NEAR; if (!probed) lastLog += ": not a box\n"; return null }
        if (!sure && (nf < MIN_FACES - 1 || r < MAYBE_NEAR || seen.isEmpty())) { lastLog += ": not a box\n"; return null }
        lastLog += ": replaced ${nt} tris\n"
        // 稜の丸み：稜の中ほど（両端 15% を除く）で、面の角（45° の向き）からの引っ込みの中央値 g → 半径 g/(√2−1)
        // raw＝平面に合わせる前の面（合わせた後の面は稜が角張っていて、丸みが消えている）
        val rad = Array(3) { DoubleArray(4) }; val rp = raw.positions; val rF = raw.indices
        for (k in 0..2) { val a = (k + 1) % 3; val b = (k + 2) % 3
            for (e in 0..3) { val sa = e and 1; val sb = e shr 1; val bins = HashMap<Int, Double>()
                // 稜に沿って 5 mm おきに、角にいちばん近い点までの引っ込み
                for (t in 0 until raw.triangleCount) for (w in 0..9) {
                    val u = (w % 4) / 3.0; val v = (w / 4) / 3.0; if (u + v > 1.0001) continue
                    val x = DoubleArray(3) { rp[rF[t * 3] * 3 + it] * (1 - u - v) + rp[rF[t * 3 + 1] * 3 + it] * u + rp[rF[t * 3 + 2] * 3 + it] * v }
                    val q = DoubleArray(3) { m2 -> (0..2).sumOf { x[it] * ax[m2][it] } }
                    val along = (q[k] - pos[k][0]) / size[k]; if (along < 0.15 || along > 0.85) continue
                    val da = abs(q[a] - pos[a][sa]); val db = abs(q[b] - pos[b][sb]); if (da > ROUND_MAX || db > ROUND_MAX || abs(da - db) > 0.004) continue
                    bins.merge((along * size[k] / 0.005).toInt(), (da + db) / sqrt(2.0)) { o, n -> kotlin.math.min(o, n) }
                }
                if (bins.size * 0.005 > 0.3 * size[k]) { val g = bins.values.sorted()[bins.size / 2]; val r0 = g / (sqrt(2.0) - 1); if (r0 > ROUND_MIN) rad[k][e] = r0.coerceAtMost(ROUND_MAX) } } }
        lastLog = lastLog.trimEnd() + " round " + (0..2).joinToString(" / ") { k -> rad[k].joinToString(",") { "%.0f".format(it * 1000) } } + " mm\n"
        // v0.113.0：写真があれば、面の位置と丸みは輪郭から求め直す（上の値は写真のない試験・道具用）
        if (seen.isEmpty()) return build(ax, pos, size, rad)
        val l = StringBuilder(); val rr = ScanRound.fit(ax, pos, seen, l, sure); if (rr == null) { lastLog += l.toString() + "not a box\n"; return null }; val sz = DoubleArray(3) { pos[it][1] - pos[it][0] }
        lastLog += l.toString() + "box size %.1f x %.1f x %.1f round %s mm\n".format(java.util.Locale.US, sz[0] * 1000, sz[1] * 1000, sz[2] * 1000, rr.joinToString(" / ") { a -> a.joinToString(",") { "%.0f".format(it * 1000) } })
        return build(ax, pos, sz, rr)
    }

    /** 先に決めた外形（ScanOuter）から */
    internal fun of(b: ScanOuter.Box): Fit { lastLog = ""; return build(b.ax, b.pos, DoubleArray(3) { b.size(it) }, b.rad) }

    /** 稜の頂点を共有する格子の直方体。面の番号は planes の順 */
    private fun build(ax: Array<DoubleArray>, pos: Array<DoubleArray>, size: DoubleArray, rad: Array<DoubleArray>): Fit {
        // 目：CELL おき＋丸みの所に細かく（22.5° ずつ）
        val cuts = Array(3) { k ->
            val lo = ArrayList<Double>(); for (j in 0..2) if (j != k) { val a = (j + 1) % 3; for (e in 0..3) { val r = rad[j][e]; if (r <= 0) continue; val s = if (a == k) e and 1 else e shr 1
                for (f in listOf(r, r * 0.4142)) lo += if (s == 0) f else size[k] - f } }
            val n = max(1, Math.round(size[k] / CELL).toInt()); val all = ArrayList(listOf(0.0, size[k])); for (x in lo.sorted()) if (all.none { abs(it - x) < 0.003 }) all += x // 細長い三角形を作らない（写真の割り当てが乱れた）
            for (i in 1 until n) { val x = size[k] * i / n; if (all.none { abs(it - x) < 0.3 * CELL }) all += x }; all.sorted() }
        val div = IntArray(3) { cuts[it].size - 1 }
        fun round(q: DoubleArray) { for (k in 0..2) { val a = (k + 1) % 3; val b = (k + 2) % 3
            for (e in 0..3) { val r = rad[k][e]; if (r <= 0) continue; val ga = if (e and 1 == 0) 1.0 else -1.0; val gb = if (e shr 1 == 0) 1.0 else -1.0
                val ca = (if (ga > 0) 0.0 else size[a]) + ga * r; val cb = (if (gb > 0) 0.0 else size[b]) + gb * r; val da = (ca - q[a]) * ga; val db = (cb - q[b]) * gb
                if (da <= 0 || db <= 0) continue; val l = sqrt(da * da + db * db); q[a] = ca - ga * r * da / l; q[b] = cb - gb * r * db / l } } }
        val P = FloatList(); val F = IntList(); val S = ArrayList<Int>(); val id = HashMap<Triple<Int, Int, Int>, Int>(); val planes = ArrayList<DoubleArray>()
        fun v(g: IntArray) = id.getOrPut(Triple(g[0], g[1], g[2])) {
            val q = DoubleArray(3) { cuts[it][g[it]] }; round(q); for (i in 0..2) q[i] += pos[i][0]
            P.add((0..2).sumOf { q[it] * ax[it][0] }.toFloat(), (0..2).sumOf { q[it] * ax[it][1] }.toFloat(), (0..2).sumOf { q[it] * ax[it][2] }.toFloat()); P.size / 3 - 1 }
        // ax は右手系（ax2 = ax0 × ax1）
        for (k in 0..2) for (s in 0..1) {
            val a = (k + 1) % 3; val b = (k + 2) % 3; val sg = if (s == 0) -1.0 else 1.0
            planes += doubleArrayOf(sg * ax[k][0], sg * ax[k][1], sg * ax[k][2], -sg * pos[k][s])
            for (i in 0 until div[a]) for (j in 0 until div[b]) {
                fun g(x: Int, y: Int) = IntArray(3).also { it[k] = s * div[k]; it[a] = i + x; it[b] = j + y }
                val v0 = v(g(0, 0)); val v1 = v(g(1, 0)); val v2 = v(g(1, 1)); val v3 = v(g(0, 1))
                if (s == 1) { F.add(v0, v1, v2); F.add(v0, v2, v3) } else { F.add(v0, v2, v1); F.add(v0, v3, v2) }
                repeat(2) { S += planes.size - 1 }
            }
        }
        val nv = P.size / 3; val m = Mesh(P.toArray(), FloatArray(nv * 3), IntArray(nv) { 0x808080 }, FloatArray(nv) { 1f }, F.toArray())
        ScanSimplify.vertexNormals(m)
        return Fit(m, S.toIntArray(), planes, size, lastLog)
    }
}
