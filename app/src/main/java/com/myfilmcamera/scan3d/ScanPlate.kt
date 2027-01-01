package com.myfilmcamera.scan3d

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// 担当：7 仕上げ
/**
 * 平らな面の絵を、多くの写真から 1 枚に重ねる（Android に依存しない）。
 * 黒い面・無地の面は、1 枚の写真だと雑音と映り込みが模様より強い。同じ所を写した写真を重ねると、雑音が減り、動く映り込みが除かれて木目が残る。
 * 絵＝ぼかした色（写真の中央値）＋細かい模様（外れた写真を除いた平均）。元の 1 枚との差として足す
 * 面から出っ張った物・奥まった所は写真ごとに別の所に写るので、食い違いの大きい所は元の 1 枚の模様のまま、そういう所の多い面は何もしない
 */
object ScanPlate {
    private const val MAX = 24; private const val MIN = 8; private const val MIN_COS = 0.35f; private const val COVER = 0.5
    private const val MB = 48L * 1024 * 1024      // 写真の切り抜きを持つ量の上限
    private const val CELL = 4                    // 粗い格子の 1 升（画素）
    private const val T0 = 2f; private const val T1 = 4f   // 食い違い（0〜255）：これ以下は重ねた模様、以上は元の 1 枚
    private const val S0 = 5f; private const val S1 = 10f   // 重ねた模様の強さ（0〜255）：これ以上はっきりしていれば元の 1 枚
    private const val FLAT = 0.5f                 // 重ねた模様を使える所がこの割合に満たない面は、元のまま
    private const val MIN_PX = 20000   // これより小さい面は、写真を読む時間のわりに効かない

    /** w×h の絵の 1 画素ごとの世界の位置 x（on の所だけ）。own：いま貼ってある写真の番号 */
    class Job(val w: Int, val h: Int, val x: FloatArray, val on: BooleanArray, val own: Int, val n: FloatArray, /** 絵（0 は無し）と、面の外の画素に足す色 */ val put: (IntArray, (Int, Int, Int) -> Float) -> Unit) { val px = on.count { it } }

    /** all：仕事を 1 つずつ作る（画素ごとの位置は大きいので、まとめて持たない） */
    fun run(all: Sequence<Job>, imgs: List<ScanImg>, count: Int, hi: (Int) -> ScanImg?, depth: (ScanImg) -> FloatArray): String {
        val t0 = System.nanoTime(); var done = 0; var few = 0; var rough = 0; val note = StringBuilder()
        for (j in all) { if (j.px < MIN_PX) continue
            val c = FloatArray(3); for (q in j.on.indices) if (j.on[q]) for (k in 0..2) c[k] += j.x[q * 3 + k] / j.px
            // 正面・近い写真から。いま貼ってある写真は必ず入れる
            val room = (MB / (3L * j.w * j.h)).toInt(); val lim = min(MAX, room)
            val cand = (0 until count).mapNotNull { k -> val t = imgs[k].pose.t; val d = FloatArray(3) { t[it] - c[it] }; val l = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]); val cs = (d[0] * j.n[0] + d[1] * j.n[1] + d[2] * j.n[2]) / l
                if (cs < MIN_COS && k != j.own || lim < MIN) null else k to max(cs, 0.01f) / l }.sortedByDescending { if (it.first == j.own) Float.MAX_VALUE else it.second }
            val shots = ArrayList<Shot>(); var best = 0f
            for ((k, g) in cand) { if (shots.size >= lim) break
                // 遠い・斜めの写真は細部がぼけるので使わない
                if (shots.size >= MIN && g < 0.5f * best) break; if (k != j.own) best = max(best, g)
                // 低い解像度で、写る割合を先に見る（大きい写真を読むのは高いので）
                val zb = depth(imgs[k]); if (k != j.own && cover(j, imgs[k], zb) < COVER) continue
                shots += shot(j, hi(k) ?: if (k == j.own) break else continue, imgs[k], zb, g * g) }
            if (shots.size < MIN) { few++; continue }
            val (out, flat) = blend(j, shots); note.append(" %d:%.2f".format(java.util.Locale.US, shots.size, flat)); if (!out) rough++ else done++ }
        return "plate $done few $few rough $rough %.1f s$note\n".format(java.util.Locale.US, (System.nanoTime() - t0) / 1e9)
    }

    private class Shot(val c: ByteArray, val ok: BooleanArray, val wt: Float)
    /** 写真 lo の面の奥行き zb で見て、手前に物が無いか */
    private fun free(lo: ScanImg, zb: FloatArray, X: FloatArray, q: Int, o: FloatArray): Boolean { lo.pose.toCam(X[q * 3], X[q * 3 + 1], X[q * 3 + 2], o); if (o[2] < 0.05f) return false
        val u = (lo.k.fx * o[0] / o[2] + lo.k.cx - lo.k.centerOffset + 0.5f).toInt(); val v = (lo.k.fy * o[1] / o[2] + lo.k.cy - lo.k.centerOffset + 0.5f).toInt(); if (u < 1 || v < 1 || u >= lo.w - 1 || v >= lo.h - 1) return false
        val lim = o[2] - 0.004f - 0.004f * o[2]; for (dy in -1..1) for (dx in -1..1) if (zb[(v + dy) * lo.w + u + dx] < lim) return false; return true }
    private fun cover(j: Job, lo: ScanImg, zb: FloatArray): Double { val o = FloatArray(3); var a = 0; var n = 0; for (q in j.on.indices step 37) if (j.on[q]) { n++; if (free(lo, zb, j.x, q, o)) a++ }; return a.toDouble() / max(1, n) }
    private fun par(n: Int, f: (Int) -> Unit) = IntStream.range(0, n).parallel().forEach { f(it) }

    private fun shot(j: Job, im: ScanImg, lo: ScanImg, zb: FloatArray, wt: Float): Shot { val c = ByteArray(j.on.size * 3); val ok = BooleanArray(j.on.size)
        par(j.h) { y -> val o = FloatArray(3); for (q in y * j.w until (y + 1) * j.w) { if (!j.on[q] || !free(lo, zb, j.x, q, o)) continue
            im.pose.toCam(j.x[q * 3], j.x[q * 3 + 1], j.x[q * 3 + 2], o); if (o[2] < 0.05f) continue; val u = im.k.fx * o[0] / o[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * o[1] / o[2] + im.k.cy - im.k.centerOffset; if (u < 0 || v < 0 || u >= im.w - 1 || v >= im.h - 1) continue
            val a = u - u.toInt(); val b = v - v.toInt(); val i = v.toInt() * im.w + u.toInt(); ok[q] = true
            for (r in 0..2) { val s = 16 - 8 * r; fun p(e: Int): Float = ((im.rgb[e] shr s) and 255).toFloat()
                c[q * 3 + r] = ((p(i) * (1 - a) + p(i + 1) * a) * (1 - b) + (p(i + im.w) * (1 - a) + p(i + im.w + 1) * a) * b + 0.5f).toInt().toByte() } } }
        return Shot(c, ok, wt) }

    /** 升の値（無い所は NaN）を、有る所だけで 3×3 の平均に n 回 */
    private fun blur(a: FloatArray, w: Int, h: Int, n: Int): FloatArray { var s = a; repeat(n) { val o = FloatArray(a.size) { Float.NaN }
        for (y in 0 until h) for (x in 0 until w) { if (a[y * w + x].isNaN()) continue; var t = 0f; var k = 0; for (dy in -1..1) for (dx in -1..1) { val xx = x + dx; val yy = y + dy; if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue; val v = s[yy * w + xx]; if (!v.isNaN()) { t += v; k++ } }; o[y * w + x] = t / k }; s = o }; return s }
    /** 升の値を画素へ（なめらかに。無い升は除く） */
    private fun at(a: FloatArray, w: Int, h: Int, x: Int, y: Int): Float { val u = ((x + 0.5f) / CELL - 0.5f).coerceIn(0f, w - 1f); val v = ((y + 0.5f) / CELL - 0.5f).coerceIn(0f, h - 1f); val i = u.toInt(); val j = v.toInt(); val fu = u - i; val fv = v - j; var s = 0f; var t = 0f
        for (e in 0..3) { val xx = min(w - 1, i + (e and 1)); val yy = min(h - 1, j + (e shr 1)); val g = a[yy * w + xx]; if (g.isNaN()) continue; val q = (if (e and 1 == 0) 1 - fu else fu) * (if (e shr 1 == 0) 1 - fv else fv) + 1e-4f; s += q * g; t += q }; return if (t > 0) s / t else Float.NaN }
    private fun med(a: FloatArray, n: Int): Float { java.util.Arrays.sort(a, 0, n); return if (n % 2 == 1) a[n / 2] else (a[n / 2 - 1] + a[n / 2]) / 2 }
    private fun lum(r: Float, g: Float, b: Float) = 0.299f * r + 0.587f * g + 0.114f * b

    private fun blend(j: Job, s: List<Shot>): Pair<Boolean, Float> { val w = j.w; val h = j.h; val gw = (w + CELL - 1) / CELL; val gh = (h + CELL - 1) / CELL; val m = s.size
        fun cells(f: (Int) -> Float): FloatArray { val a = FloatArray(gw * gh); val n = IntArray(gw * gh); for (y in 0 until h) for (x in 0 until w) { val v = f(y * w + x); if (!v.isNaN()) { val g = y / CELL * gw + x / CELL; a[g] += v; n[g]++ } }; for (g in a.indices) a[g] = if (n[g] > 0) a[g] / n[g] else Float.NaN; return a }
        // 1) 写真ごとの、ぼかした色（σ 約 13 画素）と、その中央値
        val low = arrayOfNulls<Array<FloatArray>>(m); par(m) { k -> low[k] = Array(3) { r -> blur(cells { q -> if (s[k].ok[q]) (s[k].c[q * 3 + r].toInt() and 255).toFloat() else Float.NaN }, gw, gh, 16) } }
        val base = Array(3) { r -> val t = FloatArray(m); FloatArray(gw * gh) { g -> var n = 0; for (k in 0 until m) { val v = low[k]!![r][g]; if (!v.isNaN()) t[n++] = v }; if (n == 0) Float.NaN else med(t, n) } }
        // 2) 細かい模様：明るさが中央値から離れた写真を除いた、重み付き平均
        val det = FloatArray(w * h * 3); val one = s[0]; 
        par(h) { y -> val d = Array(m) { FloatArray(3) }; val l = FloatArray(m); val t = FloatArray(m); val id = IntArray(m)
            for (x in 0 until w) { val q = y * w + x; if (!j.on[q]) continue; var n = 0
                for (k in 0 until m) if (s[k].ok[q]) { for (r in 0..2) d[n][r] = (s[k].c[q * 3 + r].toInt() and 255) - at(low[k]!![r], gw, gh, x, y); l[n] = lum(d[n][0], d[n][1], d[n][2]); id[n++] = k }
                if (n == 0) continue; System.arraycopy(l, 0, t, 0, n); val c = med(t, n); for (i in 0 until n) t[i] = abs(l[i] - c); val lim = 2 * (1.48f * med(t, n) + 0.5f); var a = 0f
                for (i in 0 until n) if (abs(l[i] - c) <= lim) { val g = s[id[i]].wt; a += g; for (r in 0..2) det[q * 3 + r] += g * d[i][r] }
                for (r in 0..2) det[q * 3 + r] /= a } }
        // 3) 写真ごとの食い違いの強さ（升の平均で雑音をならしてから）の中央値 → 重ねた模様を使う割合
        val dif = arrayOfNulls<FloatArray>(m); par(m) { k -> val e = blur(cells { q -> if (!s[k].ok[q]) Float.NaN else { val x = q % w; val y = q / w; lum((s[k].c[q * 3].toInt() and 255) - at(low[k]!![0], gw, gh, x, y) - det[q * 3], (s[k].c[q * 3 + 1].toInt() and 255) - at(low[k]!![1], gw, gh, x, y) - det[q * 3 + 1], (s[k].c[q * 3 + 2].toInt() and 255) - at(low[k]!![2], gw, gh, x, y) - det[q * 3 + 2]) } }, gw, gh, 1)
            for (g in e.indices) e[g] *= e[g]; dif[k] = blur(e, gw, gh, 3) }
        val t = FloatArray(m); val use = FloatArray(gw * gh) { g -> var n = 0; for (k in 0 until m) { val v = dif[k]!![g]; if (!v.isNaN()) t[n++] = v }; if (n == 0) Float.NaN else ((T1 - sqrt(med(t, n))) / (T1 - T0)).coerceIn(0f, 1f) }
        // はっきりした模様（文字・継ぎ目）は雑音に埋もれないので、重ねてぼかさず元の 1 枚のほうを使う
        val str = cells { q -> if (one.ok[q]) lum(det[q * 3], det[q * 3 + 1], det[q * 3 + 2]).let { it * it } else Float.NaN }; val own = blur(str, gw, gh, 2).let { e -> FloatArray(e.size) { if (e[it].isNaN()) 1f else ((S1 - sqrt(e[it])) / (S1 - S0)).coerceIn(0f, 1f) } }
        val ero = FloatArray(gw * gh) { g -> var v = use[g]; if (!v.isNaN()) for (dy in -1..1) for (dx in -1..1) { val x = g % gw + dx; val y = g / gw + dy; if (x in 0 until gw && y in 0 until gh && use[y * gw + x] < v) v = use[y * gw + x] }; v }
        val a = blur(ero, gw, gh, 2); val v = a.filter { !it.isNaN() }; val flat = v.sum() / max(1, v.size)
        if (flat < FLAT) return false to flat
        // 4) 元の 1 枚に、ぼかした色の差と、細かい模様の差を足す。縁のそばは背景の色が混ざるので、その場の差と、内側から広げた差の小さいほうを使う
        val off = Array(3) { r -> var d = FloatArray(gw * gh) { g -> if (!a[g].isNaN() && a[g] > 0.9f) base[r][g] - low[0]!![r][g] else Float.NaN }; for (e in 0 until gw + gh) { val b = d; var left = 0
            d = FloatArray(gw * gh) { g -> if (!b[g].isNaN()) b[g] else { var t1 = 0f; var k = 0; for (dy in -1..1) for (dx in -1..1) { val x = g % gw + dx; val y = g / gw + dy; if (x in 0 until gw && y in 0 until gh && !b[y * gw + x].isNaN()) { t1 += b[y * gw + x]; k++ } }; if (k > 0) t1 / k else { left++; Float.NaN } } }; if (left == 0) break }
            d }
        fun here(r: Int, g: Int) = base[r][g] - low[0]!![r][g]
        for (g in 0 until gw * gh) if (!here(0, g).isNaN() && abs(lum(here(0, g), here(1, g), here(2, g))) < abs(lum(off[0][g], off[1][g], off[2][g]))) for (r in 0..2) off[r][g] = here(r, g)
        for (r in 0..2) off[r] = blur(off[r], gw, gh, 4)
        val out = IntArray(w * h); par(h) { y -> for (x in 0 until w) { val q = y * w + x; if (!j.on[q] || !one.ok[q]) continue; val u = at(a, gw, gh, x, y) * at(own, gw, gh, x, y); var e = 0xFF
            for (r in 0..2) { val c = (one.c[q * 3 + r].toInt() and 255).toFloat(); val z = at(off[r], gw, gh, x, y); e = (e shl 8) or (c + (if (z.isNaN()) 0f else z) + u * (det[q * 3 + r] - c + at(low[0]!![r], gw, gh, x, y)) + 0.5f).toInt().coerceIn(0, 255) }; out[q] = e } }
        j.put(out) { x, y, r -> at(off[r], gw, gh, x, y).let { if (it.isNaN()) 0f else it } }; return true to flat }
}
