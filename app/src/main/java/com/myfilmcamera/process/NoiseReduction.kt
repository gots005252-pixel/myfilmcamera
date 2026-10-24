package com.myfilmcamera.process

import kotlin.math.exp
import kotlin.math.min

/**
 * ノイズリダクション（プレビュー・動画のシェーダと、静止画の CPU で同じ考え方）。
 *
 * 方針（「潰しすぎない」ための指標）：
 *  1. ノイズの量は推測せず、その場の画像から測る（Immerkær の方法：3×3 の2次差分の絶対値の中央値）。
 *     端末ごとの係数を決め打ちしないので、ISO やセンサーが変わってもそのまま合う。
 *     ISPの sRGB 出力では、光のノイズ（√明るさ）がエンコードでほぼ打ち消され、明るさによらず一定とみなせる
 *  2. かける強さは ISO で決める：実効 ISO（センサーの ISO × ハイライト優先で足したゲイン）が 400 から効き始め、800 で最大
 *  3. 輝度：測ったノイズの 2 倍より小さい差だけをならす（それより大きい差＝輪郭・模様は残す）。
 *     ならした分の 40% は戻し、細かい粒状感を残す（のっぺりさせない）
 *  4. 色：色のノイズ（赤・緑のまだら）は目障りで、目は色の細かさに鈍いので、広め・強めにならす。
 *     ただし輝度の差が大きい所（輪郭）と色の差が大きい所は混ぜない（色のにじみを防ぐ）。15% を戻す
 *  5. トーンカーブの前（ISPの出力のまま）にかける。暗部を持ち上げた後よりノイズの形が素直なため
 */
object NoiseReduction {
    const val ISO_START = 400f
    const val ISO_FULL = 800f
    /** 輝度：ノイズの何倍までの差をならすか */
    const val LUMA_RANGE = 2.0f
    /** 色：輝度の差の許し幅（ノイズの何倍か）。色の差はこの 2 倍まで */
    const val CHROMA_RANGE = 3.0f
    const val LUMA_KEEP = 0.4f
    const val CHROMA_KEEP = 0.15f
    /** 測ったノイズの上限（0〜1）。模様を誤ってノイズと測ったときの暴走を防ぐ */
    const val MAX_SIGMA = 0.04f

    /** 実効 ISO → 強さ（0〜1） */
    fun strength(isoEff: Float): Float {
        val u = ((isoEff - ISO_START) / (ISO_FULL - ISO_START)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    /**
     * 輝度（8bit）のノイズの標準偏差を測る（0〜1）。step ごとに 3×3 を取り、2次差分の絶対値の中央値から求める。
     * 平らな所のノイズで決まり、輪郭が半分を超えない限り影響を受けない。
     */
    fun estimateSigma(bytes: ByteArray, w: Int, h: Int, rowStride: Int, pixStride: Int, step: Int): Float {
        val hist = IntArray(1024)
        var n = 0
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                fun p(dx: Int, dy: Int) = bytes[(y + dy) * rowStride + (x + dx) * pixStride].toInt() and 0xFF
                val v = p(-1, -1) - 2 * p(0, -1) + p(1, -1) -
                    2 * p(-1, 0) + 4 * p(0, 0) - 2 * p(1, 0) +
                    p(-1, 1) - 2 * p(0, 1) + p(1, 1)
                hist[min(1023, if (v < 0) -v else v)]++
                n++
                x += step
            }
            y += step
        }
        if (n < 16) return 0f
        // 中央値（ヒストグラムの真ん中）。マスクの二乗和は 36 → 雑音の 6 倍、半正規分布の中央値は 0.6745σ
        var acc = 0
        var med = 0
        for (i in hist.indices) { acc += hist[i]; if (acc * 2 >= n) { med = i; break } }
        return (med / (0.6745f * 6f) / 255f).coerceIn(0f, MAX_SIGMA)
    }

    /**
     * 静止画の YUV（4:2:0）にかけ、詰めた配列（行の間隔＝幅、画素の間隔＝1）で返す。
     * @param sigma ノイズの標準偏差（0〜1、強さを掛けた後）。0 なら何もしない
     */
    fun reduce(f: YuvToneProcessor.YuvFrame, sigma: Float): YuvToneProcessor.YuvFrame {
        if (sigma <= 0f) return f
        val w = f.width
        val h = f.height
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        val s = sigma * 255f

        // 輝度：3×3、距離の重み（ガウス σ=1px）× 差の重み
        val ly = s * LUMA_RANGE
        val rangeY = FloatArray(256) { d -> exp(-0.5f * d * d / (ly * ly)) }
        val spatial = floatArrayOf(0.368f, 0.607f, 0.368f, 0.607f, 1f, 0.607f, 0.368f, 0.607f, 0.368f)
        val yOut = ByteArray(w * h)
        val yb = f.y
        val yr = f.yRowStride
        val yp = f.yPixelStride
        fun yAt(x: Int, y: Int) = yb[y.coerceIn(0, h - 1) * yr + x.coerceIn(0, w - 1) * yp].toInt() and 0xFF
        val bands = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        runBands(h, bands) { y0, y1 ->
            for (y in y0 until y1) for (x in 0 until w) {
                val c = yAt(x, y)
                var sum = 0f
                var wt = 0f
                var k = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val v = yAt(x + dx, y + dy)
                    val d = if (v > c) v - c else c - v
                    val ww = spatial[k++] * rangeY[d]
                    sum += v * ww
                    wt += ww
                }
                val filt = sum / wt
                val out = filt + (c - filt) * LUMA_KEEP
                yOut[y * w + x] = (out + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }

        // 色：色差の面（縦横1/2）で 3×3（全画素では 6px 四方）。輝度の差・色の差の大きい所は混ぜない。
        // 差はシェーダと同じ尺度（B−Y、R−Y）で測る：B−Y = 1.772(U−128)、R−Y = 1.402(V−128)
        val lc = s * CHROMA_RANGE
        val inv2y = 1f / (2f * lc * lc)
        val inv2c = 1f / (2f * 4f * lc * lc)
        val uOut = ByteArray(cw * ch)
        val vOut = ByteArray(cw * ch)
        val ub = f.u
        val vb = f.v
        val cr = f.uvRowStride
        val cp = f.uvPixelStride
        fun cIdx(x: Int, y: Int) = y.coerceIn(0, ch - 1) * cr + x.coerceIn(0, cw - 1) * cp
        runBands(ch, bands) { y0, y1 ->
            for (y in y0 until y1) for (x in 0 until cw) {
                val i0 = cIdx(x, y)
                val u0 = (ub[i0].toInt() and 0xFF).toFloat()
                val v0 = (vb[i0].toInt() and 0xFF).toFloat()
                val l0 = yAt(2 * x, 2 * y)
                var su = 0f
                var sv = 0f
                var wt = 0f
                for (dy in -1..1) for (dx in -1..1) {
                    val i = cIdx(x + dx, y + dy)
                    val u = (ub[i].toInt() and 0xFF).toFloat()
                    val v = (vb[i].toInt() and 0xFF).toFloat()
                    val dl = (yAt(2 * (x + dx), 2 * (y + dy)) - l0).toFloat()
                    val du = 1.772f * (u - u0)
                    val dv = 1.402f * (v - v0)
                    val ww = exp(-dl * dl * inv2y - (du * du + dv * dv) * inv2c)
                    su += u * ww
                    sv += v * ww
                    wt += ww
                }
                val fu = su / wt
                val fv = sv / wt
                uOut[y * cw + x] = (fu + (u0 - fu) * CHROMA_KEEP + 0.5f).toInt().coerceIn(0, 255).toByte()
                vOut[y * cw + x] = (fv + (v0 - fv) * CHROMA_KEEP + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        return YuvToneProcessor.YuvFrame(w, h, yOut, uOut, vOut, w, 1, cw, 1)
    }

    private fun runBands(rows: Int, bands: Int, body: (Int, Int) -> Unit) {
        val bandH = (rows + bands - 1) / bands
        val threads = (0 until bands).map { b ->
            Thread { body(b * bandH, min(rows, (b + 1) * bandH)) }.apply { start() }
        }
        threads.forEach { it.join() }
    }

    /** 測ったノイズ σ（0〜1）を、強さを掛けたうえで返す。測れない・弱いときは 0 */
    fun effectiveSigma(measured: Float, isoEff: Float): Float = measured * strength(isoEff)
}
