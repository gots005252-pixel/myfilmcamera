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
 * @param clip        白飛び・黒つぶれを許す画面の割合（白側・黒側それぞれ）。
 *                    H と S は場面に合わせて「この割合だけが窓の外に出る」まで狭める（プリセットの値が上限）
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
    val clip: Float = 0f,
) {
    /**
     * ネガ（どの絵作りにも重ねられる）：画面の5%までの白飛び・黒つぶれを許してダイナミックレンジを絞り、
     * 黒を浮かせ、白を抑え、中間と色を少し柔らかくする。
     */
    fun nega(): ToneParams = copy(
        id = "$id+nega",
        name = "$name・ネガ",
        outBlack = NEGA_BLACK,
        outWhite = NEGA_WHITE,
        midSlope = midSlope * NEGA_SOFTEN,
        saturation = saturation * NEGA_SOFTEN,
        clip = CLIP_NEGA,
    )

    companion object {
        /** 白と黒をはっきり出す絵作り：はみ出してよいのは各0.5% */
        const val CLIP_CLEAR = 0.005f
        /** ネガ系：各5%まで白飛び・黒つぶれを許す */
        const val CLIP_NEGA = 0.05f
        const val NEGA_BLACK = 0.06f
        const val NEGA_WHITE = 0.94f
        const val NEGA_SOFTEN = 0.85f
        /** 硬調：各2%まで */
        const val CLIP_HARD = 0.02f

        // ピクチャースタイル：素直な絵作り。場面ごとに白と黒が必ず出る（はみ出すのは画面の0.5%まで）
        /** 推奨・初期値。sRGBに近い明るさで、中間をわずかに締める */
        val STANDARD = ToneParams("standard", "スタンダード", 3.0f, 6.5f, 0.00f, 1.00f, 1.40f, 1.10f, CLIP_CLEAR)
        /** 肌向き：コントラストと彩度を抑える */
        val PORTRAIT = ToneParams("portrait", "ポートレート", 3.5f, 6.5f, 0.00f, 1.00f, 1.15f, 0.95f, CLIP_CLEAR)
        /** 風景向き：くっきり、鮮やか */
        val LANDSCAPE = ToneParams("landscape", "風景", 2.8f, 6.0f, 0.00f, 1.00f, 1.55f, 1.25f, CLIP_CLEAR)
        /** 鮮やか：中間を締め、彩度を大きく上げる */
        val VIVID = ToneParams("vivid", "ビビッド", 2.8f, 6.0f, 0.00f, 1.00f, 1.50f, 1.45f, CLIP_CLEAR)
        /** スタンダードと同じ階調のモノクロ */
        val MONO = ToneParams("mono", "ノーマルモノクロ", 3.0f, 6.5f, 0.00f, 1.00f, 1.40f, 0.00f, CLIP_CLEAR)
        /** 硬調のモノクロ：窓を狭くして中間を強く立て、白飛び・黒つぶれを2%まで許す */
        val HARD_MONO = ToneParams("mono_hard", "ハードモノクロ", 2.2f, 4.0f, 0.00f, 1.00f, 1.90f, 0.00f, CLIP_HARD)


        // 黒と白は出し切る
        val PRINT = ToneParams("print", "プリント", 2.5f, 4.5f, 0.00f, 1.00f, 1.15f, 1.00f, CLIP_CLEAR)

        val PRESETS = listOf(STANDARD, PORTRAIT, LANDSCAPE, VIVID, MONO, HARD_MONO, PRINT)
    }
}
