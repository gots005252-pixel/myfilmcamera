package com.myfilmcamera.scan3d

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// 担当：1 統括（全担当の共通部品）。写真 1 枚の入れ物と、歪み取り・縮小・箱の和
/** 写真 1 枚（縮めた灰色・色・内部パラメータ・カメラ→世界の姿勢） */
class ScanImg(val w: Int, val h: Int, val gray: FloatArray, val rgb: IntArray, val k: Intrinsics, val pose: Pose) {
    /** 光の反射（白飛び）の画素：どれかの色が SPEC_LEVEL 以上。見る向きで動くので、頂点の色には使わない。
     * v0.118.0：深度の照合では外さない。明るい模様（玉砂利・金属）まで捨てていて、流しの深度が 13 % しか残らなかった（外さないと 67 %）。
     * 模様のない白飛びは明暗のばらつきで、向きで動く光は一致検査で落ちる（スピーカーの正しさは 93 % のまま） */
    val spec = BooleanArray(w * h) { val c = rgb[it]; max(max((c shr 16) and 255, (c shr 8) and 255), c and 255) >= SPEC_LEVEL }

    companion object {
        const val SPEC_LEVEL = 245

        internal fun integral(a: FloatArray, w: Int, h: Int, out: DoubleArray) {
            val W1 = w + 1
            for (x in 0..w) out[x] = 0.0
            for (y in 1..h) {
                out[y * W1] = 0.0
                var row = 0.0
                for (x in 1..w) { row += a[(y - 1) * w + x - 1]; out[y * W1 + x] = out[(y - 1) * W1 + x] + row }
            }
        }

        internal fun box(I: DoubleArray, W1: Int, x: Int, y: Int, r: Int): Double {
            val x0 = x - r; val y0 = y - r; val x1 = x + r + 1; val y1 = y + r + 1
            return I[y1 * W1 + x1] - I[y0 * W1 + x1] - I[y1 * W1 + x0] + I[y0 * W1 + x0]
        }

        /**
         * 歪みを取って縮める：src（sw×sh、0xRRGGBB）を、内部パラメータ（OpenCV の約束、src の画素）と歪み k1・k2 から、
         * 歪みのない ow×oh の画像にする（内部パラメータは ow/sw 倍）。戻り値の ScanImg の内部パラメータはアプリの約束。
         *
         * v0.113.0：1 画素あたり「2×2 点×双線形 4 画素×3 色」の 48 回の読み出しを 1 つの式にまとめた。平均も双線形も縦横に分かれるので
         *   ¼ΣΣ B(u±h, v±h) = Σ_i Σ_j wu_i・wv_j・P(i, j)、wu_i ＝ ½[tent(u−h−i) ＋ tent(u＋h−i)]
         * と、縦横の重みの積で同じ値になる（h ≤ ½ なら 3×3 画素）。
         * zoom：ピント位置による倍率（ScanBreath）。画像を先に拡大し直す代わりに、写像を合成して 1 回で読む（読み直しのぼけも減る）
         */
        fun undistortImg(src: IntArray, sw: Int, sh: Int, fx: Double, fy: Double, cx: Double, cy: Double, k1: Double, k2: Double,
                         ow: Int, oh: Int, pose: Pose, zoom: ScanBreath.Zoom? = null, threads: Int = 1): ScanImg {
            val s = ow.toDouble() / sw
            val ofx = fx * s; val ofy = fy * s; val ocx = (cx + 0.5) * s - 0.5; val ocy = (cy + 0.5) * s - 0.5
            val rgb = IntArray(ow * oh); val gray = FloatArray(ow * oh)
            val iz = 1.0 / (zoom?.z ?: 1.0); val zx = (zoom?.ncx ?: 0.0) * sw - 0.5; val zy = (zoom?.ncy ?: 0.0) * sh - 0.5
            val gx = fx * iz; val gy = fy * iz; val bx = zx + (cx - zx) * iz; val by = zy + (cy - zy) * iz; val h = 0.25 / s * iz
            val n = floor(2 * h).toInt() + 3   // 縦横それぞれに読む画素の数（標本の幅 2h ＋ 双線形の 2 画素）
            val wp = Warp(src, sw, sh, ow, rgb, gray, doubleArrayOf(ocx, ocy, ofx, ofy, k1, k2, gx, gy, bx, by, h), n)
            fun rows(y0: Int, y1: Int) { val wu = FloatArray(n); val wv = FloatArray(n); for (y in y0 until y1) wp.row(y, wu, wv) }
            if (threads <= 1) rows(0, oh) else java.util.stream.IntStream.range(0, threads).parallel().forEach { rows(oh * it / threads, oh * (it + 1) / threads) }
            return ScanImg(ow, oh, gray, rgb, Intrinsics(ofx.toFloat(), ofy.toFloat(), (ocx + 0.5).toFloat(), (ocy + 0.5).toFloat(), ow, oh), pose)
        }

        /**
         * undistortImg の 1 行分。小さな関数に分けてある（v0.124.0）：1 つの長い関数だと、R8 が 2 つ組のレジスタを崩した命令を作り、
         * 実機で VerifyError になって仕上げが始まらなかった（v0.114.0〜v0.123.0。CI の tools/dexcheck.py で検査する）
         */
        private class Warp(val src: IntArray, val sw: Int, val sh: Int, val ow: Int, val rgb: IntArray, val gray: FloatArray, /** ocx, ocy, ofx, ofy, k1, k2, gx, gy, bx, by, h */ val c: DoubleArray, val n: Int) {
            fun row(y: Int, wu: FloatArray, wv: FloatArray) { val yn = (y - c[1]) / c[3]; val h = c[10]
                for (x in 0 until ow) { val xn = (x - c[0]) / c[2]; val r2 = xn * xn + yn * yn; val d = 1 + c[4] * r2 + c[5] * r2 * r2; val u = c[6] * xn * d + c[8]; val v = c[7] * yn * d + c[9]
                    if (u + h < 0 || v + h < 0 || u - h >= sw - 1 || v - h >= sh - 1) continue
                    val i = weights(u, h, wu); val j = weights(v, h, wv); if (n == 3 && i >= 0 && j >= 0 && i + 3 <= sw && j + 3 <= sh) fast(y * ow + x, i, j, wu, wv) else slow(y * ow + x, i, j, wu, wv) } }
            /** 位置 p の重み（½ずつの双線形 2 つの和）。戻り値は最初の画素 */
            private fun weights(p: Double, h: Double, w: FloatArray): Int { val a = p - h; val b = p + h; val i = floor(a).toInt(); val j = floor(b).toInt(); val fa = (a - i).toFloat() / 2; val fb = (b - j).toFloat() / 2
                java.util.Arrays.fill(w, 0f); w[0] = 0.5f - fa; w[1] = fa; w[j - i] += 0.5f - fb; w[j - i + 1] += fb; return i }
            /** ふつうの場合（3×3）を展開したもの */
            private fun fast(t: Int, i: Int, j: Int, wu: FloatArray, wv: FloatArray) {
                val o0 = j * sw + i; val o1 = o0 + sw; val o2 = o1 + sw; val a0 = wu[0]; val a1 = wu[1]; val a2 = wu[2]; val b0 = wv[0]; val b1 = wv[1]; val b2 = wv[2]
                val p0 = src[o0]; val p1 = src[o0 + 1]; val p2 = src[o0 + 2]; val q0 = src[o1]; val q1 = src[o1 + 1]; val q2 = src[o1 + 2]; val t0 = src[o2]; val t1 = src[o2 + 1]; val t2 = src[o2 + 2]
                val ri = (b0 * (a0 * ((p0 shr 16) and 255) + a1 * ((p1 shr 16) and 255) + a2 * ((p2 shr 16) and 255)) + b1 * (a0 * ((q0 shr 16) and 255) + a1 * ((q1 shr 16) and 255) + a2 * ((q2 shr 16) and 255)) + b2 * (a0 * ((t0 shr 16) and 255) + a1 * ((t1 shr 16) and 255) + a2 * ((t2 shr 16) and 255)) + 1e-4f).toInt()
                val gi = (b0 * (a0 * ((p0 shr 8) and 255) + a1 * ((p1 shr 8) and 255) + a2 * ((p2 shr 8) and 255)) + b1 * (a0 * ((q0 shr 8) and 255) + a1 * ((q1 shr 8) and 255) + a2 * ((q2 shr 8) and 255)) + b2 * (a0 * ((t0 shr 8) and 255) + a1 * ((t1 shr 8) and 255) + a2 * ((t2 shr 8) and 255)) + 1e-4f).toInt()
                val bi = (b0 * (a0 * (p0 and 255) + a1 * (p1 and 255) + a2 * (p2 and 255)) + b1 * (a0 * (q0 and 255) + a1 * (q1 and 255) + a2 * (q2 and 255)) + b2 * (a0 * (t0 and 255) + a1 * (t1 and 255) + a2 * (t2 and 255)) + 1e-4f).toInt()
                rgb[t] = (ri shl 16) or (gi shl 8) or bi; gray[t] = 0.299f * ri + 0.587f * gi + 0.114f * bi
            }
            private fun slow(t: Int, i: Int, j: Int, wu: FloatArray, wv: FloatArray) {
                var r = 0f; var g = 0f; var b = 0f; var ws = 0f; val inside = i >= 0 && j >= 0 && i + n <= sw && j + n <= sh
                for (q in 0 until n) { val b0 = wv[q]; if (b0 == 0f) continue; val yy = j + q; if (!inside && (yy < 0 || yy >= sh)) continue; val o = yy * sw + i
                    for (p in 0 until n) { val e = b0 * wu[p]; if (!inside && (i + p < 0 || i + p >= sw)) continue; val c = src[o + p]
                        r += e * ((c shr 16) and 255); g += e * ((c shr 8) and 255); b += e * (c and 255); ws += e } }
                if (ws < 0.2f) return; val k = (1f + 1e-6f) / ws   // 縁では入った画素だけの平均
                val ri = min(255, (r * k).toInt()); val gi = min(255, (g * k).toInt()); val bi = min(255, (b * k).toInt())
                rgb[t] = (ri shl 16) or (gi shl 8) or bi; gray[t] = 0.299f * ri + 0.587f * gi + 0.114f * bi
            }
        }
    }
}
