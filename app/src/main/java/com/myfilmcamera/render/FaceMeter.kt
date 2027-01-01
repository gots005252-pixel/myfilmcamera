package com.myfilmcamera.render

import com.myfilmcamera.camera.FaceBox
import kotlin.math.floor

/**
 * 顔を基準にした測光（評価測光のとき）。顔の明るさが TARGET_EV になるよう、画面の平均の代わりに使う値を作る。
 * 白飛びの抑え（CameraController.exposureError）と持ち上げ（PreviewRenderer の protectGain）はこの値の後ろでそのまま働くので、
 * 逆光の顔は、空を飛ばさずにゲインで明るくなる
 */
object FaceMeter {
    /** 顔の明るさの目標（18% グレーから）[EV]。肌の反射率は 18% より高いので、中間より少し明るく */
    const val TARGET_EV = 0.5f
    /** 顔のために画面の平均の狙いから明るくする・暗くする上限 [EV] */
    const val MAX_UP_EV = 1.5f
    const val MAX_DOWN_EV = 1f

    /**
     * 顔の中の明るさ [EV]：枠の中央 7 割（髪・背景を避ける）の、明暗の両端 1/4 を除いた平均（目・眼鏡の反射を避ける）。
     * @param evs 測光の画素（行は下から上）。画面の外なら NaN
     */
    fun faceEv(evs: FloatArray, w: Int, h: Int, f: FaceBox): Float {
        val x0 = floor((f.cx - 0.35f * f.w) * w).toInt().coerceAtLeast(0)
        val x1 = floor((f.cx + 0.35f * f.w) * w).toInt().coerceAtMost(w - 1)
        val cy = 1f - f.cy
        val y0 = floor((cy - 0.35f * f.h) * h).toInt().coerceAtLeast(0)
        val y1 = floor((cy + 0.35f * f.h) * h).toInt().coerceAtMost(h - 1)
        if (x1 < x0 || y1 < y0) return Float.NaN
        val v = FloatArray((x1 - x0 + 1) * (y1 - y0 + 1)) { evs[(y0 + it / (x1 - x0 + 1)) * w + x0 + it % (x1 - x0 + 1)] }
        v.sort()
        val cut = v.size / 4
        return v.copyOfRange(cut, v.size - cut).average().toFloat()
    }

    /** 顔をどれだけ優先するか（0〜1）。画面の 0.5% で半分、5% 以上で 9 割 */
    fun weight(f: FaceBox): Float = 0.5f + 0.4f * ((f.area - 0.005f) / 0.045f).coerceIn(0f, 1f)

    /** 測光の平均を顔に寄せる */
    fun blend(meanEv: Float, faceEv: Float, weight: Float): Float =
        meanEv + weight * (faceEv - TARGET_EV - meanEv).coerceIn(-MAX_UP_EV, MAX_DOWN_EV)
}
