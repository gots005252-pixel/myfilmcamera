package com.myfilmcamera.tone

import kotlin.math.pow

/**
 * カメラ（ISP）が出してくるデータの伝達関数。
 * ISPに何のトーンカーブを設定できたかで決まる（IspConfig参照）。
 */
enum class Transfer(val label: String, val glslId: Int) {
    SRGB("sRGB", 0),
    GAMMA_22("ガンマ2.2", 1);

    /** エンコード値 → 線形 */
    fun decode(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        return when (this) {
            SRGB -> if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
            GAMMA_22 -> x.pow(2.2f)
        }
    }

    companion object {
        /** 線形 → sRGBエンコード（出力は常にsRGB） */
        fun encodeSrgb(lin: Float): Float {
            val x = lin.coerceIn(0f, 1f)
            return if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1f / 2.4f) - 0.055f
        }

        fun decodeSrgb(v: Float): Float = SRGB.decode(v)
    }
}
