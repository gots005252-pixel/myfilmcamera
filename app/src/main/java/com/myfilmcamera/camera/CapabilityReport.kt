package com.myfilmcamera.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.DynamicRangeProfiles
import android.os.Build

/**
 * 仕様書の「未確認事項」を実機で確かめるための一覧。
 * トーンマップ・RAW・10bit・顔検出・AE領域数などを、全カメラ分書き出す。
 */
object CapabilityReport {

    fun build(manager: CameraManager): List<Pair<String, String>> {
        val rows = mutableListOf<Pair<String, String>>()
        rows += "端末" to "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

        for (id in manager.cameraIdList) {
            val c = manager.getCameraCharacteristics(id)
            val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraMetadata.LENS_FACING_BACK -> "背面"
                CameraMetadata.LENS_FACING_FRONT -> "前面"
                else -> "外部"
            }
            val p = "[$id $facing] "
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)

            rows += p + "ハードウェアレベル" to hwLevel(c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL))
            rows += p + "焦点距離 [mm]" to (c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString() ?: "-")
            rows += p + "絞り" to (c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.joinToString { "f/$it" } ?: "-")
            rows += p + "物理カメラ" to (if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps)
                c.physicalCameraIds.joinToString() else "-")

            rows += p + "トーンマップモード" to toneModes(c.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES))
            rows += p + "トーンカーブ最大点数" to "${c.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: "-"}"
            rows += p + "RAW (RAW_SENSOR)" to yesNo(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps)
            rows += p + "手動センサー制御" to yesNo(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps)
            rows += p + "10bit出力" to tenBit(c, caps)
            rows += p + "顔検出モード" to faceModes(c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES))
            rows += p + "最大顔数" to "${c.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: "-"}"
            rows += p + "AE領域数 / AF領域数" to
                "${c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0} / ${c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0}"
            rows += p + "NRモード" to (c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                ?.joinToString { nrName(it) } ?: "-")
            rows += p + "エッジモード" to (c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                ?.joinToString { edgeName(it) } ?: "-")
            rows += p + "露出補正" to
                "${c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)} × ${c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)} EV"
            rows += p + "ISO範囲" to "${c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: "-"}"
            rows += p + "露光時間 [ns]" to "${c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: "-"}"

            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            rows += p + "YUV最大" to (map?.getOutputSizes(ImageFormat.YUV_420_888)?.maxByOrNull { it.width * it.height }?.toString() ?: "-")
            rows += p + "RAW最大" to (map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width * it.height }?.toString() ?: "-")
            rows += p + "センサー向き" to "${c.get(CameraCharacteristics.SENSOR_ORIENTATION)}°"

            if (c.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK) {
                val isp = IspConfig.from(c)
                rows += p + "→ 本アプリの選択" to
                    "${isp.tonemapLabel} / NR=${nrName(isp.noiseReductionMode)} / エッジ=${edgeName(isp.edgeMode)}" +
                    if (isp.transferIsApproximate) "（トーンは近似）" else ""
            }
        }
        return rows
    }

    fun asText(rows: List<Pair<String, String>>): String = rows.joinToString("\n") { "${it.first}: ${it.second}" }

    private fun yesNo(b: Boolean) = if (b) "対応" else "非対応"

    private fun hwLevel(v: Int?) = when (v) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "$v"
    }

    private fun toneModes(modes: IntArray?) = modes?.joinToString {
        when (it) {
            CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE -> "CONTRAST_CURVE"
            CameraMetadata.TONEMAP_MODE_FAST -> "FAST"
            CameraMetadata.TONEMAP_MODE_HIGH_QUALITY -> "HIGH_QUALITY"
            CameraMetadata.TONEMAP_MODE_GAMMA_VALUE -> "GAMMA_VALUE"
            CameraMetadata.TONEMAP_MODE_PRESET_CURVE -> "PRESET_CURVE"
            else -> "$it"
        }
    } ?: "-"

    private fun faceModes(modes: IntArray?) = modes?.joinToString {
        when (it) {
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF -> "OFF"
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE -> "SIMPLE"
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL -> "FULL（目の位置あり）"
            else -> "$it"
        }
    } ?: "-"

    private fun tenBit(c: CameraCharacteristics, caps: IntArray): String {
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT !in caps) return "非対応"
        val profiles = c.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
            ?.supportedProfiles?.joinToString { profileName(it) } ?: ""
        return "対応 ($profiles)"
    }

    private fun profileName(p: Long) = when (p) {
        DynamicRangeProfiles.STANDARD -> "STANDARD"
        DynamicRangeProfiles.HLG10 -> "HLG10"
        DynamicRangeProfiles.HDR10 -> "HDR10"
        DynamicRangeProfiles.HDR10_PLUS -> "HDR10+"
        else -> "0x${p.toString(16)}"
    }

    fun nrName(v: Int) = when (v) {
        CameraMetadata.NOISE_REDUCTION_MODE_OFF -> "OFF"
        CameraMetadata.NOISE_REDUCTION_MODE_FAST -> "FAST"
        CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY -> "HQ"
        CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL -> "MINIMAL"
        CameraMetadata.NOISE_REDUCTION_MODE_ZERO_SHUTTER_LAG -> "ZSL"
        else -> "$v"
    }

    fun edgeName(v: Int) = when (v) {
        CameraMetadata.EDGE_MODE_OFF -> "OFF"
        CameraMetadata.EDGE_MODE_FAST -> "FAST"
        CameraMetadata.EDGE_MODE_HIGH_QUALITY -> "HQ"
        CameraMetadata.EDGE_MODE_ZERO_SHUTTER_LAG -> "ZSL"
        else -> "$v"
    }
}
