package com.myfilmcamera.process

import kotlin.math.max

/**
 * 時間方向のノイズリダクションで、前のコマまでの平均をどれだけ使うか（今のコマの割合の下限 = uMinA）。
 * ノイズが少ない（低感度・NR の強さが小さい）ほど前のコマを使わない。平均する必要が薄く、揺らぎ・残像の害の方が大きい。
 * 画面の動きは画面全体では見ない：動いた所は画素ごとの判定（Shaders.TEMPORAL_FRAGMENT の 3×3 と粗い物差し）で
 * 今のコマだけになる。以前はジャイロの揺れで画面全体の平均も減らしていたが、光学式手ぶれ補正で像が止まっていても
 * 平均が減り、画素ごとの判定とも二重だった（v0.45.0 で廃止）。
 * 今のコマの割合 a のとき、平均に使っているコマ数の目安は (2 − a) / a（a = 0.25 で約7コマ、0.5 で3コマ、1 で1コマ）
 */
object TemporalWeight {
    /** いちばん強く平均するときの今のコマの割合 */
    const val MIN_A = 0.25f
    /** 低感度（ISO 400 未満）での下限（平均は3コマ程度まで） */
    const val LOW_ISO_MIN_A = 0.5f

    /**
     * @param strength NR の強さ（0〜1）
     * @param iso センサーの感度
     */
    fun minA(strength: Float, iso: Int): Float {
        if (strength <= 0f) return 1f
        var base = MIN_A + (1f - MIN_A) * (1f - strength.coerceIn(0f, 1f))
        if (iso < 400) base = max(base, LOW_ISO_MIN_A)
        return base.coerceIn(MIN_A, 1f)
    }

    /** 平均に使っているコマ数の目安 */
    fun frames(a: Float): Float = (2f - a) / a.coerceAtLeast(0.05f)
}
