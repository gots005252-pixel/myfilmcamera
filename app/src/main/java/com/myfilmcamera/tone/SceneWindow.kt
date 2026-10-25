package com.myfilmcamera.tone

/**
 * 場面に合わせてトーンの窓（白点 H・黒点 S）を決める。ネガ・モノクロ（はみ出しを許す絵作り）だけで使う。
 * カラーの素直なスタイルは窓を動かさない：
 *  - 白点：場面で一番明るいもの（明るいオレンジの布など）を白へ引き伸ばすと色が抜ける。
 *    白飛びはセンサーの露出（ハイライト優先）で防いでおり、窓を狭めるとそれを打ち消してしまう
 *  - 黒点：一番暗いもの（黒い服など）が真っ黒につぶれる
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

    /**
     * 場面の白点・黒点の候補 [EV] から、使う H・S を決める。
     * loEv は clip、hiEv は clipWhite の位置で測った値（その割合が 0 の側は使わず、プリセットのまま）
     */
    fun window(base: ToneParams, loEv: Float, hiEv: Float): Pair<Float, Float> {
        val h = if (base.clipWhite <= 0f || hiEv.isNaN()) base.highlightEv
            else hiEv.coerceIn(minOf(MIN_HIGHLIGHT_EV, base.highlightEv), base.highlightEv)
        val s = if (base.clip <= 0f || loEv.isNaN()) base.shadowEv
            else (-loEv).coerceIn(minOf(MIN_SHADOW_EV, base.shadowEv), base.shadowEv)
        return h to s
    }

    /**
     * 窓を当てはめたトーン。keepMidContrast（ネガ）のときは、黒側を狭めた分だけ中間の傾き c を下げ、
     * 出力/EV で見た中間のコントラストを窓いっぱいのときと同じに保つ（出力/EV ∝ c / (S + H)）。
     * 白点が広がった分（ハイライト優先）は従来どおり（ほかのスタイルと同じ扱い）
     */
    fun apply(base: ToneParams, highlightEv: Float, shadowEv: Float): ToneParams {
        val c = if (base.keepMidContrast && shadowEv < base.shadowEv)
            base.midSlope * (shadowEv + highlightEv) / (base.shadowEv + highlightEv) else base.midSlope
        return base.copy(highlightEv = highlightEv, shadowEv = shadowEv, midSlope = c)
    }
}
