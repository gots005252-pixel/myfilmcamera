package com.myfilmcamera.tone

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * トーンカーブ本体。仕様書の数式をそのまま実装する。
 *
 *   x = log2(Y / 0.18)
 *   t = clamp((x + S) / (S + H), 0, 1)
 *   L = Lb + (Lw - Lb) * f(t)
 *
 * f は (0,0) (t0,m) (1,1) を通る単調3次エルミート補間（Fritsch–Carlson の制限付き）。
 * 単調性が保証されるので、階調の逆転やトーンジャンプが原理的に起きない。
 *
 * プレビュー用シェーダ（Shaders.kt）は uniforms() の値を使って同じ式を評価する。
 * どちらかを変えたら必ず両方を揃えること。
 */
class ToneCurve(val params: ToneParams) {

    val t0: Float      // 18%グレーの位置
    val m: Float       // 18%グレーでの f の値
    val slopeToe: Float
    val slopeMid: Float
    val slopeShoulder: Float

    init {
        val h = params.highlightEv
        val s = params.shadowEv
        t0 = s / (s + h)
        m = (MID_GREY_OUT - params.outBlack) / (params.outWhite - params.outBlack)

        val secLeft = m / t0
        val secRight = (1f - m) / (1f - t0)
        val (toe, midL) = limit(TOE_SLOPE, params.midSlope, secLeft)
        val (midR, shoulder) = limit(params.midSlope, SHOULDER_SLOPE, secRight)
        slopeToe = toe
        slopeMid = min(midL, midR)
        slopeShoulder = shoulder
    }

    /** 正規化入力 t（0〜1）→ f(t)（0〜1） */
    fun f(tIn: Float): Float {
        val t = tIn.coerceIn(0f, 1f)
        return if (t <= t0) {
            hermite(t, 0f, t0, 0f, m, slopeToe, slopeMid)
        } else {
            hermite(t, t0, 1f, m, 1f, slopeMid, slopeShoulder)
        }
    }

    /** 線形輝度 → 正規化位置 t（窓の外は 0 / 1 に切り捨て） */
    fun normalizedPosition(yLin: Float): Float {
        val y = if (yLin < 1e-7f) 1e-7f else yLin
        val ev = (ln(y / 0.18f) / LN2)
        return ((ev + params.shadowEv) / (params.shadowEv + params.highlightEv)).coerceIn(0f, 1f)
    }

    /** 線形輝度 → 出力（sRGBエンコード後の値） */
    fun outputEncoded(yLin: Float): Float =
        params.outBlack + (params.outWhite - params.outBlack) * f(normalizedPosition(yLin))

    /** シェーダへ渡す値 */
    fun uniforms(): FloatArray = floatArrayOf(
        params.highlightEv, params.shadowEv, params.outBlack, params.outWhite,
        t0, m, slopeToe, slopeMid, slopeShoulder, params.saturation,
        params.lumaR, params.lumaG, params.lumaB,
    )

    private fun hermite(t: Float, x0: Float, x1: Float, y0: Float, y1: Float, k0: Float, k1: Float): Float {
        val hw = x1 - x0
        val u = (t - x0) / hw
        val u2 = u * u
        val u3 = u2 * u
        val h00 = 2 * u3 - 3 * u2 + 1
        val h10 = u3 - 2 * u2 + u
        val h01 = -2 * u3 + 3 * u2
        val h11 = u3 - u2
        return h00 * y0 + h10 * hw * k0 + h01 * y1 + h11 * hw * k1
    }

    /** Fritsch–Carlson：区間の両端の傾きが割線の3倍円を超えないよう縮める */
    private fun limit(k0: Float, k1: Float, secant: Float): Pair<Float, Float> {
        val a = k0 / secant
        val b = k1 / secant
        val s = a * a + b * b
        if (s <= 9f) return k0 to k1
        val tau = 3f / sqrt(s)
        return (tau * k0) to (tau * k1)
    }

    companion object {
        const val MID_GREY_OUT = 0.46f   // 18%グレーの出力（sRGBで約0.46）
        const val TOE_SLOPE = 0.35f      // 黒へ寝かせて着地させる傾き。暗部が sRGB（人の目の感じ方）より沈まない値
        const val SHOULDER_SLOPE = 0.15f // 白へ寝かせて着地させる傾き
        // ハイライトの色は必要な分だけ落とす（白に引っ張りすぎない）
        const val HIGHLIGHT_DESAT_START = 0.9f // この t（白点の約1EV手前）から彩度を下げ始める
        const val HIGHLIGHT_DESAT_MIN = 0.8f   // t=1 での彩度の倍率
        const val CLIP_START = 0.96f           // ISPの出力（エンコード後）がこれを超えたら飽和に近いとみなす
        const val CLIP_DESAT = 0.35f           // 飽和したときに彩度を下げる割合（色相のずれを目立たなくする程度）
        /** 黒の近くで彩度を落とし始める出力の明るさ（線形）。高感度で黒に残る色むらを目立たせない */
        const val DARK_DESAT_Y = 0.02f
        const val GAMUT_KEEP = 0.8f            // 色域に収まらない分のうち、彩度を残して明るさで収める割合
        private val LN2 = ln(2f)
    }
}
