package com.myfilmcamera.tone

/**
 * トーンを決めるパラメータ（仕様書「トーンカーブ設計」）。
 *
 * @param highlightEv H：18%グレーから白点までの幅 [EV]。大きいほどハイライトが下がる
 * @param shadowEv    S：18%グレーから黒点までの幅 [EV]。これより暗い情報は捨てる
 * @param outBlack    Lb：出力の黒（sRGBエンコード後の値）。純黒を出さない
 * @param outWhite    Lw：出力の白（同上）。純白を出さない
 * @param midSlope    c：中間点の傾き。1未満で軟調、1超で硬調
 * @param saturation  彩度の倍率。0でモノクロ
 */
data class ToneParams(
    val id: String,      // XMPなどに書くASCIIの識別子
    val name: String,
    val highlightEv: Float,
    val shadowEv: Float,
    val outBlack: Float,
    val outWhite: Float,
    val midSlope: Float,
    val saturation: Float,
) {
    companion object {
        // ピクチャースタイル：素直な絵作り。黒と白は出し切り、白の手前だけなだらかに丸める
        /** 推奨・初期値。sRGBに近い明るさで、中間をわずかに締める */
        val STANDARD = ToneParams("standard", "スタンダード", 3.0f, 6.5f, 0.00f, 1.00f, 1.40f, 1.10f)
        /** 肌向き：コントラストと彩度を抑える */
        val PORTRAIT = ToneParams("portrait", "ポートレート", 3.5f, 6.5f, 0.00f, 1.00f, 1.15f, 0.95f)
        /** 風景向き：くっきり、鮮やか */
        val LANDSCAPE = ToneParams("landscape", "風景", 2.8f, 6.0f, 0.00f, 1.00f, 1.55f, 1.25f)

        // ネガ調：黒を浮かせ、白を抑えて、ダイナミックレンジを詰める（この2つだけ）
        val SOFT_NEGA = ToneParams("soft_nega", "ソフトネガ", 3.5f, 5.5f, 0.07f, 0.93f, 0.90f, 0.85f)
        val STANDARD_NEGA = ToneParams("standard_nega", "スタンダードネガ", 3.0f, 5.0f, 0.05f, 0.95f, 1.00f, 0.90f)

        // 黒と白は出し切る
        val PRINT = ToneParams("print", "プリント", 2.5f, 4.5f, 0.00f, 1.00f, 1.15f, 1.00f)
        val MONO_SOFT = ToneParams("mono_soft", "モノクロ", 3.5f, 6.0f, 0.00f, 1.00f, 1.00f, 0.00f)

        val PRESETS = listOf(STANDARD, PORTRAIT, LANDSCAPE, SOFT_NEGA, STANDARD_NEGA, PRINT, MONO_SOFT)
    }
}
