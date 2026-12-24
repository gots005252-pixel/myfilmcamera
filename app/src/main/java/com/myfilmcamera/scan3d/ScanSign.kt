package com.myfilmcamera.scan3d

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * v0.109.0：貼り紙・札（ScanCard）の絵を、多くの写真から映り込みの無い 1 枚に合成する（Android に依存しない）。
 * ラミネートの札はどの写真にも空や木が映り込み、レバーなどに隠れるので、1 枚を選んで貼ると必ず跡が残る。
 * 板の正面に仮のカメラを置き、写真ごとに (1) 隠れた所を除く (2) 位置のわずかなずれを合わせる (3) まわりの紙の明るさで割る →
 * 画素ごとに明るさの中央値の写真を使う。できた絵は「仮の写真」として、その板の面だけに貼る
 */
object ScanSign {
    /** key：ScanCard.attach が足す面の番号（板の番号×2＋裏なら 1） */
    class View(val key: Int, val lo: ScanRefine.Img, val hi: () -> ScanRefine.Img)
    private const val W = 960; private const val TX = 9; private const val TY = 6; private const val MAX = 8
    private class Shot(val c: Array<FloatArray>, val ok: BooleanArray, val q: Double)

    fun compose(cards: List<ScanCard.Card>, m: Mesh, imgs: List<ScanRefine.Img>, hiW: Int, photo: (Int) -> ScanRefine.Img?, threads: Int, log: StringBuilder): List<View> {
        val pool = Executors.newFixedThreadPool(max(1, threads)); try {
            val zb = arrayOfNulls<FloatArray>(imgs.size); val out = ArrayList<View>()
            for ((ci, c) in cards.withIndex()) for (side in 0..1) { val s = if (side == 0) 1.0 else -1.0; val o = DoubleArray(3) { k -> c.p.sumOf { it[k] } / 4 }; val a = imgs[0]
                // 仮のカメラ：板の正面、板が画面の高さ（幅）の 85% に入る距離
                val z = DoubleArray(3) { -s * c.n[it] }; val up = if (abs(z[1]) < 0.95) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(0.0, 0.0, 1.0); val x = ScanSurf.unit(ScanSurf.crossD(up, z)).let { u -> DoubleArray(3) { -u[it] } }; val y = ScanSurf.crossD(z, x)
                val ex = c.p.maxOf { p -> abs(dot(sub(p, o), x)) }; val ey = c.p.maxOf { p -> abs(dot(sub(p, o), y)) }; val k = a.k; val dist = max(ex * k.fx / (0.42 * k.width), ey * k.fy / (0.42 * k.height))
                val pose = Pose(FloatArray(9) { (when (it % 3) { 0 -> x; 1 -> y; else -> z })[it / 3].toFloat() }, FloatArray(3) { (o[it] - z[it] * dist).toFloat() })
                val h = W * k.height / k.width; val kk = k.scaled(W, h)
                val u = sub(c.p[1], c.p[0]); val v = sub(c.p[3], c.p[0]); val n = W * h; val X = FloatArray(n * 3); val on = BooleanArray(n); var cnt = 0
                for (j in 0 until h) for (i in 0 until W) { val q = j * W + i; val dx = (i + k.centerOffset - kk.cx) / kk.fx * dist; val dy = (j + k.centerOffset - kk.cy) / kk.fy * dist; val p = DoubleArray(3) { o[it] + dx * x[it] + dy * y[it] }; val e = sub(p, c.p[0]); val s1 = dot(e, u) / dot(u, u); val t1 = dot(e, v) / dot(v, v); on[q] = s1 > -0.02 && s1 < 1.02 && t1 > -0.02 && t1 < 1.02; if (on[q]) cnt++; for (r in 0..2) X[q * 3 + r] = p[r].toFloat() }
                val cs = imgs.indices.mapNotNull { i -> val d = DoubleArray(3) { imgs[i].pose.t[it] - o[it] }; val l = sqrt(dot(d, d)); val g = s * dot(d, c.n) / l; if (g < 0.35 || c.p.any { p -> !inside(imgs[i], p) }) null else i to g / l }.sortedByDescending { it.second }.take(MAX * 2)
                val shots = pool.invokeAll(cs.map { (i, g) -> Callable { val zz = synchronized(zb) { zb[i] } ?: ScanZoom.zbuffer(m, imgs[i]).also { synchronized(zb) { zb[i] = it } }; photo(i)?.let { shot(it, imgs[i], zz, X, on, cnt, g) } } }).mapNotNull { it.get() }.sortedByDescending { it.q }.take(MAX)
                if (shots.size < 4) { log.append("札 $ci ${if (side == 0) "表" else "裏"}：見える写真 ${shots.size} 枚（合成しない）\n"); continue }
                val rgb = blend(shots, on, h, pool); val rep = shots.size
                val paper = IntArray(3) { r -> val l = ArrayList<Int>(); for (q in 0 until n step 7) if (on[q]) l += (rgb[q] shr (16 - 8 * r)) and 255; l.sort(); l[l.size * 3 / 4] }.let { (it[0] shl 16) or (it[1] shl 8) or it[2] }; for (q in 0 until n) if (!on[q]) rgb[q] = paper
                fun img(w: Int): ScanRefine.Img { val hh = w * k.height / k.width; val px = IntArray(w * hh); val f = W.toFloat() / w; for (j in 0 until hh) for (i in 0 until w) px[j * w + i] = bil(rgb, W, h, (i + 0.5f) * f - 0.5f, (j + 0.5f) * f - 0.5f); return ScanRefine.Img(w, hh, FloatArray(w * hh) { val e = px[it]; 0.299f * ((e shr 16) and 255) + 0.587f * ((e shr 8) and 255) + 0.114f * (e and 255) }, px, k.scaled(w, hh), pose) }
                out += View(ci * 2 + side, img(a.w)) { img(hiW) }; log.append("札 $ci ${if (side == 0) "表" else "裏"}：写真 $rep 枚から合成\n") }
            return out } finally { pool.shutdownNow() } }

    /** 写真 1 枚を仮のカメラの絵に直す。zb は（低い解像度の lo での）面の奥行き：手前に物があれば使わない */
    private fun shot(im: ScanRefine.Img, lo: ScanRefine.Img, zb: FloatArray, X: FloatArray, on: BooleanArray, cnt: Int, g: Double): Shot? { val n = on.size; val c = Array(3) { FloatArray(n) }; val ok = BooleanArray(n); val o = FloatArray(3); var good = 0
        for (q in 0 until n) { if (!on[q]) continue; im.pose.toCam(X[q * 3], X[q * 3 + 1], X[q * 3 + 2], o); if (o[2] < 0.05f) continue; val u = im.k.fx * o[0] / o[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * o[1] / o[2] + im.k.cy - im.k.centerOffset; if (u < 0 || v < 0 || u >= im.w - 1 || v >= im.h - 1) continue
            val lu = (lo.k.fx * o[0] / o[2] + lo.k.cx - lo.k.centerOffset + 0.5f).toInt(); val lv = (lo.k.fy * o[1] / o[2] + lo.k.cy - lo.k.centerOffset + 0.5f).toInt(); var hid = false; for (dy in -1..1) for (dx in -1..1) { val a = lu + dx; val b = lv + dy; if (a in 0 until lo.w && b in 0 until lo.h && zb[b * lo.w + a] < o[2] - 0.015f) hid = true }; if (hid) continue
            val e = bil(im.rgb, im.w, im.h, u, v); c[0][q] = ((e shr 16) and 255).toFloat(); c[1][q] = ((e shr 8) and 255).toFloat(); c[2][q] = (e and 255).toFloat(); ok[q] = true; good++ }
        if (good < cnt / 3) return null
        // 白飛びの多い写真は文字まで薄いので後回しにする
        var sat = 0; for (q in 0 until n) if (ok[q] && min(c[0][q], min(c[1][q], c[2][q])) > 250f) sat++; return Shot(c, ok, g * (good.toDouble() / cnt) * (1.1 - sat.toDouble() / good)) }

    private fun blend(s: List<Shot>, on: BooleanArray, h: Int, pool: java.util.concurrent.ExecutorService): IntArray { val n = on.size
        // 紙の明るさ：升（24 画素）ごとの 85 パーセンタイルを、まわり 3×3 升の最大でなだらかに
        val B = 24; val bw = (W + B - 1) / B; val bh = (h + B - 1) / B
        class Flat(val c: Array<FloatArray>, val ok: BooleanArray, val bg: FloatArray, val share: Double)
        val f = pool.invokeAll(s.map { a -> Callable { val c = Array(3) { FloatArray(n) }; val bg = FloatArray(3); var near = 0; var all = 0
            for (r in 0..2) { val g = FloatArray(bw * bh) { -1f }; for (j in 0 until bh) for (i in 0 until bw) { val l = ArrayList<Float>(); for (y in j * B until min(h, j * B + B) step 2) for (x in i * B until min(W, i * B + B) step 2) if (a.ok[y * W + x]) l += a.c[r][y * W + x]; if (l.size > 12) { l.sort(); g[j * bw + i] = l[(l.size * 0.85).toInt()] } }
                val g2 = FloatArray(bw * bh); for (j in 0 until bh) for (i in 0 until bw) { var e = -1f; for (y in max(0, j - 1)..min(bh - 1, j + 1)) for (x in max(0, i - 1)..min(bw - 1, i + 1)) e = max(e, g[y * bw + x]); g2[j * bw + i] = e }
                val v = g2.filter { it > 0 }.sorted(); bg[r] = if (v.isEmpty()) 255f else v[v.size / 2]; for (i in g2.indices) if (g2[i] <= 0) g2[i] = bg[r]
                for (y in 0 until h) for (x in 0 until W) { val q = y * W + x; if (!a.ok[q]) continue; val u = ((x + 0.5f) / B - 0.5f).coerceIn(0f, bw - 1.001f); val w = ((y + 0.5f) / B - 0.5f).coerceIn(0f, bh - 1.001f); val i = u.toInt(); val j = w.toInt(); val fu = u - i; val fw = w - j; val i1 = min(bw - 1, i + 1); val j1 = min(bh - 1, j + 1); val p = (g2[j * bw + i] * (1 - fu) + g2[j * bw + i1] * fu) * (1 - fw) + (g2[j1 * bw + i] * (1 - fu) + g2[j1 * bw + i1] * fu) * fw; c[r][q] = min(1.08f, a.c[r][q] / max(p, 20f)) } }
            for (q in 0 until n) if (a.ok[q]) { all++; if (c[1][q] > 0.85f) near++ }; Flat(c, a.ok, bg, near.toDouble() / max(1, all)) } }).map { it.get() }
        // 地が紙（一様）でない札は、割り算をすると大きな色の面が消えるので、写真全体の明るさだけを合わせる
        val paper = f.map { it.share }.sorted()[f.size / 2] > 0.55; val src = f.mapIndexed { i, a -> if (paper) a.c else Array(3) { r -> FloatArray(n) { s[i].c[r][it] / max(a.bg[r], 20f) } } }
        // ずれ：いちばん良い写真に対する平行移動（±14 画素）を、緑の差がいちばん小さい所で
        fun cost(i: Int, ex: Int, ey: Int, x0: Int, x1: Int, y0: Int, y1: Int): Double { val a = src[0][1]; val c = src[i][1]; var e = 0.0; var k = 0; for (y in max(20, y0) until min(h - 20, y1) step 2) for (x in max(20, x0) until min(W - 20, x1) step 2) { val q = y * W + x; val p = (y + ey) * W + x + ex; if (s[0].ok[q] && s[i].ok[p]) { e += min(0.25f, abs(a[q] - c[p])); k++ } }; return if (k * 4 > (x1 - x0) * (y1 - y0) / 6) e / k else 1e9 }
        val sh = pool.invokeAll(s.indices.map { i -> Callable { val o = intArrayOf(0, 0); val t = FloatArray(TX * TY * 2); if (i > 0) { var b = 1e9
            for (st in intArrayOf(3, 1)) { val c0 = o.copyOf(); val R = if (st == 3) 4 else 2; for (dy in -R..R) for (dx in -R..R) { val e = cost(i, c0[0] + dx * st, c0[1] + dy * st, 0, W, 0, h); if (e < b) { b = e; o[0] = c0[0] + dx * st; o[1] = c0[1] + dy * st } } }
            // 板のそりや姿勢の誤差は場所ごとに違うので、升ごとにもう一度合わせる
            for (ty in 0 until TY) for (tx in 0 until TX) { var tb = cost(i, o[0], o[1], tx * W / TX - 20, (tx + 1) * W / TX + 20, ty * h / TY - 20, (ty + 1) * h / TY + 20); val t0 = tb; val m = intArrayOf(0, 0); if (tb < 1e8) for (dy in -5..5) for (dx in -5..5) { val e = cost(i, o[0] + dx, o[1] + dy, tx * W / TX - 20, (tx + 1) * W / TX + 20, ty * h / TY - 20, (ty + 1) * h / TY + 20); if (e < tb && e < t0 * 0.97) { tb = e; m[0] = dx; m[1] = dy } }; t[(ty * TX + tx) * 2] = (o[0] + m[0]).toFloat(); t[(ty * TX + tx) * 2 + 1] = (o[1] + m[1]).toFloat() } }; t } }).map { it.get() }
        val col = FloatArray(3) { r -> val l = f.map { it.bg[r] }.sorted(); min(248f, l[l.size / 2]) }; val out = IntArray(n)
        pool.invokeAll((0 until h).map { y -> Callable { val v = Array(3) { FloatArray(s.size) }; val g = FloatArray(s.size)
            for (x in 0 until W) { val q = y * W + x; if (!on[q]) continue; var k = 0; for (i in s.indices) { val d = tile(sh[i], x, y, h); val a = (x + d[0]).roundToInt(); val b = (y + d[1]).roundToInt(); if (a < 0 || b < 0 || a >= W || b >= h) continue; val p = b * W + a; if (!s[i].ok[p]) continue; for (r in 0..2) v[r][k] = src[i][r][p]; k++ }
                // 明るさ（緑）の順位で 1 枚を選び、その色をそのまま使う（色ごとに別の写真を選ぶと、にじんだ色が出る）
                var e = 0; var c = 0; if (k > 0) { System.arraycopy(v[1], 0, g, 0, k); java.util.Arrays.sort(g, 0, k); val t = g[k / 2]; while (v[1][c] != t) c++ }; val mn = if (k == 0) 1f else min(v[0][c], min(v[1][c], v[2][c])); val wh = if (paper) ((mn - 0.86f) / 0.09f).coerceIn(0f, 1f) else 0f   // 紙とほとんど同じ明るさ（映り込みの残り）は紙の色へ
                for (r in 0..2) e = (e shl 8) or ((if (k == 0) 1f else v[r][c] + (1f - v[r][c]) * wh) * col[r]).roundToInt().coerceIn(0, 255); out[q] = e } } }).forEach { it.get() }
        return out }

    /** 升ごとのずれを、升の中心の間でなめらかに */
    private fun tile(t: FloatArray, x: Int, y: Int, h: Int): FloatArray { val u = ((x + 0.5f) * TX / W - 0.5f).coerceIn(0f, TX - 1.001f); val v = ((y + 0.5f) * TY / h - 0.5f).coerceIn(0f, TY - 1.001f); val i = u.toInt(); val j = v.toInt(); val a = u - i; val b = v - j; val k = (j * TX + i) * 2; return FloatArray(2) { (t[k + it] * (1 - a) + t[k + 2 + it] * a) * (1 - b) + (t[k + TX * 2 + it] * (1 - a) + t[k + TX * 2 + 2 + it] * a) * b } }

    private fun inside(im: ScanRefine.Img, p: DoubleArray): Boolean { val o = FloatArray(3); im.pose.toCam(p[0].toFloat(), p[1].toFloat(), p[2].toFloat(), o); if (o[2] < 0.05f) return false; val u = im.k.fx * o[0] / o[2] + im.k.cx; val v = im.k.fy * o[1] / o[2] + im.k.cy; return u > -0.15f * im.w && v > -0.15f * im.h && u < 1.15f * im.w && v < 1.15f * im.h }
    private fun bil(p: IntArray, w: Int, h: Int, u0: Float, v0: Float): Int { val u = u0.coerceIn(0f, w - 1.001f); val v = v0.coerceIn(0f, h - 1.001f); val x = u.toInt(); val y = v.toInt(); val a = u - x; val b = v - y; val i = y * w + x; val c0 = p[i]; val c1 = p[i + 1]; val c2 = p[i + w]; val c3 = p[i + w + 1]; var o = 0
        for (s in intArrayOf(16, 8, 0)) { val e = (((c0 shr s) and 255) * (1 - a) + ((c1 shr s) and 255) * a) * (1 - b) + (((c2 shr s) and 255) * (1 - a) + ((c3 shr s) and 255) * a) * b; o = (o shl 8) or (e + 0.5f).toInt() }; return o }
    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}
