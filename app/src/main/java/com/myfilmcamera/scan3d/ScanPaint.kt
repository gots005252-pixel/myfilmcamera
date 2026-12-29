package com.myfilmcamera.scan3d

import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 頂点の色の取り直しと、式で決まる部品の貼り付け（v0.130.0 に ScanRefine から分けた。担当：7 仕上げ） */
object ScanPaint {
    /**
     * 色の取り直し（光の反射と床の色の混ざりへの対策）。頂点ごとに、
     *  - 面そのものの奥行き（写真ごとに作る）で見えている（3×3 がすべて 1.2% 以内：縁で床や背景の画素を拾わない）
     *  - 面が写真の方を向いている（cos 0.25 以上、重み cos²）
     *  - 白飛びでない
     * 写真の色を集め、明るい方 25%（反射）と暗い方 10%（影・遮り）を除いて重み付き平均。集まらなければ元の色。
     * 取り直した頂点数を返す
     */
    fun recolor(m: Mesh, imgs: List<ScanImg>, threads: Int): Int {
        val nv = m.vertexCount; val p = m.positions; val no = m.normals
        val pool = Executors.newFixedThreadPool(max(1, threads)); val chunk = (nv + 63) / 64
        try {
        // 写真ごとに、面そのものの奥行き（頂点を 3×3 画素に置いた一番近い値）
        val depths = imgs.map { im ->
            pool.submit<FloatArray> {
                val zb = FloatArray(im.w * im.h) { Float.MAX_VALUE }; val c = FloatArray(3)
                for (v in 0 until nv) {
                    im.pose.toCam(p[v * 3], p[v * 3 + 1], p[v * 3 + 2], c); if (c[2] <= 0.05f) continue
                    val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val vv = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                    for (dy in -1..1) for (dx in -1..1) {
                        val x = u + dx; val y = vv + dy
                        if (x < 0 || y < 0 || x >= im.w || y >= im.h) continue
                        if (c[2] < zb[y * im.w + x]) zb[y * im.w + x] = c[2]
                    }
                }
                zb
            }
        }.map { it.get() }
        val cnt = java.util.concurrent.atomic.AtomicInteger(0)
        (0 until 64).map { ci ->
            pool.submit {
                val c = FloatArray(3); val lum = FloatArray(imgs.size); val col = IntArray(imgs.size); val wt = FloatArray(imgs.size); val ord = arrayOfNulls<Int>(imgs.size)
                for (v in ci * chunk until min(nv, (ci + 1) * chunk)) {
                    val px = p[v * 3]; val py = p[v * 3 + 1]; val pz = p[v * 3 + 2]
                    var n = 0
                    for ((k, im) in imgs.withIndex()) {
                        val C = im.pose.t
                        var vx = C[0] - px; var vy = C[1] - py; var vz = C[2] - pz; val l = sqrt(vx * vx + vy * vy + vz * vz)
                        vx /= l; vy /= l; vz /= l
                        val cs = vx * no[v * 3] + vy * no[v * 3 + 1] + vz * no[v * 3 + 2]
                        if (cs < 0.25f) continue
                        im.pose.toCam(px, py, pz, c); if (c[2] <= 0.05f) continue
                        val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val vv = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                        if (u < 1 || vv < 1 || u >= im.w - 1 || vv >= im.h - 1) continue
                        val d = depths[k]; val tol = 0.012f * c[2]; var vis = true
                        loop@ for (dy in -1..1) for (dx in -1..1) { val q = d[(vv + dy) * im.w + u + dx]; if (abs(q - c[2]) > tol) { vis = false; break@loop } }
                        if (!vis) continue
                        val i = vv * im.w + u; if (im.spec[i]) continue
                        val rgb = im.rgb[i]
                        col[n] = rgb; lum[n] = (((rgb shr 16) and 255) * 0.299f + ((rgb shr 8) and 255) * 0.587f + (rgb and 255) * 0.114f); wt[n] = cs * cs; ord[n] = n; n++
                    }
                    if (n == 0) continue
                    val o = (0 until n).sortedBy { lum[it] }
                    val lo = if (n >= 4) n / 10 else 0; val hi = if (n >= 4) n - n / 4 else n
                    var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                    for (q in lo until hi) { val j = o[q]; val cc = col[j]; val ww = wt[j]; sr += ww * ((cc shr 16) and 255); sg += ww * ((cc shr 8) and 255); sb += ww * (cc and 255); sw += ww }
                    if (sw <= 0f) continue
                    m.colors[v] = (0xFF shl 24) or ((sr / sw).toInt() shl 16) or ((sg / sw).toInt() shl 8) or (sb / sw).toInt()
                    cnt.incrementAndGet()
                }
            }
        }.forEach { it.get() }
        return cnt.get()
        } finally { pool.shutdownNow() }
    }

    /** 部品の格子 ps に、表が見える写真（正面寄りの BAKE_VIEWS 枚まで）を重ねて貼り、アトラスに継ぎ足せる層にする */
    internal fun bakeParts(ps: List<ScanBake.Patch>, imgs: List<ScanImg>, hiScale: Float, hi: (Int) -> ScanImg?): ScanVeil.Layer {
        val c = DoubleArray(3) { k -> ps.sumOf { q -> (0 until q.rows * q.cols).sumOf { q.p[it * 3 + k] } } / ps.sumOf { it.rows * it.cols } }
        // 部品の表の向き：いちばん広い格子どうしの法線の和（向かい合う壁は打ち消し合い、開いた側が残る）
        val n = DoubleArray(3); for (q in ps) for (i in 0 until q.rows - 1) for (j in 0 until q.cols - 1) { val x = ScanSurf.crossD(DoubleArray(3) { q.at(i + 1, j, it) - q.at(i, j, it) }, DoubleArray(3) { q.at(i, j + 1, it) - q.at(i, j, it) }); for (k in 0..2) n[k] += x[k] }
        val u = ScanSurf.unit(n); val pick = imgs.indices.map { k -> val d = ScanSurf.unit(DoubleArray(3) { imgs[k].pose.t[it] - c[it] }); k to (0..2).sumOf { d[it] * u[it] } }.filter { it.second > 0.5 }.sortedByDescending { it.second }.take(BAKE_VIEWS).map { it.first }
        return layer(ScanBake.run(ps, pick.map { imgs[it] }, hiScale, { hi(pick[it]) }, 4))
    }
    internal fun layer(r: ScanTexture.Result): ScanVeil.Layer {
        // 層の絵は左半分だけ使う（ScanTexture.Result.plus は左右を別々に並べる）。使っていない下の行は捨てる
        val h = min(r.size, ((0 until r.vertexCount).maxOf { r.uvs[it * 2 + 1] } * r.size).toInt() + 4); val w = r.size; val tex = IntArray(2 * w * h) { 0xFF808080.toInt() }
        for (y in 0 until h) for (x in 0 until w) tex[y * 2 * w + x] = r.atlas[y * r.size + x] or (0xFF shl 24)
        return ScanVeil.Layer(r.positions, FloatArray(r.uvs.size) { if (it % 2 == 0) r.uvs[it] / 2 else r.uvs[it] * r.size / h }, r.indices, tex, 2 * w, h)
    }
    private const val BAKE_VIEWS = 24
}
