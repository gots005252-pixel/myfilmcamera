package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.floor

/**
 * ブリージング（ピント位置で画角が変わる）の補正（v0.87.1、Android に依存しない）。
 *
 * ソニーの「ブリージング補正」と同じく、画像ごとに主点を中心に拡大・縮小して、基準のピント位置で撮った画角にそろえる。
 * そろえた後の照合・調整・貼り付けは内部パラメータ 1 つのまま（ScanFinish の Source を包むだけ）。
 *
 * 模型：レンズ全体を動かしてピントを合わせる（スマホのボイスコイル）。像までの距離 v = 1/(1/f − D) なので
 * 画素で測った焦点距離は 1/(1 − f·D) に比例する（f：焦点距離 [m]、D：ピント位置 [ディオプター]）。
 * Pixel 9a（f ≈ 5.5 mm）で 0.3 m と 0.6 m の差は約 0.9%（距離 0.43 m で約 ±2 mm に相当）。
 * 係数は端末の値（LENS_INFO_AVAILABLE_FOCAL_LENGTHS）。Harness では -Ds3d.breath=f[m] で差し替え、0 で切る。
 */
object ScanBreath {
    /** 画像の拡大率 z と中心（幅・高さに対する割合、画素の端が 0）。ScanRefine.undistortImg が歪み取りと同時に掛ける（v0.113.0） */
    class Zoom(val z: Double, val ncx: Double, val ncy: Double)

    /** 焦点距離の倍率（D = ピント位置） */
    fun scale(fM: Double, d: Double) = 1.0 / (1.0 - fM * d)

    /** 写真ごとの拡大率（基準のピント dRef の画角に合わせる）。ピント位置が不明なら 1 */
    fun zooms(fM: Double, ds: List<Float>, dRef: Double): DoubleArray =
        DoubleArray(ds.size) { val d = ds[it]; if (fM <= 0.0 || d < 0f) 1.0 else scale(fM, dRef) / scale(fM, d.toDouble()) }

    /** 基準のピント位置：分かっている値の中央値（なければ 0） */
    fun reference(ds: List<Float>): Double {
        val v = ds.filter { it >= 0f }.sorted(); return if (v.isEmpty()) 0.0 else v[v.size / 2].toDouble()
    }

    /** ARGB の画像を主点 (cx, cy)（画素の中心が整数）を中心に z 倍する（双一次）。大きさは同じ */
    fun zoom(px: IntArray, w: Int, h: Int, cx: Double, cy: Double, z: Double): IntArray {
        if (abs(z - 1.0) < 1e-5) return px
        val out = IntArray(w * h); val iz = 1.0 / z
        for (y in 0 until h) {
            val sy = cy + (y - cy) * iz; val y0 = floor(sy).toInt(); val fy = sy - y0
            if (y0 < 0 || y0 + 1 >= h) { val yy = y0.coerceIn(0, h - 1); for (x in 0 until w) out[y * w + x] = px[yy * w + ((cx + (x - cx) * iz).toInt().coerceIn(0, w - 1))]; continue }
            for (x in 0 until w) {
                val sx = cx + (x - cx) * iz; val x0 = floor(sx).toInt()
                if (x0 < 0 || x0 + 1 >= w) { out[y * w + x] = px[y0 * w + x0.coerceIn(0, w - 1)]; continue }
                val fx = sx - x0
                val a = px[y0 * w + x0]; val b = px[y0 * w + x0 + 1]; val c = px[(y0 + 1) * w + x0]; val d = px[(y0 + 1) * w + x0 + 1]
                var o = 0xFF shl 24
                for (sh in intArrayOf(16, 8, 0)) {
                    val v = ((a shr sh) and 255) * (1 - fx) * (1 - fy) + ((b shr sh) and 255) * fx * (1 - fy) +
                        ((c shr sh) and 255) * (1 - fx) * fy + ((d shr sh) and 255) * fx * fy
                    o = o or ((v + 0.5).toInt().coerceIn(0, 255) shl sh)
                }
                out[y * w + x] = o
            }
        }
        return out
    }

    /**
     * Source を包んで、プレビュー・静止画・板の角を補正する。ncx, ncy：主点（画像の幅・高さに対する割合、画素の端が 0）
     */
    fun wrap(src: ScanFinish.Source, zp: DoubleArray, zs: DoubleArray, ncx: Double, ncy: Double): ScanFinish.Source = object : ScanFinish.Source {
        fun z(t: Triple<IntArray, Int, Int>?, k: Double) = t?.let { (p, w, h) -> Triple(zoom(p, w, h, ncx * w - 0.5, ncy * h - 0.5, k), w, h) }
        override fun preview(i: Int, sample: Int) = z(src.preview(i, sample), zp[i])
        override fun still(i: Int, sample: Int) = z(src.still(i, sample), zs[i])
        override fun stillWidth(i: Int) = src.stillWidth(i)
        override fun board(i: Int) = src.board(i)?.let { o ->
            val k = zp[i]; if (abs(k - 1.0) < 1e-5) return@let o
            val w = o.width; val h = w * 9.0 / 16.0 // 板はプレビュー（16:9）で測る
            val cx = ncx * w - 0.5; val cy = ncy * h - 0.5
            ScanBoard.Obs(o.ids, FloatArray(o.uv.size) { j -> if (j % 2 == 0) (cx + (o.uv[j] - cx) * k).toFloat() else (cy + (o.uv[j] - cy) * k).toFloat() }, w)
        }
    }
}
