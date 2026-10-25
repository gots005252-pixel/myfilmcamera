package com.myfilmcamera.process

import kotlin.math.min

/**
 * 本体が周辺減光を直すために場所ごと・色ごとに掛けている倍率（Camera2 のレンズシェーディングマップ）。
 * 格子点は センサーの全面の四隅を含む（列 0 = 左端、列 cols−1 = 右端。行 0 = 上端）。
 *
 * 使い道：高感度では黒の基準のわずかなずれ p に、この倍率がそのまま掛かる。
 * 周辺ほど倍率が大きいので、周辺の暗部だけが赤紫などに転ぶ（偽色）。ずれを「p × その場所の倍率」として場所ごとに引く。
 *
 * @param gains 格子点ごとの R・G・B（G は2つの平均）。行ごとに上から
 * @param crop 映像が全面の何分の1を切り出しているか（ズーム ÷ そのカメラの全面の倍率。1 以上）
 */
class ShadingMap(val cols: Int, val rows: Int, val gains: FloatArray, val crop: Float) {

    /**
     * 映像の点（左上原点 0〜1）での倍率を out[0..2] に書く。
     * @param streamAspect 映像の 縦÷横（4:3 = 0.75。16:9 は上下を切っているので 0.5625）
     */
    fun at(qx: Float, qy: Float, streamAspect: Float, out: FloatArray) {
        val c = crop.coerceAtLeast(1f)
        val ax = 0.5f + (qx - 0.5f) / c
        val ay = 0.5f + (qy - 0.5f) * (streamAspect / SENSOR_ASPECT) / c
        val x = (ax.coerceIn(0f, 1f) * (cols - 1))
        val y = (ay.coerceIn(0f, 1f) * (rows - 1))
        val x0 = min(x.toInt(), cols - 2).coerceAtLeast(0)
        val y0 = min(y.toInt(), rows - 2).coerceAtLeast(0)
        val fx = x - x0
        val fy = y - y0
        for (k in 0..2) {
            val a = gains[(y0 * cols + x0) * 3 + k]
            val b = gains[(y0 * cols + x0 + 1) * 3 + k]
            val d = gains[((y0 + 1) * cols + x0) * 3 + k]
            val e = gains[((y0 + 1) * cols + x0 + 1) * 3 + k]
            val top = a + (b - a) * fx
            val bot = d + (e - d) * fx
            out[k] = top + (bot - top) * fy
        }
    }

    companion object {
        /** センサーの縦÷横（Pixel の超広角・標準とも 4:3） */
        const val SENSOR_ASPECT = 0.75f
    }
}
