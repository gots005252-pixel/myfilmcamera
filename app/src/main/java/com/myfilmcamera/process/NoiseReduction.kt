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
    /** いちばん細かい帯域で戻す割合（粒状感） */
    const val GRAIN = 0.3f
    const val BINS = 4
    const val MAX_LEVELS = 6
    /** 粗い帯域のノイズは、最も細かい帯域の輝度ノイズのこの倍までとみなす（模様をノイズと誤って測った時の歯止め） */
    const val COARSE_CAP = 1.5f
    /** 何画素の幅を「いちばん粗い帯域の間隔 1」とみなすか。プレビュー 1440 幅で間隔 8（4帯域） */
    private const val WIDTH_PER_COARSE_STEP = 180f

    /** 帯域ごとのノイズの大きさ（帯域の係数の標準偏差、0〜1 または 0〜255 の値の単位）と明るさ別の倍率 */
    class Profile(val luma: FloatArray, val chroma: FloatArray, val shape: FloatArray) {
        val levels: Int get() = luma.size
        override fun toString() = "Y=" + luma.joinToString { "%.2f".format(it * 255) } +
            " C=" + chroma.joinToString { "%.2f".format(it * 255) } + " shape=" + shape.joinToString { "%.2f".format(it) }
    }

    /**
     * ズームでノイズの粒が何倍に引き伸ばされているか。デジタルズームは中央を切り出して拡大するので、
     * ノイズのむらも同じ倍率で大きくなる。帯域の間隔と測り方をこの倍率に合わせ、センサーの画素で考える。
     * 1倍未満（広角側）はそのカメラの最も広い画角からの拡大として数える
     */
    fun noiseScale(zoom: Float, zoomMin: Float): Float =
        (if (zoom >= 1f) zoom else zoom / zoomMin.coerceAtMost(1f)).coerceAtLeast(1f)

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

    /** s0〜sL（s0 = 元、sL = いちばん粗い） */
    private fun decompose(p: Plane, levels: Int): Array<Plane> {
        val out = Array(levels + 1) { if (it == 0) p else Plane(p.w, p.h) }
        val tmp = Plane(p.w, p.h)
        for (k in 0 until levels) atrous(out[k], 1 shl k, tmp, out[k + 1])
        return out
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
        // 明るさ別：いちばん粗い輝度で分け、いちばん細かい帯域のノイズを比べる
        val coarse = sy[lumaLevels]
        val scale = valueScale
        val shape = FloatArray(BINS) { Float.NaN }
        for (bi in 0 until BINS) {
            var n = 0
            for (yy in m until y.h - m) for (xx in m until y.w - m) {
                val i = yy * y.w + xx
                val e = coarse.v[i] / scale
                if (e >= bi.toFloat() / BINS && e < (bi + 1f) / BINS) buf[n++] = sy[0].v[i] - sy[1].v[i]
            }
            if (n >= 200 && lumaSig[0] > 0f) shape[bi] = (medianAbs(buf, n) / 0.6745f / lumaSig[0]).coerceIn(0.5f, 3f)
        }
        fillGaps(shape)
        // 粗い帯域は模様を含みやすいので、細かい帯域の輝度ノイズを基準に上限を置く
        val cap = COARSE_CAP * lumaSig[0]
        for (k in 1 until lumaLevels) lumaSig[k] = min(lumaSig[k], cap)
        for (k in 0 until chromaLevels) chromaSig[k] = min(chromaSig[k], cap)
        return Profile(lumaSig, chromaSig, shape)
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
        guide: ((Int, Int) -> Float)?, valueScale: Float, threads: Int, baseStep: Int = 1,
    ) {
        val levels = sig.size
        val apron = baseStep shl levels
        val tile = 256
        val tilesX = (w + tile - 1) / tile
        val tilesY = (h + tile - 1) / tile
        val jobs = (0 until tilesX * tilesY).toList()
        val workers = (0 until threads).map { t ->
            Thread {
                val pw = tile + 2 * apron
                val pads = Array(levels + 1) { Plane(pw, pw) }
                val tmp = Plane(pw, pw)
                var j = t
                while (j < jobs.size) {
                    val tx = (j % tilesX) * tile
                    val ty = (j / tilesX) * tile
                    val p0 = pads[0]
                    for (yy in 0 until pw) {
                        val sy = (ty - apron + yy).coerceIn(0, h - 1)
                        for (xx in 0 until pw) p0.v[yy * pw + xx] = src((tx - apron + xx).coerceIn(0, w - 1), sy)
                    }
                    for (l in 0 until levels) atrous(pads[l], baseStep shl l, tmp, pads[l + 1])
                    val cw = min(tile, w - tx)
                    val chh = min(tile, h - ty)
                    for (yy in 0 until chh) for (xx in 0 until cw) {
                        val i = (yy + apron) * pw + xx + apron
                        val e = guide?.invoke(tx + xx, ty + yy) ?: (pads[levels].v[i] / valueScale)
                        val sh = shapeAt(shape, e)
                        var v = pads[levels].v[i]
                        for (l in 0 until levels) {
                            val d = pads[l].v[i] - pads[l + 1].v[i]
                            var g = shrink(d, k[min(l, k.size - 1)] * sig[l] * sh)
                            if (l == 0) g += (d - g) * grain
                            v += g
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
    fun reduce(f: YuvToneProcessor.YuvFrame, strength: Float, scale: Float = 1f): Pair<YuvToneProcessor.YuvFrame, Profile?> {
        if (strength <= 0f) return f to null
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
        val lc = levelsFor(cw / b)
        // 測るのは中央の切り出し（輝度 512 四方、色差 256 四方）
        fun crop(pw: Int, ph: Int, at: (Int, Int) -> Float, n: Int): Plane {
            val s = min(n, min(pw, ph) / b)
            return Plane(s, s, FloatArray(s * s) {
                at((pw / 2 + (it % s - s / 2) * b).coerceIn(0, pw - 1), (ph / 2 + (it / s - s / 2) * b).coerceIn(0, ph - 1))
            })
        }
        val measured = measure(crop(w, h, yAt, 512), crop(cw, ch, uAt, 256), crop(cw, ch, vAt, 256), ly, lc, 255f)
        val prof = Profile(
            FloatArray(ly) { measured.luma[it] * strength },
            FloatArray(lc) { measured.chroma[it] * strength },
            measured.shape,
        )
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val yOut = ByteArray(w * h)
        val uOut = ByteArray(cw * ch)
        val vOut = ByteArray(cw * ch)
        denoisePlane(w, h, yAt, yOut, prof.luma, K_LUMA, GRAIN, prof.shape, null, 255f, threads, b)
        val lumaGuide: (Int, Int) -> Float = { x, yy -> yAt(min(2 * x, w - 1), min(2 * yy, h - 1)) / 255f }
        val kc = floatArrayOf(K_CHROMA)
        denoisePlane(cw, ch, uAt, uOut, prof.chroma, kc, 0f, prof.shape, lumaGuide, 255f, threads, b)
        denoisePlane(cw, ch, vAt, vOut, prof.chroma, kc, 0f, prof.shape, lumaGuide, 255f, threads, b)
        return YuvToneProcessor.YuvFrame(w, h, yOut, uOut, vOut, w, 1, cw, 1) to prof
    }
}
