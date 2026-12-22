package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.102.0：立体の軸を見いだす（Android に依存しない）。深度は使わず、多視点の交会で決まった直線・面・円の「並び方」だけを証拠にする。
 *  - 等断面体（角柱・直方体）：向きの違う側面がどれも含む共通の方向。側面が足りなければ、平行で同じ平面に載らない稜 3 本以上
 *  - 角錐・角錐台：三角形・台形の側面の、すぼまる先が 1 点に集まる（直方体の角も 3 面が 1 点で交わるが、面が平行四辺形なので入らない）
 *  - 回転体（円柱・円錐・同心円）：円の中心が、円の面に垂直な 1 本の直線に並ぶ。円の向きは楕円の傾きより、載っている面の向きの方が確か
 */
object ScanAxis {
    enum class Kind(val ja: String) { PRISM("等断面体"), PYRAMID("角錐"), CYLINDER("円柱"), CONE("円錐"), REVOLVED("回転体") }
    class Circle(val c: DoubleArray, val n: DoubleArray, val r: Double, val w: Double, val onFace: Boolean = false)
    /** o を通る向き d の軸。lo〜hi は o からの範囲 [m]、rings は（位置, 半径）、support は証拠の数（面・稜・円） */
    class Axis(val kind: Kind, val o: DoubleArray, val d: DoubleArray, val lo: Double, val hi: Double, val rings: List<DoubleArray>, val support: Int, val weight: Double) {
        fun at(t: Double) = DoubleArray(3) { o[it] + t * d[it] }
        /** 点の軸までの距離 */
        fun off(x: DoubleArray): Double { val g = sub(x, o); val k = dot(g, d); return sqrt(max(0.0, dot(g, g) - k * k)) }
        override fun toString() = "${kind.ja} 証拠 $support 重み %.0f 点 %s 向き %s 範囲 %.0f..%.0f mm 輪 %s".format(java.util.Locale.US, weight, o.joinToString(",") { "%.0f".format(it * 1000) },
            d.joinToString(",") { "%.3f".format(java.util.Locale.US, it) }, lo * 1000, hi * 1000, rings.joinToString(" ") { "%.0f:r%.1f".format(java.util.Locale.US, it[0] * 1000, it[1] * 1000) })
    }

    private const val MIN_W = 3.0   // 円の重み（回数×見つかる割合、面に載っていれば 2 倍）の下限

    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun len(a: DoubleArray) = sqrt(dot(a, a))

    fun find(segs: List<ScanFace.Seg>, faces: List<ScanFace.Face>, circles: List<Circle>): List<Axis> = prisms(segs, faces) + pyramids(faces) + revolved(faces, circles)

    // ---------------------------------------------------------------- 等断面体

    private fun prisms(segs: List<ScanFace.Seg>, faces: List<ScanFace.Face>): List<Axis> {
        val out = ArrayList<Axis>()
        val cand = ArrayList<DoubleArray>()
        for (i in faces.indices) for (j in i + 1 until faces.size) { val c = ScanSurf.crossD(faces[i].n, faces[j].n); if (len(c) > 0.35) cand += ScanSurf.unit(c) }
        // 面が閉じていない細い物（鉛筆など）：平行な稜の向き。長い順に少しだけ
        val sd = segs.sortedByDescending { len(sub(it.q, it.p)) }.take(12)
        for (s in sd) cand += ScanSurf.unit(sub(s.q, s.p))
        for (d0 in cand) {
            if (out.any { abs(dot(it.d, d0)) > 0.98 }) continue
            // 同じ向きの稜で向きを決め直す（長いほど確か）
            val par = segs.filter { val u = sub(it.q, it.p); val l = len(u); l > 0.015 && abs(dot(u, d0)) > 0.995 * l }
            if (par.isEmpty()) continue
            val s = DoubleArray(3); for (p in par) { val u = sub(p.q, p.p); val g = if (dot(u, d0) < 0) -1 else 1; for (k in 0..2) s[k] += g * u[k] }
            val d = ScanSurf.unit(s)
            val side = faces.filter { abs(dot(it.n, d)) < 0.1 }; val cap = faces.filter { abs(dot(it.n, d)) > 0.98 }
            // 側面でも端の面でもない面が多ければ、等断面体ではない（角錐の底の辺の向きなど）
            if (faces.sumOf { it.area } > 1.3 * (side + cap).sumOf { it.area }) continue
            // 側面の向きが 2 通り以上あり、向かい合う面か端の面で範囲も決まる
            val twoDirs = side.any { a -> side.any { b -> abs(dot(a.n, b.n)) < 0.9 } }
            val pts: List<DoubleArray>; val n: Int
            if (twoDirs && side.size + cap.size >= 3) { pts = (side + cap).flatMap { it.pts }; n = side.size + cap.size }
            else {
                val far = par.filter { p -> par.count { q -> abs(dot(sub(q.p, p.p), d) + dot(sub(q.q, p.p), d) - dot(sub(p.q, p.p), d)) < 0.6 * len(sub(p.q, p.p)) } >= 3 && len(sub(p.q, p.p)) > 0.6 * len(sub(par.maxByOrNull { len(sub(it.q, it.p)) }!!.q, par.maxByOrNull { len(sub(it.q, it.p)) }!!.p)) }
                val feet = ArrayList<DoubleArray>()
                for (p in far) { val f = foot(p.p, d); if (feet.none { len(sub(it, f)) < 0.003 }) feet += f }
                val width = feet.maxOfOrNull { a -> feet.maxOf { len(sub(a, it)) } } ?: 0.0
                // 同じ平面に載る平行線（板目・網）は立体の証拠にならない。面が 2 つ以上あるときは面に任せる
                if (faces.size >= 2 || feet.size < 3 || !solid(feet, d, width) || par.maxOf { len(sub(it.q, it.p)) } < 2 * width) continue
                pts = far.flatMap { listOf(it.p, it.q) }; n = feet.size
            }
            // 断面の外接長方形の真ん中を軸が通る（重心は、片側だけ稜が多いと偏る）
            val a = side.maxByOrNull { it.area }?.n?.let { v -> val k = dot(v, d); ScanSurf.unit(DoubleArray(3) { v[it] - k * d[it] }) } ?: ScanSurf.unit(ScanSurf.crossD(d, if (abs(d[1]) < 0.9) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0)))
            val b = ScanSurf.crossD(d, a); val o = pts[0]
            fun mid(v: DoubleArray): Double { val t = pts.map { dot(sub(it, o), v) }; return (t.min() + t.max()) / 2 }
            val ma = mid(a); val mb = mid(b); val md = mid(d); val c = DoubleArray(3) { o[it] + ma * a[it] + mb * b[it] + md * d[it] }
            val half = pts.maxOf { abs(dot(sub(it, c), d)) }
            out += Axis(Kind.PRISM, c, d, -half, half, emptyList(), n, par.sumOf { len(sub(it.q, it.p)) } * 1000)
        }
        // 長い軸から（直方体は 3 本）
        return out.sortedByDescending { it.hi }.take(3)
    }

    private fun foot(p: DoubleArray, d: DoubleArray): DoubleArray { val k = dot(p, d); return DoubleArray(3) { p[it] - k * d[it] } }
    private fun solid(feet: List<DoubleArray>, d: DoubleArray, width: Double): Boolean {
        val i = feet.indices.maxByOrNull { a -> feet.maxOf { len(sub(feet[a], it)) } } ?: return false; val j = feet.indices.maxByOrNull { len(sub(feet[i], feet[it])) }!!
        val n = ScanSurf.crossD(ScanSurf.unit(sub(feet[j], feet[i])), d); return feet.any { abs(dot(sub(it, feet[i]), n)) > max(0.002, 0.15 * width) }
    }

    // ---------------------------------------------------------------- 角錐

    private fun pyramids(faces: List<ScanFace.Face>): List<Axis> {
        class Lat(val f: ScanFace.Face, val apex: DoubleArray, val base: List<DoubleArray>)
        val lat = ArrayList<Lat>()
        for (f in faces) {
            val m = f.pts.size
            if (m == 3) for (k in 0..2) lat += Lat(f, f.pts[k], listOf(f.pts[(k + 1) % 3], f.pts[(k + 2) % 3]))
            if (m == 4) for (k in 0..1) { // 辺 k と k+2 が側稜
                val a = f.pts[k]; val b = f.pts[k + 1]; val c = f.pts[k + 2]; val e = f.pts[(k + 3) % 4]
                val u = ScanSurf.unit(sub(b, a)); val v = ScanSurf.unit(sub(c, e)); val g = dot(u, v); if (g > 0.99 || g < 0.2) continue // 8°〜78°
                val w = sub(e, a); val den = 1 - g * g; val s = (dot(w, u) - g * dot(w, v)) / den
                val x = DoubleArray(3) { a[it] + s * u[it] }
                lat += if (s > 0) Lat(f, x, listOf(a, e)) else Lat(f, x, listOf(b, c))
            }
        }
        val out = ArrayList<Axis>()
        val used = HashSet<ScanFace.Face>()
        fun group(l: Lat): List<Lat> { val h = len(sub(l.apex, l.base[0])); return lat.filter { len(sub(it.apex, l.apex)) < max(0.006, 0.1 * h) } }
        for (l in lat.sortedByDescending { l -> group(l).map { it.f }.distinct().size }) {
            val h = len(sub(l.apex, l.base[0])); val g = group(l); if (g.count { it.f in used } * 2 > g.size) continue
            if (g.map { it.f }.distinct().size < 2 || g.none { abs(dot(it.f.n, l.f.n)) < 0.97 }) continue
            val apex = DoubleArray(3) { k -> g.sumOf { it.apex[k] } / g.size }; val base = g.flatMap { it.base }
            val corners = ArrayList<DoubleArray>(); for (p in base) if (corners.none { len(sub(it, p)) < 0.01 }) corners += p
            var c = DoubleArray(3) { k -> corners.sumOf { it[k] } / corners.size }
            // 底の面が見えていれば、その中心（側面が片側だけでも偏らない）
            faces.filter { f -> g.none { it.f === f } && corners.count { p -> abs(f.dist(p[0], p[1], p[2])) < 0.01 } >= corners.size - 1 && abs(f.dist(apex[0], apex[1], apex[2])) > 0.3 * h }.maxByOrNull { it.area }?.let { c = it.o }
            val d = sub(apex, c); val hh = len(d); if (hh < 0.01) continue
            used += g.map { it.f }
            out += Axis(Kind.PYRAMID, c, ScanSurf.unit(d), 0.0, hh, emptyList(), g.size, g.sumOf { it.f.area } * 1e4)
        }
        return out.take(3)
    }

    // ---------------------------------------------------------------- 回転体

    private fun revolved(faces: List<ScanFace.Face>, circles: List<Circle>): List<Axis> {
        // 面に載った円は、向きを面にそろえる（正面に近い円ほど楕円の傾きは決まらない。面の向きは長い稜で決まる）
        val cs = circles.map { c ->
            val f = faces.filter { abs(it.dist(c.c[0], c.c[1], c.c[2])) < 0.012 + 0.1 * c.r && it.covers(c.c[0], c.c[1], c.c[2]) && abs(dot(it.n, c.n)) > 0.8 }.maxByOrNull { it.area }
            Circle(c.c, f?.n ?: c.n, c.r, c.w * (if (f != null) 2 else 1), f != null)
        }.sortedByDescending { it.w * sqrt(it.r / 0.02) }
            .filter { it.w >= MIN_W }
        val left = cs.toMutableList(); val out = ArrayList<Axis>()
        while (left.isNotEmpty()) {
            val s = left[0]; var o = s.c; var d = s.n; var g = listOf(s)
            fun on(o: DoubleArray, d: DoubleArray) = left.filter { c -> val v = sub(c.c, o); val k = dot(v, d); abs(dot(c.n, d)) > 0.94 && sqrt(max(0.0, dot(v, v) - k * k)) < max(0.004, 0.25 * min(c.r, s.r)) }
            // 面に載っていない円（缶・びん・円錐の縁）は、離れた円の中心を結ぶ向きも試し、いちばん多く並ぶ向きを取る
            if (!s.onFace) (left.filter { !it.onFace && len(sub(it.c, s.c)) > max(0.01, 0.5 * max(it.r, s.r)) }.map { ScanSurf.unit(sub(it.c, s.c)) }.filter { abs(dot(it, s.n)) > 0.96 } + s.n).maxByOrNull { on(o, it).sumOf { c -> c.w } }?.let { d = it }
            repeat(3) {
                g = on(o, d)
                if (g.isEmpty()) g = listOf(s)
                val w = g.sumOf { it.w }; o = DoubleArray(3) { k -> g.sumOf { it.w * it.c[k] } / w }
                val m = DoubleArray(3); for (c in g) { val sg = if (dot(c.n, d) < 0) -1 else 1; for (k in 0..2) m[k] += sg * c.w * c.n[k] }; d = ScanSurf.unit(m)
                // 円が軸に沿って離れていれば、中心を結ぶ向きの方が確か
                val a = g.minByOrNull { dot(sub(it.c, o), d) }!!; val b = g.maxByOrNull { dot(sub(it.c, o), d) }!!; val v = sub(b.c, a.c)
                if (len(v) > 2 * max(a.r, b.r) && abs(dot(ScanSurf.unit(v), d)) > 0.94) d = ScanSurf.unit(v)
            }
            left.removeAll(g.toSet()); left.remove(s)
            // 大きさ・位置の近い円は 1 つの輪に
            val rings = ArrayList<DoubleArray>()   // 位置, 半径, 重み
            for (c in g) { val t = dot(sub(c.c, o), d); val q = rings.firstOrNull { abs(it[1] - c.r) < 0.12 * c.r && abs(it[0] - t) < max(0.006, 0.15 * c.r) }
                if (q == null) rings += doubleArrayOf(t, c.r, c.w) else { for ((k, x) in listOf(t, c.r).withIndex()) q[k] += (x - q[k]) * c.w / (q[2] + c.w); q[2] += c.w } }
            rings.sortBy { it[0] }
            val span = rings.last()[0] - rings[0][0]; val rm = rings.maxOf { it[1] }
            val slope = if (span > 1e-6) (rings.last()[1] - rings[0][1]) / span else 0.0
            val lin = rings.all { abs(rings[0][1] + slope * (it[0] - rings[0][0]) - it[1]) < 0.06 * rm }
            // 円柱・円錐と呼ぶのは、離れた 2 つ以上の輪が 1 本の母線で説明できるときだけ
            val kind = if (span > max(0.012, 0.5 * rm) && lin && rings.all { it[2] > 0.25 * rings.maxOf { r -> r[2] } }) (if (abs(slope) < 0.05) Kind.CYLINDER else if (abs(slope) < 4) Kind.CONE else Kind.REVOLVED) else Kind.REVOLVED
            if (g.sumOf { it.w } < 2 * MIN_W) continue
            out += Axis(kind, o, d, min(rings[0][0], -0.6 * rm), max(rings.last()[0], 0.6 * rm), rings, g.size, g.sumOf { it.w })
        }
        // より確かな円の中に中心がある、同じ大きさ以下の円（ずれた像・映り込み・網の模様に多い）は別の軸としない
        return out.filterNot { a -> out.any { b -> b !== a && b.weight > a.weight && abs(dot(a.d, b.d)) > 0.94 && a.rings.maxOf { it[1] } < 1.3 * b.rings.maxOf { it[1] } && b.off(a.o) < 0.9 * b.rings.maxOf { it[1] } && abs(dot(sub(a.o, b.o), b.d)) < 0.03 } }
            .sortedByDescending { it.weight }.take(8)
    }
}
