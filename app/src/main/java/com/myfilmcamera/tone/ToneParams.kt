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
 * @param clip        黒つぶれを許す画面の割合。S は場面に合わせて「この割合だけが窓の外に出る」まで狭める（プリセットの値が上限）
 * @param clipWhite   白飛びを許す画面の割合（H を同じように狭める）。0 = 白点は動かさない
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
    /** 輝度の混ぜ方（線形RGBの重み）。カラーは Rec.709、モノクロはパンクロフィルム寄り */
    val lumaR: Float = 0.2126f,
    val lumaG: Float = 0.7152f,
    val lumaB: Float = 0.0722f,
    val clipWhite: Float = clip,
    /** 黒側の窓を狭めても、中間の傾き（出力/EV）を変えない（ネガ：場面によって硬くならないように） */
    val keepMidContrast: Boolean = false,
) {
    /*
     * ネガ・モノクロは、スタイルに「かぶせる」だけでなく、次の指標を満たすように決めている（README にも記載）。
     *  1. 露出の基準：18%グレー → 0.46（どの組み合わせも同じ。明るさが変わらない）
     *  2. 中間の傾き（出力/EV）：カラーの基準は sRGB 並み（約0.15）。
     *     モノクロは +15%（色の差がなくなる分を明暗の差で補う）。
     *     ネガは元のスタイルの −20%（出力の幅 0.88 と、白点を 1EV 広げた分）。場面で黒側の窓を狭めても、この傾きは変えない
     *  3. 端の扱い：カラーは窓を場面で動かさない（白飛び・黒つぶれは露出とカーブで防ぐ）。
     *     モノクロは白黒とも1%、ネガは黒側だけ3% はみ出しを許して窓を狭める。
     *     ネガは露出オーバーに強く、アンダーで暗部が締まらなくなるフィルムなので、白点は場面で狭めない
     *  4. 色：ネガは彩度 ×0.85（ハイライトはさらに下げる）、出力を 0.06〜0.94 に収める。
     *     モノクロは彩度0、輝度は R0.30・G0.59・B0.11（パンクロフィルム寄り：肌は明るく、空は落ち着く）
     */

    /** ネガ（どのスタイルにも重ねられる） */
    fun nega(): ToneParams = copy(
        id = "$id+nega",
        name = "$name・ネガ",
        highlightEv = highlightEv + NEGA_SHOULDER_EV,
        outBlack = NEGA_BLACK,
        outWhite = NEGA_WHITE,
        midSlope = midSlope * NEGA_MID,
        saturation = saturation * NEGA_SAT,
        clip = maxOf(clip, CLIP_NEGA),
        clipWhite = 0f,
        keepMidContrast = true,
    )

    /** モノクロ（どのスタイルにも、ネガにも重ねられる） */
    fun mono(): ToneParams = copy(
        id = "$id+mono",
        name = "$name・モノクロ",
        midSlope = midSlope * MONO_MID,
        saturation = 0f,
        clip = maxOf(clip, CLIP_MONO),
        // ネガに重ねたときは、ネガの白の扱い（白点を動かさない）を残す
        clipWhite = if (keepMidContrast) clipWhite else maxOf(clipWhite, CLIP_MONO),
        lumaR = 0.30f, lumaG = 0.59f, lumaB = 0.11f,
    )

    companion object {
        /** カラーの素直な絵作り：窓は場面で動かさない（白飛び・黒つぶれは露出とカーブの肩・足で防ぐ） */
        const val CLIP_CLEAR = 0f
        /** ネガ：黒側だけ3%まで黒つぶれを許す（白側は許さない） */
        const val CLIP_NEGA = 0.03f
        const val CLIP_MONO = 0.01f
        const val NEGA_BLACK = 0.06f
        const val NEGA_WHITE = 0.94f
        const val NEGA_MID = 1.0f        // 出力の幅が 0.88 に縮む分と白点を広げた分で、中間 −20%
        const val NEGA_SAT = 0.85f
        /** 白点を広げる量。ネガの露出オーバーへの強さ。0.5 だと白へ急いで、中間より明るい所が硬くなっていた */
        const val NEGA_SHOULDER_EV = 1.0f
        const val MONO_MID = 1.15f

        // ピクチャースタイル：素直な絵作り。白点は 18%グレーの約3EV上（ハイライト優先で露出を下げたときはその分広げる）。
        // 黒点は 18%グレーの7EV下（反射率約1.4%）に固定し、暗部は −6〜0EV で sRGB（人の目の明るさの感じ方）と±3以内にそろえる
        // （ポートレートはやや明るく、風景・ビビッドはやや締まる）。暗い緑や黒い布も色と質感が残る
        /** 推奨・初期値。sRGBに近い明るさで、中間をわずかに締める */
        val STANDARD = ToneParams("standard", "スタンダード", 3.0f, 7.0f, 0.00f, 1.00f, 1.40f, 1.10f, CLIP_CLEAR)
        /** 肌向き：コントラストと彩度を抑える */
        val PORTRAIT = ToneParams("portrait", "ポートレート", 3.5f, 7.0f, 0.00f, 1.00f, 1.15f, 0.95f, CLIP_CLEAR)
        /** 風景向き：くっきり、鮮やか */
        val LANDSCAPE = ToneParams("landscape", "風景", 2.8f, 7.0f, 0.00f, 1.00f, 1.55f, 1.25f, CLIP_CLEAR)
        /** 鮮やか：中間を締め、彩度を大きく上げる */
        val VIVID = ToneParams("vivid", "ビビッド", 2.8f, 7.0f, 0.00f, 1.00f, 1.50f, 1.45f, CLIP_CLEAR)


        // 黒と白は出し切る
        val PRINT = ToneParams("print", "プリント", 2.5f, 4.5f, 0.00f, 1.00f, 1.15f, 1.00f, CLIP_CLEAR)

        val PRESETS = listOf(PORTRAIT, STANDARD, LANDSCAPE, VIVID, PRINT)   // 柔らかい → 強い の順
    }
}
