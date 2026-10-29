package com.myfilmcamera.process

import kotlin.math.max

/**
 * 時間方向のノイズリダクションで、前のコマまでの平均をどれだけ使うか（今のコマの割合の下限 = uMinA）。
 * 一律にせず、そのときの条件で変える：
 *  - ノイズが少ない（低感度・NR の強さが小さい）ほど前のコマを使わない。平均する必要が薄く、揺らぎ・残像の害の方が大きい
 *  - 画面が動いている（手ぶれ・ズームで拡大した揺れ）ほど使わない。ずれた前のコマを重ねると、細かい模様が揺らぐ
 *  - シャッターが速いほど動きに厳しく。遅いシャッターは1コマの中でぶれて輪郭がなだらかなので、少しのずれは目立たない
 * 今のコマの割合 a のとき、平均に使っているコマ数の目安は (2 − a) / a（a = 0.25 で約7コマ、0.5 で3コマ、1 で1コマ）
 */
object TemporalWeight {
    /** いちばん強く平均するときの今のコマの割合 */
    const val MIN_A = 0.25f
    /** 低感度（ISO 400 未満）での下限（平均は3コマ程度まで） */
    const val LOW_ISO_MIN_A = 0.5f
    /** 光学式手ぶれ補正で、ジャイロの揺れのうち映像に残る割合の見積もり */
    const val OIS_RESIDUAL = 0.5f
    /** 高感度（ISO 3200 以上）で、揺れによる平均の減らし方をどれだけ弱めるか */
    const val HIGH_ISO_KEEP = 0.6f

    /**
     * @param strength NR の強さ（0〜1）
     * @param iso センサーの感度
     * @param motionPx 1コマの間の画面の動き [映像の画素]（ジャイロから見積もった値）
     * @param exposureFrac 露出時間 ÷ コマの間隔（0〜1）
     */
    fun minA(strength: Float, iso: Int, motionPx: Float, exposureFrac: Float): Float {
        if (strength <= 0f) return 1f
        var base = MIN_A + (1f - MIN_A) * (1f - strength.coerceIn(0f, 1f))
        if (iso < 400) base = max(base, LOW_ISO_MIN_A)
        val blur = 1f - 0.5f * exposureFrac.coerceIn(0f, 1f)
        // 高感度ではノイズの害の方が大きいので、揺れていても平均をやめきらない（動いた所は画素ごとの判定で今のコマだけになる）
        val keep = 1f - HIGH_ISO_KEEP * smooth(800f, 3200f, iso.toFloat())
        val m = smooth(0.3f, 1.5f, motionPx * blur) * keep
        return (base + (1f - base) * m).coerceIn(MIN_A, 1f)
    }

    /** 平均に使っているコマ数の目安 */
    fun frames(a: Float): Float = (2f - a) / a.coerceAtLeast(0.05f)

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
}
