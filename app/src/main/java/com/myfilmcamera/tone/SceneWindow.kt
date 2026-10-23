package com.myfilmcamera.tone

/**
 * 場面に合わせてトーンの窓（白点 H・黒点 S）を決める。
 *
 * 画面の輝度（18%グレー基準の EV、ゲイン適用後）を並べ、明るい側・暗い側から
 * それぞれ clip の割合にあたる値を白点・黒点にする。これより外は白飛び・黒つぶれになる。
 * 窓はプリセットの H・S より広げない（狭めるだけ）。狭めすぎて硬くならないよう下限も置く。
 * 18%グレーの出力（0.46）は変えないので、露出の明るさは保ったまま両端だけが動く。
 */
object SceneWindow {
    // 狭めすぎると8bitの段が引き伸ばされ、なだらかな明暗に段（バンディング）が出る。
    // 窓いっぱい（約9.5EV）からの引き伸ばしを約1.3倍までに抑える
    const val MIN_HIGHLIGHT_EV = 2.5f
    const val MIN_SHADOW_EV = 5.0f

    /** evs（並べ替え済みでなくてよい）から、下側・上側 clip の位置の EV を返す */
    fun percentiles(evs: FloatArray, clip: Float): Pair<Float, Float> {
        val sorted = evs.copyOf().also { it.sort() }
        val n = sorted.size
        val k = (clip * n).toInt().coerceIn(0, n - 1)
        return sorted[k] to sorted[n - 1 - k]
    }

    /** 場面の白点・黒点の候補 [EV] から、使う H・S を決める */
    fun window(base: ToneParams, loEv: Float, hiEv: Float): Pair<Float, Float> {
        if (base.clip <= 0f) return base.highlightEv to base.shadowEv
        val h = hiEv.coerceIn(minOf(MIN_HIGHLIGHT_EV, base.highlightEv), base.highlightEv)
        // 黒点：カラーの素直なスタイルでは場面に合わせて動かさない。
        // 動かすと、画面で一番暗いもの（黒い服など、実際は反射率3〜4%の濃いグレー）が真っ黒にされ、
        // 目で見るより黒がつぶれる。黒になるのは反射率1%程度より暗いもの（すき間・深い影）だけにする。
        // ネガ・モノクロなど、はみ出しを多く許す絵作りだけ狭める
        val s = if (base.clip <= ToneParams.CLIP_CLEAR) base.shadowEv
            else (-loEv).coerceIn(minOf(MIN_SHADOW_EV, base.shadowEv), base.shadowEv)
        return h to s
    }

    fun apply(base: ToneParams, highlightEv: Float, shadowEv: Float): ToneParams =
        base.copy(highlightEv = highlightEv, shadowEv = shadowEv)
}
