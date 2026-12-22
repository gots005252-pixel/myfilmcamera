package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 撮影中の直線・円弧の積み上げ（アンカー基準の 3D）。検出の専用スレッドだけから呼ぶ。
 * v0.96.0：
 *  - 位置は多視点の交会（視線・視面の最小二乗）で決める。粗い深度は最初の仮の位置と、隠れているかの判断だけに使う
 *  - 照合は「3D の位置をいまのコマに写した画素の位置」で行う（深度のばらつきで別の部品と数えない）
 *  - 画角の外・陰にある間は何もしない（回数も位置も残る）。見えるはずなのに見つからないことが続いた未確定の候補だけ捨てる
 *  - 円は閉じていなくてよい。見えた範囲（32 等分）を向きの違うコマから足し合わせる
 */
class ScanLiveMap {
    /** そのコマの姿勢・内部の値・深度 [m]（空でもよい）。uv は画像の画素 → 深度の画像（0〜1）の一次変換 [u0 v0 dux dvx duy dvy] */
    class View(val pose: Pose, val k: Intrinsics, val depth: FloatArray, val dw: Int, val dh: Int, val uv: FloatArray)

    /** 1 コマの検出（ScanLive） */
    class Result(val ts: Long, val lines: FloatArray, val ellipses: FloatArray, val arcs: IntArray, val ms: Long)
    // ellipses：1 個 5 値（cx, cy, 長半径, 短半径, 角度°）。arcs：見えた範囲（楕円の媒介変数の角を 32 等分したビット）

    private class Track(val c: DoubleArray) {
        var hits = 0; var miss = 0; var seenNs = 0L
        val nn = DoubleArray(9); val b = DoubleArray(3); var s = 0.0; var w = 0.0   // 正規方程式：Σnnᵀ、Σn(n·o)、Σ(n·o)²、重み
        var solved = false; var rms = 9.0
        val apart = HashMap<Track, Int>()   // 同じコマで別々の線として見えた回数（近くても別の稜）
        // v0.101.0：見えるはずのコマで実際に見つかった割合（直近 約 20 コマの平均）。前に何回見えたかによらず、間違いなら消える
        var rate = 1.0
        /** 直近の検出の両端（直線上の 3D の点、2 点ずつ）。何度も見えた区間だけを線の長さにする */
        val obs = ArrayDeque<DoubleArray>()
        // 直線：両端（c は中点）
        val p = DoubleArray(3); val q = DoubleArray(3)
        // 円：半径、向きの 2 つの仮説（楕円の傾きは鏡写しの 2 通り）とその食い違いの平均 [°]、見えた範囲
        var radius = 0.0
        val hyp = arrayOf(DoubleArray(3), DoubleArray(3)); val bad = DoubleArray(2); val seen = IntArray(2)
        val pick get() = if (bad[0] <= bad[1]) 0 else 1

        fun decay() { val f = if (w > 40) 40 / w else 1.0; for (i in 0..8) nn[i] *= f; for (i in 0..2) b[i] *= f; s *= f; w *= f }
        /** 交会。視線の広がりが足りなければ false（c は変えない）。line なら向きの自由度を残して解く */
        fun solve(): Boolean {
            val (e, _) = ScanBA.jacobiEigen(nn, 3); val o = e.sorted()
            return o[0] / w > MIN_SPREAD
        }
    }

    private val lines = ArrayList<Track>()
    private val arcs = ArrayList<Track>()
    private class Held(var f: ScanFace.Face) { var hits = 1; var miss = 0; var fresh = true }
    private val held = ArrayList<Held>()
    var noDepth = 0; private set
    var outside = 0; private set

    fun reset() { lines.clear(); arcs.clear(); held.clear(); noDepth = 0; outside = 0 }

    private fun depthAt(v: View, x: Float, y: Float): Float {
        if (v.depth.isEmpty()) return 0f
        val a = x / v.k.width; val b = y / v.k.height
        val du = ((v.uv[0] + a * v.uv[2] + b * v.uv[4]) * v.dw).toInt(); val dv = ((v.uv[1] + a * v.uv[3] + b * v.uv[5]) * v.dh).toInt()
        if (du < 0 || dv < 0 || du >= v.dw || dv >= v.dh) return 0f
        val z = v.depth[dv * v.dw + du]
        return if (z in 0.1f..2f) z else 0f
    }

    private fun median(z: List<Float>): Float = if (z.isEmpty()) 0f else z.sorted()[z.size / 2]
    private fun near(v: View, x: Float, y: Float) = median((-1..1).flatMap { dy -> (-1..1).map { dx -> depthAt(v, x + dx * 6, y + dy * 6) } }.filter { it > 0f })

    private val f3 = FloatArray(3)
    private fun world(v: View, x: Double, y: Double, z: Double): DoubleArray {
        v.pose.toWorld(((x - v.k.cx) / v.k.fx * z).toFloat(), ((y - v.k.cy) / v.k.fy * z).toFloat(), z.toFloat(), f3); return DoubleArray(3) { f3[it].toDouble() }
    }
    private fun ray(v: View, x: Double, y: Double): DoubleArray { val w = world(v, x, y, 1.0); return ScanSurf.unit(DoubleArray(3) { w[it] - v.pose.t[it] }) }
    /** 画素 x・y と奥行き z。カメラの後ろなら null */
    private fun proj(v: View, c: DoubleArray): DoubleArray? {
        v.pose.toCam(c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), f3); if (f3[2] < 0.05f) return null
        return doubleArrayOf((f3[0] / f3[2] * v.k.fx + v.k.cx).toDouble(), (f3[1] / f3[2] * v.k.fy + v.k.cy).toDouble(), f3[2].toDouble())
    }
    private fun dotD(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun dist(a: DoubleArray, b: DoubleArray) = sqrt((0..2).sumOf { (a[it] - b[it]) * (a[it] - b[it]) })

    /** 範囲の箱（底の中心 bottom、一辺 size）の中か（背景を捨てる。余裕 1 cm。まだ粗い位置のうちは 4 cm） */
    private fun inside(p: DoubleArray, bottom: FloatArray, size: Float, m: Double): Boolean {
        val h = size / 2 + m
        return abs(p[0] - bottom[0]) <= h && abs(p[2] - bottom[2]) <= h && p[1] >= bottom[1] - m && p[1] <= bottom[1] + size + m
    }

    private fun addLine(t: Track, v: View, x0: Double, y0: Double, x1: Double, y1: Double) {
        val r0 = ray(v, x0, y0); val r1 = ray(v, x1, y1); val n = ScanSurf.unit(ScanSurf.crossD(r0, r1))
        val o = DoubleArray(3) { v.pose.t[it].toDouble() }; val d = dotD(n, o)
        t.decay(); for (r in 0..2) { for (c in 0..2) t.nn[r * 3 + c] += n[r] * n[c]; t.b[r] += n[r] * d }; t.s += d * d; t.w += 1.0
        val (e, ev) = ScanBA.jacobiEigen(t.nn, 3); val ord = (0..2).sortedBy { e[it] }
        if (e[ord[1]] / t.w < MIN_SPREAD) return   // 視面がまだほぼ 1 枚
        val dir = ScanSurf.unit(DoubleArray(3) { ev[it * 3 + ord[0]] })
        // 向き dir に垂直な位置だけ交会で決める（dir の方向は今の中点のまま）
        val a = t.nn.copyOf(); val b = t.b.copyOf(); val k = dotD(dir, t.c)
        for (r in 0..2) { for (c in 0..2) a[r * 3 + c] += t.w * dir[r] * dir[c]; b[r] += t.w * dir[r] * k }
        val x = ScanBA.solve(a, b, 3) ?: return
        if (dist(x, t.c) > 0.08 && t.solved) return
        // いまの両端の視線にいちばん近い直線上の点
        fun along(r: DoubleArray): Double { val m = dotD(dir, r); val g = DoubleArray(3) { o[it] - x[it] }; val den = 1 - m * m; return if (den < 0.01) Double.NaN else (dotD(g, dir) - m * dotD(g, r)) / den }
        // v0.101.0：以前は見えた端の最小〜最大で、1 回の取り違え・床の板目で伸びたまま戻らなかった。直近の検出を重ね、よく見えた区間だけにする
        val s0 = along(r0); val s1 = along(r1)
        if (!s0.isNaN() && !s1.isNaN()) { t.obs.addLast(DoubleArray(6) { x[it % 3] + (if (it < 3) s0 else s1) * dir[it % 3] }); if (t.obs.size > MAX_OBS) t.obs.removeFirst() }
        if (t.obs.isEmpty()) return
        val iv = t.obs.map { e -> val u = (0..2).sumOf { (e[it] - x[it]) * dir[it] }; val w = (0..2).sumOf { (e[3 + it] - x[it]) * dir[it] }; doubleArrayOf(min(u, w), max(u, w)) }
        val (lo, hi) = support(iv)
        for (i in 0..2) { t.p[i] = x[i] + lo * dir[i]; t.q[i] = x[i] + hi * dir[i]; t.c[i] = (t.p[i] + t.q[i]) / 2 }
        t.solved = true
        t.rms = sqrt(max(0.0, (quad(t.nn, x) - 2 * dotD(x, t.b) + t.s) / t.w))
    }

    /** 区間の重なりがいちばん多い所から、その SUPPORT 倍以上（2 回以上）重なっている範囲まで広げた区間 */
    private fun support(iv: List<DoubleArray>): Pair<Double, Double> {
        val at = iv.flatMap { listOf(it[0], it[1]) }.sorted(); val n = at.size - 1
        val cnt = IntArray(n) { k -> val m = (at[k] + at[k + 1]) / 2; iv.count { it[0] <= m && m <= it[1] } }
        var b = 0; for (k in 1 until n) if (cnt[k] > cnt[b]) b = k
        val need = max(min(2, cnt[b]).toDouble(), SUPPORT * cnt[b]); var i = b; var j = b
        while (i > 0 && (cnt[i - 1] >= need || at[i] - at[i - 1] < 1e-9)) i--
        while (j < n - 1 && (cnt[j + 1] >= need || at[j + 2] - at[j + 1] < 1e-9)) j++
        return at[i] to at[j + 1]
    }

    private fun quad(a: DoubleArray, x: DoubleArray): Double { var s = 0.0; for (r in 0..2) for (c in 0..2) s += x[r] * a[r * 3 + c] * x[c]; return s }

    private fun addArc(t: Track, v: View, e: FloatArray, i: Int, mask: Int) {
        val cx = e[i].toDouble(); val cy = e[i + 1].toDouble(); val a = e[i + 2].toDouble(); val b = e[i + 3].toDouble(); val th = Math.toRadians(e[i + 4].toDouble())
        val r = ray(v, cx, cy); val o = DoubleArray(3) { v.pose.t[it].toDouble() }
        t.decay()
        val ro = dotD(r, o)
        for (k in 0..2) { for (c in 0..2) t.nn[k * 3 + c] += (if (k == c) 1.0 else 0.0) - r[k] * r[c]; t.b[k] += o[k] - r[k] * ro }
        t.s += dotD(o, o) - ro * ro; t.w += 1.0
        if (t.solve()) ScanBA.solve(t.nn, t.b, 3)?.let { x ->
            if (!t.solved || dist(x, t.c) < 0.08) {
                x.copyInto(t.c); t.solved = true
                t.rms = sqrt(max(0.0, (quad(t.nn, x) - 2 * dotD(x, t.b) + t.s) / t.w))
            }
        }
        val z = proj(v, t.c)?.get(2) ?: return
        val rad = a * z / v.k.fx; t.radius += (rad - t.radius) / min(t.hits + 1, 20)
        // 円の向き：長軸のまわりに ±acos(短/長) 傾けた 2 通り
        val m0 = world(v, cx, cy, 1.0); val m1 = world(v, cx + 100 * cos(th), cy + 100 * sin(th), 1.0)
        val mj = DoubleArray(3) { m1[it] - m0[it] }.let { d -> val k = dotD(d, r); ScanSurf.unit(DoubleArray(3) { d[it] - k * r[it] }) }
        val mi = ScanSurf.crossD(r, mj); val tilt = acos((b / a).coerceIn(0.0, 1.0))
        val cand = Array(2) { s -> val g = if (s == 0) tilt else -tilt; ScanSurf.unit(DoubleArray(3) { -cos(g) * r[it] + sin(g) * mi[it] }) }
        for (h in 0..1) {
            if (t.hits == 0) { cand[h].copyInto(t.hyp[h]); continue }
            val d = cand.maxByOrNull { dotD(it, t.hyp[h]) }!!; val ang = Math.toDegrees(acos(dotD(d, t.hyp[h]).coerceIn(-1.0, 1.0)))
            val w = 1.0 / min(t.hits + 1, 20)
            t.bad[h] += w * (ang - t.bad[h]); ScanSurf.unit(DoubleArray(3) { t.hyp[h][it] + w * (d[it] - t.hyp[h][it]) }).copyInto(t.hyp[h])
        }
        // 見えた弧を円の面に写して、見えた範囲に足す
        for (h in 0..1) { val (ex, ey) = basis(t.hyp[h])
            for (j in 0 until SEG) if (mask ushr j and 1 == 1) {
                val g = (j + 0.5) * 2 * PI / SEG; val u = a * cos(g); val w = b * sin(g)
                val q = ray(v, cx + u * cos(th) - w * sin(th), cy + u * sin(th) + w * cos(th)); val den = dotD(q, t.hyp[h]); if (abs(den) < 0.1) continue
                val s = dotD(DoubleArray(3) { t.c[it] - o[it] }, t.hyp[h]) / den
                val d = DoubleArray(3) { o[it] + s * q[it] - t.c[it] }
                t.seen[h] = t.seen[h] or (1 shl Math.floorMod((atan2(dotD(d, ey), dotD(d, ex)) / (2 * PI) * SEG).let { Math.floor(it).toInt() }, SEG))
            } }
    }

    private fun basis(n: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val t = if (abs(n[1]) < 0.7) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0)
        val ex = ScanSurf.unit(ScanSurf.crossD(t, n)); return ex to ScanSurf.crossD(n, ex)
    }

    fun add(r: Result, v: View, bottom: FloatArray, size: Float) {
        val px = v.k.width / 1920.0; val ns = r.ts
        for (i in 0 until r.ellipses.size / 5) {
            val cx = r.ellipses[i * 5]; val cy = r.ellipses[i * 5 + 1]; val a = r.ellipses[i * 5 + 2]
            var best: Track? = null; var bd = 1.0
            for (t in arcs) {
                if (t.seenNs == ns) continue
                val p = proj(v, t.c) ?: continue
                val d = hypot(p[0] - cx, p[1] - cy) / ((if (t.solved) 25 else 45) * px)
                val dr = abs(a * p[2] / v.k.fx / t.radius - 1) / (if (t.solved) 0.12 else 0.25)
                if (d < 1 && dr < 1 && (d + dr) / 2 < bd) { bd = (d + dr) / 2; best = t }
            }
            if (best == null) {
                val th = Math.toRadians(r.ellipses[i * 5 + 4].toDouble()); val b = r.ellipses[i * 5 + 3]
                val z = median((0 until SEG).filter { r.arcs[i] ushr it and 1 == 1 }.map { j -> val g = (j + 0.5) * 2 * PI / SEG
                    depthAt(v, (cx + a * cos(g) * cos(th) - b * sin(g) * sin(th)).toFloat(), (cy + a * cos(g) * sin(th) + b * sin(g) * cos(th)).toFloat()) }.filter { it > 0f })
                if (z == 0f) { noDepth++; continue }
                val c = world(v, cx.toDouble(), cy.toDouble(), z.toDouble())
                if (!inside(c, bottom, size, 0.04)) { outside++; continue }
                best = Track(c).also { it.radius = (a * z / v.k.fx).toDouble(); arcs += it }
            }
            addArc(best, v, r.ellipses, i * 5, r.arcs[i]); best.hits++; best.miss = 0; best.seenNs = ns
        }
        // v0.99.0：直線は、近い平行線（鉛筆の稜など）を取り違えないように照合する。許すずれは同じコマの隣の線との間隔の半分までにし、
        // 組み合わせはコマ全体で合う順に決める（検出の並び順で隣の線を取らない）
        val nl = r.lines.size / 4
        val segs = Array(nl) { i -> DoubleArray(4) { r.lines[i * 4 + it].toDouble() } }
        fun seg(i: Int) = segs[i]
        /** 線分 (p, q) と検出 d の、重なりの真ん中での垂直の距離 [画素]。向き・重なりが合わなければ null */
        fun gap(px0: Double, py0: Double, qx: Double, qy: Double, d: DoubleArray): Double? {
            val len = hypot(d[2] - d[0], d[3] - d[1]); val ux = (d[2] - d[0]) / len; val uy = (d[3] - d[1]) / len
            val lt = hypot(qx - px0, qy - py0); if (lt < 1 || len < 1) return null
            if (abs((qx - px0) * uy - (qy - py0) * ux) / lt > 0.1) return null
            val tp = (px0 - d[0]) * ux + (py0 - d[1]) * uy; val tq = (qx - d[0]) * ux + (qy - d[1]) * uy
            val lo = max(0.0, min(tp, tq)); val hi = min(len, max(tp, tq)); if (hi - lo < 0.3 * min(len, lt)) return null
            val f = ((lo + hi) / 2 - tp) / (tq - tp + 1e-9)
            return abs(-(px0 + f * (qx - px0) - d[0]) * uy + (py0 + f * (qy - py0) - d[1]) * ux)
        }
        val sep = DoubleArray(nl) { i -> val d = seg(i); (0 until nl).mapNotNull { j -> if (j == i) null else seg(j).let { e -> gap(e[0], e[1], e[2], e[3], d) }?.takeIf { it > SAME_EDGE * px } }.minOrNull() ?: 1e9 }
        class Pair3(val i: Int, val t: Track, val cost: Double)
        val cand = ArrayList<Pair3>()
        for (t in lines) {
            val p = proj(v, t.p) ?: continue; val q = proj(v, t.q) ?: continue
            for (i in 0 until nl) {
                val g = gap(p[0], p[1], q[0], q[1], seg(i)) ?: continue
                val gate = max(SAME_EDGE * px, min((if (t.solved) 10 else 30) * px, 0.5 * sep[i]))
                if (g < gate) cand += Pair3(i, t, g / gate)
            }
        }
        val got = arrayOfNulls<Track>(nl)
        for (c in cand.sortedBy { it.cost }) if (got[c.i] == null && c.t.seenNs != ns) { got[c.i] = c.t; c.t.seenNs = ns }
        for (i in 0 until nl) {
            val (x0, y0, x1, y1) = seg(i)
            var best = got[i]
            if (best == null) {
                val z0 = near(v, x0.toFloat(), y0.toFloat()); val z1 = near(v, x1.toFloat(), y1.toFloat())
                if (z0 == 0f || z1 == 0f) { noDepth++; continue }
                val p = world(v, x0, y0, z0.toDouble()); val q = world(v, x1, y1, z1.toDouble()); val c = DoubleArray(3) { (p[it] + q[it]) / 2 }
                if (!inside(c, bottom, size, 0.04)) { outside++; continue }
                best = Track(c).also { p.copyInto(it.p); q.copyInto(it.q); lines += it }
            }
            addLine(best, v, x0, y0, x1, y1); best.hits++; best.miss = 0; best.seenNs = ns
            got[i] = best
        }
        for (i in 0 until nl) for (j in i + 1 until nl) {
            val a = got[i] ?: continue; val b = got[j] ?: continue
            val d = seg(i); val e = seg(j); val g = gap(e[0], e[1], e[2], e[3], d) ?: continue
            if (a !== b && g > SAME_EDGE * px && g < 80 * px) { a.apart.merge(b, 1, Int::plus); b.apart.merge(a, 1, Int::plus) }
        }
        val alive = lines.size
        for (list in listOf(lines, arcs)) {
            for (t in list) if (t.seenNs == ns) t.rate += 0.05 * (1 - t.rate) else if (visible(t, v) == true) { t.miss++; t.rate -= 0.05 * t.rate }
            // v0.101.0：確定済みでも、見えるはずなのに最近ほとんど見つからないものは、間違い・ずれた像とみなして捨てる（以前は回数の貯金で残り続けた）
            list.removeAll { (!ok(it, bottom, size) && it.miss > 25 && it.miss > 3 * it.hits) || it.rate < MIN_RATE }
            if (list.size > MAX_TRACKS) { val keep = list.sortedByDescending { it.hits * 1000 - it.miss }.take(MAX_TRACKS * 3 / 4); list.clear(); list += keep }
        }
        // v0.100.0：捨てた線の記録を apart から外す（残すと撮影中ずっと溜まり続ける）
        if (lines.size != alive) { val live = lines.toHashSet(); for (t in lines) t.apart.keys.retainAll(live) }
    }

    /** いまの画角の中で、手前の物に隠れていないか。深度がなくて分からないときは null */
    private fun visible(t: Track, v: View): Boolean? {
        val p = proj(v, t.c) ?: return false
        if (p[0] < 0 || p[1] < 0 || p[0] >= v.k.width || p[1] >= v.k.height) return false
        val z = near(v, p[0].toFloat(), p[1].toFloat()); if (z == 0f) return null
        return z > p[2] - 0.03
    }

    private fun ok(t: Track, bottom: FloatArray, size: Float, confirm: Int = CONFIRM) = t.hits >= confirm && t.solved && t.rms < MAX_RMS && inside(t.c, bottom, size, 0.01) &&
        (t.radius == 0.0 || (t.bad[t.pick] < 20 && Integer.bitCount(t.seen[t.pick]) >= 8))

    /** 表示する線分（1 本 6 値、アンカー基準）。確定したもののうち、いま隠れていないもの。ほぼ重なる線は 1 本に */
    class Shown(val lines: FloatArray, val arcs: FloatArray, val faces: List<ScanFace.Face>, val circles: List<DoubleArray>, val axes: List<ScanAxis.Axis>, val bends: List<ScanSpine.Spine>)

    fun shown(v: View, bottom: FloatArray, size: Float): Shown {
        fun pick(list: List<Track>, n: Int, first: (Track) -> Double, same: (Track, Track) -> Boolean): List<Track> {
            val out = ArrayList<Track>()
            for (t in list.filter { ok(it, bottom, size) }.sortedByDescending(first)) { if (out.size >= n) break; if (out.none { same(it, t) }) out += t } // v0.97.0：隠れたものも返し、描くときに点線にする
            return out
        }
        val fy = floorY(bottom)
        fun onFloor(t: Track) = abs(t.p[1] - fy) < FLOOR_M && abs(t.q[1] - fy) < FLOOR_M
        val all = lines.filter { ok(it, bottom, size, 3) && // 面は輪がそろうことが確かめになるので、まだ回数の少ない線からも探す
             dist(it.p, it.q) > 0.008 }.sortedByDescending { it.hits }.take(120)
        // 床（板目など）の上だけにある面は数えない
        val faces = ScanFace.find(all.map { ScanFace.Seg(it.p, it.q) }).filterNot { f -> f.segs.all { onFloor(all[it]) } || f.pts.any { !inside(it, bottom, size, 0.02) } }
        // 続けて FACE_CONFIRM 回見つかった面だけ出す（線の組み合わせの偶然を避ける）。見つからなくても少しの間は残す
        for (h in held) h.fresh = false
        for (f in faces) {
            val h = held.firstOrNull { !it.fresh && abs(dotD(it.f.n, f.n)) > 0.95 && abs(it.f.dist(f.o[0], f.o[1], f.o[2])) < 0.01 && (it.f.covers(f.o[0], f.o[1], f.o[2]) || f.covers(it.f.o[0], it.f.o[1], it.f.o[2])) }
            if (h == null) held += Held(f) else { h.f = f; h.hits++; h.miss = 0; h.fresh = true }
        }
        held.removeAll { !it.fresh && ++it.miss > (if (it.hits >= FACE_CONFIRM) 12 else 2) }
        val used = faces.flatMap { it.segs }.map { all[it] }.toHashSet()
        // v0.101.0：床の模様の線は出さない（物の下の縁のように、面の辺になっているものは出す）
        val ls = pick(lines.filter { it in used || !onFloor(it) }, MAX_SHOWN, { it.hits * it.rate + (if (it in used) 1e6 else 0.0) }) { a, b ->
            val d = ScanSurf.unit(DoubleArray(3) { a.q[it] - a.p[it] }); val e = ScanSurf.unit(DoubleArray(3) { b.q[it] - b.p[it] })
            val g = DoubleArray(3) { b.c[it] - a.c[it] }; val s = dotD(g, d)
            (a.apart[b] ?: 0) < 3 && abs(dotD(d, e)) > 0.99 && abs(s) < dist(a.p, a.q) / 2 && sqrt(max(0.0, dotD(g, g) - s * s)) < 0.006
        }
        val cs = pick(arcs.filter { abs(it.c[1] - fy) > FLOOR_M }, 25, { it.hits * it.rate }) { a, b ->
            // 同じ円の像、または大きさの近い円が半分以上重なるもの（位置のずれで二重になった像）は 1 つに
            abs(a.radius - b.radius) < 0.1 * a.radius && dist(a.c, b.c) < 0.006 || abs(a.radius - b.radius) < 0.3 * a.radius && dist(a.c, b.c) < 0.8 * a.radius
        }
        val fl = FloatList(); for (t in ls) clip(t.p, t.q, bottom, size)?.let { (p, q) -> fl.add(p[0].toFloat(), p[1].toFloat(), p[2].toFloat()); fl.add(q[0].toFloat(), q[1].toFloat(), q[2].toFloat()) }
        val fa = FloatList()
        for (t in cs) { val (ex, ey) = basis(t.hyp[t.pick])
            for (j in 0 until SEG) if (t.seen[t.pick] ushr j and 1 == 1) for (e in 0..1) { val g = (j + e) * 2 * PI / SEG
                val x = DoubleArray(3) { t.c[it] + t.radius * (cos(g) * ex[it] + sin(g) * ey[it]) }; fa.add(x[0].toFloat(), x[1].toFloat(), x[2].toFloat()) } }
        val sure = held.filter { it.hits >= FACE_CONFIRM }.map { it.f }
        // v0.104.0：同じ範囲にだけ見えている 2 本の弧（曲がった棒・板の縁）は、真ん中を通る円弧の軸にする
        val bends = ScanSpine.fromArcs(arcs.filter { ok(it, bottom, size) && it.bad[it.pick] < 12 && abs(it.c[1] - fy) > FLOOR_M }.map { t -> val (ex, ey) = basis(t.hyp[t.pick])
            ScanSpine.ArcEdge(t.c, t.hyp[t.pick], t.radius, (0 until SEG).filter { t.seen[t.pick] ushr it and 1 == 1 }.map { j -> val g = (j + 0.5) * 2 * PI / SEG; DoubleArray(3) { t.c[it] + t.radius * (cos(g) * ex[it] + sin(g) * ey[it]) } },
                Integer.bitCount(t.seen[t.pick]) / SEG.toDouble(), t.hits * t.rate) })
        val axes = ScanAxis.find(all.filterNot { onFloor(it) && it !in used }.map { ScanFace.Seg(it.p, it.q) }, sure, arcs.filter { ok(it, bottom, size) && it.bad[it.pick] < 12 && abs(it.c[1] - fy) > FLOOR_M }.map { ScanAxis.Circle(it.c, it.hyp[it.pick], it.radius, it.hits * it.rate) })
        return Shown(fl.toArray(), fa.toArray(), sure, cs.map { doubleArrayOf(it.c[0], it.c[1], it.c[2], it.radius) }, axes, bends)
    }

    /** 線分を範囲の箱で切る。箱の外なら null */
    private fun clip(p: DoubleArray, q: DoubleArray, bottom: FloatArray, size: Float): Pair<DoubleArray, DoubleArray>? {
        var a = 0.0; var b = 1.0
        for (k in 0..2) {
            val lo = if (k == 1) bottom[1].toDouble() else bottom[k] - size / 2.0; val hi = lo + size; val d = q[k] - p[k]
            if (abs(d) < 1e-9) { if (p[k] < lo || p[k] > hi) return null; continue }
            val u = (lo - p[k]) / d; val v = (hi - p[k]) / d; a = max(a, min(u, v)); b = min(b, max(u, v))
        }
        return if (b <= a) null else DoubleArray(3) { p[it] + a * (q[it] - p[it]) } to DoubleArray(3) { p[it] + b * (q[it] - p[it]) }
    }

    /** 床の高さ：箱の底の近く（±6 cm）にある水平な線がいちばん集まる高さ（ARCore の床は 3 cm ほどずれることがある）。線が少なければ箱の底 */
    private fun floorY(bottom: FloatArray): Double {
        val h = lines.filter { it.solved && it.hits >= CONFIRM && abs(it.p[1] - it.q[1]) < 0.05 * dist(it.p, it.q) && abs(it.c[1] - bottom[1]) < 0.06 }.map { it.c[1] to dist(it.p, it.q) }
        if (h.size < 4) return bottom[1].toDouble()
        val y = h.maxByOrNull { a -> h.filter { abs(it.first - a.first) < 0.004 }.sumOf { it.second } }!!.first
        return h.map { it.first }.filter { abs(it - y) < 0.004 }.average()
    }

    /** 記録用：直線の候補・確定、円弧の候補・確定、深度なし、箱の外 */
    fun stats(bottom: FloatArray, size: Float) = "${lines.size} ${lines.count { ok(it, bottom, size) }} ${arcs.size} ${arcs.count { ok(it, bottom, size) }} $noDepth $outside"

    /** 確定した円の中心・半径・向き（確かめ用） */
    internal fun circles(bottom: FloatArray, size: Float) = arcs.filter { ok(it, bottom, size) }.map { doubleArrayOf(it.c[0], it.c[1], it.c[2], it.radius, it.hits.toDouble(), it.hyp[it.pick][0], it.hyp[it.pick][1], it.hyp[it.pick][2], it.rms, it.rate, it.bad[it.pick], Integer.bitCount(it.seen[it.pick]).toDouble()) }
    internal fun segments(bottom: FloatArray, size: Float) = lines.filter { ok(it, bottom, size) }.map { it.p + it.q + doubleArrayOf(it.hits.toDouble()) }

    companion object {
        /** 点（アンカー基準）が、そのコマの深度で手前の物に隠れているか。画角の外・深度なしは隠れていない扱い */
        fun occluded(v: View, x: Float, y: Float, z: Float, tmp: FloatArray): Boolean {
            if (v.depth.isEmpty()) return false
            v.pose.toCam(x, y, z, tmp); if (tmp[2] < 0.05f) return false
            val a = (tmp[0] / tmp[2] * v.k.fx + v.k.cx) / v.k.width; val b = (tmp[1] / tmp[2] * v.k.fy + v.k.cy) / v.k.height
            if (a < 0f || b < 0f || a >= 1f || b >= 1f) return false
            val du = ((v.uv[0] + a * v.uv[2] + b * v.uv[4]) * v.dw).toInt(); val dv = ((v.uv[1] + a * v.uv[3] + b * v.uv[5]) * v.dh).toInt()
            if (du < 0 || dv < 0 || du >= v.dw || dv >= v.dh) return false
            val d = v.depth[dv * v.dw + du]
            return d > 0.1f && d < tmp[2] - HIDE_MARGIN
        }
        const val HIDE_MARGIN = 0.025f   // 深度の誤差より大きく、物の表と裏の差より小さく [m]
        const val DASH = 0.004f          // 点線の 1 こま [m]
        const val CONFIRM = 5
        const val MAX_OBS = 24           // 線の長さを決めるのに使う直近の検出の数
        const val SUPPORT = 0.3          // いちばん重なった所のこの割合以上見えた区間までを線とする
        const val MIN_RATE = 0.15        // 見えるはずのコマで見つかる割合がこれを切ったら捨てる
        const val FLOOR_M = 0.012        // 床の線とみなす高さの幅 [m]
        const val MAX_SHOWN = 45
        const val FACE_CONFIRM = 3
        const val SAME_EDGE = 5.0       // これより近い 2 本は同じ縁の二重検出とみなす [横 1920 の画素]
        const val SEG = 32
        const val MIN_SPREAD = 0.002      // 視線の広がり（標準偏差 約 2.5°）
        const val MAX_RMS = 0.004         // 交会の残り [m]
        const val MAX_TRACKS = 500
    }
}
