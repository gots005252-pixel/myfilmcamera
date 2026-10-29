package com.myfilmcamera.render

/**
 * 時間方向のノイズリダクションで、前のコマを今のコマに重ねる座標の変換（映像の座標 0〜1、3×3、列優先：GLSL の mat3 にそのまま渡せる）。
 *
 * ピントが動くと像の大きさが変わる（ブリージング）ので、前のコマを中心まわりに拡大・縮小して重ねる。
 * 手ぶれの回転は合わせない：本体の光学式手ぶれ補正（OIS）がレンズを動かして揺れを打ち消すので、ジャイロの回転は
 * 映像のずれにならない（RAW テストで確認）。以前のジャイロでの回転の重ね合わせ（軸の自動判定つき）は v0.46.0 で外した。
 */
object FrameWarp {
    /**
     * 今のコマの点 → 前のコマの点。
     * @param prevScale 前のコマの像の大きさ ÷ 今のコマの像の大きさ
     */
    fun scale(prevScale: Float): FloatArray {
        val o = 0.5f * (1f - prevScale)
        return floatArrayOf(prevScale, 0f, 0f, 0f, prevScale, 0f, o, o, 1f)
    }

    /** 列優先の H で点 (u, v) を写す */
    fun apply(h: FloatArray, u: Float, v: Float, out: FloatArray) {
        val x = h[0] * u + h[3] * v + h[6]
        val y = h[1] * u + h[4] * v + h[7]
        val z = h[2] * u + h[5] * v + h[8]
        out[0] = x / z; out[1] = y / z
    }
}
