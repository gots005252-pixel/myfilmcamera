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
        var hits = 0; var miss = 0; var guess = false; var seenNs = 0L
        val nn = DoubleArray(9); val b = DoubleArray(3); var s = 0.0; var w = 0.0   // 正規方程式：Σnnᵀ、Σn(n·o)、Σ(n·o)²、重み
        var solved = false; var rms = 9.0; var z = 0.0   // z：直近のコマでの奥行き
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
        /** 円の見えた弧（カメラの位置と、弧の点への視線）。refine が使う */
        class ArcObs(val o: DoubleArray, val q: List<DoubleArray>)
        val seenArcs = ArrayList<ArcObs>(); var refined = false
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

    /**
     * v0.105.0：画素 x・y の仮の位置。深度が使えない（透明・つや・白い無地は深度が無いか、素通しで後ろの面を返す）ときは、視線が箱の中を通る区間の真ん中に置く。
     * 本当の位置は多視点の交会で決まるので、仮の位置は照合が続く程度に近ければよい。視線が箱を通らなければ null
     */
    private var guessed = false   // place が深度を使わずに置いたか
    private fun place(v: View, x: Double, y: Double, z: Float, bottom: FloatArray, size: Float): DoubleArray? {
        guessed = false
        if (z > 0f) { val p = world(v, x, y, z.toDouble()); if (inside(p, bottom, size, 0.04)) return p }
        guessed = true
        val d = world(v, x, y, 1.0); val o = v.pose.t; var a = 0.1; var b = 1.5
        for (k in 0..2) {
            val lo = if (k == 1) bottom[1].toDouble() else bottom[k] - size / 2.0; val g = d[k] - o[k]; if (abs(g) < 1e-9) continue
            val s = (lo - o[k]) / g; val e = (lo + size - o[k]) / g; a = max(a, min(s, e)); b = min(b, max(s, e))
        }
        return if (b <= a) null else world(v, x, y, (a + b) / 2)
    }

    private fun addLine(t: Track, v: View, x0: Double, y0: Double, x1: Double, y1: Double) {
        // v0.105.0：位置が決まるまでは、仮の奥行きのまま、いま見えた所へ置き直す（奥行きが違っていても、コマの間のわずかな動きだけなら照合が続く）
        if (!t.solved) { val a = proj(v, t.p); val b = proj(v, t.q); if (a != null && b != null) {
            val same = (b[0] - a[0]) * (x1 - x0) + (b[1] - a[1]) * (y1 - y0) >= 0
            world(v, x0, y0, (if (same) a else b)[2]).copyInto(t.p); world(v, x1, y1, (if (same) b else a)[2]).copyInto(t.q); for (i in 0..2) t.c[i] = (t.p[i] + t.q[i]) / 2 } }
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
        t.solved = true; proj(v, t.c)?.let { t.z = it[2] }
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
        val o = DoubleArray(3) { v.pose.t[it].toDouble() }
        // v0.105.0：円の中心の像は、楕円の中心とは一致しない（近くの大きな円で数 mm ずれる）。いまの推定から、そのずれを引いて交会する
        val e0 = if (t.hits < 3 || t.refined) null else proj(v, t.c)?.let { c ->
            val f = world(v, v.k.cx.toDouble(), v.k.cy.toDouble(), 1.0); val zz = DoubleArray(3) { f[it] - o[it] }; val n = t.hyp[t.pick]; val nz = dotD(n, zz)
            proj(v, DoubleArray(3) { o[it] + (t.c[it] - o[it]) - t.radius * t.radius / c[2] * (zz[it] - nz * n[it]) })?.let { doubleArrayOf(c[0] - it[0], c[1] - it[1]) } }
        val r = ray(v, cx + (e0?.get(0) ?: 0.0), cy + (e0?.get(1) ?: 0.0))
        t.decay()
        val ro = dotD(r, o)
        for (k in 0..2) { for (c in 0..2) t.nn[k * 3 + c] += (if (k == c) 1.0 else 0.0) - r[k] * r[c]; t.b[k] += o[k] - r[k] * ro }
        t.s += dotD(o, o) - ro * ro; t.w += 1.0
        if (!t.refined && t.solve()) ScanBA.solve(t.nn, t.b, 3)?.let { x ->
            if (!t.solved || dist(x, t.c) < 0.08) {
                x.copyInto(t.c); t.solved = true
                t.rms = sqrt(max(0.0, (quad(t.nn, x) - 2 * dotD(x, t.b) + t.s) / t.w))
            }
        }
        val z = proj(v, t.c)?.get(2) ?: return; t.z = z
        t.seenArcs += Track.ArcObs(o, arcRays(v, e, i, mask))
        // 溜まりすぎたら、隣と視点がいちばん近いコマを捨てる（視差を残す）
        if (t.seenArcs.size > MAX_OBS) t.seenArcs.removeAt((1 until t.seenArcs.size - 1).minByOrNull { dist(t.seenArcs[it].o, t.seenArcs[it - 1].o) }!!)
        val rad = a * z / v.k.fx; if (!t.refined) t.radius += (rad - t.radius) / min(t.hits + 1, 20)
        // 円の向き：長軸のまわりに ±acos(短/長) 傾けた 2 通り
        val m0 = world(v, cx, cy, 1.0); val m1 = world(v, cx + 100 * cos(th), cy + 100 * sin(th), 1.0)
        val mj = DoubleArray(3) { m1[it] - m0[it] }.let { d -> val k = dotD(d, r); ScanSurf.unit(DoubleArray(3) { d[it] - k * r[it] }) }
        val mi = ScanSurf.crossD(r, mj); val tilt = acos((b / a).coerceIn(0.0, 1.0))
        val cand = Array(2) { s -> val g = if (s == 0) tilt else -tilt; ScanSurf.unit(DoubleArray(3) { -cos(g) * r[it] + sin(g) * mi[it] }) }
        if (!t.refined) for (h in 0..1) {
            if (t.hits == 0) { cand[h].copyInto(t.hyp[h]); continue }
            val d = cand.maxByOrNull { dotD(it, t.hyp[h]) }!!; val ang = Math.toDegrees(acos(dotD(d, t.hyp[h]).coerceIn(-1.0, 1.0)))
            val w = 1.0 / min(t.hits + 1, 20)
            t.bad[h] += w * (ang - t.bad[h]); ScanSurf.unit(DoubleArray(3) { t.hyp[h][it] + w * (d[it] - t.hyp[h][it]) }).copyInto(t.hyp[h])
        }
        if (t.solved && t.hits >= 4 && t.hits % 2 == 0) refine(t, v.k.fx * 1920.0 / v.k.width)
        // 見えた弧を円の面に写して、見えた範囲に足す
        for (h in 0..1) mark(t, h, o, t.seenArcs.last().q)
    }

    /** 検出した弧の点への視線（長さ 1） */
    private fun arcRays(v: View, e: FloatArray, i: Int, mask: Int): List<DoubleArray> {
        val th = Math.toRadians(e[i + 4].toDouble())
        return (0 until SEG).filter { mask ushr it and 1 == 1 }.map { j -> val g = (j + 0.5) * 2 * PI / SEG; val u = e[i + 2] * cos(g); val w = e[i + 3] * sin(g)
            ray(v, e[i] + u * cos(th) - w * sin(th), e[i + 1] + u * sin(th) + w * cos(th)) }
    }

    /** 視線 q の点と、円（中心 c・向き n・半径 r）の像との距離 [ラジアン]。面とほぼ平行・後ろなら大きな値 */
    private fun off(o: DoubleArray, q: DoubleArray, c: DoubleArray, n: DoubleArray, r: Double): Double {
        val den = dotD(q, n); if (abs(den) < 0.05) return 0.05
        val s = ((c[0] - o[0]) * n[0] + (c[1] - o[1]) * n[1] + (c[2] - o[2]) * n[2]) / den; if (s < 0.05) return 0.05
        val x = o[0] + s * q[0] - c[0]; val y = o[1] + s * q[1] - c[1]; val z = o[2] + s * q[2] - c[2]; val l = sqrt(x * x + y * y + z * z) + 1e-9
        val t = ((n[1] * z - n[2] * y) * q[0] + (n[2] * x - n[0] * z) * q[1] + (n[0] * y - n[1] * x) * q[2]) / l   // 接線の、視線方向の成分
        return ((l - r) * abs(den) / sqrt(max(0.01, 1 - t * t)) / s).coerceIn(-0.05, 0.05)
    }

    /**
     * v0.105.0：円の中心・向き・半径を、各コマで見えた弧の点すべてに合わせる（6 変数のガウス・ニュートン）。
     * 楕円の中心だけの交会は、一部しか見えない弧（注ぎ口のある縁・物の陰）で中心がふらついて確定できなかった。向きの 2 つの仮説も、合う方に決まる。
     * 動かない円でないもの（丸い面の見かけの輪郭・映り込み・角の丸み）は合わないので、確定しない
     */
    private fun refine(t: Track, f: Double) {
        var bs = 1e9; var bc = t.c; var bn = t.hyp[t.pick]; var br = t.radius
        fun err(c: DoubleArray, n: DoubleArray, r: Double) = sqrt(t.seenArcs.map { a -> a.q.sumOf { q -> off(a.o, q, c, n, r).let { it * it } } / a.q.size }.sorted().let { it.take(max(1, it.size * 4 / 5)).average() }) * f
        for (h in (if (t.refined) listOf(t.pick) else listOf(0, 1))) {
            var c = t.c.copyOf(); var n = t.hyp[h].copyOf(); var r = t.radius
            for (k in 0 until (if (t.refined) 2 else 8)) {
                val (ex, ey) = basis(n); val a = DoubleArray(36); val b = DoubleArray(6); val j = DoubleArray(6)
                for (ob in t.seenArcs) for (q in ob.q) {
                    val e = off(ob.o, q, c, n, r); val w = 1 / (1 + (e * f / 4) * (e * f / 4))
                    for (m in 0..5) j[m] = when (m) {
                        in 0..2 -> { val c2 = c.copyOf(); c2[m] += 1e-4; (off(ob.o, q, c2, n, r) - e) / 1e-4 }
                        5 -> (off(ob.o, q, c, n, r + 1e-4) - e) / 1e-4
                        else -> { val d = if (m == 3) ex else ey; (off(ob.o, q, c, DoubleArray(3) { n[it] + 1e-3 * d[it] }, r) - e) / 1e-3 }
                    }
                    for (x in 0..5) { b[x] -= w * j[x] * e; for (y in 0..5) a[x * 6 + y] += w * j[x] * j[y] }
                }
                for (x in 0..5) a[x * 7] = a[x * 7] * 1.001 + 1e-9
                val x = ScanBA.solve(a, b, 6) ?: break
                val lim = min(1.0, 0.3 * r / (sqrt(x[0] * x[0] + x[1] * x[1] + x[2] * x[2]) + 1e-9))
                c = DoubleArray(3) { c[it] + lim * x[it] }; n = ScanSurf.unit(DoubleArray(3) { n[it] + (x[3].coerceIn(-0.3, 0.3)) * ex[it] + (x[4].coerceIn(-0.3, 0.3)) * ey[it] }); r = (r + x[5].coerceIn(-0.3 * r, 0.3 * r))
            }
            val s = err(c, n, r); if (r > 0.001 && s < bs) { bs = s; bc = c; bn = n; br = r }
        }
        if (bs > 2 * ARC_FIT_PX) { if (t.refined) { t.rms = 9.0 }; return }   // まだ合わない。確定にはしない
        if (!t.refined) t.seen.fill(0)
        t.refined = true; bc.copyInto(t.c); t.radius = br; for (h in 0..1) { bn.copyInto(t.hyp[h]); t.bad[h] = bs }
        t.rms = if (bs < ARC_FIT_PX) 0.0 else 9.0
        if (t.seen[0] == 0) for (o in t.seenArcs) mark(t, 0, o.o, o.q)
    }

    /** 見えた弧の点を円の面に写して、見えた範囲に足す */
    private fun mark(t: Track, h: Int, o: DoubleArray, rays: List<DoubleArray>) {
        val (ex, ey) = basis(t.hyp[h])
        for (q in rays) {
            val den = dotD(q, t.hyp[h]); if (abs(den) < 0.1) continue
            val s = dotD(DoubleArray(3) { t.c[it] - o[it] }, t.hyp[h]) / den
            val d = DoubleArray(3) { o[it] + s * q[it] - t.c[it] }
            t.seen[h] = t.seen[h] or (1 shl Math.floorMod((atan2(dotD(d, ey), dotD(d, ex)) / (2 * PI) * SEG).let { Math.floor(it).toInt() }, SEG))
        }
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
                if (t.refined) {   // 位置が決まった円とは、弧の点そのもので照合する（一部しか見えないと楕円の中心・大きさはふらつく）
                    val rays = arcRays(v, r.ellipses, i * 5, r.arcs[i]); val o = DoubleArray(3) { v.pose.t[it].toDouble() }
                    val g = sqrt(rays.sumOf { q -> off(o, q, t.c, t.hyp[0], t.radius).let { it * it } } / rays.size) * v.k.fx / (12 * px)
                    if (g < 1 && g < bd) { bd = g; best = t }
                    continue
                }
                val d = hypot(p[0] - cx, p[1] - cy) / ((if (t.solved) 25 else 45) * px)
                val dr = abs(a * p[2] / v.k.fx / t.radius - 1) / (if (t.solved) 0.12 else 0.25)
                if (d < 1 && dr < 1 && (d + dr) / 2 < bd) { bd = (d + dr) / 2; best = t }
            }
            if (best == null) {
                val th = Math.toRadians(r.ellipses[i * 5 + 4].toDouble()); val b = r.ellipses[i * 5 + 3]
                val z = median((0 until SEG).filter { r.arcs[i] ushr it and 1 == 1 }.map { j -> val g = (j + 0.5) * 2 * PI / SEG
                    depthAt(v, (cx + a * cos(g) * cos(th) - b * sin(g) * sin(th)).toFloat(), (cy + a * cos(g) * sin(th) + b * sin(g) * cos(th)).toFloat()) }.filter { it > 0f })
                if (z == 0f) noDepth++
                val c = place(v, cx.toDouble(), cy.toDouble(), z, bottom, size)
                if (c == null || guessed && arcs.count { it.guess } >= MAX_GUESS) { outside++; continue }
                best = Track(c).also { it.guess = guessed; it.radius = a * proj(v, c)!![2] / v.k.fx; arcs += it }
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
                if (z0 == 0f || z1 == 0f) noDepth++
                val c = place(v, (x0 + x1) / 2, (y0 + y1) / 2, if (z0 == 0f || z1 == 0f) 0f else (z0 + z1) / 2, bottom, size)
                if (c == null || guessed && lines.count { it.guess } >= MAX_GUESS) { outside++; continue }
                val z = proj(v, c)!![2]; val p = world(v, x0, y0, if (guessed) z else z0.toDouble()); val q = world(v, x1, y1, if (guessed) z else z1.toDouble())
                if (!guessed) for (k in 0..2) c[k] = (p[k] + q[k]) / 2
                best = Track(c).also { it.guess = guessed; p.copyInto(it.p); q.copyInto(it.q); lines += it }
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
        for (l in listOf(lines, arcs)) for (t in l) if (t.guess && ok(t, bottom, size)) t.guess = false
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

    private fun ok(t: Track, bottom: FloatArray, size: Float, confirm: Int = CONFIRM) = t.hits >= confirm && (confirm < CONFIRM || t.hits * t.rate >= CONFIRM - 1) && t.solved && t.rms < min(MAX_RMS, REL_RMS * t.z) && inside(t.c, bottom, size, 0.01) &&
        (t.radius == 0.0 || (t.bad[t.pick] < 20 && Integer.bitCount(t.seen[t.pick]) >= 8))

    /** 表示する線分（1 本 6 値、アンカー基準）。確定したもののうち、いま隠れていないもの。ほぼ重なる線は 1 本に */
    class Shown(val lines: FloatArray, val arcs: FloatArray, val faces: List<ScanFace.Face>, val circles: List<DoubleArray>, val axes: List<ScanAxis.Axis>, val bends: List<ScanSpine.Spine>)

    fun shown(v: View, bottom: FloatArray, size: Float): Shown {
        fun pick(list: List<Track>, n: Int, first: (Track) -> Double, same: (Track, Track) -> Boolean): List<Track> {
            val out = ArrayList<Track>()
            for (t in list.filter { ok(it, bottom, size) }.sortedByDescending(first)) { if (out.size >= n) break; if (out.none { same(it, t) }) out += t } // v0.97.0：隠れたものも返し、描くときに点線にする
            return out
        }
        val fy = floorY(bottom, size)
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
            if (a.refined && b.refined) abs(a.radius - b.radius) < 0.15 * a.radius && dist(a.c, b.c) < max(0.003, 0.15 * a.radius) else   // 位置の決まった円どうしは、上下に並ぶ別の円（縁と液面など）を残す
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

    /**
     * 床の高さ：箱の底の近く（±6 cm）にある水平な線がいちばん集まる高さ（ARCore の床は 3 cm ほどずれることがある）。線が少なければ箱の底。
     * v0.105.0：その高さより下にも線があるなら、床ではなく薄い物の上面（以前は電卓の上面を床とみなし、キーや画面の線をすべて隠していた）。
     * 床の模様は箱いっぱいに広がるので、狭い範囲に集まっている高さも床とはみなさない
     */
    private fun floorY(bottom: FloatArray, size: Float): Double {
        val all = lines.filter { ok(it, bottom, 9f) && abs(it.c[1] - bottom[1]) < 0.06 }
        val h = all.filter { abs(it.p[1] - it.q[1]) < 0.05 * dist(it.p, it.q) }
        val y = h.filter { a -> h.count { abs(it.c[1] - a.c[1]) < 0.004 } >= 4 && all.count { it.c[1] < a.c[1] - 0.008 } < 0.1 * all.size && wide(h.filter { abs(it.c[1] - a.c[1]) < 0.004 }, bottom, size) }
            .maxByOrNull { a -> h.filter { abs(it.c[1] - a.c[1]) < 0.004 }.sumOf { dist(it.p, it.q) } }?.let { it.c[1] } ?: return bottom[1].toDouble()
        return h.map { it.c[1] }.filter { abs(it - y) < 0.004 }.average()
    }

    private fun wide(l: List<Track>, bottom: FloatArray, size: Float) = intArrayOf(0, 2).all { k ->
        val v = l.flatMap { listOf(it.p[k], it.q[k]) }.map { it.coerceIn(bottom[k] - size / 2.0, bottom[k] + size / 2.0) }.sorted(); v[v.size * 95 / 100] - v[v.size * 5 / 100] > 0.6 * size
    }

    /** 形（ScanForms）を探すのに使う、床の上でない確定した直線 */
    fun offFloor(bottom: FloatArray, size: Float): List<ScanFace.Seg> { val fy = floorY(bottom, size)
        return lines.filter { ok(it, bottom, size) && !(abs(it.p[1] - fy) < FLOOR_M && abs(it.q[1] - fy) < FLOOR_M) }.map { ScanFace.Seg(it.p.copyOf(), it.q.copyOf()) } }

    /** 記録用：直線の候補・確定、円弧の候補・確定、深度なし、箱の外 */
    fun stats(bottom: FloatArray, size: Float) = "${lines.size} ${lines.count { ok(it, bottom, size) }} ${arcs.size} ${arcs.count { ok(it, bottom, size) }} $noDepth $outside"

    /** 確定した円の中心・半径・向き（確かめ用） */
    internal fun circles(bottom: FloatArray, size: Float) = arcs.filter { ok(it, bottom, size) }.map { doubleArrayOf(it.c[0], it.c[1], it.c[2], it.radius, it.hits.toDouble(), it.hyp[it.pick][0], it.hyp[it.pick][1], it.hyp[it.pick][2], it.rms, it.rate, it.bad[it.pick], Integer.bitCount(it.seen[it.pick]).toDouble()) }
    internal fun debug(bottom: FloatArray, size: Float) = "床 %.4f\n".format(floorY(bottom, size)) + arcs.filter { it.hits >= 5 }.sortedByDescending { it.hits }.joinToString("\n") { "弧 %d r %.1f 中心 %.0f %.0f %.0f rms %.1f 率 %.2f 向きの差 %.0f 範囲 %d ".format(it.hits, it.radius * 1000, it.c[0] * 1000, it.c[1] * 1000, it.c[2] * 1000, it.rms * 1000, it.rate, it.bad[it.pick], Integer.bitCount(it.seen[it.pick])) + (if (it.solved) "" else "未") + (if (ok(it, bottom, size)) "○" else "") }
    internal fun segments(bottom: FloatArray, size: Float) = lines.filter { ok(it, bottom, size) }.map { it.p + it.q + doubleArrayOf(it.hits.toDouble(), it.rms, it.rate) }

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
        const val CONFIRM = 6
        const val MAX_OBS = 24           // 線の長さを決めるのに使う直近の検出の数
        const val SUPPORT = 0.3          // いちばん重なった所のこの割合以上見えた区間までを線とする
        const val MIN_RATE = 0.15        // 見えるはずのコマで見つかる割合がこれを切ったら捨てる
        const val FLOOR_M = 0.008        // 床の線とみなす高さの幅 [m]
        const val MAX_SHOWN = 90
        const val FACE_CONFIRM = 3
        const val SAME_EDGE = 5.0       // これより近い 2 本は同じ縁の二重検出とみなす [横 1920 の画素]
        const val SEG = 32
        const val MIN_SPREAD = 0.002      // 視線の広がり（標準偏差 約 2.5°）
        const val MAX_RMS = 0.004         // 交会の残り [m]
        const val ARC_FIT_PX = 4.0        // 円の像と見えた弧のずれ [横 1920 の画素]
        const val MAX_GUESS = 120         // 深度によらず仮に置いた、まだ確定していない候補の数の上限（背景の線で候補が埋まらないように）
        const val REL_RMS = 0.008         // 同、奥行きに対する割合（近くの物で 4 mm は大きすぎる）
        const val MAX_TRACKS = 500
    }
}
