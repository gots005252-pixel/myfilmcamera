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

/** 静止画の露出と姿勢（v0.75.0、Android に依存しない） */
object ScanStill {
    /** 物の明るさの目標（8 bit の Y の中央値） */
    const val TARGET_LUMA = 100f
    /** プレビューからの露出の倍率の範囲（−2 EV〜＋4 EV） */
    const val RATIO_MIN = 0.25f
    const val RATIO_MAX = 16f

    /** プレビューの露出量 eFrame（露出時間 × ISO）と物の明るさ yObj から、静止画の露出量 */
    fun exposure(eFrame: Float, yObj: Float, yHi: Float = -1f): Float {
        var r = Math.pow((TARGET_LUMA / yObj.coerceAtLeast(4f)).toDouble(), 2.2).toFloat().coerceIn(RATIO_MIN, RATIO_MAX)
        // v0.77.0：物のまわり（箱の写る範囲）の明るい側（90%）が HI_LUMA を超えないように上げ幅を抑える。
        // 実機 Scan_20261213_203446 は +4 EV で静止画の 70〜90% が白とびし、照合も色合わせもできなかった
        if (yHi > 0f) r = min(r, max(1f, Math.pow((HI_LUMA / yHi).toDouble(), 2.2).toFloat()))
        return eFrame * r
    }

    /** 静止画で白とびさせない明るさの上限（8 bit の Y） */
    const val HI_LUMA = 225f

    /** 箱の 8 隅を写した範囲全体の Y の 90% 点（物と、そのまわりの床）。写っていなければ -1 */
    fun boxHighLuma(y: ByteArray, w: Int, h: Int, pose: Pose, fx: Float, fy: Float, cx: Float, cy: Float, center: FloatArray, size: Float): Float {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        val c = FloatArray(3); val hs = size / 2
        for (i in 0 until 8) {
            pose.toCam(center[0] + if (i and 1 == 0) -hs else hs, center[1] + if (i and 2 == 0) -hs else hs, center[2] + if (i and 4 == 0) -hs else hs, c)
            if (c[2] <= 0.05f) return -1f
            val u = fx * c[0] / c[2] + cx; val v = fy * c[1] / c[2] + cy
            x0 = minOf(x0, u); x1 = maxOf(x1, u); y0 = minOf(y0, v); y1 = maxOf(y1, v)
        }
        val ax = x0.toInt().coerceIn(0, w - 1); val bx = x1.toInt().coerceIn(0, w - 1)
        val ay = y0.toInt().coerceIn(0, h - 1); val by = y1.toInt().coerceIn(0, h - 1)
        if (bx - ax < 4 || by - ay < 4) return -1f
        val hist = IntArray(256); var n = 0
        var yy = ay; while (yy <= by) { var xx = ax; while (xx <= bx) { hist[y[yy * w + xx].toInt() and 255]++; n++; xx += 4 }; yy += 4 }
        var acc = 0; for (i in 0 until 256) { acc += hist[i]; if (acc * 10 >= n * 9) return i.toFloat() }
        return -1f
    }

    /**
     * 物の明るさ：箱の 8 隅を写した範囲の、中央の半分（縦横とも）の Y の中央値。y は w×h の Y（NV21 の先頭）。
     * 箱が写っていなければ -1
     */
    fun objectLuma(y: ByteArray, w: Int, h: Int, pose: Pose, fx: Float, fy: Float, cx: Float, cy: Float, center: FloatArray, size: Float): Float {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        val c = FloatArray(3); val hs = size / 2
        for (i in 0 until 8) {
            pose.toCam(center[0] + if (i and 1 == 0) -hs else hs, center[1] + if (i and 2 == 0) -hs else hs, center[2] + if (i and 4 == 0) -hs else hs, c)
            if (c[2] <= 0.05f) return -1f
            val u = fx * c[0] / c[2] + cx; val v = fy * c[1] / c[2] + cy
            x0 = minOf(x0, u); x1 = maxOf(x1, u); y0 = minOf(y0, v); y1 = maxOf(y1, v)
        }
        val qx = (x1 - x0) / 4; val qy = (y1 - y0) / 4
        val ax = (x0 + qx).toInt().coerceIn(0, w - 1); val bx = (x1 - qx).toInt().coerceIn(0, w - 1)
        val ay = (y0 + qy).toInt().coerceIn(0, h - 1); val by = (y1 - qy).toInt().coerceIn(0, h - 1)
        if (bx - ax < 4 || by - ay < 4) return -1f
        val hist = IntArray(256); var n = 0
        var yy = ay; while (yy <= by) { var xx = ax; while (xx <= bx) { hist[y[yy * w + xx].toInt() and 255]++; n++; xx += 4 }; yy += 4 }
        var acc = 0; for (i in 0 until 256) { acc += hist[i]; if (acc * 2 >= n) return i.toFloat() }
        return -1f
    }

    /**
     * 静止画の姿勢：同じ写真の CPU 画像の姿勢を調整で直した分（baC と arC の差）を、静止画の ARCore の姿勢 arS にも当てる。
     * R' = Rb Rc^T Rs、t' = Rb Rc^T (ts − tc) + tb
     */
    fun transfer(baC: Pose, arC: Pose, arS: Pose): Pose {
        val a = baC.r; val c = arC.r; val s = arS.r
        // m = Rb Rc^T
        val m = FloatArray(9)
        for (i in 0 until 3) for (j in 0 until 3) m[i * 3 + j] = a[i * 3] * c[j * 3] + a[i * 3 + 1] * c[j * 3 + 1] + a[i * 3 + 2] * c[j * 3 + 2]
        val r = FloatArray(9)
        for (i in 0 until 3) for (j in 0 until 3) r[i * 3 + j] = m[i * 3] * s[j] + m[i * 3 + 1] * s[3 + j] + m[i * 3 + 2] * s[6 + j]
        val d = floatArrayOf(arS.t[0] - arC.t[0], arS.t[1] - arC.t[1], arS.t[2] - arC.t[2])
        val t = FloatArray(3) { i -> m[i * 3] * d[0] + m[i * 3 + 1] * d[1] + m[i * 3 + 2] * d[2] + baC.t[i] }
        return Pose(r, t)
    }
}
