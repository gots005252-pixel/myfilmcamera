package com.myfilmcamera.scan3d

import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 仕上げ（v0.59.0）：撮り終えたあと、保存した写真から細かい形を作り直す。Android に依らない。
 *
 * 2026-12-10 に v0.58.0 の実機データ（黒いスピーカー、FHD 写真 168 枚）で作業環境で試した方式をそのまま移した：
 *  1. 深度：写真ごとに近い写真（視線の角度 4〜30°、12° に近い順に 4 枚）と見比べる。逆数で等間隔の面を掃き、
 *     7×7 の ZNCC の上位 2 枚の平均が最大の面（放物線で補間）。ZNCC 0.5 未満・模様のない所は捨てる
 *  2. 一致検査：その点を近い写真の深度に投影し、1% 以内で一致するのが 2 枚以上なら残す（実験では 27% が残った）
 *  3. 積み上げ：Tsdf（ボクセル＝箱 ÷ 160、2 mm 以上）。確からしさ＝ZNCC
 *  4. 穴埋め：一致した深度の視線が通った所を「空き」、どの視線も通らず 1/3 以上のカメラから見える所を「中身」とし、
 *     床に接した一番大きな塊だけ残す（スペースカービング）。ならした場を、積み上げで見えていない所だけに補う。
 *     模様のない面（黒いスピーカーの側面）の穴が埋まる
 * 実験の結果：作業環境の C で 1 枚 11 秒（960×540・128 面）。アプリでは 640×360・64 面・並列で数十秒の見込み。
 */
/** 手元の道具用：測り直す前の形を書き出す */
internal var ScanZoomDump: ((String, Mesh, IntArray?, List<DoubleArray>?, List<ScanCard.Card>) -> Unit)? = null

object ScanRefine {
    /** 写真 1 枚（縮めた灰色・色・内部パラメータ・カメラ→世界の姿勢） */
    class Img(val w: Int, val h: Int, val gray: FloatArray, val rgb: IntArray, val k: Intrinsics, val pose: Pose) {
        /** 光の反射（白飛び）の画素：どれかの色が SPEC_LEVEL 以上。見る向きで動くので、頂点の色には使わない。
         * v0.118.0：深度の照合では外さない。明るい模様（玉砂利・金属）まで捨てていて、流しの深度が 13 % しか残らなかった（外さないと 67 %）。
         * 模様のない白飛びは明暗のばらつきで、向きで動く光は一致検査で落ちる（スピーカーの正しさは 93 % のまま） */
        val spec = BooleanArray(w * h) { val c = rgb[it]; max(max((c shr 16) and 255, (c shr 8) and 255), c and 255) >= SPEC_LEVEL }
    }

    const val SPEC_LEVEL = 245
    const val TOP_CAP_M = 0.004f        // 調整の点の天面（97 パーセンタイル）に足す余裕
    const val TOP_CAP_RANGE_M = 0.04f   // これより高い頂点は天面ではなく別の物とみなして触らない
    const val TOP_CAP_MIN_POINTS = 150  // 天面の見積もりに使う調整の点の最少数

    class Options(
        /** v0.79.0：調整の点から求めた物のおおよその形（切り抜きの「物かもしれない範囲」に足す） */
        val prior: ScanPrior.Shape? = null,
        /** v0.80.0：調整の 3D 点（2 枚以上・交会角 5° 以上、x, y, z）。ScanCap.pointCap に使う */
        val capPoints: FloatArray? = null,
        /** v0.122.0：1 級の点（[ScanGrade]）。平面に合わせてよいかの検査に使う */
        val surePoints: FloatArray = FloatArray(0),
        /** v0.125.0：写真ごとの、見えている特徴点（x, y, z の並び）。奥行きを探す範囲に使う（[ScanDepth]） */
        val viewPoints: List<FloatArray>? = null,
        /** v0.125.0：利用者が囲った箱の中心と一辺。この真ん中の物だけを残す（[ScanObject]） */
        val focus: FloatArray? = null, val focusSize: Float = 0f,
        val planes: Int = 64,
        val radius: Int = 3,
        val neighbors: Int = 4,
        val nccMin: Float = 0.5f,
        val consistRel: Float = 0.01f,
        val consistMin: Int = 2,
        val voxelMinM: Float = 0.0015f,
        val gridDiv: Int = 160,
        val threads: Int = 4,
    )

    class Result(val tsdf: Tsdf, val mesh: Mesh, val log: String, val kept: Float, val textured: ScanTexture.Result? = null)

    /** 視線の角度 4〜30° の写真を、12° に近い順に n 枚 */
    fun neighbors(imgs: List<Img>, n: Int): List<IntArray> = imgs.indices.map { k ->
        val fk = imgs[k].pose.forward()
        imgs.indices.filter { it != k }.map { i -> i to ScanGuide.angleDeg(fk, imgs[i].pose.forward()) }
            .filter { it.second > 4f && it.second < 30f && dist(imgs[it.first].pose.t, imgs[k].pose.t) > 1e-3f }
            .sortedBy { abs(it.second - 12f) }.take(n).map { it.first }.toIntArray()
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        val x = a[0] - b[0]; val y = a[1] - b[1]; val z = a[2] - b[2]; return sqrt(x * x + y * y + z * z)
    }

    /** 箱の 8 隅の奥行きから、掃く範囲（少し広げる） */
    fun depthRange(img: Img, center: FloatArray, size: Float): Pair<Float, Float> {
        var lo = Float.MAX_VALUE; var hi = 0f
        val c = FloatArray(3); val h = size / 2
        for (a in -1..1 step 2) for (b in -1..1 step 2) for (e in -1..1 step 2) {
            img.pose.toCam(center[0] + a * h, center[1] + b * h, center[2] + e * h, c)
            lo = min(lo, c[2]); hi = max(hi, c[2])
        }
        return max(lo * 0.97f, 0.05f) to max(hi * 1.03f, 0.1f)
    }

    internal fun integral(a: FloatArray, w: Int, h: Int, out: DoubleArray) {
        val W1 = w + 1
        for (x in 0..w) out[x] = 0.0
        for (y in 1..h) {
            out[y * W1] = 0.0
            var row = 0.0
            for (x in 1..w) { row += a[(y - 1) * w + x - 1]; out[y * W1 + x] = out[(y - 1) * W1 + x] + row }
        }
    }

    internal fun box(I: DoubleArray, W1: Int, x: Int, y: Int, r: Int): Double {
        val x0 = x - r; val y0 = y - r; val x1 = x + r + 1; val y1 = y + r + 1
        return I[y1 * W1 + x1] - I[y0 * W1 + x1] - I[y1 * W1 + x0] + I[y0 * W1 + x0]
    }

    /**
     * 歪みを取って縮める：src（sw×sh、0xRRGGBB）を、内部パラメータ（OpenCV の約束、src の画素）と歪み k1・k2 から、
     * 歪みのない ow×oh の画像にする（内部パラメータは ow/sw 倍）。戻り値の Img の内部パラメータはアプリの約束。
     *
     * v0.113.0：1 画素あたり「2×2 点×双線形 4 画素×3 色」の 48 回の読み出しを 1 つの式にまとめた。平均も双線形も縦横に分かれるので
     *   ¼ΣΣ B(u±h, v±h) = Σ_i Σ_j wu_i・wv_j・P(i, j)、wu_i ＝ ½[tent(u−h−i) ＋ tent(u＋h−i)]
     * と、縦横の重みの積で同じ値になる（h ≤ ½ なら 3×3 画素）。
     * zoom：ピント位置による倍率（ScanBreath）。画像を先に拡大し直す代わりに、写像を合成して 1 回で読む（読み直しのぼけも減る）
     */
    fun undistortImg(src: IntArray, sw: Int, sh: Int, fx: Double, fy: Double, cx: Double, cy: Double, k1: Double, k2: Double,
                     ow: Int, oh: Int, pose: Pose, zoom: ScanBreath.Zoom? = null, threads: Int = 1): Img {
        val s = ow.toDouble() / sw
        val ofx = fx * s; val ofy = fy * s; val ocx = (cx + 0.5) * s - 0.5; val ocy = (cy + 0.5) * s - 0.5
        val rgb = IntArray(ow * oh); val gray = FloatArray(ow * oh)
        val iz = 1.0 / (zoom?.z ?: 1.0); val zx = (zoom?.ncx ?: 0.0) * sw - 0.5; val zy = (zoom?.ncy ?: 0.0) * sh - 0.5
        val gx = fx * iz; val gy = fy * iz; val bx = zx + (cx - zx) * iz; val by = zy + (cy - zy) * iz; val h = 0.25 / s * iz
        val n = floor(2 * h).toInt() + 3   // 縦横それぞれに読む画素の数（標本の幅 2h ＋ 双線形の 2 画素）
        val wp = Warp(src, sw, sh, ow, rgb, gray, doubleArrayOf(ocx, ocy, ofx, ofy, k1, k2, gx, gy, bx, by, h), n)
        fun rows(y0: Int, y1: Int) { val wu = FloatArray(n); val wv = FloatArray(n); for (y in y0 until y1) wp.row(y, wu, wv) }
        if (threads <= 1) rows(0, oh) else java.util.stream.IntStream.range(0, threads).parallel().forEach { rows(oh * it / threads, oh * (it + 1) / threads) }
        return Img(ow, oh, gray, rgb, Intrinsics(ofx.toFloat(), ofy.toFloat(), (ocx + 0.5).toFloat(), (ocy + 0.5).toFloat(), ow, oh), pose)
    }

    /**
     * undistortImg の 1 行分。小さな関数に分けてある（v0.124.0）：1 つの長い関数だと、R8 が 2 つ組のレジスタを崩した命令を作り、
     * 実機で VerifyError になって仕上げが始まらなかった（v0.114.0〜v0.123.0。CI の tools/dexcheck.py で検査する）
     */
    private class Warp(val src: IntArray, val sw: Int, val sh: Int, val ow: Int, val rgb: IntArray, val gray: FloatArray, /** ocx, ocy, ofx, ofy, k1, k2, gx, gy, bx, by, h */ val c: DoubleArray, val n: Int) {
        fun row(y: Int, wu: FloatArray, wv: FloatArray) { val yn = (y - c[1]) / c[3]; val h = c[10]
            for (x in 0 until ow) { val xn = (x - c[0]) / c[2]; val r2 = xn * xn + yn * yn; val d = 1 + c[4] * r2 + c[5] * r2 * r2; val u = c[6] * xn * d + c[8]; val v = c[7] * yn * d + c[9]
                if (u + h < 0 || v + h < 0 || u - h >= sw - 1 || v - h >= sh - 1) continue
                val i = weights(u, h, wu); val j = weights(v, h, wv); if (n == 3 && i >= 0 && j >= 0 && i + 3 <= sw && j + 3 <= sh) fast(y * ow + x, i, j, wu, wv) else slow(y * ow + x, i, j, wu, wv) } }
        /** 位置 p の重み（½ずつの双線形 2 つの和）。戻り値は最初の画素 */
        private fun weights(p: Double, h: Double, w: FloatArray): Int { val a = p - h; val b = p + h; val i = floor(a).toInt(); val j = floor(b).toInt(); val fa = (a - i).toFloat() / 2; val fb = (b - j).toFloat() / 2
            java.util.Arrays.fill(w, 0f); w[0] = 0.5f - fa; w[1] = fa; w[j - i] += 0.5f - fb; w[j - i + 1] += fb; return i }
        /** ふつうの場合（3×3）を展開したもの */
        private fun fast(t: Int, i: Int, j: Int, wu: FloatArray, wv: FloatArray) {
            val o0 = j * sw + i; val o1 = o0 + sw; val o2 = o1 + sw; val a0 = wu[0]; val a1 = wu[1]; val a2 = wu[2]; val b0 = wv[0]; val b1 = wv[1]; val b2 = wv[2]
            val p0 = src[o0]; val p1 = src[o0 + 1]; val p2 = src[o0 + 2]; val q0 = src[o1]; val q1 = src[o1 + 1]; val q2 = src[o1 + 2]; val t0 = src[o2]; val t1 = src[o2 + 1]; val t2 = src[o2 + 2]
            val ri = (b0 * (a0 * ((p0 shr 16) and 255) + a1 * ((p1 shr 16) and 255) + a2 * ((p2 shr 16) and 255)) + b1 * (a0 * ((q0 shr 16) and 255) + a1 * ((q1 shr 16) and 255) + a2 * ((q2 shr 16) and 255)) + b2 * (a0 * ((t0 shr 16) and 255) + a1 * ((t1 shr 16) and 255) + a2 * ((t2 shr 16) and 255)) + 1e-4f).toInt()
            val gi = (b0 * (a0 * ((p0 shr 8) and 255) + a1 * ((p1 shr 8) and 255) + a2 * ((p2 shr 8) and 255)) + b1 * (a0 * ((q0 shr 8) and 255) + a1 * ((q1 shr 8) and 255) + a2 * ((q2 shr 8) and 255)) + b2 * (a0 * ((t0 shr 8) and 255) + a1 * ((t1 shr 8) and 255) + a2 * ((t2 shr 8) and 255)) + 1e-4f).toInt()
            val bi = (b0 * (a0 * (p0 and 255) + a1 * (p1 and 255) + a2 * (p2 and 255)) + b1 * (a0 * (q0 and 255) + a1 * (q1 and 255) + a2 * (q2 and 255)) + b2 * (a0 * (t0 and 255) + a1 * (t1 and 255) + a2 * (t2 and 255)) + 1e-4f).toInt()
            rgb[t] = (ri shl 16) or (gi shl 8) or bi; gray[t] = 0.299f * ri + 0.587f * gi + 0.114f * bi
        }
        private fun slow(t: Int, i: Int, j: Int, wu: FloatArray, wv: FloatArray) {
            var r = 0f; var g = 0f; var b = 0f; var ws = 0f; val inside = i >= 0 && j >= 0 && i + n <= sw && j + n <= sh
            for (q in 0 until n) { val b0 = wv[q]; if (b0 == 0f) continue; val yy = j + q; if (!inside && (yy < 0 || yy >= sh)) continue; val o = yy * sw + i
                for (p in 0 until n) { val e = b0 * wu[p]; if (!inside && (i + p < 0 || i + p >= sw)) continue; val c = src[o + p]
                    r += e * ((c shr 16) and 255); g += e * ((c shr 8) and 255); b += e * (c and 255); ws += e } }
            if (ws < 0.2f) return; val k = (1f + 1e-6f) / ws   // 縁では入った画素だけの平均
            val ri = min(255, (r * k).toInt()); val gi = min(255, (g * k).toInt()); val bi = min(255, (b * k).toInt())
            rgb[t] = (ri shl 16) or (gi shl 8) or bi; gray[t] = 0.299f * ri + 0.587f * gi + 0.114f * bi
        }
    }

    /** 箱より奥が見えている画素の印（深度の配列に入れる負の値。積み上げ・一致検査では無効、削り出しでは視線が箱を素通りする） */
    const val FAR = -1f

    /** 1 枚の深度 [m] と確からしさ（ZNCC）。0 は無効、FAR は箱より奥 */
    /**
     * v0.70.0：箱が写る範囲（＋ZNCC の窓の分）だけで深度を測る。箱の外の画素の視線は箱を通らず、形にも空きの判定にも使われない。
     * 範囲の中の画素の値は、全体で測ったときと同じ。範囲の外は深度 0・確からしさ −1
     */
    fun depthMap(ref: Img, nbs: List<Img>, zmin: Float, zmax: Float, o: Options, center: FloatArray, size: Float): Pair<FloatArray, FloatArray> {
        val k = ref.k; val c = FloatArray(3); val hs = size / 2
        var u0 = Float.MAX_VALUE; var v0 = Float.MAX_VALUE; var u1 = -Float.MAX_VALUE; var v1 = -Float.MAX_VALUE
        for (a in -1..1 step 2) for (b in -1..1 step 2) for (e in -1..1 step 2) {
            ref.pose.toCam(center[0] + a * hs, center[1] + b * hs, center[2] + e * hs, c)
            if (c[2] <= 0.05f) return depthMapAll(ref, nbs, zmin, zmax, o)
            val u = k.fx * c[0] / c[2] + k.cx - k.centerOffset; val v = k.fy * c[1] / c[2] + k.cy - k.centerOffset
            u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v)
        }
        val m = o.radius + 3
        val x0 = max(0, floor(u0).toInt() - m); val y0 = max(0, floor(v0).toInt() - m)
        val x1 = min(ref.w - 1, floor(u1).toInt() + 1 + m); val y1 = min(ref.h - 1, floor(v1).toInt() + 1 + m)
        val cw = x1 - x0 + 1; val ch = y1 - y0 + 1
        if (cw <= 2 * o.radius + 2 || ch <= 2 * o.radius + 2) return FloatArray(ref.w * ref.h) to FloatArray(ref.w * ref.h) { -1f }
        if (cw * ch > 0.85f * ref.w * ref.h) return depthMapAll(ref, nbs, zmin, zmax, o)
        val g = FloatArray(cw * ch); val rgb = IntArray(cw * ch)
        for (y in 0 until ch) for (x in 0 until cw) { val i = (y + y0) * ref.w + x + x0; g[y * cw + x] = ref.gray[i]; rgb[y * cw + x] = ref.rgb[i] }
        val sub = Img(cw, ch, g, rgb, Intrinsics(k.fx, k.fy, k.cx - x0, k.cy - y0, cw, ch, k.centerOffset), ref.pose)
        val (d, cf) = depthMapAll(sub, nbs, zmin, zmax, o)
        val depth = FloatArray(ref.w * ref.h); val conf = FloatArray(ref.w * ref.h) { -1f }
        for (y in 0 until ch) for (x in 0 until cw) { val i = (y + y0) * ref.w + x + x0; depth[i] = d[y * cw + x]; conf[i] = cf[y * cw + x] }
        return depth to conf
    }

    fun depthMapAll(ref: Img, nbs: List<Img>, zmin: Float, zmax: Float, o: Options): Pair<FloatArray, FloatArray> {
        val w = ref.w; val h = ref.h; val n = w * h; val W1 = w + 1; val sz = (w + 1) * (h + 1)
        val r = o.radius; val A = ((2 * r + 1) * (2 * r + 1)).toDouble()
        val Ir = DoubleArray(sz); val Ir2 = DoubleArray(sz)
        integral(ref.gray, w, h, Ir); integral(FloatArray(n) { ref.gray[it] * ref.gray[it] }, w, h, Ir2)
        // v0.113.0：基準の写真の側の窓の和・分散は深さによらないので、1 度だけ求める
        val refA = DoubleArray(n); val refV = DoubleArray(n) { -1.0 }
        for (y in r until h - r) for (x in r until w - r) { val i = y * w + x; val sa = box(Ir, W1, x, y, r); val va = box(Ir2, W1, x, y, r) - sa * sa / A; if (va > A * 16) { refA[i] = sa; refV[i] = va } }
        val warp = FloatArray(n); val sq = FloatArray(n); val prod = FloatArray(n)
        val I1 = DoubleArray(sz); val I2 = DoubleArray(sz); val I3 = DoubleArray(sz)
        val ncc = Array(nbs.size) { FloatArray(n) }
        val cur = FloatArray(n); val prev = FloatArray(n) { -2f }
        val bestC = FloatArray(n) { -3f }; val bestP = IntArray(n) { -1 }; val bestPrev = FloatArray(n); val bestNext = FloatArray(n) { -2f }
        val k = ref.k
        val rx = FloatArray(w) { (it + k.centerOffset - k.cx) / k.fx }; val ry = FloatArray(h) { (it + k.centerOffset - k.cy) / k.fy }
        // 近い写真ごとの M・b（参照カメラの座標 → 近い写真のカメラの座標）
        val Ms = nbs.map { nb ->
            val Rr = ref.pose.r; val Rn = nb.pose.r
            val M = FloatArray(9); for (i in 0 until 3) for (j in 0 until 3) { var s = 0f; for (l in 0 until 3) s += Rn[l * 3 + i] * Rr[l * 3 + j]; M[i * 3 + j] = s }
            val d = floatArrayOf(ref.pose.t[0] - nb.pose.t[0], ref.pose.t[1] - nb.pose.t[1], ref.pose.t[2] - nb.pose.t[2])
            val b = FloatArray(3) { i -> Rn[i] * d[0] + Rn[3 + i] * d[1] + Rn[6 + i] * d[2] }
            M to b
        }
        for (p in 0 until o.planes) {
            val inv = 1f / zmax + (1f / zmin - 1f / zmax) * p / (o.planes - 1)
            val d = 1f / inv
            for (q in nbs.indices) {
                val nb = nbs[q]; val (M, b) = Ms[q]; val nk = nb.k; val g = nb.gray; val nw = nb.w; val nh = nb.h
                for (y in 0 until h) {
                    val yy = ry[y]
                    for (x in 0 until w) {
                        val xx = rx[x]
                        val X = d * (M[0] * xx + M[1] * yy + M[2]) + b[0]
                        val Y = d * (M[3] * xx + M[4] * yy + M[5]) + b[1]
                        val Z = d * (M[6] * xx + M[7] * yy + M[8]) + b[2]
                        var v = 0f
                        if (Z > 1e-4f) {
                            val u = nk.fx * X / Z + nk.cx - nk.centerOffset; val vv = nk.fy * Y / Z + nk.cy - nk.centerOffset
                            val ui = floor(u).toInt(); val vi = floor(vv).toInt()
                            if (ui >= 0 && vi >= 0 && ui < nw - 1 && vi < nh - 1) {
                                val fu = u - ui; val fv = vv - vi; val s = vi * nw + ui
                                v = (g[s] * (1 - fu) + g[s + 1] * fu) * (1 - fv) + (g[s + nw] * (1 - fu) + g[s + nw + 1] * fu) * fv
                            }
                        }
                        val i = y * w + x
                        warp[i] = v; sq[i] = v * v; prod[i] = v * ref.gray[i]
                    }
                }
                integral(warp, w, h, I1); integral(sq, w, h, I2); integral(prod, w, h, I3)
                val z = ncc[q]
                for (y in 0 until h) for (x in 0 until w) {
                    var value = -1f
                    val va = refV[y * w + x]
                    if (va > 0) {
                        val sa = refA[y * w + x]
                        val sb = box(I1, W1, x, y, r); val sb2 = box(I2, W1, x, y, r); val sab = box(I3, W1, x, y, r)
                        val vb = sb2 - sb * sb / A
                        if (vb > A * 4) value = ((sab - sa * sb / A) / sqrt(va * vb)).toFloat()
                    }
                    z[y * w + x] = value
                }
            }
            for (i in 0 until n) {
                var m1 = -2f; var m2 = -2f
                for (q in nbs.indices) { val v = ncc[q][i]; if (v > m1) { m2 = m1; m1 = v } else if (v > m2) m2 = v }
                val c = if (nbs.size >= 2) (m1 + m2) / 2 else m1
                cur[i] = c
                if (bestP[i] == p - 1) bestNext[i] = c
                if (c > bestC[i]) { bestC[i] = c; bestP[i] = p; bestPrev[i] = prev[i]; bestNext[i] = -2f }
                prev[i] = c
            }
        }
        val depth = FloatArray(n); val conf = FloatArray(n)
        for (i in 0 until n) {
            val bp = bestP[i]; val bc = bestC[i]
            conf[i] = bc
            if (bc >= o.nccMin && bp == o.planes - 1) { depth[i] = FAR; continue }
            if (bc < o.nccMin || bp <= 0 || bp >= o.planes - 1) continue
            val c0 = bestPrev[i]; val c2 = bestNext[i]; val den = c0 - 2 * bc + c2
            val off = if (den < 0f) (0.5f * (c0 - c2) / den).coerceIn(-0.5f, 0.5f) else 0f
            val inv = 1f / zmax + (1f / zmin - 1f / zmax) * (bp + off) / (o.planes - 1)
            depth[i] = 1f / inv
        }
        return depth to conf
    }

    /** 一致検査：近い写真の深度と 1% 以内で一致するのが consistMin 枚以上の点だけ残す。残った割合を返す */
    fun consistency(imgs: List<Img>, depths: List<FloatArray>, nbrs: List<IntArray>, o: Options): Pair<List<FloatArray>, Float> {
        var tot = 0L; var kept = 0L
        val c = FloatArray(3); val wp = FloatArray(3)
        val out = imgs.indices.map { k ->
            val im = imgs[k]; val d = depths[k]; val res = FloatArray(d.size)
            for (y in 0 until im.h) for (x in 0 until im.w) {
                val z = d[y * im.w + x]; if (z <= 0f) continue
                tot++
                im.pose.toWorld((x + im.k.centerOffset - im.k.cx) / im.k.fx * z, (y + im.k.centerOffset - im.k.cy) / im.k.fy * z, z, wp)
                var agree = 0
                for (q in nbrs[k]) {
                    val nq = imgs[q]; nq.pose.toCam(wp[0], wp[1], wp[2], c)
                    if (c[2] <= 1e-4f) continue
                    val u = Math.round(nq.k.fx * c[0] / c[2] + nq.k.cx - nq.k.centerOffset); val v = Math.round(nq.k.fy * c[1] / c[2] + nq.k.cy - nq.k.centerOffset)
                    if (u < 0 || v < 0 || u >= nq.w || v >= nq.h) continue
                    val dq = depths[q][v * nq.w + u]
                    if (dq > 0f && abs(dq - c[2]) < o.consistRel * c[2]) agree++
                }
                if (agree >= o.consistMin) { res[y * im.w + x] = z; kept++ }
            }
            res
        }
        return out to (if (tot == 0L) 0f else kept.toFloat() / tot)
    }

    /**
     * スペースカービング。格子は tsdf と同じボクセル・同じ番号。戻り値は中身（1）の配列（x 速い順）。
     * floorY より 6 mm 上から上だけ。床に接した（floorY + 1 cm 以内に入る）一番大きな塊だけ残す
     */
    fun carve(imgs: List<Img>, depths: List<FloatArray>, far: List<FloatArray>, voxel: Float, lo: IntArray, n: IntArray, floorY: Float): ByteArray {
        val nx = n[0]; val ny = n[1]; val nz = n[2]; val nv = nx * ny * nz
        val free = ShortArray(nv); val seen = ShortArray(nv)
        val mark = BooleanArray(nv)
        // v0.62.1：深度の取れた視線だけで空けた回数。黒い面は「遠い」と判定されやすく、遠い視線は物を突き抜けて空けてしまう
        val freeV = ShortArray(nv); val markV = BooleanArray(nv)
        val c = FloatArray(3)
        for ((k, im) in imgs.withIndex()) {
            java.util.Arrays.fill(mark, false); java.util.Arrays.fill(markV, false)
            val d = depths[k]; val fd = far[k]; val R = im.pose.r; val C = im.pose.t
            // 箱（格子）の範囲 [m]
            val bmin = FloatArray(3) { (lo[it] - 0.5f) * voxel }; val bmax = FloatArray(3) { (lo[it] + n[it] - 0.5f) * voxel }
            for (y in 0 until im.h) {
                for (x in 0 until im.w) {
                    val z = d[y * im.w + x]
                    val isFar = fd[y * im.w + x] == FAR
                    if (z > 0f || isFar) {
                        val cx = (x + im.k.centerOffset - im.k.cx) / im.k.fx; val cy = (y + im.k.centerOffset - im.k.cy) / im.k.fy
                        val rw0 = R[0] * cx + R[1] * cy + R[2]; val rw1 = R[3] * cx + R[4] * cy + R[5]; val rw2 = R[6] * cx + R[7] * cy + R[8]
                        val L = sqrt(rw0 * rw0 + rw1 * rw1 + rw2 * rw2)
                        val dir = floatArrayOf(rw0 / L, rw1 / L, rw2 / L)
                        // 視線と箱の交わる区間だけ調べる
                        var t0 = 0.05f; var t1 = if (isFar) 10f else z * L - 3 * voxel
                        for (a in 0 until 3) {
                            if (abs(dir[a]) < 1e-6f) { if (C[a] < bmin[a] || C[a] > bmax[a]) t1 = -1f; continue }
                            var ta = (bmin[a] - C[a]) / dir[a]; var tb = (bmax[a] - C[a]) / dir[a]
                            if (ta > tb) { val tmp = ta; ta = tb; tb = tmp }
                            t0 = max(t0, ta); t1 = min(t1, tb)
                        }
                        var s = t0
                        val end = t1
                        while (s < end) {
                            val ix = Math.round((C[0] + rw0 / L * s) / voxel) - lo[0]
                            val iy = Math.round((C[1] + rw1 / L * s) / voxel) - lo[1]
                            val iz = Math.round((C[2] + rw2 / L * s) / voxel) - lo[2]
                            if (ix in 0 until nx && iy in 0 until ny && iz in 0 until nz) { val q = (iz * ny + iy) * nx + ix; mark[q] = true; if (!isFar) markV[q] = true }
                            s += voxel * 0.7f
                        }
                    }
                }
            }
            for (iz in 0 until nz) for (iy in 0 until ny) for (ix in 0 until nx) {
                val id = (iz * ny + iy) * nx + ix
                if (mark[id]) free[id]++
                if (markV[id]) freeV[id]++
                im.pose.toCam((ix + lo[0]) * voxel, (iy + lo[1]) * voxel, (iz + lo[2]) * voxel, c)
                if (c[2] <= 0.05f) continue
                val u = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset
                if (u >= 0 && v >= 0 && u < im.w && v < im.h) seen[id]++
            }
        }
        val need = max(8, ceil(imgs.size / 3.0).toInt())
        val occ = ByteArray(nv)
        for (iz in 0 until nz) for (iy in 0 until ny) for (ix in 0 until nx) {
            val id = (iz * ny + iy) * nx + ix
            if (free[id] <= 1 && seen[id] >= need && (iy + lo[1]) * voxel > floorY + 0.006f) occ[id] = 1
        }
        lastFree = ByteArray(nv) { if (freeV[it] >= max(3, seen[it] * FREE_HULL_PCT / 100)) 1 else 0 }
        val out = keepFloorComponent(occ, nx, ny, nz, ((floorY + 0.01f) / voxel).toInt() - lo[1])
        // 2＝空けた視線が少ない（深度の取れた視線で写った回数の 1 割未満、遠い視線は数えない）。
        // 黒い面の誤った深度や「遠い」判定が突き抜けた所。物の輪郭の内側でだけ中身とみなす（mergeCarve）
        for (id in 0 until nv) if (out[id].toInt() == 0 && freeV[id] < max(3, seen[id] * FREE_HULL_PCT / 100) && seen[id] >= need && (id / nx % ny + lo[1]) * voxel > floorY + 0.006f) out[id] = 2
        return out
    }

    /** v0.107.0：深度の取れた視線が十分通って「空き」と確かめた所（carve の結果。fuse が使う） */
    private var lastFree: ByteArray? = null

    /** 写真どうしの照合で測った面（積み上げた TSDF）の写し：符号つきの距離（切り捨て幅を 127）と重み（1.0 を 50） */
    private class Measured(val dist: ByteArray, val w: ByteArray, val truncMm: Float)
    private fun measured(t: Tsdf, lo: IntArray, n: IntArray): Measured { val d = ByteArray(n[0] * n[1] * n[2]); val w = ByteArray(d.size); var id = 0
        for (z in 0 until n[2]) for (y in 0 until n[1]) for (x in 0 until n[0]) { val i = x + lo[0]; val j = y + lo[1]; val k = z + lo[2]; t.find(i, j, k)?.let { b -> val l = t.local(i, j, k); d[id] = (b.dist[l].coerceIn(-1f, 1f) * 127).toInt().toByte(); w[id] = min(127f, b.weight[l] * 50).toInt().toByte() }; id++ }
        return Measured(d, w, t.trunc * 1000) }

    /**
     * v0.107.0：輪郭の交わりの場 f（mm、+ が中）を、測れた所では測った面に置き換える。輪郭だけではへこみ・平らな面・張り出しの下が丸く埋まり、
     * 模様のある物（水道のコンクリート）ではせっかく正しく測れた面を捨てていた。模様の少ない物では割合が低いので何もしない
     */
    private fun fuse(f: FloatArray, m: Measured, lo: IntArray, n: IntArray, voxel: Float, floorY: Float, log: StringBuilder): Boolean {
        val nx = n[0]; val ny = n[1]; val y0 = max(0, ceil((floorY + 0.006f) / voxel).toInt() - lo[1]); var hull = 0; var meas = 0
        for (id in f.indices) { val y = id / nx % ny; if (y < y0) continue; if (m.w[id] >= 30 && abs(m.dist[id].toInt()) < 22) meas++; if (id % nx > 0 && (f[id] > 0) != (f[id - 1] > 0) || y > 0 && (f[id] > 0) != (f[id - nx] > 0) || id >= nx * ny && (f[id] > 0) != (f[id - nx * ny] > 0)) hull++ }
        val share = meas / max(1f, hull.toFloat()); val ok = share > MIN_MEASURED; log.append("measured surface %.2f of hull (use if > %.2f)\n".format(share, MIN_MEASURED)); if (!ok) return false
        val free = lastFree
        for (id in f.indices) { if (id / nx % ny < y0) continue
            if (free != null && free[id].toInt() == 1) f[id] = min(f[id], -m.truncMm / 2)
            val a = min(1f, m.w[id] / 50f); if (a > 0f) f[id] = a * (-m.dist[id] / 127f * m.truncMm) + (1 - a) * f[id] }
        return true
    }
    const val MIN_MEASURED = 0.3f

    /** 6 近傍でつながる塊のうち、y 番号 floorLayer 以下に入る一番大きなものだけ残す */
    fun keepFloorComponent(occ: ByteArray, nx: Int, ny: Int, nz: Int, floorLayer: Int): ByteArray {
        val nv = occ.size; val lab = IntArray(nv); var next = 0
        val sizes = ArrayList<Int>(); val touch = ArrayList<Boolean>()
        val queue = IntArray(nv)
        for (s in 0 until nv) {
            if (occ[s].toInt() == 0 || lab[s] != 0) continue
            next++; var head = 0; var tail = 0; queue[tail++] = s; lab[s] = next; var size = 0; var t = false
            while (head < tail) {
                val id = queue[head++]; size++
                val ix = id % nx; val iy = (id / nx) % ny; val iz = id / (nx * ny)
                if (iy <= floorLayer) t = true
                fun visit(j: Int) { if (occ[j].toInt() != 0 && lab[j] == 0) { lab[j] = next; queue[tail++] = j } }
                if (ix > 0) visit(id - 1); if (ix < nx - 1) visit(id + 1)
                if (iy > 0) visit(id - nx); if (iy < ny - 1) visit(id + nx)
                if (iz > 0) visit(id - nx * ny); if (iz < nz - 1) visit(id + nx * ny)
            }
            sizes += size; touch += t
        }
        var best = -1
        for (i in sizes.indices) if (touch[i] && (best < 0 || sizes[i] > sizes[best])) best = i
        val out = ByteArray(nv)
        if (best >= 0) for (i in 0 until nv) if (lab[i] == best + 1) out[i] = 1
        return out
    }

    /** 中身の場をならし、積み上げで見えていない所だけに補う。色は遮られていない写真から取る。補ったボクセル数を返す */
    /**
     * 物の輪郭（v0.62.1）：確かめた面のうち床（y0 より下）を除いた、一番大きなつながり（26 近傍）を物とみなし、
     * 高さの層ごとに（上下 3 層の点で）水平の凸包を作って、その内側を印す。黒い面のように深度の取れない面も、
     * 縁が取れていれば凸包の内側として穴埋めできる。背景の切れ端は物とつながらないので凸包を広げない
     */
    fun sliceHull(seeds: BooleanArray, nx: Int, ny: Int, nz: Int, y0: Int): BooleanArray {
        val lab = IntArray(seeds.size); val queue = IntArray(seeds.size); var best = 0; var bestSize = 0; var next = 0
        for (s0 in seeds.indices) {
            if (!seeds[s0] || lab[s0] != 0 || (s0 / nx) % ny < y0) continue
            next++; var head = 0; var tail = 0; queue[tail++] = s0; lab[s0] = next
            while (head < tail) {
                val id = queue[head++]; val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny)
                for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                    val xx = x + dx; val yy = y + dy; val zz = z + dz
                    if (xx < 0 || yy < y0 || zz < 0 || xx >= nx || yy >= ny || zz >= nz) continue
                    val q = (zz * ny + yy) * nx + xx
                    if (seeds[q] && lab[q] == 0) { lab[q] = next; queue[tail++] = q }
                }
            }
            if (tail > bestSize) { bestSize = tail; best = next }
        }
        val out = BooleanArray(seeds.size)
        if (best == 0) return out
        val layers = Array(ny) { ArrayList<Long>() }
        for (id in seeds.indices) if (lab[id] == best) { val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny); layers[y] += (x.toLong() shl 32) or z.toLong() }
        for (y in y0 until ny) {
            val pts = ArrayList<Long>()
            for (yy in max(y0, y - 3)..min(ny - 1, y + 3)) pts += layers[yy]
            if (pts.size < 3) continue
            val p = pts.distinct().sorted()
            fun X(a: Long) = (a shr 32).toInt()
            fun Z(a: Long) = (a and 0xFFFFFFFFL).toInt()
            fun cross(o: Long, a: Long, b: Long) = (X(a) - X(o)).toLong() * (Z(b) - Z(o)) - (Z(a) - Z(o)).toLong() * (X(b) - X(o))
            val h = ArrayList<Long>()
            for (q in p) { while (h.size >= 2 && cross(h[h.size - 2], h[h.size - 1], q) <= 0) h.removeAt(h.size - 1); h += q }
            val lower = h.size + 1
            for (q in p.asReversed()) { while (h.size >= lower && cross(h[h.size - 2], h[h.size - 1], q) <= 0) h.removeAt(h.size - 1); h += q }
            h.removeAt(h.size - 1)
            if (h.size < 3) continue
            val xs = h.map { X(it) }; val zs = h.map { Z(it) }
            for (z in zs.minOrNull()!!..zs.maxOrNull()!!) for (x in xs.minOrNull()!!..xs.maxOrNull()!!) {
                var inside = true
                for (e in h.indices) {
                    val a = h[e]; val b = h[(e + 1) % h.size]
                    if ((X(b) - X(a)).toLong() * (z - Z(a)) - (Z(b) - Z(a)).toLong() * (x - X(a)) < 0) { inside = false; break }
                }
                if (inside) out[(z * ny + y) * nx + x] = true
            }
        }
        return out
    }

    /** 輪郭の内側で空とみなす、深度の取れた視線で空いた割合 [%]（10 と 50 を比べ、10 の方がウーファーのくぼみが残り、床の板も出なかった） */
    const val FREE_HULL_PCT = 10

    /** 輪郭の内側で、写真の深度による「空」を上書きしてよい重みの上限 */
    const val OVERRIDE_W = 6f

    /** 穴埋めしてよい、確かめた面からの距離（ボクセル）。1.6 mm で約 13 mm */
    const val NEAR_VOX = 8

    /** 輪郭の交わりで形を作れたか（v0.66.0〜。作れなければ v0.65 までの削り出しの面） */
    @Volatile var lastHull = false
    /** v0.80.0：輪郭の交わりの場（mm、+ が中）と格子。合わせ直し（ScanEdgeHull）・実測で削る（ScanCap）に使う */
    @Volatile var lastField: FloatArray? = null
    @Volatile var lastFieldLo = IntArray(3)
    @Volatile var lastFieldN = IntArray(3)
    /** v0.80.0：高い解像度の輪郭・実測で削る（-Ds3d.edge=0 で旧方式） */
    val EDGE_HULL = System.getProperty("s3d.edge") != "0"

    /**
     * 連続値（mm、+ が中）を TSDF に書く。面は値 0 の位置（Surface Nets が線形に補間）。
     * v0.81.0：符号が隣（6 近傍）と変わるボクセルは、値が切り捨て幅を超えても ±0.998 で必ず書く。
     * 旧：|値| ≥ 3 ボクセルは書かず、削り（ScanCap の min）や合わせ直し（ScanEdgeHull の max）で場が急に変わる所では
     * 面の両側のボクセルが欠け、Surface Nets がその升を飛ばして側面に穴が開いていた（実機 201239：縁の辺 2723、高さ 5〜200 mm 全体）
     */
    fun writeField(t: Tsdf, fld0: FloatArray, lo: IntArray, n: IntArray, sigmaVox: Float = FIELD_SIGMA_VOX): Int {
        val fld = smoothField(fld0, n, sigmaVox)
        val nx = n[0]; val ny = n[1]; val nz = n[2]; val sc = 3f * t.voxel * 1000f
        t.blocks.clear(); var cnt = 0
        fun inside(x: Int, y: Int, z: Int) = fld[(z * ny + y) * nx + x] > 0f
        fun crosses(x: Int, y: Int, z: Int): Boolean {
            val s = inside(x, y, z)
            return (x > 0 && inside(x - 1, y, z) != s) || (x < nx - 1 && inside(x + 1, y, z) != s) ||
                (y > 0 && inside(x, y - 1, z) != s) || (y < ny - 1 && inside(x, y + 1, z) != s) ||
                (z > 0 && inside(x, y, z - 1) != s) || (z < nz - 1 && inside(x, y, z + 1) != s)
        }
        // 符号の変わるボクセルと、その 26 近傍（Surface Nets の升は 8 隅すべてが要る）
        val near = BooleanArray(fld.size)
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) if (crosses(x, y, z))
            for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx; val yy = y + dy; val zz = z + dz
                if (xx in 0 until nx && yy in 0 until ny && zz in 0 until nz) near[(zz * ny + yy) * nx + xx] = true
            }
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            var v = (-fld[(z * ny + y) * nx + x] / sc).coerceIn(-1f, 1f)
            if (abs(v) >= 0.999f) { if (!near[(z * ny + y) * nx + x]) continue; v = if (v > 0f) 0.998f else -0.998f }
            val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
            val blk = t.blocks.getOrPut(Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))) { Tsdf.Block() }
            val l = t.local(i, j, kk); blk.dist[l] = v; blk.weight[l] = 2f; blk.color[l] = Tsdf.SET or 0x808080; cnt++
        }
        return cnt
    }

    /** v0.81.0：面を取り出す前に場をならす幅（ボクセル）。201239 で 3 枚以上が共有する辺 796→3、減らしが目標の 3000 三角形に届く。寸法は ±0.1 mm */
    const val FIELD_SIGMA_VOX = 1.0f

    /**
     * v0.81.0：場を 3 軸に分けたガウスでならす（σ ボクセル）。符号が 1 ボクセルおきに入れ替わる所（薄い切れ端・輪郭の交わりの筋）を消し、
     * Surface Nets の 3 枚以上が共有する辺を減らす。平らな面の位置はほぼ変わらない（線形の場はガウスで不変）
     */
    fun smoothField(fld: FloatArray, n: IntArray, sigmaVox: Float): FloatArray {
        val r = kotlin.math.ceil(2.5f * sigmaVox).toInt(); if (r < 1) return fld
        val k = FloatArray(2 * r + 1) { kotlin.math.exp(-((it - r) * (it - r)) / (2f * sigmaVox * sigmaVox)) }
        val ks = k.sum(); for (i in k.indices) k[i] /= ks
        var a = fld.copyOf(); var b = FloatArray(fld.size)
        val nx = n[0]; val ny = n[1]; val nz = n[2]
        val stride = intArrayOf(1, nx, nx * ny); val len = intArrayOf(nx, ny, nz)
        for (ax in 0..2) {
            val st = stride[ax]; val L = len[ax]
            for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
                val c = intArrayOf(x, y, z)[ax]; val base = (z * ny + y) * nx + x - c * st
                var sum = 0f
                for (j in -r..r) { val cc = (c + j).coerceIn(0, L - 1); sum += k[j + r] * a[base + cc * st] }
                b[base + c * st] = sum
            }
            val t = a; a = b; b = t
        }
        return a
    }

    /** 0/1 の中身（ScanSil.field が作れなかったとき）を ±1 ボクセルの場にして writeField で書く（v0.81.0：同じ書き方に統一） */
    fun writeSolid(t: Tsdf, solid: BooleanArray, lo: IntArray, n: IntArray): Int {
        val h = t.voxel * 1000f
        return writeField(t, FloatArray(solid.size) { if (solid[it]) h else -h }, lo, n, 1.5f)
    }

    fun mergeCarve(t: Tsdf, occ: ByteArray, lo: IntArray, n: IntArray, imgs: List<Img>, depths: List<FloatArray>, floorY: Float, threads: Int = 2, shape: ScanPrior.Shape? = null, /** depths と同じ大きさの写真 */ dimg: List<Img> = imgs, /** 物でありうる升（[ScanObject]） */ body: BooleanArray? = null): Int {
        val nx = n[0]; val ny = n[1]; val nz = n[2]
        // 輪郭（凸包）は先に作る：中身は「1」か、輪郭の内側の「2」
        val seeds0 = BooleanArray(occ.size)
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
            val blk = t.blocks[Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))] ?: continue
            val l = t.local(i, j, kk)
            if (blk.weight[l] >= ScanParams.EXTRACT_MIN_WEIGHT && abs(blk.dist[l]) < 0.5f) seeds0[(z * ny + y) * nx + x] = true
        }
        val hull = sliceHull(seeds0, nx, ny, nz, max(0, ((floorY + 0.008f) / t.voxel).toInt() - lo[1]))
        // 中身は輪郭の内側だけ。外の「見通せなかった空間」は物ではない（そこを中身にすると、その縁が幕になる）
        val solid0 = BooleanArray(occ.size) { hull[it] && occ[it].toInt() != 0 }
        // v0.64.0：静止画の輪郭で削る（物が全部写った写真が足りなければ使わない）
        val seenObj = BooleanArray(occ.size) { seeds0[it] && hull[it] }
        // v0.66.0：輪郭の交わり（GrabCut の切り抜き）をそのまま形にする。黒い面は深度が出ないので、輪郭だけで決める
        lastHull = false
        run {
            val init = BooleanArray(occ.size) { solid0[it] || seenObj[it] }
            val yMin = kotlin.math.ceil((floorY + 0.003f) / t.voxel).toInt() - lo[1]
            // v0.79.0：調整の点の足跡×高さも「物かもしれない範囲」に入れる（深度が 1 面しか出ない黒い物）
            val extra = shape?.let { sh -> BooleanArray(occ.size) { id ->
                val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny)
                y >= yMin && (body == null || body[id]) && (y + lo[1]) * t.voxel <= sh.top && sh.inside((x + lo[0]) * t.voxel, (z + lo[2]) * t.voxel)
            } }
            ScanSil.hull(init, nx, ny, nz, lo, t.voxel, imgs, yMin, threads, extra)?.let { vh ->
                lastHull = true
                // v0.77.1：連続値の交わり（ボクセル以下の位置）。作れなければ従来の 0/1
                ScanSil.field(vh, nx, ny, nz, lo, t.voxel, imgs, floorY, threads)?.let { fl -> lastField = fl; lastFieldLo = lo.copyOf(); lastFieldN = n.copyOf(); return writeField(t, fl, lo, n) }
                return writeSolid(t, vh, lo, n)
            }
        }
        val solid = ScanSil.carve(solid0, seenObj, nx, ny, nz, lo, t.voxel, imgs, threads) ?: solid0
        // 輪郭の外の、確かめた面（背景の切れ端・飛び出した雑音・物の根元に付いた床）を消す。床そのもの（floorY + 3 mm より下）は残す
        ScanSil.lastVotes?.let { votes ->
            val yMin = ((floorY + 0.003f) / t.voxel).toInt() - lo[1]
            for (z in 0 until nz) for (y in max(0, yMin) until ny) for (x in 0 until nx) {
                val id = (z * ny + y) * nx + x
                if (votes[id] < ScanSil.VOTES) continue
                val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
                val blk = t.blocks[Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))] ?: continue
                val l = t.local(i, j, kk); blk.weight[l] = 0f
            }
        }
        var fld = FloatArray(occ.size) { if (solid[it]) -1f else 1f }
        repeat(2) {
            val o = FloatArray(fld.size)
            for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
                var s = 0f; var c = 0
                for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                    val xx = x + dx; val yy = y + dy; val zz = z + dz
                    if (xx < 0 || yy < 0 || zz < 0 || xx >= nx || yy >= ny || zz >= nz) continue
                    s += fld[(zz * ny + yy) * nx + xx]; c++
                }
                o[(z * ny + y) * nx + x] = s / c
            }
            fld = o
        }
        // v0.62.1：穴埋めは、写真で確かめた面（重みのある面）から NEAR_VOX 以内だけ。
        // それより遠い所は「見通せなかった空間」の縁で、物の面ではない（v0.62.0 まではここが斜めの幕になり、背景の色が付いていた）
        val near = BooleanArray(occ.size)
        val queue = IntArray(occ.size); var tail = 0
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
            val blk = t.blocks[Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))] ?: continue
            val l = t.local(i, j, kk)
            if (blk.weight[l] >= ScanParams.EXTRACT_MIN_WEIGHT && abs(blk.dist[l]) < 0.5f) { val id = (z * ny + y) * nx + x; near[id] = true; queue[tail++] = id }
        }
        var head = 0
        repeat(NEAR_VOX) {
            val end = tail
            while (head < end) {
                val id = queue[head++]; val x = id % nx; val y = (id / nx) % ny; val z = id / (nx * ny)
                fun add(q: Int) { if (!near[q]) { near[q] = true; queue[tail++] = q } }
                if (x > 0) add(id - 1); if (x < nx - 1) add(id + 1)
                if (y > 0) add(id - nx); if (y < ny - 1) add(id + nx)
                if (z > 0) add(id - nx * ny); if (z < nz - 1) add(id + nx * ny)
            }
        }
        // 輪郭の外側 2 ボクセルにも「外」を書く（面は内と外の両方に重みがないと作られない）
        val hullBand = hull.copyOf()
        repeat(2) {
            val src = hullBand.copyOf()
            for (z in 1 until nz - 1) for (y in 1 until ny - 1) for (x in 1 until nx - 1) {
                val id = (z * ny + y) * nx + x
                if (!src[id] && (src[id - 1] || src[id + 1] || src[id - nx] || src[id + nx] || src[id - nx * ny] || src[id + nx * ny])) hullBand[id] = true
            }
        }
        var filled = 0
        val c = FloatArray(3)
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            val hv = fld[(z * ny + y) * nx + x]
            val id = (z * ny + y) * nx + x
            if (abs(hv) > 0.95f || !(near[id] || hullBand[id])) continue
            val i = x + lo[0]; val j = y + lo[1]; val kk = z + lo[2]
            val key = Tsdf.blockKey(Math.floorDiv(i, Tsdf.N), Math.floorDiv(j, Tsdf.N), Math.floorDiv(kk, Tsdf.N))
            val blk = t.blocks.getOrPut(key) { Tsdf.Block() }
            val l = t.local(i, j, kk)
            // 輪郭の内側では、弱い「空」（黒い面の誤った深度、重み OVERRIDE_W 未満）を上書きする
            if (blk.weight[l] >= (if (hull[id]) OVERRIDE_W else ScanParams.EXTRACT_MIN_WEIGHT)) continue
            if (blk.weight[l] >= ScanParams.EXTRACT_MIN_WEIGHT && !(hv < 0f && blk.dist[l] > 0f)) continue
            blk.dist[l] = hv; blk.weight[l] = 2f
            if (blk.color[l] == 0) {
                // 遮られていない写真（その画素の深度が無いか、この点より奥）から色を平均（最大 3 枚）
                var r = 0; var g = 0; var b = 0; var cnt = 0
                for ((k, im) in dimg.withIndex()) {
                    im.pose.toCam(i * t.voxel, j * t.voxel, kk * t.voxel, c)
                    if (c[2] <= 0.05f) continue
                    val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                    if (u < 0 || v < 0 || u >= im.w || v >= im.h) continue
                    val dd = depths[k][v * im.w + u]
                    if (dd > 0f && dd < c[2] - 3 * t.voxel) continue
                    val px = im.rgb[v * im.w + u]; r += (px shr 16) and 255; g += (px shr 8) and 255; b += px and 255
                    if (++cnt >= 3) break
                }
                blk.color[l] = Tsdf.SET or (if (cnt == 0) 0x808080 else ((r / cnt) shl 16) or ((g / cnt) shl 8) or (b / cnt))
            }
            filled++
        }
        return filled
    }

    // ------------------------------------------------------------ v0.62.0：掃除・補完・なめらかに・色の取り直し

    /**
     * 深度の掃除（誤った点のクリーニング）：
     *  - 縁：上下左右の隣と 3% 以上違う画素（前と奥の混ざった画素）を捨てる
     *  - 小島：隣と 1% 以内でつながる塊が minPix 画素未満なら捨てる（宙に浮いた点）
     * 捨てた画素数を返す
     */
    fun cleanDepth(d: FloatArray, w: Int, h: Int, minPix: Int = 60): Int {
        var removed = 0
        val edge = BooleanArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x; val z = d[i]; if (z <= 0f) continue
            for (j in intArrayOf(i - 1, i + 1, i - w, i + w)) { val q = d[j]; if (q > 0f && abs(q - z) > 0.03f * z) { edge[i] = true; break } }
        }
        for (i in edge.indices) if (edge[i]) { d[i] = 0f; removed++ }
        val lab = IntArray(w * h); val queue = IntArray(w * h); var next = 0
        for (s0 in 0 until w * h) {
            if (d[s0] <= 0f || lab[s0] != 0) continue
            next++; var head = 0; var tail = 0; queue[tail++] = s0; lab[s0] = next
            while (head < tail) {
                val i = queue[head++]; val x = i % w; val y = i / w; val z = d[i]
                fun visit(j: Int) { if (lab[j] == 0 && d[j] > 0f && abs(d[j] - z) < 0.01f * z) { lab[j] = next; queue[tail++] = j } }
                if (x > 0) visit(i - 1); if (x < w - 1) visit(i + 1); if (y > 0) visit(i - w); if (y < h - 1) visit(i + w)
            }
            if (tail < minPix) for (q in 0 until tail) { d[queue[q]] = 0f; removed++ }
        }
        return removed
    }

    /** 画素 (x, y) を奥行き z の正面向きの面として近い写真に写し、7×7 の ZNCC。調べられなければ −1 */
    fun nccAt(ref: Img, nb: Img, x: Int, y: Int, z: Float, r: Int = 3): Float {
        if (x < r || y < r || x >= ref.w - r || y >= ref.h - r) return -1f
        val k = ref.k; val nk = nb.k; val c = FloatArray(3); val wp = FloatArray(3)
        var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0; var n = 0
        for (dy in -r..r) for (dx in -r..r) {
            val xx = x + dx; val yy = y + dy; val ia = yy * ref.w + xx
            ref.pose.toWorld((xx + k.centerOffset - k.cx) / k.fx * z, (yy + k.centerOffset - k.cy) / k.fy * z, z, wp)
            nb.pose.toCam(wp[0], wp[1], wp[2], c); if (c[2] <= 1e-4f) return -1f
            val u = nk.fx * c[0] / c[2] + nk.cx - nk.centerOffset; val v = nk.fy * c[1] / c[2] + nk.cy - nk.centerOffset
            val ui = floor(u).toInt(); val vi = floor(v).toInt()
            if (ui < 0 || vi < 0 || ui >= nb.w - 1 || vi >= nb.h - 1) return -1f
            val fu = u - ui; val fv = v - vi; val s = vi * nb.w + ui; val g = nb.gray
            val b = (g[s] * (1 - fu) + g[s + 1] * fu) * (1 - fv) + (g[s + nb.w] * (1 - fu) + g[s + nb.w + 1] * fu) * fv
            val a = ref.gray[ia]
            sa += a; sb += b; saa += a * a; sbb += b * b; sab += a * b; n++
        }
        val va = saa - sa * sa / n; val vb = sbb - sb * sb / n
        if (va < n * 16.0 || vb < n * 4.0) return -1f
        return ((sab - sa * sb / n) / sqrt(va * vb)).toFloat()
    }

    /**
     * 特徴の間の補完：深度のない画素を、まわりの確かな深度から色の近さで重み付けして埋める（2 回、半径 6・2 画素おき）。
     * 4 方向のうち 3 方向以上に支えがある所だけ（外へは伸ばさない）。
     * 模様のある所は近い写真との ZNCC（上位 2 枚の平均）が FILL_NCC 以上なら採る。
     * 模様のない所（黒い面）は照合できないので、支えの深度のばらつきが 2% 以内（平らな面）なら採る。
     * 戻り値：埋めた画素の印（確からしさを低くして積み上げるため）
     */
    /** v0.77.2：ScanSil.field が数えた「輪郭が通る写真の枚数」を頂点の位置で引く（近く 3×3×3 の最大）。無ければ null */
    private fun rimLookup(): ((Float, Float, Float) -> Int)? {
        if (System.getProperty("s3d.rim") == "0") return null
        val rim = ScanSil.lastRim ?: return null; val g = ScanSil.lastRimGrid ?: return null; val vx = ScanSil.lastRimVoxel
        return { x, y, z ->
            val ix = Math.round(x / vx) - g[3]; val iy = Math.round(y / vx) - g[4]; val iz = Math.round(z / vx) - g[5]
            var best = 0
            for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                val a = ix + dx; val b = iy + dy; val c = iz + dz
                if (a < 0 || b < 0 || c < 0 || a >= g[0] || b >= g[1] || c >= g[2]) continue
                best = maxOf(best, rim[(c * g[1] + b) * g[0] + a].toInt())
            }
            best
        }
    }

    const val FILL_NCC = 0.4f
    fun fillDepth(ref: Img, nbs: List<Img>, d: FloatArray, far: FloatArray): BooleanArray {
        val w = ref.w; val h = ref.h; val filled = BooleanArray(w * h)
        val R = 6; val sigC = 12f; val sigS = 4f
        repeat(2) {
            val src = d.copyOf()
            for (y in R until h - R) for (x in R until w - R) {
                val i = y * w + x
                if (src[i] > 0f || far[i] == FAR) continue
                val gi = ref.gray[i]
                var sw = 0.0; var sz = 0.0; var quad = 0; var zmin = Float.MAX_VALUE; var zmax = 0f; var cnt = 0
                for (dy in -R..R step 2) for (dx in -R..R step 2) {
                    val z = src[(y + dy) * w + x + dx]; if (z <= 0f) continue
                    val dc = ref.gray[(y + dy) * w + x + dx] - gi
                    val wt = kotlin.math.exp(-(dc * dc) / (2 * sigC * sigC) - (dx * dx + dy * dy) / (2 * sigS * sigS))
                    sw += wt; sz += wt * z; cnt++
                    quad = quad or (if (dx >= 0) 1 else 2).let { q -> if (dy >= 0) q else q shl 2 }
                    zmin = min(zmin, z); zmax = max(zmax, z)
                }
                if (cnt < 6 || Integer.bitCount(quad) < 3 || sw < 1e-3) continue
                val z = (sz / sw).toFloat()
                // 模様があるか（7×7 の分散）
                var sa = 0f; var saa = 0f
                for (dy in -3..3) for (dx in -3..3) { val a = ref.gray[(y + dy) * w + x + dx]; sa += a; saa += a * a }
                val textured = saa - sa * sa / 49f >= 49f * 16f
                val ok = if (textured) {
                    var m1 = -2f; var m2 = -2f
                    for (nb in nbs) { val v = nccAt(ref, nb, x, y, z); if (v > m1) { m2 = m1; m1 = v } else if (v > m2) m2 = v }
                    (if (nbs.size >= 2) (m1 + m2) / 2 else m1) >= FILL_NCC
                } else zmax - zmin <= 0.02f * z
                if (ok) { d[i] = z; filled[i] = true }
            }
        }
        return filled
    }

    /** Taubin のなめらか化（縮まない）。λ 0.5・μ −0.53 を iters 回。法線は面から作り直し、元の向きに合わせる */
    fun smoothMesh(m: Mesh, iters: Int = 4) {
        val nv = m.vertexCount; if (nv == 0) return
        val deg = IntArray(nv + 1); val idx = m.indices
        for (t in 0 until idx.size / 3) for (e in 0 until 3) { deg[idx[t * 3 + e] + 1] += 2 }
        for (i in 0 until nv) deg[i + 1] += deg[i]
        val adj = IntArray(deg[nv]); val fill = deg.copyOf()
        for (t in 0 until idx.size / 3) for (e in 0 until 3) {
            val a = idx[t * 3 + e]; val b = idx[t * 3 + (e + 1) % 3]; val c = idx[t * 3 + (e + 2) % 3]
            adj[fill[a]++] = b; adj[fill[a]++] = c
        }
        val p = m.positions; val tmp = FloatArray(p.size)
        repeat(iters * 2) { it2 ->
            val f = if (it2 % 2 == 0) 0.5f else -0.53f
            for (v in 0 until nv) {
                val a = deg[v]; val b = deg[v + 1]
                if (b == a) { for (c in 0..2) tmp[v * 3 + c] = p[v * 3 + c]; continue }
                for (c in 0..2) {
                    var sum = 0f; for (q in a until b) sum += p[adj[q] * 3 + c]
                    tmp[v * 3 + c] = p[v * 3 + c] + f * (sum / (b - a) - p[v * 3 + c])
                }
            }
            System.arraycopy(tmp, 0, p, 0, p.size)
        }
        val nn = FloatArray(p.size)
        for (t in 0 until idx.size / 3) {
            val a = idx[t * 3]; val b = idx[t * 3 + 1]; val c = idx[t * 3 + 2]
            val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (v in intArrayOf(a, b, c)) { nn[v * 3] += nx; nn[v * 3 + 1] += ny; nn[v * 3 + 2] += nz }
        }
        val no = m.normals
        for (v in 0 until nv) {
            var x = nn[v * 3]; var y = nn[v * 3 + 1]; var z = nn[v * 3 + 2]; val l = sqrt(x * x + y * y + z * z)
            if (l < 1e-12f) continue
            x /= l; y /= l; z /= l
            if (x * no[v * 3] + y * no[v * 3 + 1] + z * no[v * 3 + 2] < 0) { x = -x; y = -y; z = -z }
            no[v * 3] = x; no[v * 3 + 1] = y; no[v * 3 + 2] = z
        }
    }

    /**
     * 色の取り直し（光の反射と床の色の混ざりへの対策）。頂点ごとに、
     *  - 面そのものの奥行き（写真ごとに作る）で見えている（3×3 がすべて 1.2% 以内：縁で床や背景の画素を拾わない）
     *  - 面が写真の方を向いている（cos 0.25 以上、重み cos²）
     *  - 白飛びでない
     * 写真の色を集め、明るい方 25%（反射）と暗い方 10%（影・遮り）を除いて重み付き平均。集まらなければ元の色。
     * 取り直した頂点数を返す
     */
    fun recolor(m: Mesh, imgs: List<Img>, threads: Int): Int {
        val nv = m.vertexCount; val p = m.positions; val no = m.normals
        val pool = Executors.newFixedThreadPool(max(1, threads)); val chunk = (nv + 63) / 64
        try {
        // 写真ごとに、面そのものの奥行き（頂点を 3×3 画素に置いた一番近い値）
        val depths = imgs.map { im ->
            pool.submit<FloatArray> {
                val zb = FloatArray(im.w * im.h) { Float.MAX_VALUE }; val c = FloatArray(3)
                for (v in 0 until nv) {
                    im.pose.toCam(p[v * 3], p[v * 3 + 1], p[v * 3 + 2], c); if (c[2] <= 0.05f) continue
                    val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val vv = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                    for (dy in -1..1) for (dx in -1..1) {
                        val x = u + dx; val y = vv + dy
                        if (x < 0 || y < 0 || x >= im.w || y >= im.h) continue
                        if (c[2] < zb[y * im.w + x]) zb[y * im.w + x] = c[2]
                    }
                }
                zb
            }
        }.map { it.get() }
        val cnt = java.util.concurrent.atomic.AtomicInteger(0)
        (0 until 64).map { ci ->
            pool.submit {
                val c = FloatArray(3); val lum = FloatArray(imgs.size); val col = IntArray(imgs.size); val wt = FloatArray(imgs.size); val ord = arrayOfNulls<Int>(imgs.size)
                for (v in ci * chunk until min(nv, (ci + 1) * chunk)) {
                    val px = p[v * 3]; val py = p[v * 3 + 1]; val pz = p[v * 3 + 2]
                    var n = 0
                    for ((k, im) in imgs.withIndex()) {
                        val C = im.pose.t
                        var vx = C[0] - px; var vy = C[1] - py; var vz = C[2] - pz; val l = sqrt(vx * vx + vy * vy + vz * vz)
                        vx /= l; vy /= l; vz /= l
                        val cs = vx * no[v * 3] + vy * no[v * 3 + 1] + vz * no[v * 3 + 2]
                        if (cs < 0.25f) continue
                        im.pose.toCam(px, py, pz, c); if (c[2] <= 0.05f) continue
                        val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val vv = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                        if (u < 1 || vv < 1 || u >= im.w - 1 || vv >= im.h - 1) continue
                        val d = depths[k]; val tol = 0.012f * c[2]; var vis = true
                        loop@ for (dy in -1..1) for (dx in -1..1) { val q = d[(vv + dy) * im.w + u + dx]; if (abs(q - c[2]) > tol) { vis = false; break@loop } }
                        if (!vis) continue
                        val i = vv * im.w + u; if (im.spec[i]) continue
                        val rgb = im.rgb[i]
                        col[n] = rgb; lum[n] = (((rgb shr 16) and 255) * 0.299f + ((rgb shr 8) and 255) * 0.587f + (rgb and 255) * 0.114f); wt[n] = cs * cs; ord[n] = n; n++
                    }
                    if (n == 0) continue
                    val o = (0 until n).sortedBy { lum[it] }
                    val lo = if (n >= 4) n / 10 else 0; val hi = if (n >= 4) n - n / 4 else n
                    var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                    for (q in lo until hi) { val j = o[q]; val cc = col[j]; val ww = wt[j]; sr += ww * ((cc shr 16) and 255); sg += ww * ((cc shr 8) and 255); sb += ww * (cc and 255); sw += ww }
                    if (sw <= 0f) continue
                    m.colors[v] = (0xFF shl 24) or ((sr / sw).toInt() shl 16) or ((sg / sw).toInt() shl 8) or (sb / sw).toInt()
                    cnt.incrementAndGet()
                }
            }
        }.forEach { it.get() }
        return cnt.get()
        } finally { pool.shutdownNow() }
    }

    /**
     * 全体：写真から深度 → 一致検査 → 積み上げ → 穴埋め → 面。
     * center・size は範囲の箱（アンカー基準）、floorY は机の面の高さ。progress は（段階、何枚目、全部）
     */
    internal fun run(imgs: List<Img>, center: FloatArray, size: Float, floorY: Float, o: Options = Options(),
            texHiScale: Float = 1f, texHi: ((Int) -> Img?)? = null,
            ctrl: List<FloatArray> = emptyList(),
            progress: (String, Int, Int) -> Unit = { _, _, _ -> }, texPaint: ((Int) -> Img?)? = null,
            /** 縮めた写真（960 幅前後）：texHi の半分・texPaint の半分。輪郭・凹凸・札を探す所で使う（v0.113.0） */
            midHi: ((Int) -> Img?)? = null, midPaint: ((Int) -> Img?)? = null, /** v0.116.0：見つけた円柱（ScanCylinder） */ cyls: List<ScanCylinder.Cyl> = emptyList(), /** v0.120.0：地面の証拠と、見いだした回転体 */ ground: ScanGround.Seen? = null, lathe: ScanLathe.Result? = null): Result {
        val log = StringBuilder()
        var t0 = System.nanoTime()
        fun lap(s: String) { val t1 = System.nanoTime(); log.append(s).append(" %.1f s\n".format((t1 - t0) / 1e9)); t0 = t1 }
        val pool = Executors.newFixedThreadPool(max(1, o.threads))
        // v0.125.0：深度は、物の上の 1 画素の大きさをそろえて切り抜いた写真 dimg で求める（ScanDepth）。元の写真が無ければ従来どおり imgs で
        val fine = texPaint != null && System.getProperty("s3d.fine") != "0"
        val dimg = if (!fine) imgs else { val two = Executors.newFixedThreadPool(min(2, max(1, o.threads))); val cut = java.util.concurrent.atomic.AtomicInteger(0)   // 元の大きさの写真を開くので同時に 2 枚まで
            try { imgs.indices.map { k -> two.submit<Img> { (texPaint!!(k)?.let { ScanDepth.crop(it, center, size) } ?: ScanDepth.empty(imgs[k].pose)).also { progress("切り抜き", cut.incrementAndGet(), imgs.size) } } }.map { it.get() } } finally { two.shutdownNow() } }
        if (fine) lap("crop %.1f 万画素/枚".format(dimg.sumOf { it.w * it.h } / 1e4 / dimg.size))
        val nbrs = if (fine) ScanDepth.neighbors(dimg, center) else neighbors(imgs, o.neighbors)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        // 確からしさは 0〜1 を 1 バイトに（メモリを減らす）
        val futs: List<Future<Pair<FloatArray, ByteArray>>> = imgs.indices.map { k ->
            pool.submit<Pair<FloatArray, ByteArray>> {
                val nb = nbrs[k]
                val res = if (nb.size < 2) FloatArray(dimg[k].w * dimg[k].h) to FloatArray(dimg[k].w * dimg[k].h)
                else if (fine) { val (zn, zf) = ScanDepth.range(dimg[k], o.viewPoints?.getOrNull(k), center, size); ScanDepth.sweep(dimg[k], nb.map { dimg[it] }, zn, zf, o.viewPoints?.getOrNull(k)) }
                else { val (zl, zh) = depthRange(imgs[k], center, size); depthMap(imgs[k], nb.map { imgs[it] }, zl, zh, o, center, size) }
                progress("深度", done.incrementAndGet(), imgs.size)
                res.first to ByteArray(res.second.size) { (res.second[it].coerceIn(0f, 1f) * 255).toInt().toByte() }
            }
        }
        // v0.79.1：中止・例外のとき残りの仕事を捨てる（旧：shutdown のみで、深度 90 枚が走り切るまで中止が効かなかった）
        val raw = try { futs.map { it.get() } } finally { pool.shutdownNow() }
        lap("depth ${imgs.size} imgs" + if (fine) "" else " ${imgs[0].w}x${imgs[0].h} planes ${o.planes}")
        progress("一致検査", 0, 1)
        val (depths, keptRatio) = consistency(dimg, raw.map { it.first }, nbrs, o)
        lap("consistency kept %.2f".format(keptRatio))
        // 掃除と補完（並列）
        progress("掃除と補完", 0, 1)
        val pool2 = Executors.newFixedThreadPool(max(1, o.threads))
        val removed = java.util.concurrent.atomic.AtomicLong(0)
        val fills = imgs.indices.map { k ->
            pool2.submit<BooleanArray> {
                removed.addAndGet(cleanDepth(depths[k], dimg[k].w, dimg[k].h).toLong())
                val f = fillDepth(dimg[k], nbrs[k].map { dimg[it] }, depths[k], raw[k].first)
                progress("掃除と補完", done.incrementAndGet() - imgs.size, imgs.size); f
            }
        }.let { fs -> try { fs.map { it.get() } } finally { pool2.shutdownNow() } }
        val tot = dimg.sumOf { it.w * it.h }.toFloat()
        val validRatio = depths.sumOf { d -> d.count { it > 0f } } / tot
        lap("clean removed %.3f filled %.3f valid %.2f".format(removed.get() / tot, fills.sumOf { f -> f.count { it } } / tot, validRatio))

        val p = ScanParams.OBJECT.copy(voxelMinM = max(o.voxelMinM, size / o.gridDiv), voxelMaxM = max(o.voxelMinM, size / o.gridDiv) * 4,
            depthMaxM = 3f, maxVoxels = 8_000_000)
        val t = Tsdf(p, center, size)
        for ((k, im) in dimg.withIndex()) {
            progress("積み上げ", k + 1, imgs.size)
            val conf = FloatArray(raw[k].second.size) { if (fills[k][it]) 0.35f else (raw[k].second[it].toInt() and 255) / 255f }
            t.integrate(depths[k], conf, im.k, im.pose, im.rgb, im.k)
        }
        System.getProperty("s3d.dumpfuse")?.let { f -> java.io.File(f).outputStream().use { ScanExport.writeGlb(SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT), floatArrayOf(0f, 0f, 0f), it) } }
        lap("integrate voxel ${t.voxel} voxels ${t.voxelCount} full ${t.full}")
        progress("穴埋め", 0, 1)
        val n = IntArray(3) { t.hi[it] - t.lo[it] + 1 }
        // v0.125.0：囲った箱の真ん中の物だけを残す。まわりの砂利・看板は、ここで面・中身・「物かもしれない範囲」から外す
        val only = if (o.focus == null || System.getProperty("s3d.object") == "0") null else ScanObject.mask(t, t.lo, n, o.focus, o.focusSize, floorY, ScanObject.rough(o.capPoints, floorY), log)
        val others = only?.others(t, t.lo, n)
        only?.let { k -> for (i in k.surf.indices) if (!k.surf[i]) { val x = i % n[0] + t.lo[0]; val y = i / n[0] % n[1] + t.lo[1]; val z = i / (n[0] * n[1]) + t.lo[2]; t.find(x, y, z)?.let { b -> b.weight[t.local(x, y, z)] = 0f } } }
        val seenSurface = measured(t, t.lo, n)
        val occ = carve(dimg, depths, raw.map { it.first }, t.voxel, t.lo, n, floorY).also { c -> only?.let { k -> for (i in c.indices) if (!k.body[i]) c[i] = 0 } }
        val keep: ((DoubleArray) -> Boolean)? = lathe?.let { l -> { p -> with(ScanLathe) { l.gap(p) < 0 } } }
        ground?.let { it.clear(occ, t.lo, n, t.voxel, cyls, keep, log); lap("ground") }
        val filled = mergeCarve(t, occ, t.lo, n, imgs, depths, floorY, o.threads, o.prior, dimg, only?.body)
        lap("carve occupied ${occ.count { it.toInt() != 0 }} filled $filled\n${ScanSil.lastLog}")
        // v0.120.0：輪郭の交わりで作った形にも、空いている所を反映する（深度の「中身」だけを削っても、輪郭の側が取っ手の穴や縁のまわりを埋め直していた）
        val open = if (ground == null || !lastHull) null else lastField?.let { f -> ground.clear(ByteArray(f.size) { if (f[it] > 0f) 1 else 0 }, lastFieldLo, lastFieldN, t.voxel, cyls, keep, log) }
        fun clearField(f: FloatArray) { open?.forEach { f[it] = min(f[it], -0.7f * t.voxel * 1000f) } }
        if (open != null && open.isNotEmpty()) { clearField(lastField!!); writeField(t, lastField!!, lastFieldLo, lastFieldN); lap("ground hull ${open.size}") }
        progress("面", 0, 1)
        var m0 = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
        // v0.80.0：高い解像度の輪郭で交わりを作り直し、輪郭で決まらない面を実測で削る
        var edgeOk = false; var fused = false
        val fl0 = lastField
        if (EDGE_HULL && lastHull && fl0 != null && texHi != null && m0.vertexCount > 0) {
            try {
                val lo = lastFieldLo; val nn = lastFieldN
                val fe = ScanEdgeHull.refine(m0, fl0, lo, nn, t.voxel, floorY, imgs.size, texHi, o.threads) { i, k -> progress("輪郭", i, k) }
                lap(ScanEdgeHull.lastLog)
                if (fe != null) {
                    writeField(t, fe, lo, nn); val mE = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
                    ScanCap.lastLog = ""
                    val st = ScanCap.stereo(mE, imgs, floorY, o.threads) { i, k -> progress("ステレオ", i, k) }
                    lap("stereo samples ${st.size} good ${(0 until st.size).count { st.good(it) }}")
                    System.getProperty("s3d.dumpst")?.let { fn -> java.io.File(fn).printWriter().use { w -> for (i in 0 until st.size) w.println("${st.v[i * 3]} ${st.v[i * 3 + 1]} ${st.v[i * 3 + 2]} ${st.nrm[i * 3]} ${st.nrm[i * 3 + 1]} ${st.nrm[i * 3 + 2]} ${st.d[i]} ${st.score[i]} ${st.second[i]} ${st.agree[i]} ${st.tex[i]}") } }
                    System.getProperty("s3d.dumpmesh")?.let { fn -> java.io.File(fn).outputStream().use { ScanExport.writeGlb(mE, floatArrayOf(0f, 0f, 0f), it) } }
                    ScanCap.heightCap(fe, lo, nn, t.voxel, mE, st, floorY)
                    writeField(t, fe, lo, nn); val mH = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
                    o.capPoints?.let { ScanCap.pointCap(fe, lo, nn, t.voxel, mH, it, st, floorY) }
                    fused = System.getProperty("s3d.fuse") != "0" && fuse(fe, seenSurface, lo, nn, t.voxel, floorY, log)
                    clearField(fe); writeField(t, fe, lo, nn); m0 = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
                    System.getProperty("s3d.dumpfield")?.let { fn -> java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(fn))).use { w ->
                        w.writeFloat(t.voxel); w.writeFloat(floorY); for (q in lo) w.writeInt(q); for (q in nn) w.writeInt(q); for (x in fe) w.writeFloat(x) } }
                    lastField = fe
                    edgeOk = true
                    lap(ScanCap.lastLog.trimEnd())
                }
            } catch (e: OutOfMemoryError) { log.append("edge hull failed: out of memory\n") }
        }
        // 床の平面で切る（v0.65.0：箱を床の下まで広げたので、床の切れ端が入る）
        var m = ScanFloor.cut(m0, floorY + if (lastHull) -0.001f else ScanFloor.CUT_ABOVE_M) // 輪郭の交わりは床より上だけなので底を残す
        lap("mesh verts ${m.vertexCount} tris ${m.triangleCount} (before floor cut ${m0.triangleCount})")
        progress("なめらかに・色", 0, 1)
        if (System.getProperty("s3d.nosmooth") == null) smoothMesh(m)
        // v0.122.0：深度の刻みと格子では 3 cm より細かい起伏が半分しか残らないので、写真で高さを測り直す
        if (midPaint != null && System.getProperty("s3d.detail") != "0") try { val vs = ArrayList<ScanDetail.View>(); val low = ArrayList<Img>(); for (k in imgs.indices) midPaint(k)?.let { vs += ScanDetail.view(it); low += imgs[k] }
            m = ScanDetail.run(m, vs, low, t.voxel, o.threads, log) { i, n2 -> progress("細部を測っています", i, n2) }; lap("detail") } catch (e: Throwable) { if (generateSequence(e) { it.cause }.none { it is OutOfMemoryError }) throw e; System.gc(); log.append("detail failed: out of memory\n") }   // 並列の仕事の中の不足は包まれて届く
        // v0.80.0：実測で削った後はクリギング・天面の切り揃えは使わない（二重に直さない）
        if (ctrl.isNotEmpty() && lastHull && !edgeOk) log.append(ScanKrig.apply(m, ctrl, floorY, rimLookup()))
        // v0.79.3：輪郭の交わりは真上に近い写真が足りないと天面が屋根形に尖る（実機 233852：天面 206 mm、実寸 189 mm）。
        // 調整の点が天面に十分あるとき（prior.count >= TOP_CAP_MIN_POINTS）、その高さ＋TOP_CAP_M を超える頂点を同じ高さに揃える
        val topPrior = o.prior
        if (lastHull && !edgeOk && topPrior != null && topPrior.count >= TOP_CAP_MIN_POINTS) {
            val cap = topPrior.top + TOP_CAP_M; var nCap = 0; var maxOver = 0f
            for (v in 0 until m.vertexCount) {
                val y = m.positions[v * 3 + 1]
                if (y > cap && y < cap + TOP_CAP_RANGE_M) { maxOver = max(maxOver, y - cap); m.positions[v * 3 + 1] = cap; nCap++ }
            }
            log.append("top cap %.1f mm above floor, flattened %d verts (max %.1f mm)\n".format((cap - floorY) * 1000, nCap, maxOver * 1000))
        }
        val rc = recolor(m, imgs, o.threads)
        lap("smooth + recolor %d/%d".format(rc, m.vertexCount))
        // v0.67.0：三角形を減らして写真を貼る（1990 年代の CG 程度）。失敗しても細かい面は残す
        progress("写真を貼る", 0, 1)
        val tex = try {
            // v0.116.0：格子の 1/3 を超えてつぶさない（多くても 3 万枚）
            val cy = if (System.getProperty("s3d.section") == "0") cyls else ScanGloss.check(cyls, imgs, m, log).also { if (cyls.isNotEmpty()) lap("section") }   // v0.126.0：角柱を円柱に置き換えない
            val s = ScanSimplify.run((if (cy.isEmpty()) m else ScanCylinder.strip(m, cy)).let { q -> if (lathe == null) q else ScanLathe.strip(q, lathe) }, if (fused) 9000 else ScanSimplify.TARGET_TRIS, t.voxel / 3.0, 30000)
            lap("simplify tris ${s.triangleCount}")
            val (tx, l) = shapeAndPaint(s, imgs, texHiScale, texHi, texPaint, if (texPaint == null || System.getProperty("s3d.card") == "0") null else { lg -> progress("貼り紙・板を探しています", 0, 1); ScanCard.search(imgs.size, midPaint ?: texPaint, center, size, floorY, lg) }, midHi, cyls = cy, lathe = lathe, sure = o.surePoints, others = others) { lap(it) }
            log.append(l); log.append(tx.log); lap("texture"); tx
        } catch (e: Throwable) { log.append("texture failed ${e.javaClass.simpleName}: ${e.message}\n"); null }
        return Result(t, m, log.toString(), keptRatio, tex)
    }

    /** v0.114.0：外形の直方体が先に決まっているとき。深度・積み上げ・輪郭の交わりは通らず、面の上の部品 → 貼り付けだけ */
    internal fun runBox(b: ScanBox.Fit, seen: List<ScanRound.Seen>, imgs: List<Img>, center: FloatArray, size: Float, hiScale: Float, hi: (Int) -> Img?, mid: (Int) -> Img?, threads: Int, progress: (String, Int, Int) -> Unit): Result {
        val log = StringBuilder(); var t0 = System.nanoTime(); fun lap(s: String) { val t1 = System.nanoTime(); log.append(s).append(" %.1f s\n".format((t1 - t0) / 1e9)); t0 = t1 }
        progress("部品を探しています", 0, 1); recolor(b.mesh, imgs, threads)
        val vox = max(0.0015f, size / 160); val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = vox, voxelMaxM = vox * 4, depthMaxM = 3f), center, size)
        val tex = try { val (tx, l) = shapeAndPaint(b.mesh, imgs, hiScale, hi, hi, if (System.getProperty("s3d.card") == "0") null else { lg -> progress("貼り紙・板を探しています", 0, 1); ScanCard.search(imgs.size, mid, center, size, b.mesh.positions.filterIndexed { i, _ -> i % 3 == 1 }.min(), lg) }, mid, b, seen) { lap(it) }
            log.append(l); log.append(tx.log); lap("texture"); tx } catch (e: Exception) { log.append("texture failed ${e.javaClass.simpleName}: ${e.message}\n"); null }
        return Result(t, b.mesh, log.toString(), 1f, tex)
    }

    /** 部品から作った面 m に写真を貼るだけ（v0.107.0、ScanLathe）。深度は使わないので一致は 1 とする */
    fun paint(m: Mesh, patches: List<ScanBake.Patch>, clear: Mesh?, imgs: List<Img>, center: FloatArray, size: Float, hiScale: Float, hi: (Int) -> Img?, threads: Int, progress: (String, Int, Int) -> Unit): Result {
        progress("写真を貼る", 0, 1)
        // 頂点の色は点群用。写真を貼る方が主なので、メモリが足りなければ半分の写真で
        try { recolor(m, imgs, threads) } catch (e: Throwable) { if (generateSequence(e) { it.cause }.none { it is OutOfMemoryError }) throw e; System.gc(); recolor(m, imgs.filterIndexed { i, _ -> i % 3 == 0 }, 1) }
        val vox = max(0.0015f, size / 160); val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = vox, voxelMaxM = vox * 4, depthMaxM = 3f), center, size)
        val l = StringBuilder(); val tx = try { if (patches.isEmpty()) ScanTexture.run(m, imgs, hiScale, hi) else ScanBake.run(patches, imgs, hiScale, hi, threads) } catch (e: Exception) { l.append("texture failed ${e.javaClass.simpleName}: ${e.message}\n"); null }
        tx?.clear = clear
        return Result(t, m, l.toString() + (tx?.log ?: ""), 1f, tx)
    }

    /** 部品の格子 ps に、表が見える写真（正面寄りの BAKE_VIEWS 枚まで）を重ねて貼り、アトラスに継ぎ足せる層にする */
    private fun bakeParts(ps: List<ScanBake.Patch>, imgs: List<Img>, hiScale: Float, hi: (Int) -> Img?): ScanVeil.Layer {
        val c = DoubleArray(3) { k -> ps.sumOf { q -> (0 until q.rows * q.cols).sumOf { q.p[it * 3 + k] } } / ps.sumOf { it.rows * it.cols } }
        // 部品の表の向き：いちばん広い格子どうしの法線の和（向かい合う壁は打ち消し合い、開いた側が残る）
        val n = DoubleArray(3); for (q in ps) for (i in 0 until q.rows - 1) for (j in 0 until q.cols - 1) { val x = ScanSurf.crossD(DoubleArray(3) { q.at(i + 1, j, it) - q.at(i, j, it) }, DoubleArray(3) { q.at(i, j + 1, it) - q.at(i, j, it) }); for (k in 0..2) n[k] += x[k] }
        val u = ScanSurf.unit(n); val pick = imgs.indices.map { k -> val d = ScanSurf.unit(DoubleArray(3) { imgs[k].pose.t[it] - c[it] }); k to (0..2).sumOf { d[it] * u[it] } }.filter { it.second > 0.5 }.sortedByDescending { it.second }.take(BAKE_VIEWS).map { it.first }
        return layer(ScanBake.run(ps, pick.map { imgs[it] }, hiScale, { hi(pick[it]) }, 4))
    }
    private fun layer(r: ScanTexture.Result): ScanVeil.Layer {
        // 層の絵は左半分だけ使う（ScanTexture.Result.plus は左右を別々に並べる）。使っていない下の行は捨てる
        val h = min(r.size, ((0 until r.vertexCount).maxOf { r.uvs[it * 2 + 1] } * r.size).toInt() + 4); val w = r.size; val tex = IntArray(2 * w * h) { 0xFF808080.toInt() }
        for (y in 0 until h) for (x in 0 until w) tex[y * 2 * w + x] = r.atlas[y * r.size + x] or (0xFF shl 24)
        return ScanVeil.Layer(r.positions, FloatArray(r.uvs.size) { if (it % 2 == 0) r.uvs[it] / 2 else r.uvs[it] * r.size / h }, r.indices, tex, 2 * w, h, 0)
    }
    private const val BAKE_VIEWS = 24

    /** 減らした面 s から：平面に合わせる → 直方体なら置き換える → 凹凸 → 写真を貼る。戻り値は結果と記録（手元の FinishTool と共有） */
    internal fun shapeAndPaint(s: Mesh, imgs: List<Img>, hiScale: Float, texHi: ((Int) -> Img?)?, texPaint: ((Int) -> Img?)?, findCards: ((StringBuilder) -> List<ScanCard.Card>)? = null, midHi: ((Int) -> Img?)? = null, fixed: ScanBox.Fit? = null, given: List<ScanRound.Seen>? = null, cyls: List<ScanCylinder.Cyl> = emptyList(), lathe: ScanLathe.Result? = null, sure: FloatArray = FloatArray(0), /** まわりの物の面（隠れの判定だけ） */ others: Mesh? = null, lap: (String) -> Unit): Pair<ScanTexture.Result, String> {
        val log = StringBuilder()
        // v0.85.0：平らな所を平面に合わせ、平面ごとに 1 枚の写真で貼る
        val sp = if (fixed != null || System.getProperty("s3d.planes") == "0") null else ScanPlanes.run(s, sure)
        sp?.let { log.append(it.log) }
        // v0.102.0：直方体とみなせるなら、軸と寸法から作り直す
        // v0.113.0：写真の輪郭（960 幅）は、直方体の寸法・部品の検出で同じ物を使い回す（旧：面ごとに読み直していた）
        val mid = midHi ?: texHi; val seenMap = java.util.concurrent.ConcurrentHashMap<Int, ScanRound.Seen>()
        given?.forEachIndexed { k, v -> seenMap[k] = v }
        fun seen(k: Int): ScanRound.Seen? = seenMap[k] ?: try { mid?.invoke(k)?.let { im -> val w = min(im.w, ScanLathe.WIDTH); val s1 = w.toDouble() / im.w; val c = im.k.centerOffset
            ScanRound.Seen(ScanLathe.view(im.rgb, im.w, im.h, w), ScanLathe.Cam(DoubleArray(12) { if (it < 9) im.pose.r[it].toDouble() else im.pose.t[it - 9].toDouble() }, im.k.fx * s1, im.k.fy * s1, (im.k.cx - c + 0.5) * s1 - 0.5, (im.k.cy - c + 0.5) * s1 - 0.5)).also { seenMap[k] = it } } } catch (e: OutOfMemoryError) { null }
        val bx = fixed ?: if (sp == null || lathe != null || System.getProperty("s3d.box") == "0") null else (if (mid == null) ScanBox.fit(sp.mesh, sp.plane, sp.planes, s) else if (!ScanBox.maybe(sp.mesh, sp.plane, sp.planes)) null else ScanBox.fit(sp.mesh, sp.plane, sp.planes, s, imgs.indices.let { java.util.stream.IntStream.range(0, imgs.size).parallel().forEach { k -> seen(k) }; it.mapNotNull { k -> seenMap[k] } })).also { log.append(ScanBox.lastLog) }
        val mesh = bx?.mesh ?: sp?.mesh ?: s; val plane = bx?.plane ?: sp?.plane; val planes = bx?.planes ?: sp?.planes
        // v0.86.0：大きな平面の凹凸を写真の平面掃引で測り、平面の三角形を凹凸のある所だけ細かくして法線の向きに動かす
        var front: ScanFront.Out? = null
        val rp = if (plane == null || planes == null || texHi == null || System.getProperty("s3d.relief") == "0") null else try {
            val maps = ScanRelief.measure(mesh, plane, planes, s, imgs.map { it.pose }, bx != null) { k -> mid!!(k) }
            log.append(ScanRelief.lastLog)
            // v0.109.0：箱の面の部品（ユニット・ホーン・奥まった板）は式で決まる形にする。見つかった面は凹凸の地図で動かさない
            if (bx != null && System.getProperty("s3d.front") != "0") try { front = ScanFront.run(mesh, plane, planes, maps, imgs.map { it.pose }, { k -> seen(k) }, 4, log); lap("front ${front?.handled}") } catch (e: OutOfMemoryError) { log.append("front failed: out of memory\n") }
            val rest = maps.filter { it.plane !in (front?.handled ?: emptySet()) }
            if (rest.isEmpty()) null else ScanRelief.displace(front?.mesh ?: mesh, front?.plane ?: plane, rest, if (bx != null) 0.8f else ScanRelief.TOL_MM).also { log.append(ScanRelief.lastLog); lap("relief") }
        } catch (e: OutOfMemoryError) { log.append("relief failed: out of memory\n"); null }
        // v0.108.0：薄い板（貼り紙・札）は形に残らないので、四隅から作って足す
        val cards = try { findCards?.invoke(log) ?: emptyList() } catch (e: OutOfMemoryError) { log.append("cards failed: out of memory\n"); emptyList() }; if (findCards != null) lap("cards ${cards.size}")
        seenMap.clear(); var m0 = rp?.first ?: front?.mesh ?: mesh; var p0 = rp?.second ?: front?.plane ?: plane
        // v0.109.0：形が信頼できない所（蛇口・札の支えなど）だけ、拡大した写真で測り直す。箱・回転体の物には使わない
        // v0.116.0：既定では使わない。三角形を減らすときに蛇口などをつぶさなくなったので、150 秒かけても写真との一致は上がらない（水飲み場 NCC 0.480 → 0.465）
        if (bx == null && texHi != null && System.getProperty("s3d.zoom") == "1") { System.getProperty("s3d.zoomdump")?.let { ScanZoomDump?.invoke(it, m0, p0, planes, cards) }
            try { ScanZoom.run(m0, p0, planes, cards, imgs, { k -> (texPaint ?: texHi)(k) }, 4, log)?.let { m0 = it.first; p0 = it.second } } catch (e: OutOfMemoryError) { log.append("zoom failed: out of memory\n") }; lap("zoom") }
        if (bx == null && cyls.isNotEmpty()) ScanCylinder.put(m0, p0, cyls, log).let { m0 = it.first; p0 = it.second }
        // v0.112.0：網のすき間から見える奥を、別の面に分ける（箱の各面）。v0.116.0：箱でない物（枝）は合成の試験だけで、実写の水飲み場では 8 方向のうち 7 つを誤って採り形を壊したので使わない
        val veil = if ((texPaint ?: texHi) == null || System.getProperty("s3d.veil") == "0" || bx == null && System.getProperty("s3d.veil") != "1") null else try { ScanVeil.run(m0, p0, ScanVeil.frames(m0, planes, bx != null).let { fr -> val rm = front?.rims ?: emptyList()
            // v0.114.0：網は面の上の部品（輪）に張ってあるので、輪が見つかっていればその面だけを調べる（ほかの面は毎回「証拠なし」で 8 割の時間を使っていた）
            fr.filter { f -> rm.isEmpty() || rm.any { r -> (0..2).sumOf { r[3 + it] * f.n[it] } > 0.97 } } }, imgs.map { it.pose }, { k -> (texPaint ?: texHi)!!(k) }, 4, log, front?.rims ?: emptyList()).also { lap("veil ${it?.layers?.size ?: 0}") } } catch (e: OutOfMemoryError) { log.append("veil failed: out of memory\n"); null }
        veil?.let { m0 = it.mesh; p0 = it.plane }
        val (fm, fp) = if (cards.isEmpty()) Pair(m0, p0) else ScanCard.attach(m0, p0, cards, log)
        val ph = texPaint ?: texHi; val signs = if (cards.isEmpty() || ph == null) emptyList() else try { ScanSign.compose(cards, fm, imgs, (imgs[0].w * hiScale + 0.5f).toInt(), ph, 4, log).also { lap("signs ${it.size}") } } catch (e: OutOfMemoryError) { log.append("signs failed: out of memory\n"); emptyList() }
        // v0.113.0：式で決まる曲面（ホーン）は、三角形ごとに 1 枚の写真を選ぶと継ぎはぎになるので、正面寄りの写真を重ねて貼る
        val baked = front?.bake?.takeIf { it.isNotEmpty() && ph != null }?.let { b -> try { bakeParts(b.map { it.second }, imgs, hiScale, ph!!).let { b.map { x -> x.first }.toSet() to it }.also { lap("bake parts ${b.size}") } } catch (e: OutOfMemoryError) { log.append("bake failed: out of memory\n"); null } }
        // v0.120.0：回転体は、式の形のまま写真を重ねて貼った絵を継ぎ足す
        val round = lathe?.patches?.takeIf { it.isNotEmpty() && ph != null }?.let { ps -> try { layer(ScanBake.run(ps, imgs, hiScale, ph!!, 4)).also { lap("lathe ${ps.size}") } } catch (e: OutOfMemoryError) { log.append("lathe bake failed: out of memory\n"); null } }
        // v0.126.0：箱の面は、まわりの光の強い映り込みを写真から引いてから貼る（ScanGloss）。箱でない物の平面は、形のずれが混ざって写真との一致が下がったので使わない（水飲み場 0.573 → 0.562）。小さい写真も同じように直す（この後は貼り付けにしか使わない）
        val gloss = if (fp == null || bx == null && System.getProperty("s3d.gloss") != "1" || System.getProperty("s3d.gloss") == "0") emptyList() else try { ScanGloss.faces(fm, fp, imgs, 4, log) } catch (e: OutOfMemoryError) { log.append("gloss failed: out of memory\n"); emptyList() }
        if (gloss.isNotEmpty()) java.util.stream.IntStream.range(0, imgs.size).parallel().forEach { k -> ScanCap.zbuffer(fm, imgs[k])?.let { ScanGloss.clean(imgs[k], gloss, it, imgs[k]) } }; if (bx != null) lap("gloss ${gloss.size}")
        val pc = if (gloss.isEmpty() || ph == null) ph else { k -> ph(k)?.also { im -> ScanCap.zbuffer(fm, imgs[k])?.let { ScanGloss.clean(im, gloss, it, imgs[k]) } } }
        return ScanTexture.run(fm, imgs + signs.map { it.lo }, hiScale, pc?.let { p -> { k -> if (k < imgs.size) p(k) else signs[k - imgs.size].hi() } }, fp, if (cards.isEmpty()) Int.MAX_VALUE else m0.triangleCount, signs, baked?.first ?: emptySet(), others).let { r -> veil?.layers?.let { r.plus(it) } ?: r }.let { r -> baked?.let { r.plus(listOf(it.second)) } ?: r }.let { r -> round?.let { r.plus(listOf(it)) } ?: r }.also { r -> if (veil == null) front?.clear?.let { r.clear = it; r.clearTint = floatArrayOf(0.09f, 0.09f, 0.1f, 0.35f) } } to log.toString()
    }
}
