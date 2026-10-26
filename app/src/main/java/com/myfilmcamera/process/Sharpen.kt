package com.myfilmcamera.process

import kotlin.math.max
import kotlin.math.min

/**
 * 場所ごとに強さを変えるシャープネス（プレビュー・動画は Shaders.FRAGMENT の nrColor、静止画は NoiseReduction.denoisePlane）。
 * 両方とも同じ式。どちらかを変えたら必ず両方をそろえる。
 *
 * ノイズリダクションと同じ多重解像度の帯域（細部）を、輝度だけ、次の条件をすべて満たす所で強める：
 *  1. ノイズより十分大きい細部だけ（帯域の大きさが測ったノイズの SHARP_NOISE_K 倍を超えるほど強める）。
 *     ノイズ・平らな所・なだらかなグラデーション（8bit の段も含む）は強めない
 *  2. もともとくっきりした強い輪郭は控える（縁取り＝ハローの元）。弱い模様・質感ほど強める
 *  3. 黒の近く（ノイズが目立つ）と白の近く（飽和の境目）は控える
 *  4. 動いている所（時間方向の平均を使っていない所）は少し控える（動画で、ぶれの輪郭を硬くしない）
 * さらに、強めた結果が周りの画素の明るさの範囲を大きく越えないよう抑え（ハロー防止）、
 * RGB のどれかが 0〜1 からはみ出すなら、はみ出さない所まで弱める（色相のずれ・色の飽和を防ぐ。輝度だけを動かすので色差は変わらない）。
 * 全体の強さは、設定（切・弱・中・強）× ノイズの多さ（高感度ほど弱く）。ズームで引き伸ばした絵は帯域の間隔が倍率に合わせて広がるので、
 * 「センサーの画素の細かさ」の細部を強めることになる。
 */
object Sharpen {
    /** 帯域ごとの重み（1・2・4 画素の帯域）。細かい帯域ほど強く */
    val BAND_W = floatArrayOf(1.0f, 0.6f, 0.3f)
    const val BANDS = 3
    /** ノイズの何倍から細部とみなすか */
    const val NOISE_K = 2.0f
    /** ノイズの下限（0〜1 の値。8bit の段 1 つ分ほど） */
    const val NOISE_MIN = 0.8f / 255f
    /** これより大きい帯域（強い輪郭）は強めを控える（0〜1 の値） */
    const val EDGE = 0.04f
    /** 周りの範囲を越えてよい量：範囲の幅に対する割合と、下限 */
    const val OVERSHOOT = 0.15f
    const val OVERSHOOT_MIN = 1.5f / 255f

    /**
     * 設定（0 = 切、1 = 弱、2 = 中、3 = 強）→ 全体の強さ。
     * 「中」は適正値（斜めの境目で測った MTF から決めた base。EdgeMtf.fitGain）、弱・強はその 0.5・1.5 倍
     */
    fun gain(level: Int, base: Float = DEFAULT_BASE): Float = base * when (level) { 1 -> 0.5f; 2 -> 1.0f; 3 -> 1.5f; else -> 0f }

    /** 測っていないときの「中」の強さ */
    const val DEFAULT_BASE = 1.0f

    /** 適正値を覚える単位：カメラとズームの段 */
    fun key(cam: String, scale: Float): String = "${cam.ifEmpty { "-" }}|z${kotlin.math.log2(scale.coerceAtLeast(1f)).let { kotlin.math.round(it).toInt() }}"

    /** ノイズの多さ（いちばん細かい帯域の輝度ノイズ、8bit の値）で全体の強さを下げる */
    fun noiseFactor(sigmaLsb: Float): Float = 1f / (1f + (sigmaLsb / 4f) * (sigmaLsb / 4f))

    /** 明るさ（0〜1、エンコード後）による重み */
    fun lumaWeight(e: Float): Float = smooth(0.04f, 0.15f, e) * (1f - smooth(0.88f, 0.98f, e))

    /** 1つの帯域の強め方：帯域の値 g（ノイズリダクション後）→ 足す量 */
    fun extra(g: Float, noise: Float, band: Int, gain: Float): Float {
        val n = max(noise * NOISE_K, NOISE_MIN)
        val g2 = g * g
        val gate = g2 / (g2 + n * n)
        val e = g / EDGE
        val taper = 1f / (1f + e * e)
        return g * gain * BAND_W[band] * gate * taper
    }

    /** 周りの範囲 [lo, hi] から大きく出ないよう抑える */
    fun limit(y: Float, base: Float, lo0: Float, hi0: Float): Float {
        val lo = min(lo0, base)
        val hi = max(hi0, base)
        val m = max((hi - lo) * OVERSHOOT, OVERSHOOT_MIN)
        return y.coerceIn(lo - m, hi + m)
    }

    /**
     * 輝度の変化 dy を、RGB のどれも 0〜1 を出ない範囲に収める（色差は変えない＝RGB に同じだけ足すのと同じ）。
     * @param minC・maxC 変化前の RGB の最小・最大（0〜1）
     */
    fun gamutLimit(dy: Float, minC: Float, maxC: Float): Float =
        if (dy > 0f) min(dy, max(1f - maxC, 0f)) else max(dy, -max(minC, 0f))

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
}
