package com.myfilmcamera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.TonemapCurve
import android.util.Range
import android.util.Rational
import com.myfilmcamera.tone.Transfer
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * ISP（カメラ内処理）をどう設定するか。端末が対応している中から、
 * 「トーンが既知（＝アプリ側で正確に線形へ戻せる）」「NR・シャープが弱い」設定を選ぶ。
 */
class IspConfig private constructor(
    val tonemapMode: Int,
    val tonemapCurve: TonemapCurve?,
    val transfer: Transfer,
    /** ISPのトーンが分からず sRGB とみなしている場合 true（精度が落ちる） */
    val transferIsApproximate: Boolean,
    val noiseReductionMode: Int,
    val edgeMode: Int,
    val aeCompRange: Range<Int>,
    val aeCompStep: Rational,
) {
    val tonemapLabel: String
        get() = when (tonemapMode) {
            CameraMetadata.TONEMAP_MODE_PRESET_CURVE -> "PRESET_CURVE (sRGB)"
            CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE -> "CONTRAST_CURVE (sRGB相当を自作)"
            CameraMetadata.TONEMAP_MODE_GAMMA_VALUE -> "GAMMA_VALUE (2.2)"
            else -> "端末既定（sRGBと仮定）"
        }

    private val stepEv: Float get() = aeCompStep.toFloat()

    /**
     * 露出補正の割り振り。
     * ISP側は「ユーザー補正 − ヘッドルーム」で暗めに撮り、アプリ側のゲインで戻す。
     * 8bitのYUVでも白点H（18%グレー+3EV前後）までの情報を残すため。
     * @return ISPに渡す補正ステップ数と、アプリで掛けるゲイン
     */
    fun splitExposure(userEv: Float, headroomEv: Float): Pair<Int, Float> {
        val wantSteps = ((userEv - headroomEv) / stepEv).roundToInt()
        val steps = wantSteps.coerceIn(aeCompRange.lower, aeCompRange.upper)
        val ispEv = steps * stepEv
        val gain = 2f.pow(userEv - ispEv)
        return steps to gain
    }

    fun ispEvOf(steps: Int): Float = steps * stepEv

    fun applyTo(b: CaptureRequest.Builder) {
        b.set(CaptureRequest.TONEMAP_MODE, tonemapMode)
        when (tonemapMode) {
            CameraMetadata.TONEMAP_MODE_PRESET_CURVE ->
                b.set(CaptureRequest.TONEMAP_PRESET_CURVE, CameraMetadata.TONEMAP_PRESET_CURVE_SRGB)
            CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE ->
                b.set(CaptureRequest.TONEMAP_CURVE, tonemapCurve)
            CameraMetadata.TONEMAP_MODE_GAMMA_VALUE ->
                b.set(CaptureRequest.TONEMAP_GAMMA, 2.2f)
        }
        b.set(CaptureRequest.NOISE_REDUCTION_MODE, noiseReductionMode)
        b.set(CaptureRequest.EDGE_MODE, edgeMode)
    }

    companion object {
        fun from(chars: CameraCharacteristics): IspConfig {
            val toneModes = chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: IntArray(0)
            val maxPoints = chars.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 0

            var mode = CameraMetadata.TONEMAP_MODE_FAST
            var curve: TonemapCurve? = null
            var transfer = Transfer.SRGB
            var approximate = false
            when {
                CameraMetadata.TONEMAP_MODE_PRESET_CURVE in toneModes ->
                    mode = CameraMetadata.TONEMAP_MODE_PRESET_CURVE
                CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE in toneModes && maxPoints >= 32 -> {
                    mode = CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE
                    curve = srgbCurve(minOf(64, maxPoints))
                }
                CameraMetadata.TONEMAP_MODE_GAMMA_VALUE in toneModes -> {
                    mode = CameraMetadata.TONEMAP_MODE_GAMMA_VALUE
                    transfer = Transfer.GAMMA_22
                }
                else -> approximate = true
            }

            val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
            // ノイズリダクションは使わない（切れなければ最小）
            val nr = when {
                CameraMetadata.NOISE_REDUCTION_MODE_OFF in nrModes -> CameraMetadata.NOISE_REDUCTION_MODE_OFF
                CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL in nrModes -> CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL
                else -> CameraMetadata.NOISE_REDUCTION_MODE_FAST
            }
            val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
            val edge = when {
                CameraMetadata.EDGE_MODE_OFF in edgeModes -> CameraMetadata.EDGE_MODE_OFF
                else -> CameraMetadata.EDGE_MODE_FAST
            }

            return IspConfig(
                tonemapMode = mode,
                tonemapCurve = curve,
                transfer = transfer,
                transferIsApproximate = approximate,
                noiseReductionMode = nr,
                edgeMode = edge,
                aeCompRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0),
                aeCompStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP) ?: Rational(1, 3),
            )
        }

        /** 線形 → sRGBエンコードのカーブ。暗部に点を多く置く */
        private fun srgbCurve(points: Int): TonemapCurve {
            val arr = FloatArray(points * 2)
            for (i in 0 until points) {
                val x = (i / (points - 1f)).pow(2)
                arr[i * 2] = x
                arr[i * 2 + 1] = Transfer.encodeSrgb(x)
            }
            return TonemapCurve(arr, arr.copyOf(), arr.copyOf())
        }
    }
}
