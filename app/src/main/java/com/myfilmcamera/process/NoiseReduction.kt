package com.myfilmcamera.process

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * ノイズリダクション（多重解像度・実測プロファイル）。プレビュー・動画のシェーダと静止画の CPU で同じ指標を使う。
 *
 * 見直した点（v0.14 の 3×3 方式で効かなかった理由）：
 *  - 高感度のノイズは1画素ごとのザラつきではなく、デモザイクや縮小で数画素に広がった「むら」になっている。
 *    3×3 では届かず、しかも 1画素の差分で測るとノイズを数分の1に小さく見積もっていた
 *  - 暗部ほどノイズが大きい（エンコード後でも一定ではない）のに、画面全体で1つの値を使っていた
 *
 * 方式：
 *  1. 画像を Y（輝度）と B−Y・R−Y（色差）に分け、à trous ウェーブレット（[1,2,1] の 3×3 を 1・2・4・8… 画素おきに）で
 *     細かい順に帯域（細部）に分ける。帯域ごとに「ノイズの大きさ」を測る（中央値 / 0.6745：輪郭や模様に強い）
 *  2. 輝度の明るさ別（4段階）にノイズの大きさを測り、明るさに応じた倍率（プロファイル）にする
 *  3. 各帯域の係数 d を d³/(d²+t²) で縮める（t = 係数 × その帯域・その明るさのノイズ）。
 *     ノイズ程度の小さい係数はほぼ消え、それより大きい輪郭・模様はほぼそのまま残る。0/1 で切らないので斑点が出にくい
 *  4. 輝度は控えめ（1倍前後）にし、いちばん細かい帯域は 3 割を戻して粒状感を残す（のっぺりさせない）。
 *     色のむらは目障りで、目は色の細かさに鈍いので強め（4倍）
 *  5. 強さは実効 ISO（センサーの ISO × ハイライト優先のゲイン）で 200 から効き始め 400 で最大。
 *     ノイズの量そのものは測った値なので、ノイズが少なければ自然に弱くなる
 *  6. トーンカーブの前（ISP の出力のまま）にかける
 */
object NoiseReduction {
    const val ISO_START = 200f
    const val ISO_FULL = 400f
    /** 輝度：帯域ごとの係数（細かい順） */
    val K_LUMA = floatArrayOf(1.0f, 1.2f, 1.0f, 0.6f, 0.4f, 0.3f)
    const val K_CHROMA = 4.0f
    /**
     * 色差の帯域ごとの係数（細かい順）。高感度の色むらは 8〜32 画素の大きな斑になるので、
     * 色差は輝度より2段粗い帯域（32 画素おき）まで扱う。粗い帯域は本物の色の変化も含むので少し控える
     */
    val K_CHROMA_LEVELS = floatArrayOf(4.0f, 4.0f, 4.0f, 4.0f, 3.0f, 2.5f)
    /** 色差だけ、輝度より何段多く分けるか */
    const val CHROMA_EXTRA_LEVELS = 2
    /** いちばん細かい帯域で戻す割合（粒状感） */
    const val GRAIN = 0.3f
    /**
     * 残すノイズの目安（いちばん細かい帯域の輝度、8bit の値、プレビューの画素で）。
     * ノイズがこれ以下なら控えめのまま（粒状感を残す）。超えるほど、超えた倍率 m だけ輝度を強くかけ、粒状感を戻す割合を 1/m に減らす。
     * 一定の割合で減らすだけだと、超高感度（超広角の ISO 5000 前後など）でノイズが多く残るため
     */
    const val TARGET_LSB = 2.5f
    /** 強める倍率の上限（帯域ごと、細かい順）。粗い帯域ほど模様・陰影を含むので控える */
    val BOOST_CAP = floatArrayOf(3.0f, 2.0f, 1.4f, 1.15f, 1.1f, 1.0f)
    /** プレビューの幅の目安。静止画は画素が細かい分だけ1画素のノイズが大きいので、目安をその分ゆるめる */
    private const val PREVIEW_WIDTH = 1440f

    /** ノイズ（いちばん細かい帯域の輝度、8bit の値）がどれだけ目安を超えているか（1 以上） */
    fun boost(sigma0Lsb: Float, target: Float = TARGET_LSB): Float = max(1f, sigma0Lsb / target)

    /** 強めた輝度の係数（帯域ごと） */
    fun lumaK(m: Float, levels: Int): FloatArray =
        FloatArray(levels) { K_LUMA[min(it, K_LUMA.size - 1)] * min(m, BOOST_CAP[min(it, BOOST_CAP.size - 1)]) }
    const val BINS = 4
    /** 元の解像度のまま分ける細かい段の数（それより粗い段は縮めて処理する。2 段なら仕上がりは全段 à trous とほぼ同じ） */
    const val FULL_LEVELS = 2
    /** 点状のノイズ：1画素のノイズの何倍飛び出た孤立点を消すか、その下限（8bit） */
    const val SPECK_K = 4f
    const val SPECK_MIN = 6f

    /**
     * 点状のノイズを消す（シェーダの despeckle と同じ）。2 画素離れた周りの 8 点のどれよりも t 以上暗い・明るい点を、
     * 周りの平均に置き換える。輝度だけ（静止画の色差は縦横 1/2 で、色のむらは色差のノイズ処理で消える）
     */
    /**
     * 孤立した点を周りの平均にする（プレビューの Shaders.NOISE_FRAGMENT の despeckle と同じ考え方）。
     * 暗い点は消す。明るい点は本物の光の点のことが多いので、luma のときは明るい所（153 超）では残し、
     * それ以外でも t の 3 倍（下限 25.5）を超えて飛び出た点は残す
     */
    fun despeckle(src: ByteArray, w: Int, h: Int, row: Int, pix: Int, t: Float, luma: Boolean = false, step: Int = 1): ByteArray {
        val lim = maxOf(t * 3f, 25.5f)
        val out = ByteArray(w * h)
        // 周りの 8 点は 2 画素離れた所。ズームで引き伸ばされているときは、センサーの画素の間隔（step 倍）にする
        val ox = intArrayOf(2, 2, 0, -2, -2, -2, 0, 2).map { it * step }.toIntArray()
        val oy = intArrayOf(0, 2, 2, 2, 0, -2, -2, -2).map { it * step }.toIntArray()
        fun at(x: Int, y: Int) = (src[y.coerceIn(0, h - 1) * row + x.coerceIn(0, w - 1) * pix].toInt() and 0xFF)
        java.util.stream.IntStream.range(0, h).parallel().forEach { y -> for (x in 0 until w) {
            val c = at(x, y)
            var mn = 255; var mx = 0; var sum = 0
            for (i in 0 until 8) { val r = at(x + ox[i], y + oy[i]); if (r < mn) mn = r; if (r > mx) mx = r; sum += r }
            val bright = c > mx + t && c < mx + lim && !(luma && c > 153)
            out[y * w + x] = (if (c < mn - t || bright) (sum + 4) / 8 else c).toByte()
        } }
        return out
    }
    const val MAX_LEVELS = 6
    /** 区画ごとの測定の下から 25% は、区画内の数のばらつきで本当の値より少し小さく出るので、その分の余裕 */
    const val BLOCK_MARGIN = 1.1f

    /**
     * 感度から見て大きすぎる測定（模様を拾った）を抑える（プレビュー・動画、値は 0〜1）。
     * ISO 125 でいちばん細かい帯域の輝度ノイズは 1 前後（8bit）。それの 1.3 倍 × √(ISO/125) を上限にする。
     * 高感度で本体の NR が細かいノイズを消すと測定は小さく出るので、上限はほとんど効かない
     */
    /** いちばん細かい帯域（[1,2,1]² でならした差） */
    fun band0(p: Plane): Plane {
        val s = decompose(p, 1)
        return Plane(p.w, p.h, FloatArray(p.w * p.h) { s[0].v[it] - s[1].v[it] })
    }

    /**
     * 続けて撮った2コマの同じ切り出しの、いちばん細かい帯域の差からノイズを測る（模様は2コマで同じなので消え、ノイズだけが残る）。
     * 動いた所は差が大きいので、16 画素四方の区画の下から 25% をとる。値はいちばん細かい帯域のノイズ（measure の luma[0] と同じ物差し）
     */
    fun temporalSigma(a: Plane, b: Plane): Float? {
        if (a.w != b.w || a.h != b.h) return null
        val bs = 16
        val m = 4
        val tmp = FloatArray(bs * bs)
        val list = ArrayList<Float>()
        var by = m
        while (by + bs <= a.h - m) {
            var bx = m
            while (bx + bs <= a.w - m) {
                var n = 0
                for (yy in by until by + bs) for (xx in bx until bx + bs) tmp[n++] = a.v[yy * a.w + xx] - b.v[yy * a.w + xx]
                list += medianAbs(tmp, n) / 0.6745f / 1.4142f
                bx += bs
            }
            by += bs
        }
        if (list.size < 12) return null
        list.sort()
        return list[list.size / 4] * BLOCK_MARGIN
    }

    /**
     * 時間方向の判定と同じ物差しのノイズ：続けて撮った2コマを、それぞれ [1,2,1]² でならしてから差をとり、
     * その揺れの大きさ（標準偏差相当）を返す。全体の明るさの差は先に引く。動いた所・模様の所は大きく出るので、
     * 16 画素四方の区画の下から 25% をとる。高感度で端末の NR が細かい粒を消すと、いちばん細かい帯域（band0）の
     * ノイズは小さく出るが、残る粗いむらはコマごとに揺れる。時間方向の判定はならした値で比べるので、こちらで測る
     */
    fun smoothedDiffSigma(a: Plane, b: Plane): Float? {
        if (a.w != b.w || a.h != b.h) return null
        val sa = decompose(a, 1)[1]
        val sb = decompose(b, 1)[1]
        val d = FloatArray(a.w * a.h) { sa.v[it] - sb.v[it] }
        val off = d.copyOf().also { it.sort() }[d.size / 2]
        val bs = 16
        val m = 4
        val tmp = FloatArray(bs * bs)
        val list = ArrayList<Float>()
        var by = m
        while (by + bs <= a.h - m) {
            var bx = m
            while (bx + bs <= a.w - m) {
                var n = 0
                for (yy in by until by + bs) for (xx in bx until bx + bs) tmp[n++] = d[yy * a.w + xx] - off
                list += medianAbs(tmp, n) / 0.6745f
                bx += bs
            }
            by += bs
        }
        if (list.size < 12) return null
        list.sort()
        return list[list.size / 4] * BLOCK_MARGIN
    }

    /**
     * 粗い物差しのノイズ：続けて撮った2コマを、それぞれ「中央と斜め 3 画素先の 4 か所の 2×2 の平均」（20 画素の平均。
     * シェーダの coarseAt と同じ）にしてから差をとり、1コマあたりの揺れの大きさを返す（差の揺れ ÷ √2）。
     * 高感度でノイズが大きいと、3×3 の差では大きな物の動きもノイズと区別できない。粗く見るとノイズは小さくなり、
     * 物の明るさの差はそのまま残るので、動きをこちらで見分ける
     */
    fun coarseDiffSigma(a: Plane, b: Plane): Float? {
        val list = coarseDiffBlocks(a, b) ?: return null
        return list[list.size / 4] * BLOCK_MARGIN
    }

    /** 粗く見た2コマの差の、16 画素四方の区画ごとの1コマあたりの揺れ（小さい順）。全体の明るさの差は引いてある */
    private fun coarseDiffBlocks(a: Plane, b: Plane): FloatArray? {
        if (a.w != b.w || a.h != b.h) return null
        val w = a.w; val h = a.h
        fun at(p: Plane, x: Int, y: Int) = p.v[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
        fun box(p: Plane, x: Int, y: Int) = (at(p, x, y) + at(p, x + 1, y) + at(p, x, y + 1) + at(p, x + 1, y + 1)) * 0.25f
        fun coarse(p: Plane, x: Int, y: Int) =
            (box(p, x, y) + box(p, x + 3, y + 3) + box(p, x - 3, y - 3) + box(p, x + 3, y - 3) + box(p, x - 3, y + 3)) * 0.2f
        val d = FloatArray(w * h) { coarse(a, it % w, it / w) - coarse(b, it % w, it / w) }
        val off = d.copyOf().also { it.sort() }[d.size / 2]
        val bs = 16
        val m = 6
        val tmp = FloatArray(bs * bs)
        val list = ArrayList<Float>()
        var by = m
        while (by + bs <= h - m) {
            var bx = m
            while (bx + bs <= w - m) {
                var n = 0
                for (yy in by until by + bs) for (xx in bx until bx + bs) tmp[n++] = d[yy * w + xx] - off
                list += medianAbs(tmp, n) / 0.6745f / 1.4142f
                bx += bs
            }
            by += bs
        }
        if (list.size < 12) return null
        return list.toFloatArray().also { it.sort() }
    }

    /**
     * 続けて撮った2コマ（同じ切り出し）で、場面が動いているか。動いている（振っている・物が横切る）間に1コマで測った
     * ノイズは、模様の動きを拾って大きく出る（振りながら ISO が上がる所で、感度の上限に張り付いていた）。
     * そういう測定は覚えない・使わないために見分ける。
     * 粗く見た（20 画素の平均の）差で、(1) 静かな区画（下から 25%）でも、感度から見込むノイズの上限より大きい、
     * (2) 静かな区画の 3 倍を超える区画が 4 分の 1 以上ある、のどちらかなら動いている。
     * 平らな所だけが動いても差はノイズ程度なので、動いていないとみなす（そのときの測定は正しい）
     * @param pixCap 感度から見込む、1画素のノイズの上限（値と同じ単位）
     */
    fun isMoving(a: Plane, b: Plane, pixCap: Float): Boolean {
        val list = coarseDiffBlocks(a, b) ?: return false
        val coarseCap = pixCap / kotlin.math.sqrt(20f)
        val q = list[list.size / 4]
        if (q > MOVING_QUIET_K * coarseCap) return true
        val lim = MOVING_BLOCK_K * maxOf(q, 0.25f * coarseCap)
        val busy = list.count { it > lim }
        return busy >= list.size * MOVING_FRACTION
    }

    /** isMoving の目安：静かな区画が感度の上限の何倍を超えたら動きか、区画が静かな区画の何倍を超えたら動きか、その割合 */
    const val MOVING_QUIET_K = 2.5f
    const val MOVING_BLOCK_K = 3f
    const val MOVING_FRACTION = 0.25f

    /**
     * smoothedDiffSigma を、時間方向の判定が使う「1画素のノイズ」に直す倍率。判定は [1,2,1]² でならした値
     * （1画素のノイズの 0.375 倍）の差で比べ、差は2コマ分で √2 倍になる。1 / (0.375 × √2)
     */
    const val PIXEL_SIGMA_FROM_SMOOTHED_DIFF = 1.8856f

    /** 2コマの差で測ったノイズ t より大きく見積もっていたら、その比で縮める（色差は大きく膨らんでいたときだけ） */
    fun capByTemporal(p: Profile, t0: Float, iso: Int = 0): Profile {
        val y0 = p.luma.firstOrNull() ?: return p
        if (t0.isNaN() || t0 <= 0f) return p
        // 端末側の時間方向のノイズ処理で前後のコマのノイズが似てくると、2コマの差は小さく出る（高感度ほど）。
        // 感度から見込むノイズの TEMPORAL_FLOOR 倍より下には縮めない（縮めすぎると高感度でノイズが残る）
        val t = if (iso > 0) maxOf(t0, TEMPORAL_FLOOR * isoCapLsb(iso) / 255f) else t0
        if (y0 <= t) return p
        val f = t / y0
        val fc = if (f < 0.6f) f else 1f
        return Profile(FloatArray(p.luma.size) { p.luma[it] * f }, FloatArray(p.chroma.size) { p.chroma[it] * fc }, p.shape, p.radial,
            p.rawLuma, p.binSigma, p.binCount)
    }

    /** 2コマの差で縮めるときの下限（感度から見込むノイズに対する割合） */
    const val TEMPORAL_FLOOR = 0.8f

    /** 感度から見込む、いちばん細かい帯域の輝度ノイズの上限（8bit の値） */
    fun isoCapLsb(iso: Int): Float = 1.3f * 0.9f * kotlin.math.sqrt(maxOf(iso, 50) / 125f)

    fun capForIso(p: Profile, iso: Int): Profile {
        val capLsb = isoCapLsb(iso)
        val y0 = p.luma.firstOrNull() ?: return p
        if (y0 * 255f <= capLsb || y0 <= 0f) return p
        val f = capLsb / (y0 * 255f)
        return Profile(FloatArray(p.luma.size) { p.luma[it] * f }, FloatArray(p.chroma.size) { p.chroma[it] * f }, p.shape, p.radial,
            p.rawLuma, p.binSigma, p.binCount)
    }
    /** 粗い帯域のノイズは、最も細かい帯域の輝度ノイズのこの倍までとみなす（模様をノイズと誤って測った時の歯止め） */
    const val COARSE_CAP = 2.0f
    /** 輝度ノイズが帯域ごとに減る割合の範囲（粗い帯域の上限の見積もりに使う） */
    const val LUMA_DECAY_MIN = 0.35f
    const val LUMA_DECAY_MAX = 0.8f
    /** 色差は輝度より粗く大きいむらになりやすいので、上限を広くとる */
    const val CHROMA_CAP = 3.0f
    /** 測ったノイズ（いちばん細かい帯域の輝度、センサーの画素の単位、8bit の値）でも強さを決める。ISO が低く出るカメラ（超広角など）でも、見えるノイズがあればかける */
    const val NOISE_LSB_START = 1.0f
    const val NOISE_LSB_FULL = 2.0f
    /** 何画素の幅を「いちばん粗い帯域の間隔 1」とみなすか。プレビュー 1440 幅で間隔 8（4帯域） */
    private const val WIDTH_PER_COARSE_STEP = 180f

    /** 帯域ごとのノイズの大きさ（帯域の係数の標準偏差、0〜1 または 0〜255 の値の単位）と明るさ別の倍率 */
    /**
     * @param radial 四隅（中心から CORNER_OFFSET の位置）のノイズが中央の何倍か。
     *   周辺減光の補正（特に超広角）で四隅ほど持ち上げられ、ノイズも大きくなる。中心からの距離の2乗で増えるとみなす
     */
    class Profile(
        val luma: FloatArray, val chroma: FloatArray, val shape: FloatArray, val radial: Float = 1f,
        /** 記録用：上限・減衰をかける前の輝度の帯域ごとの測定値 */
        val rawLuma: FloatArray? = null,
        /** 記録用：明るさ別（4段階）のいちばん細かい帯域の輝度ノイズ（測れなかった段階は NaN）と画素数 */
        val binSigma: FloatArray? = null,
        val binCount: IntArray? = null,
    ) {
        val levels: Int get() = luma.size
        override fun toString() = "Y=" + luma.joinToString { "%.2f".format(it * 255) } +
            " C=" + chroma.joinToString { "%.2f".format(it * 255) } + " shape=" + shape.joinToString { "%.2f".format(it) } +
            " radial=%.2f".format(radial)
    }

    /** 四隅を測る位置（画面の中心からの位置、幅・高さに対する割合。±0.5 が端） */
    const val CORNER_OFFSET = 0.35f
    const val MAX_RADIAL = 4f

    /**
     * 画面上の位置（中心からの割合 dx・dy、±0.5 が端）でのノイズの倍率。
     * 距離は画面の隅を 1 とし、四隅を測った位置（約 0.49）で radial になるよう 2乗で増やす
     */
    fun radialFactor(radial: Float, dx: Float, dy: Float, aspect: Float): Float {
        if (radial <= 1.001f) return 1f
        val a2 = aspect * aspect
        val r2 = (dx * dx * a2 + dy * dy) / (0.25f * a2 + 0.25f)
        val rc2 = 2f * CORNER_OFFSET * CORNER_OFFSET / 0.5f
        return (1f + (radial - 1f) * r2 / rc2).coerceIn(1f, radial * 1.3f)
    }

    /** 中央と四隅の切り出しから、四隅のノイズが中央の何倍かを求める（細かい2帯域の輝度。四隅は中央値で、模様のある隅に引っ張られない） */
    fun radialRatio(center: Plane, corners: List<Plane>): Float {
        fun fine(p: Plane): Float {
            val s = decompose(p, 2)
            val m = min(4, min(p.w, p.h) / 4)
            val buf = FloatArray(p.w * p.h)
            var tot = 0f
            for (k in 0..1) {
                var n = 0
                for (yy in m until p.h - m) for (xx in m until p.w - m) { val i = yy * p.w + xx; buf[n++] = s[k].v[i] - s[k + 1].v[i] }
                tot += medianAbs(buf, n)
            }
            return tot
        }
        val c = fine(center)
        if (c <= 0f || corners.isEmpty()) return 1f
        val r = corners.map { fine(it) / c }.sorted()
        val med = if (r.size % 2 == 1) r[r.size / 2] else (r[r.size / 2 - 1] + r[r.size / 2]) / 2f
        return med.coerceIn(1f, MAX_RADIAL)
    }

    /**
     * ズームでノイズの粒が何倍に引き伸ばされているか。デジタルズームは中央を切り出して拡大するので、
     * ノイズのむらも同じ倍率で大きくなる。帯域の間隔と測り方をこの倍率に合わせ、センサーの画素で考える。
     * 1倍未満（広角側）はそのカメラの最も広い画角からの拡大として数える
     */
    fun noiseScale(zoom: Float, zoomMin: Float): Float =
        (if (zoom >= 1f) zoom else zoom / zoomMin.coerceAtMost(1f)).coerceAtLeast(1f)

    /**
     * 何回分もの測定から、帯域ごとに下側の分位点（q）をとったプロファイル。
     * 1回の測定は写っている模様・陰影で大きく出ることがある（粗い帯域で中央値が下側 25% の約2倍）。
     * 本物のノイズはどの場面にもあるので、下側をとれば場面の影響を外せる。明るさ別の倍率と四隅は中央値
     */
    fun robustProfile(list: List<Profile>, q: Float = 0.25f): Profile {
        val n = list.size
        fun pick(get: (Profile) -> Float, qq: Float): Float {
            val v = FloatArray(n) { get(list[it]) }.also { it.sort() }
            return v[((n - 1) * qq).roundToInt().coerceIn(0, n - 1)]
        }
        val lv = list.minOf { it.luma.size }
        val cv = list.minOf { it.chroma.size }
        return Profile(
            FloatArray(lv) { k -> pick({ it.luma[k] }, q) },
            FloatArray(cv) { k -> pick({ it.chroma[k] }, q) },
            FloatArray(BINS) { k -> pick({ it.shape[k] }, 0.5f) },
            pick({ it.radial }, 0.5f),
        )
    }

    /** 保存用の文字列（輝度;色差;明るさ別;四隅） */
    fun encode(p: Profile): String = listOf(p.luma, p.chroma, p.shape, floatArrayOf(p.radial))
        .joinToString(";") { a -> a.joinToString(",") { "%.6f".format(java.util.Locale.US, it) } }

    fun decode(s: String): Profile? = runCatching {
        val parts = s.split(";").map { part -> part.split(",").map { it.toFloat() }.toFloatArray() }
        if (parts.size != 4 || parts[2].size != BINS) null else Profile(parts[0], parts[1], parts[2], parts[3][0])
    }.getOrNull()

    /** 測ったノイズ（いちばん細かい帯域の輝度、8bit の値）→ 強さ（0〜1） */
    fun strengthFromNoise(lsb: Float): Float {
        val u = ((lsb - NOISE_LSB_START) / (NOISE_LSB_FULL - NOISE_LSB_START)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    /** 実効 ISO → 強さ（0〜1） */
    fun strength(isoEff: Float): Float {
        val u = ((isoEff - ISO_START) / (ISO_FULL - ISO_START)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    /** 画像の幅に応じた帯域の数（同じ大きさの「むら」を、プレビューでも高解像度の静止画でも扱えるように） */
    fun levelsFor(width: Int): Int = (log2(width / WIDTH_PER_COARSE_STEP).roundToInt() + 1).coerceIn(3, MAX_LEVELS)

    /** 明るさ（エンコード後 0〜1）→ ノイズの倍率（BINS 個の中心で直線補間） */
    fun shapeAt(shape: FloatArray, e: Float): Float {
        val x = (e * BINS - 0.5f).coerceIn(0f, BINS - 1f)
        val i = min(x.toInt(), BINS - 2)
        val f = x - i
        return shape[i] + (shape[i + 1] - shape[i]) * f
    }

    /** 縮め方：d³/(d²+t²) */
    fun shrink(d: Float, t: Float): Float {
        val d2 = d * d
        return if (d2 + t * t <= 1e-20f) 0f else d * d2 / (d2 + t * t)
    }

    // ------------------------------------------------------------ 平面（float の2次元配列）

    class Plane(val w: Int, val h: Int, val v: FloatArray = FloatArray(w * h)) {
        operator fun get(x: Int, y: Int) = v[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
    }

    /** à trous の1段：[1,2,1]/4 を step 画素おきに、横→縦（端は端の値を延ばす） */
    fun atrous(src: Plane, step: Int, tmp: Plane, dst: Plane) {
        val w = src.w
        val h = src.h
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) {
                val l = src.v[r + max(0, x - step)]
                val c = src.v[r + x]
                val rr = src.v[r + min(w - 1, x + step)]
                tmp.v[r + x] = (l + 2f * c + rr) * 0.25f
            }
        }
        for (y in 0 until h) {
            val u = max(0, y - step) * w
            val r = y * w
            val d = min(h - 1, y + step) * w
            for (x in 0 until w) dst.v[r + x] = (tmp.v[u + x] + 2f * tmp.v[r + x] + tmp.v[d + x]) * 0.25f
        }
    }

    /**
     * 縮小の1段：出力（縦横 1/2）の各画素で、元の平面を [1,2,1]×[1,2,1]/16 の 9 点（step 画素おき）で
     * 双線形に読んで平均する。シェーダ（Shaders.DOWN_FRAGMENT）と同じ座標・同じ式
     */
    fun down(src: Plane, step: Int): Plane {
        val dw = (src.w + 1) / 2
        val dh = (src.h + 1) / 2
        val dst = Plane(dw, dh)
        val sx = step.toFloat() / src.w
        val sy = step.toFloat() / src.h
        for (j in 0 until dh) {
            val v = (j + 0.5f) / dh
            for (i in 0 until dw) {
                val u = (i + 0.5f) / dw
                var acc = 0f
                for (dj in -1..1) for (di in -1..1) {
                    val wgt = (if (di == 0) 2f else 1f) * (if (dj == 0) 2f else 1f)
                    acc += wgt * sample(src, u + di * sx, v + dj * sy)
                }
                dst.v[j * dw + i] = acc / 16f
            }
        }
        return dst
    }

    /** 双線形の読み出し（u・v は 0〜1、画素の中心が (i+0.5)/w。端は端の値。GL の LINEAR・CLAMP_TO_EDGE と同じ） */
    fun sample(p: Plane, u: Float, v: Float): Float {
        val x = (u * p.w - 0.5f).coerceIn(0f, p.w - 1f)
        val y = (v * p.h - 0.5f).coerceIn(0f, p.h - 1f)
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = min(x0 + 1, p.w - 1)
        val y1 = min(y0 + 1, p.h - 1)
        val fx = x - x0
        val fy = y - y0
        val r0 = y0 * p.w
        val r1 = y1 * p.w
        val a = p.v[r0 + x0] + (p.v[r0 + x1] - p.v[r0 + x0]) * fx
        val b = p.v[r1 + x0] + (p.v[r1 + x1] - p.v[r1 + x0]) * fx
        return a + (b - a) * fy
    }

    /**
     * 多重解像度：s0〜sL（s0 = 元、sL = いちばん粗い）。細かい FULL_LEVELS 段は元の解像度の à trous、
     * それより粗い段は1段ごとに縦横 1/2 に縮める（粗い帯域は低い解像度で足りる。計算は数分の1）。
     * 縮めた段の間隔は step = baseStep・2^FULL_LEVELS（その段の画素で）なので、元の画素での広がりは à trous と同じく倍々
     */
    fun pyramid(p: Plane, levels: Int, baseStep: Int = 1): Array<Plane> {
        val out = arrayOfNulls<Plane>(levels + 1)
        out[0] = p
        val full = min(FULL_LEVELS, levels)
        if (full > 0) {
            val tmp = Plane(p.w, p.h)
            for (k in 0 until full) { val d = Plane(p.w, p.h); atrous(out[k]!!, baseStep shl k, tmp, d); out[k + 1] = d }
        }
        for (k in full until levels) out[k + 1] = down(out[k]!!, baseStep shl FULL_LEVELS)
        @Suppress("UNCHECKED_CAST")
        return out as Array<Plane>
    }

    /** 粗い段を元の大きさに戻した（双線形）s0〜sL。測定用 */
    private fun decompose(p: Plane, levels: Int): Array<Plane> {
        val lv = pyramid(p, levels)
        return Array(levels + 1) { k ->
            val q = lv[k]
            if (q.w == p.w && q.h == p.h) q else Plane(p.w, p.h, FloatArray(p.w * p.h) { i ->
                sample(q, (i % p.w + 0.5f) / p.w, (i / p.w + 0.5f) / p.h)
            })
        }
    }

    private fun medianAbs(values: FloatArray, n: Int): Float {
        if (n == 0) return 0f
        val a = values.copyOf(n)
        for (i in 0 until n) a[i] = abs(a[i])
        a.sort()
        return a[n / 2]
    }

    /**
     * ノイズを測る。y・cb・cr は同じ大きさでなくてよい（静止画では色差が縦横 1/2）。
     * 値の単位はそのまま（プレビューは 0〜1、静止画の YUV は 0〜255）。
     */
    fun measure(y: Plane, cb: Plane, cr: Plane, lumaLevels: Int, chromaLevels: Int, valueScale: Float): Profile {
        val sy = decompose(y, lumaLevels)
        // 端は延ばした値でならされるので、いちばん粗い帯域の届く幅（最大 1/4）を除いて数える
        val m = min(1 shl lumaLevels, min(y.w, y.h) / 4)
        val buf = FloatArray(y.w * y.h)
        val lumaSig = FloatArray(lumaLevels) { k ->
            var n = 0
            val a = sy[k]
            val b = sy[k + 1]
            for (yy in m until y.h - m) for (xx in m until y.w - m) buf[n++] = a.v[yy * y.w + xx] - b.v[yy * y.w + xx]
            medianAbs(buf, n) / 0.6745f
        }
        val sc = decompose(cb, chromaLevels)
        val sr = decompose(cr, chromaLevels)
        val mc = min(1 shl chromaLevels, min(cb.w, cb.h) / 4)
        val bigBuf = FloatArray(cb.w * cb.h * 2)
        val chromaSig = FloatArray(chromaLevels) { k ->
            var n = 0
            for (s in arrayOf(sc, sr)) {
                val a = s[k]; val b = s[k + 1]
                for (yy in mc until a.h - mc) for (xx in mc until a.w - mc) bigBuf[n++] = a.v[yy * a.w + xx] - b.v[yy * a.w + xx]
            }
            medianAbs(bigBuf, n) / 0.6745f
        }
        // 細かい模様（草・葉・布目）が画面を占めると、帯域の中央値は模様を拾って何倍にも大きく出る（NR がかかりすぎて
        // 細部が溶け、色もにじむ）。16 画素四方の区画ごとに測り、下から 25% の区画（平らな所）の値を上限にする。
        // 平らな場面では区画の値はそろうので、ほぼ元のまま
        run {
            fun blockLow(p: Array<Plane>, pw: Int, ph: Int, mm: Int): Float? {
                val a = p[0]; val b = p[1]
                val list = ArrayList<Float>()
                val bs = 16
                val tmp = FloatArray(bs * bs)
                var by = mm
                while (by + bs <= ph - mm) {
                    var bx = mm
                    while (bx + bs <= pw - mm) {
                        var n = 0
                        for (yy in by until by + bs) for (xx in bx until bx + bs) tmp[n++] = a.v[yy * pw + xx] - b.v[yy * pw + xx]
                        list += medianAbs(tmp, n) / 0.6745f
                        bx += bs
                    }
                    by += bs
                }
                if (list.size < 12) return null
                list.sort()
                return list[list.size / 4] * BLOCK_MARGIN
            }
            blockLow(sy, y.w, y.h, m)?.let { low ->
                if (lumaSig[0] > low && lumaSig[0] > 0f) {
                    val f = low / lumaSig[0]
                    for (k in lumaSig.indices) lumaSig[k] *= f
                }
            }
            val lc = listOfNotNull(blockLow(sc, cb.w, cb.h, mc), blockLow(sr, cr.w, cr.h, mc))
            if (lc.isNotEmpty()) {
                val low = lc.max()
                // 色差のノイズは粗いまだらで、区画ごとの値のばらつきが大きい（ノイズだけでも下側の区画は小さく出る）。
                // 模様で大きく膨らんだとき（下側の区画が全体の 6 割未満）だけ抑える
                if (chromaSig[0] > 0f && low < chromaSig[0] * 0.6f) {
                    val f = low / chromaSig[0]
                    for (k in chromaSig.indices) chromaSig[k] *= f
                }
            }
        }
        // 明るさ別：いちばん粗い輝度で分け、いちばん細かい帯域のノイズを比べる
        val coarse = sy[lumaLevels]
        val scale = valueScale
        val rawLuma = lumaSig.copyOf()
        val shape = FloatArray(BINS) { Float.NaN }
        val binSigma = FloatArray(BINS) { Float.NaN }
        val binCount = IntArray(BINS)
        for (bi in 0 until BINS) {
            var n = 0
            for (yy in m until y.h - m) for (xx in m until y.w - m) {
                val i = yy * y.w + xx
                val e = coarse.v[i] / scale
                if (e >= bi.toFloat() / BINS && e < (bi + 1f) / BINS) buf[n++] = sy[0].v[i] - sy[1].v[i]
            }
            binCount[bi] = n
            if (n >= 200) binSigma[bi] = medianAbs(buf, n) / 0.6745f
            if (n >= 200 && lumaSig[0] > 0f) shape[bi] = (binSigma[bi] / lumaSig[0]).coerceIn(0.5f, 3f)
        }
        fillGaps(shape)
        // 粗い帯域は模様を含みやすいので、細かい帯域の輝度ノイズを基準に上限を置く
        // 輝度の粗い帯域は、ほとんどが本物の形・陰影で、中央値でも「ノイズ」として大きく測ってしまう（ぼやけの原因）。
        // 本物のノイズは粗くなるほど小さくなるので、細かい2帯域の比 r（0.35〜0.8）で順に減らした値を上限にする
        val cap = COARSE_CAP * lumaSig[0]
        if (lumaLevels > 1) lumaSig[1] = min(lumaSig[1], cap)
        if (lumaLevels > 2 && lumaSig[0] > 0f) {
            val r = (lumaSig[1] / lumaSig[0]).coerceIn(LUMA_DECAY_MIN, LUMA_DECAY_MAX)
            for (k in 2 until lumaLevels) lumaSig[k] = min(lumaSig[k], lumaSig[k - 1] * r)
        }
        for (k in 0 until chromaLevels) chromaSig[k] = min(chromaSig[k], CHROMA_CAP * lumaSig[0])
        return Profile(lumaSig, chromaSig, shape, 1f, rawLuma, binSigma, binCount)
    }

    private fun fillGaps(s: FloatArray) {
        if (s.all { it.isNaN() }) { s.fill(1f); return }
        for (i in s.indices) if (s[i].isNaN()) {
            var best = 1f
            var dist = Int.MAX_VALUE
            for (j in s.indices) if (!s[j].isNaN() && abs(j - i) < dist) { dist = abs(j - i); best = s[j] }
            s[i] = best
        }
    }

    /**
     * 1枚の平面にかける（タイルごと。高解像度でもメモリを食わない）。
     * @param sig 帯域ごとのノイズ（平面の値の単位）×強さ
     * @param k 帯域ごとの係数
     * @param grain いちばん細かい帯域で戻す割合
     * @param guide 明るさ（0〜1）を返す関数。null なら自分のいちばん粗い帯域（輝度）
     */
    fun denoisePlane(
        w: Int, h: Int, src: (Int, Int) -> Float, out: ByteArray,
        sig: FloatArray, k: FloatArray, grain: Float, shape: FloatArray,
        guide: ((Int, Int) -> Float)?, valueScale: Float, threads: Int, baseStep: Int = 1, radial: Float = 1f,
        sharp: SharpParams? = null,
    ) {
        val aspect = w.toFloat() / h
        val levels = sig.size
        // 余白は最も粗い段が届く幅。縮める段の格子が画像全体でそろうよう、2^levels の倍数（区画の原点も同じ倍数）
        val apron = baseStep shl levels
        val tile = 512
        val tilesX = (w + tile - 1) / tile
        val tilesY = (h + tile - 1) / tile
        val jobs = (0 until tilesX * tilesY).toList()
        val workers = (0 until threads).map { t ->
            Thread {
                val pw = tile + 2 * apron
                val p0 = Plane(pw, pw)
                val vals = FloatArray(levels + 1)
                var j = t
                while (j < jobs.size) {
                    val tx = (j % tilesX) * tile
                    val ty = (j / tilesX) * tile
                    for (yy in 0 until pw) {
                        val sy = (ty - apron + yy).coerceIn(0, h - 1)
                        for (xx in 0 until pw) p0.v[yy * pw + xx] = src((tx - apron + xx).coerceIn(0, w - 1), sy)
                    }
                    val pads = pyramid(p0, levels, baseStep)
                    val cw = min(tile, w - tx)
                    val chh = min(tile, h - ty)
                    for (yy in 0 until chh) for (xx in 0 until cw) {
                        val px = xx + apron
                        val py = yy + apron
                        val i = py * pw + px
                        val u = (px + 0.5f) / pw
                        val v0 = (py + 0.5f) / pw
                        for (l in 0..levels) {
                            val q = pads[l]
                            vals[l] = if (q.w == pw) q.v[i] else sample(q, u, v0)
                        }
                        val e = guide?.invoke(tx + xx, ty + yy) ?: (vals[levels] / valueScale)
                        val sh = shapeAt(shape, e) *
                            radialFactor(radial, (tx + xx + 0.5f) / w - 0.5f, (ty + yy + 0.5f) / h - 0.5f, aspect)
                        var v = vals[levels]
                        var extra = 0f
                        val sw = if (sharp == null) 0f else sharp.gain * Sharpen.lumaWeight(vals[levels] / valueScale)
                        for (l in 0 until levels) {
                            val d = vals[l] - vals[l + 1]
                            var g = shrink(d, k[min(l, k.size - 1)] * sig[l] * sh)
                            if (l == 0) g += (d - g) * grain
                            v += g
                            if (sw > 0f && l < Sharpen.BANDS) {
                                extra += Sharpen.extra(g / valueScale, sharp!!.noise[min(l, sharp.noise.size - 1)] / valueScale * sh, l, sw) * valueScale
                            }
                        }
                        if (extra != 0f && sharp != null) {
                            // 周りの範囲を大きく越えない・RGB が 0〜1 を出ない所まで（Sharpen の説明）
                            val q0 = pads[0].v
                            val n1 = q0[i + 1]; val n2 = q0[i - 1]; val n3 = q0[i + pw]; val n4 = q0[i - pw]
                            val y0 = v / valueScale
                            val lo = minOf(minOf(n1, n2), minOf(n3, n4)) / valueScale
                            val hi = maxOf(maxOf(n1, n2), maxOf(n3, n4)) / valueScale
                            val ys = Sharpen.limit(y0 + extra / valueScale, y0, lo, hi)
                            val gx = tx + xx; val gy = ty + yy
                            val cb = sharp.cb(gx, gy); val cr = sharp.cr(gx, gy)
                            val r0 = (v + 1.402f * cr) / valueScale
                            val g0 = (v - 0.344136f * cb - 0.714136f * cr) / valueScale
                            val b0 = (v + 1.772f * cb) / valueScale
                            val dy = Sharpen.gamutLimit(ys - y0, minOf(r0, minOf(g0, b0)), maxOf(r0, maxOf(g0, b0)))
                            v += dy * valueScale
                        }
                        out[(ty + yy) * w + tx + xx] = (v + 0.5f).toInt().coerceIn(0, 255).toByte()
                    }
                    j += threads
                }
            }.apply { start() }
        }
        workers.forEach { it.join() }
    }

    /**
     * 静止画の YUV（4:2:0）にかけ、詰めた配列で返す。ノイズはこの写真から測る。
     * @return 処理後のフレームと、使ったプロファイル（強さ込み）。強さ 0 なら元のまま
     */
    /** @param scale ズームでノイズが引き伸ばされた倍率（noiseScale） */
    /**
     * @param isoStrength ISO から決めた強さ。測ったノイズからの強さと大きい方を使う
     */
    /** シャープネスの指定（静止画）。noise は帯域ごとの測ったノイズ（強さを掛ける前、平面の値の単位）、cb・cr は輝度の座標での色差（−128〜127） */
    class SharpParams(val gain: Float, val noise: FloatArray, val cb: (Int, Int) -> Float, val cr: (Int, Int) -> Float)

    /**
     * @param nrOn ノイズリダクションをかけるか（MENU の NR）
     * @param sharpness シャープネスの設定（0 = 切 … 3 = 強）
     */
    fun reduce(f: YuvToneProcessor.YuvFrame, isoStrength: Float, scale: Float = 1f, nrOn: Boolean = true, sharpness: Int = 0,
               sharpBase: Float = Sharpen.DEFAULT_BASE): Pair<YuvToneProcessor.YuvFrame, Profile?> {
        val w = f.width
        val h = f.height
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        val yAt: (Int, Int) -> Float = { x, yy -> (f.y[yy * f.yRowStride + x * f.yPixelStride].toInt() and 0xFF).toFloat() }
        val uAt: (Int, Int) -> Float = { x, yy -> (f.u[yy * f.uvRowStride + x * f.uvPixelStride].toInt() and 0xFF).toFloat() }
        val vAt: (Int, Int) -> Float = { x, yy -> (f.v[yy * f.uvRowStride + x * f.uvPixelStride].toInt() and 0xFF).toFloat() }
        // 帯域の間隔はズームの倍率（整数に丸める）から始める。測るときは同じ間隔で間引いて、センサーの画素に戻す
        val b = scale.roundToInt().coerceAtLeast(1)
        val ly = levelsFor(w / b)
        val lc = min(levelsFor(cw / b) + CHROMA_EXTRA_LEVELS, MAX_LEVELS)
        // 測るのは中央の切り出し（輝度 512 四方、色差 256 四方）
        fun crop(pw: Int, ph: Int, at: (Int, Int) -> Float, n: Int, ox: Float = 0f, oy: Float = 0f): Plane {
            val s = min(n, min(pw, ph) / b)
            val cx = (pw * (0.5f + ox)).toInt()
            val cy = (ph * (0.5f + oy)).toInt()
            return Plane(s, s, FloatArray(s * s) {
                at((cx + (it % s - s / 2) * b).coerceIn(0, pw - 1), (cy + (it / s - s / 2) * b).coerceIn(0, ph - 1))
            })
        }
        val measured = measure(crop(w, h, yAt, 512), crop(cw, ch, uAt, 256), crop(cw, ch, vAt, 256), ly, lc, 255f)
        val strength = if (!nrOn) 0f else max(isoStrength, strengthFromNoise(measured.luma[0]))
        val sharpGain = Sharpen.gain(sharpness, sharpBase) * Sharpen.noiseFactor(measured.luma[0])
        if (strength <= 0f && sharpGain <= 0f) return f to null
        val o = CORNER_OFFSET
        // 四隅の切り出しが画面からはみ出さない大きさ（中心から 0.35 の位置なので、端まで 0.15）。中央も同じ大きさで比べる
        val cs = min(192, (0.3f * min(w, h) / b).toInt())
        val corners = listOf(-o to -o, o to -o, -o to o, o to o).map { (ox, oy) -> crop(w, h, yAt, cs, ox, oy) }
        val radial = radialRatio(crop(w, h, yAt, cs), corners)
        val prof = Profile(
            FloatArray(ly) { measured.luma[it] * strength },
            FloatArray(lc) { measured.chroma[it] * strength },
            measured.shape,
            radial,
        )
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        // 点状のノイズを先に消す（プレビューと同じ）。以後の輝度はこの結果から読む
        val sigPix = measured.luma[0] * 1.6f
        val yClean = if (strength <= 0f) ByteArray(w * h).also { o -> for (yy in 0 until h) for (x in 0 until w) o[yy * w + x] = f.y[yy * f.yRowStride + x * f.yPixelStride] }
            else despeckle(f.y, w, h, f.yRowStride, f.yPixelStride, max(sigPix * SPECK_K, SPECK_MIN), luma = true, step = b)
        val yAtC: (Int, Int) -> Float = { x, yy -> (yClean[yy * w + x].toInt() and 0xFF).toFloat() }
        // ノイズの多さに応じて輝度を強める（静止画は画素が細かい分、目安をゆるめる）
        val m = boost(measured.luma[0], TARGET_LSB * kotlin.math.sqrt((w / b / PREVIEW_WIDTH).coerceAtLeast(1f)))
        val yOut = ByteArray(w * h)
        val uOut = ByteArray(cw * ch)
        val vOut = ByteArray(cw * ch)
        val sharp = if (sharpGain <= 0f) null else SharpParams(
            sharpGain, measured.luma,
            cb = { x, yy -> uAt(min(x / 2, cw - 1), min(yy / 2, ch - 1)) - 128f },
            cr = { x, yy -> vAt(min(x / 2, cw - 1), min(yy / 2, ch - 1)) - 128f },
        )
        denoisePlane(w, h, yAtC, yOut, prof.luma, lumaK(m, ly), GRAIN / m, prof.shape, null, 255f, threads, b, radial, sharp)
        // ノイズリダクションなし（シャープネスだけ）：色差は元のまま
        if (strength <= 0f) {
            for (yy in 0 until ch) for (x in 0 until cw) {
                uOut[yy * cw + x] = f.u[yy * f.uvRowStride + x * f.uvPixelStride]
                vOut[yy * cw + x] = f.v[yy * f.uvRowStride + x * f.uvPixelStride]
            }
            return YuvToneProcessor.YuvFrame(w, h, yOut, uOut, vOut, w, 1, cw, 1) to prof
        }
        val lumaGuide: (Int, Int) -> Float = { x, yy -> yAtC(min(2 * x, w - 1), min(2 * yy, h - 1)) / 255f }
        val kc = K_CHROMA_LEVELS
        // 色の点：色差の平面ごとに、周りのどれとも違う孤立した点を周りの平均にする（プレビューの despeckle と同じ考え）
        val tC = max(measured.chroma[0] * 1.6f * SPECK_K, SPECK_MIN)
        // 色差は縦横 1/2 なので、周りを見る距離も半分（プレビューと同じく映像の 2×step 画素離れた所）
        val uClean = despeckle(f.u, cw, ch, f.uvRowStride, f.uvPixelStride, tC, step = (b + 1) / 2)
        val vClean = despeckle(f.v, cw, ch, f.uvRowStride, f.uvPixelStride, tC, step = (b + 1) / 2)
        val uAtC: (Int, Int) -> Float = { x, yy -> (uClean[yy * cw + x].toInt() and 0xFF).toFloat() }
        val vAtC: (Int, Int) -> Float = { x, yy -> (vClean[yy * cw + x].toInt() and 0xFF).toFloat() }
        denoisePlane(cw, ch, uAtC, uOut, prof.chroma, kc, 0f, prof.shape, lumaGuide, 255f, threads, b, radial)
        denoisePlane(cw, ch, vAtC, vOut, prof.chroma, kc, 0f, prof.shape, lumaGuide, 255f, threads, b, radial)
        return YuvToneProcessor.YuvFrame(w, h, yOut, uOut, vOut, w, 1, cw, 1) to prof
    }
}
