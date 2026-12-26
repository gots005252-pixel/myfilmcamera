package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.113.0：直方体の面の位置と稜の丸みを、写真の輪郭から式で求める（Android に依存しない）。
 *
 * これまでは粗い面（輪郭の交わりを 9000 枚に減らした物）の引っ込みから測っていたので、床の影・ケーブルのそばの稜に
 * 実物にない丸み（222515：背面の下 14 mm）が付き、実物の丸い稜は片側だけになった。
 *
 * 稜の断面で、面 A・B の外向きの法線から角度 φ だけ回った向き n(φ) の支持関数（その向きにいちばん出ている距離）は
 *     h(φ) = a cosφ + b sinφ − r (cosφ + sinφ − 1)
 * で、a・b（面の位置）と r（丸みの半径）の一次式になる。面を作り直して描き比べる繰り返しは要らない。
 * 写真では、面が片方だけ見えているときに稜が輪郭になり、φ は視線だけで決まる（n ⟂ 視線）。
 * 1) 写真ごとに、稜と平行な線を n の向きにずらしながら輪郭との一致を 1 度だけ表にする（Radon 変換と同じ。稜に沿った平均で雑音が減る）
 * 2) (a, b, r) の組ごとの一致は、表を h(φ) で引いて足すだけ
 */
internal object ScanRound {
    /** 直前の fit の、12 本の稜の一致の中央 */
    @Volatile var lastMed = 0.0
    class Seen(val v: ScanLathe.View, val c: ScanLathe.Cam)
    /** 稜ごとの結果：面のずれ a・b [mm、外が +]、半径 r [mm]、一致 s（丸みなしの一致 s0）、写真の数 */
    class Edge(val a: Double, val b: Double, val r: Double, val s: Double, val s0: Double, val views: Int)
    private const val STEP = 0.25; private const val LO = -22.0; private const val HI = 15.0; private const val N = ((HI - LO) / STEP).toInt() + 1
    private const val MIN_VIEWS = 6; private const val SHIFT = 3.0; private const val WIDE = 14.0; const val R_MAX = 20.0; private const val ALONG = 24

    /** ax・pos：直方体の軸と面の位置（軸の座標）。k 本目の軸に平行な、a 側 sa・b 側 sb の稜 */
    fun edge(ax: Array<DoubleArray>, pos: Array<DoubleArray>, k: Int, sa: Int, sb: Int, seen: List<Seen>, shift: Double = SHIFT): Edge? {
        val ia = (k + 1) % 3; val ib = (k + 2) % 3; val ga = if (sa == 0) -1.0 else 1.0; val gb = if (sb == 0) -1.0 else 1.0
        val na = DoubleArray(3) { ga * ax[ia][it] }; val nb = DoubleArray(3) { gb * ax[ib][it] }; val len = pos[k][1] - pos[k][0]
        val tabs = ArrayList<FloatArray>(); val cs = ArrayList<DoubleArray>(); val p = DoubleArray(3); val q = DoubleArray(3); val e = DoubleArray(3)
        fun at(t: Double) = DoubleArray(3) { (pos[k][0] + t * len) * ax[k][it] + pos[ia][sa] * ax[ia][it] + pos[ib][sb] * ax[ib][it] }
        val m = at(0.5)
        for (w in seen) { val c = w.c.p; val va = (0..2).sumOf { (c[9 + it] - m[it]) * na[it] }; val vb = (0..2).sumOf { (c[9 + it] - m[it]) * nb[it] }
            if (va * vb >= 0) continue   // 両方見える・両方見えない稜は輪郭にならない
            val l = sqrt(va * va + vb * vb); val cp = abs(vb) / l; val sp = abs(va) / l; val n = DoubleArray(3) { cp * na[it] + sp * nb[it] }
            val sum = FloatArray(N); val cnt = IntArray(N)
            for (i in 0 until ALONG) { val x = at(0.12 + 0.76 * i / (ALONG - 1)); w.c.proj(x[0], x[1], x[2], p); if (p[2] < 0.05) continue
                w.c.proj(x[0] + 0.001 * n[0], x[1] + 0.001 * n[1], x[2] + 0.001 * n[2], q); w.c.proj(x[0] + 0.005 * ax[k][0], x[1] + 0.005 * ax[k][1], x[2] + 0.005 * ax[k][2], e)
                val tx = e[0] - p[0]; val ty = e[1] - p[1]; val tl = sqrt(tx * tx + ty * ty); if (tl < 1.0) continue; val nx = -ty / tl; val ny = tx / tl
                val mm = (q[0] - p[0]) * nx + (q[1] - p[1]) * ny; if (abs(mm) < 0.5) continue   // 1 mm が 0.5 画素に満たない（遠い・斜め）
                for (j in 0 until N) { val o = (LO + j * STEP) * mm; val g = ScanLathe.sample(w.v, p[0] + o * nx, p[1] + o * ny, nx, ny, 0, 0.8, 0.0); if (g >= 0) { sum[j] += g.toFloat(); cnt[j]++ } } }
            if (cnt[(-LO / STEP).toInt()] < ALONG / 2) continue
            tabs += FloatArray(N) { if (cnt[it] < ALONG / 2) 0f else sum[it] / cnt[it] }; cs += doubleArrayOf(cp, sp) }
        if (tabs.size < MIN_VIEWS) return null
        fun score(a: Double, b: Double, r: Double): Double { var s = 0.0
            for (i in tabs.indices) { val (cp, sp) = cs[i]; val x = (a * cp + b * sp - r * (cp + sp - 1) - LO) / STEP; val j = x.toInt().coerceIn(0, N - 2); val f = (x - j).toFloat().coerceIn(0f, 1f); s += tabs[i][j] * (1 - f) + tabs[i][j + 1] * f }
            return s / tabs.size }
        var best = doubleArrayOf(0.0, 0.0, 0.0, -1.0); var flat = 0.0
        if (shift > SHIFT) {   // 面の位置が大きくずれているかもしれないとき：丸みなしで粗く探す
            var a = -shift; while (a <= shift) { var b = -shift; while (b <= shift) { val s = score(a, b, 0.0) - 0.0004 * (a * a + b * b); if (s > best[3]) best = doubleArrayOf(a, b, 0.0, s); b += 0.5 }; a += 0.5 }
            return Edge(best[0], best[1], 0.0, best[3], best[3], tabs.size) }
        var r = 0.0; while (r <= R_MAX) { var a = -shift; while (a <= shift) { var b = -shift; while (b <= shift) { val s = score(a, b, r) - 0.004 * (a * a + b * b) / (SHIFT * SHIFT) - (if (r > 0) R_COST else 0.0); if (s > best[3]) best = doubleArrayOf(a, b, r, s); if (r == 0.0) flat = max(flat, s); b += 0.5 }; a += 0.5 }; r += 0.5 }
        return Edge(best[0], best[1], best[2], best[3] + (if (best[2] > 0) R_COST else 0.0), flat, tabs.size)
    }

    /**
     * 12 本の稜を測り、面の位置（中央値で直す）と半径を返す。pos を書き換える。写真が足りない・はっきりしない稜は角のまま。
     * sure = false：粗い面からは直方体と言い切れないとき。面のずれを広く探し、写真の輪郭が 12 本のほとんどで合うときだけ認める（だめなら null）
     */
    fun fit(ax: Array<DoubleArray>, pos: Array<DoubleArray>, seen: List<Seen>, log: StringBuilder, sure: Boolean = true): Array<DoubleArray>? {
        fun all(shift: Double) = (0..2).map { k -> (0..3).map { e -> edge(ax, pos, k, e and 1, e shr 1, seen, shift) } }
        val moved = Array(3) { DoubleArray(2) }; var es = all(if (sure) SHIFT else WIDE)
        fun shiftFaces() {
        // 面のずれ：その面の 4 本の稜の値を、一致の強さで重み付けした中央値
        for (k in 0..2) for (s in 0..1) { val v = ArrayList<DoubleArray>()
            for (j in 0..2) { if (j == k) continue; val first = (j + 1) % 3 == k; for (e in 0..3) { if ((if (first) e and 1 else e shr 1) != s) continue; es[j][e]?.let { if (it.s > MIN_FIT) v += doubleArrayOf(if (first) it.a else it.b, it.s * it.views) } } }
            if (v.size < 2) continue; v.sortBy { it[0] }; var w = 0.0; val half = v.sumOf { it[1] } / 2; val d = v.first { w += it[1]; w >= half }[0]
            moved[k][s] += d; pos[k][s] += (if (s == 0) -1 else 1) * d / 1000 } }
        shiftFaces(); if (!sure) { es = all(SHIFT); shiftFaces() }
        es = all(0.5)   // 面の位置を決めた後は、丸みだけを（面のずれと半径は一部の写真だけでは見分けにくい）
        val q = es.flatten().map { it?.s ?: 0.0 }.sorted(); val ok = q[2] >= SURE_MIN && q[6] >= SURE_MED
        lastMed = q[6]
        if (!sure) log.append("写真の輪郭で直方体か確かめる：一致 最小 %.2f 3 番目 %.2f 中央 %.2f → %s\n".format(q[0], q[2], q[6], if (ok) "直方体" else "ちがう"))
        val rad = Array(3) { k -> DoubleArray(4) { e -> es[k][e]?.let { if (it.r >= R_MIN && it.s > MIN_FIT && it.s > it.s0 + GAIN) it.r / 1000 else 0.0 } ?: 0.0 } }
        log.append("輪郭から 面のずれ ${moved.joinToString(" / ") { m -> m.joinToString(",") { "%.1f".format(it) } }} mm 半径（一致/角のまま/枚数） ${es.joinToString(" | ") { l -> l.joinToString(" ") { it?.let { "%.1f(%.2f/%.2f/%d)".format(it.r, it.s, it.s0, it.views) } ?: "-" } }}\n")
        return if (sure || ok) rad else null
    }
    private const val SURE_MIN = 0.6; private const val SURE_MED = 0.75
    private const val MIN_FIT = 0.35; private const val GAIN = 0.035; private const val R_MIN = 5.0   // 面の位置を決めた後の、丸みなしとの差。222515：丸い稜 +0.34（写真 60 枚では +0.04〜0.1）、角の稜 +0.02 以下
    private const val R_COST = 0.02   // 「少し外の面＋小さな丸み」と「角のまま」はほとんど区別がつかないので、角を優先する
}
