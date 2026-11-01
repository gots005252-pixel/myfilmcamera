package com.myfilmcamera.process

import kotlin.math.max

/**
 * 時間方向のノイズリダクションで、前のコマまでの平均をどれだけ使うか（今のコマの割合の下限 = uMinA）。
 *  - ノイズが少ない（低感度・NR の強さが小さい）ほど前のコマを使わない。平均する必要が薄く、揺らぎ・残像の害の方が大きい
 *  - 意図して振っている（ジャイロで毎秒 PAN_START_DEG 度より速い）間は使わない。振りの間は画面全体が動き、
 *    ISO の高いノイズに埋もれる程度の模様の動きは画素ごとの判定では見分けられず、前のコマが混ざって残る
 *    （エミュレータの A/B 試験で、振りの動いた所の誤差が v0.44.0 より 23% 大きかった）
 *  - 手の揺れ（毎秒 1〜2° 程度）では減らさない。光学式手ぶれ補正で像は止まっているので、動いた所は画素ごとの判定
 *    （Shaders.TEMPORAL_FRAGMENT の 3×3 と粗い物差し）に任せる（以前は手の揺れでも平均が減っていた：0.39.0 の不具合）
 *  - 高感度ではノイズの害の方が大きいので、振っていても平均をやめきらない
 * 今のコマの割合 a のとき、平均に使っているコマ数の目安は (2 − a) / a（a = 0.25 で約7コマ、0.5 で3コマ、1 で1コマ）
 */
object TemporalWeight {
    /** いちばん強く平均するときの今のコマの割合 */
    const val MIN_A = 0.25f
    /** 低感度（ISO 400 未満）での下限（平均は3コマ程度まで） */
    const val LOW_ISO_MIN_A = 0.5f
    /** 振りとみなし始める速さと、平均をやめる速さ [°/s] */
    const val PAN_START_DEG = 3f
    const val PAN_FULL_DEG = 8f
    /** 高感度（ISO 3200 以上）で、振りによる平均の減らし方をどれだけ弱めるか */
    const val HIGH_ISO_KEEP = 0.6f

    /**
     * @param strength NR の強さ（0〜1）
     * @param iso センサーの感度
     * @param panRadS 端末の向きが変わる速さ [rad/s]（GyroRate）
     */
    fun minA(strength: Float, iso: Int, panRadS: Float = 0f): Float {
        if (strength <= 0f) return 1f
        var base = MIN_A + (1f - MIN_A) * (1f - strength.coerceIn(0f, 1f))
        if (iso < 400) base = max(base, LOW_ISO_MIN_A)
        val deg = Math.toDegrees(panRadS.toDouble()).toFloat()
        val keep = 1f - HIGH_ISO_KEEP * smoothstep(800f, 3200f, iso.toFloat())
        val m = smoothstep(PAN_START_DEG, PAN_FULL_DEG, deg) * keep
        return (base + (1f - base) * m).coerceIn(MIN_A, 1f)
    }

    /** 平均に使っているコマ数の目安 */
    fun frames(a: Float): Float = (2f - a) / a.coerceAtLeast(0.05f)
}
