package com.myfilmcamera.lens

import com.myfilmcamera.process.YuvToneProcessor.YuvFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.floor
import kotlin.math.min

/** 静止画（YUV）の歪みを直す。プレビューのシェーダ（Shaders.FRAGMENT の lensUv）と同じ写像 */
object LensRemap {

    suspend fun apply(f: YuvFrame, m: LensMapping): YuvFrame = coroutineScope {
        val w = f.width
        val h = f.height
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        val y = ByteArray(w * h)
        val u = ByteArray(cw * ch)
        val v = ByteArray(cw * ch)
        val bands = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val bandH = (ch + bands - 1) / bands
        (0 until bands).map { b ->
            async(Dispatchers.Default) {
                val o = DoubleArray(2)
                val r0 = b * bandH
                val r1 = min(ch, r0 + bandH)
                // 輝度
                for (py in r0 * 2 until min(h, r1 * 2)) {
                    val qy = (py + 0.5) / h
                    for (px in 0 until w) {
                        m.source((px + 0.5) / w, qy, o)
                        y[py * w + px] = sample(f.y, f.yRowStride, f.yPixelStride, w, h, o[0] * w - 0.5, o[1] * h - 0.5)
                    }
                }
                // 色差（2×2 の中心で写像を求める）
                for (cy in r0 until r1) {
                    val qy = (cy * 2 + 1.0) / h
                    for (cx in 0 until cw) {
                        m.source((cx * 2 + 1.0) / w, qy, o)
                        val sx = o[0] * w / 2 - 0.5
                        val sy = o[1] * h / 2 - 0.5
                        u[cy * cw + cx] = sample(f.u, f.uvRowStride, f.uvPixelStride, cw, ch, sx, sy)
                        v[cy * cw + cx] = sample(f.v, f.uvRowStride, f.uvPixelStride, cw, ch, sx, sy)
                    }
                }
            }
        }.awaitAll()
        YuvFrame(w, h, y, u, v, w, 1, cw, 1)
    }

    /** 双線形。外は端の画素で埋める */
    private fun sample(p: ByteArray, row: Int, pix: Int, w: Int, h: Int, x: Double, y: Double): Byte {
        val xc = x.coerceIn(0.0, w - 1.0)
        val yc = y.coerceIn(0.0, h - 1.0)
        val x0 = floor(xc).toInt().coerceAtMost(w - 2).coerceAtLeast(0)
        val y0 = floor(yc).toInt().coerceAtMost(h - 2).coerceAtLeast(0)
        val fx = xc - x0
        val fy = yc - y0
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        fun at(xx: Int, yy: Int): Double {
            val i = yy * row + xx * pix
            return if (i < p.size) (p[i].toInt() and 0xFF).toDouble() else 0.0
        }
        val top = at(x0, y0) * (1 - fx) + at(x1, y0) * fx
        val bot = at(x0, y1) * (1 - fx) + at(x1, y1) * fx
        return (top * (1 - fy) + bot * fy + 0.5).toInt().coerceIn(0, 255).toByte()
    }
}
