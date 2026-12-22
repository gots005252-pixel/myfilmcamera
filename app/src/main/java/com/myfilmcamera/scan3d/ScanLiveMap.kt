package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.95.0：撮影中の部品の積み上げ。コマごとの 2D 検出を深度と姿勢で 3D（アンカー基準）にして、
 * 同じ場所で繰り返し見つかったものを数える。画面の位置ではなく 3D の位置で比べるので、端末が動いても回数が残る。
 * 検出の専用スレッドだけから呼ぶ。
 */
class ScanLiveMap {
    /** そのコマの姿勢・内部の値・深度 [m]。uv は画像の画素 → 深度の画像（0〜1）の一次変換 [u0 v0 dux dvx duy dvy] */
    class View(val pose: Pose, val k: Intrinsics, val depth: FloatArray, val dw: Int, val dh: Int, val uv: FloatArray)

    private class Track(val c: FloatArray, var radius: Float, var shape: FloatArray) { var hits = 1; var seenNs = 0L }

    private val lines = ArrayList<Track>()
    private val ellipses = ArrayList<Track>()
    var noDepth = 0; private set
    var outside = 0; private set

    fun reset() { lines.clear(); ellipses.clear(); noDepth = 0; outside = 0 }

    private fun depthAt(v: View, x: Float, y: Float): Float {
        val a = x / v.k.width; val b = y / v.k.height
        val du = ((v.uv[0] + a * v.uv[2] + b * v.uv[4]) * v.dw).toInt(); val dv = ((v.uv[1] + a * v.uv[3] + b * v.uv[5]) * v.dh).toInt()
        if (du < 0 || dv < 0 || du >= v.dw || dv >= v.dh) return 0f
        val z = v.depth[dv * v.dw + du]
        return if (z in 0.1f..2f) z else 0f
    }

    private fun median(z: List<Float>): Float = if (z.isEmpty()) 0f else z.sorted()[z.size / 2]

    private fun world(v: View, x: Float, y: Float, z: Float) =
        FloatArray(3).also { v.pose.toWorld((x - v.k.cx) / v.k.fx * z, (y - v.k.cy) / v.k.fy * z, z, it) }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        val x = a[0] - b[0]; val y = a[1] - b[1]; val z = a[2] - b[2]; return sqrt(x * x + y * y + z * z)
    }

    /** 範囲の箱（底の中心 bottom、一辺 size）の中か（背景の線を捨てる。余裕 1 cm） */
    private fun inside(p: FloatArray, bottom: FloatArray, size: Float): Boolean {
        val h = size / 2 + 0.01f
        return abs(p[0] - bottom[0]) <= h && abs(p[2] - bottom[2]) <= h && p[1] >= bottom[1] - 0.01f && p[1] <= bottom[1] + size + 0.01f
    }

    /** 同じ部品があれば位置を平均して回数を足し、形は新しい観測に置き換える。1 コマで同じ部品は 1 回だけ数える */
    private fun put(list: ArrayList<Track>, c: FloatArray, radius: Float, shape: FloatArray, ns: Long, maxDist: Float, same: (Track) -> Boolean) {
        var best: Track? = null; var bd = maxDist
        for (t in list) {
            val d = dist(t.c, c)
            if (d < bd && same(t)) { bd = d; best = t }
        }
        val t = best ?: run { list += Track(c, radius, shape).also { it.seenNs = ns }; return }
        if (t.seenNs == ns) return
        val w = 1f / (minOf(t.hits, 20) + 1)
        for (i in 0..2) t.c[i] += w * (c[i] - t.c[i])
        t.radius += w * (radius - t.radius)
        t.shape = shape; t.hits++; t.seenNs = ns
    }

    fun add(r: ScanLive.Result, v: View, bottom: FloatArray, size: Float) {
        for (i in 0 until r.ellipses.size / 5) {
            val cx = r.ellipses[i * 5]; val cy = r.ellipses[i * 5 + 1]; val a = r.ellipses[i * 5 + 2]; val b = r.ellipses[i * 5 + 3]
            val th = Math.toRadians(r.ellipses[i * 5 + 4].toDouble()); val ct = cos(th).toFloat(); val st = sin(th).toFloat()
            val rim = Array(SEG) { j ->
                val t = j * 2 * Math.PI / SEG; val u = a * cos(t).toFloat(); val w = b * sin(t).toFloat()
                floatArrayOf(cx + u * ct - w * st, cy + u * st + w * ct)
            }
            val zs = rim.map { depthAt(v, it[0], it[1]) }.filter { it > 0f }
            if (zs.size < SEG / 2) { noDepth++; continue }
            val z = median(zs)
            val c = world(v, cx, cy, z)
            if (!inside(c, bottom, size)) { outside++; continue }
            val shape = FloatArray(SEG * 6)
            for (j in 0 until SEG) {
                world(v, rim[j][0], rim[j][1], z).copyInto(shape, j * 6)
                world(v, rim[(j + 1) % SEG][0], rim[(j + 1) % SEG][1], z).copyInto(shape, j * 6 + 3)
            }
            val radius = a * z / v.k.fx
            put(ellipses, c, radius, shape, r.ts, 0.012f) { abs(it.radius - radius) < 0.2f * radius }
        }
        for (i in 0 until r.lines.size / 4) {
            val x0 = r.lines[i * 4]; val y0 = r.lines[i * 4 + 1]; val x1 = r.lines[i * 4 + 2]; val y1 = r.lines[i * 4 + 3]
            fun end(x: Float, y: Float): FloatArray? {
                val z = median((-1..1).flatMap { dy -> (-1..1).map { dx -> depthAt(v, x + dx * 6, y + dy * 6) } }.filter { it > 0f })
                return if (z > 0f) world(v, x, y, z) else null
            }
            val p = end(x0, y0); val q = end(x1, y1)
            if (p == null || q == null) { noDepth++; continue }
            val c = FloatArray(3) { (p[it] + q[it]) / 2 }
            if (!inside(c, bottom, size)) { outside++; continue }
            val len = dist(p, q)
            if (len < 0.01f) continue
            put(lines, c, len, p + q, r.ts, 0.015f) { t ->
                var dot = 0f
                for (k in 0..2) dot += (t.shape[3 + k] - t.shape[k]) * (q[k] - p[k])
                abs(dot) > 0.985f * len * dist(t.shape.copyOfRange(0, 3), t.shape.copyOfRange(3, 6)) && abs(t.radius - len) < 0.4f * len
            }
        }
        // 確かでないまま 4 秒見えないものは捨てる
        lines.removeAll { it.hits < CONFIRM && r.ts - it.seenNs > 4_000_000_000L }
        ellipses.removeAll { it.hits < CONFIRM && r.ts - it.seenNs > 4_000_000_000L }
    }

    /** 表示する線分（1 本 6 値、アンカー基準）。CONFIRM 回以上で、直近 3 秒に見えたもの */
    class Shown(val lines: FloatArray, val ellipses: FloatArray)

    fun shown(now: Long): Shown {
        fun pick(list: List<Track>, n: Int): FloatArray {
            val l = list.filter { it.hits >= CONFIRM && now - it.seenNs < 3_000_000_000L }.sortedByDescending { it.hits }.take(n)
            val per = l.firstOrNull()?.shape?.size ?: 0
            return FloatArray(l.size * per).also { a -> l.forEachIndexed { i, t -> t.shape.copyInto(a, i * per) } }
        }
        return Shown(pick(lines, 30), pick(ellipses, 10))
    }

    /** 記録用：直線の候補・確定、楕円の候補・確定、深度なし、箱の外 */
    fun stats() = "${lines.size} ${lines.count { it.hits >= CONFIRM }} ${ellipses.size} ${ellipses.count { it.hits >= CONFIRM }} $noDepth $outside"

    companion object {
        const val CONFIRM = 5
        private const val SEG = 32
    }
}
