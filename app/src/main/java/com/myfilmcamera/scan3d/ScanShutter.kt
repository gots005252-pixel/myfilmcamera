package com.myfilmcamera.scan3d

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 3D スキャンの速いシャッター（v0.73.0）。ARCore の共有カメラで露出をアプリが決めるときの計算だけ（Android に依存しない）。
 *
 * 露出量 E = 露出時間 [s] × ISO を、シャッター TARGET_S（1/250 s）を目標に振り分ける。
 * ISO の上限は ARCore の自動露出が選んだ ISO の ISO_GAIN_MAX 倍（引継書：感度は 5 倍までは照合の数が落ちない）。
 * 上限に当たったら、そのぶんだけシャッターを遅くする（最長 MAX_S）。それでも暗ければ ISO を端末の上限まで上げる。
 */
object ScanShutter {
    /** 目標のシャッター。横 1920 で 600 px/s（ふつうに回る速さ）のとき約 2.4 px のぶれ */
    const val TARGET_S = 1f / 250
    const val MIN_S = 1f / 2000
    /** 30 fps の 1 コマより長くしない */
    const val MAX_S = 1f / 30
    const val ISO_GAIN_MAX = 5f
    /** ISO の上限の下限・上限（自動の ISO がごく低い・高いとき） */
    const val ISO_CAP_MIN = 200f
    const val ISO_CAP_MAX = 3200f
    /** 明るさの目標（8 bit の Y の平均）の範囲 */
    const val LUMA_MIN = 90f
    const val LUMA_MAX = 150f
    /** 1 回に動かす露出の上限 [EV] と、追い付き方（1 回で差の何割を詰めるか） */
    const val STEP_EV = 0.5f
    const val GAIN = 0.5f
    /** これより小さい変化では送り直さない [EV] */
    const val DEAD_EV = 0.06f

    data class Plan(val timeS: Float, val iso: Int)

    /** 自動露出の ISO から、速いシャッターのときの ISO の上限を決める */
    fun isoCap(autoIso: Float, isoMax: Int): Float =
        min((autoIso * ISO_GAIN_MAX).coerceIn(ISO_CAP_MIN, ISO_CAP_MAX), isoMax.toFloat())

    /** 露出量 e を、シャッターと ISO に振り分ける */
    fun split(e: Float, isoMin: Int, isoMax: Int, cap: Float, tMinDev: Float = MIN_S, tMaxDev: Float = MAX_S): Plan {
        val tLo = max(MIN_S, tMinDev); val tHi = min(MAX_S, tMaxDev)
        var t = TARGET_S.coerceIn(tLo, tHi)
        var iso = e / t
        if (iso > cap) { iso = cap; t = (e / iso).coerceAtMost(tHi) }
        if (iso * t < e) iso = min(e / t, isoMax.toFloat()) // 一番遅いシャッターでも足りないとき
        if (iso < isoMin) { iso = isoMin.toFloat(); t = (e / iso).coerceIn(tLo, tHi) }
        return Plan(t, kotlin.math.round(iso).toInt().coerceIn(isoMin, isoMax))
    }

    /** 明るさの目標：自動露出のときの明るさを、極端な所だけ丸める */
    fun lumaTarget(autoLuma: Float) = autoLuma.coerceIn(LUMA_MIN, LUMA_MAX)

    /**
     * 今の明るさ luma（8 bit の Y の平均）を目標に近づける次の露出量。Y はガンマ 2.2 として線形の比に直す。
     * 白飛び・黒つぶれでは比が小さく出るので、Y を 4〜250 に丸めてから比べる
     */
    fun next(e: Float, luma: Float, target: Float, eMin: Float, eMax: Float): Float {
        val l = luma.coerceIn(4f, 250f)
        val ev = (2.2f * ln(target / l) / ln(2f) * GAIN).coerceIn(-STEP_EV, STEP_EV)
        if (kotlin.math.abs(ev) < DEAD_EV) return e
        return (e * 2f.pow(ev)).coerceIn(eMin, eMax)
    }
}
