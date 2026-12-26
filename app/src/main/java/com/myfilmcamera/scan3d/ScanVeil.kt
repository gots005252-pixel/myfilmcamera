package com.myfilmcamera.scan3d

import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.112.0：透ける層。網・枝・柵のような細かい物と、そのすき間から見える奥の物を、別々の面にする（Android に依存しない）。
 *
 * 普通の照合は 1 点に 1 つの深さしか持てず、窓の中に手前と奥が混ざるとどちらも合わない（220745 のユニット：網越しのキャップの一致 0.13）。
 * 手前は「細かい模様」、奥は「すき間をつないだ大きな明暗」として写るので、写真を 3 つの成分に分けて別々に深さを探す。
 *  細かい成分＝元の明るさ − ぼかし、明るい側の包絡（穴埋め。暗い枝の向こうの明るい物）、暗い側の包絡（その逆）
 * 成分の深さが離れていて、奥の方が深ければ、そこは透けている（同じ写真で包絡のキャップの一致 0.4〜0.5、網の 25 mm 奥）。
 * 重ねる計算は、写真ごとに基準の面へ 1 回だけ写しておけば、別の深さへは「カメラの足元を中心にした拡大・縮小」だけで済む。
 * 手前は 2 通り：網のように詰まった物は、なめらかな 1 枚の面。枝のようにまばらな物（箱でない物だけ）は、奥の面を先に決め、その手前にある物を 1 つずつの深さで扱う
 * 出力は、奥の面（不透明）と手前の面（すき間が抜けた模様）。証拠が無ければ何もしない
 */
object ScanVeil {
    /** 探す面。o＝中心、n＝手前向き、ex・ey＝面の軸、hu・hv＝半分の大きさ、top・deep＝手前・奥へ探す範囲 [m]。id＝箱の面の番号（なければ -1） */
    class Frame(val n: DoubleArray, val o: DoubleArray, val ex: DoubleArray, val ey: DoubleArray, val hu: Double, val hv: Double, val top: Double, val deep: Double, val sparse: Boolean)
    /** 面と貼る絵。tex の上位 8 ビットが HOLE の画素は抜けている */
    class Layer(val pos: FloatArray, val uv: FloatArray, val idx: IntArray, val tex: IntArray, val w: Int, val h: Int, val back: Int)
    class Out(val mesh: Mesh, val plane: IntArray?, val layers: List<Layer>)
    const val HOLE = 1

    private const val FRONT_MIN = 0.18f; private const val BACK_MIN = 0.25f
    private const val MAX_VIEWS = 12; private const val MIN_VIEWS = 6; private const val MIN_COS = 0.62
    private const val LAP = 3; private const val EDGE = 8; private const val MIN_HIT = 0.42        // 奥の証拠が範囲の 5 % 以下のときの手前の一致。10 % 以上なら 0.30 まで緩める（部品の円が分かっているときだけ）
    private const val MIN_AREA = 100        // 奥の証拠の最小（粗い格子の升）

    /** 箱なら側面と天面、それ以外はまわりの 8 方向 */
    fun frames(m: Mesh, planes: List<DoubleArray>?, box: Boolean): List<Frame> {
        val dirs = if (box && planes != null) planes.filter { it[1] > -0.8 }.map { doubleArrayOf(it[0], it[1], it[2]) } else (0 until 8).map { val a = Math.PI * it / 4; doubleArrayOf(Math.sin(a), 0.0, Math.cos(a)) }
        return dirs.map { n0 -> val n = ScanSurf.unit(n0); val ex = ScanSurf.unit(if (abs(n[1]) > 0.8) ScanSurf.crossD(n, doubleArrayOf(0.0, 0.0, 1.0)) else ScanSurf.crossD(doubleArrayOf(0.0, 1.0, 0.0), n)); val ey = ScanSurf.crossD(n, ex)
            val ax = arrayOf(ex, ey, n); val r = ax.map { a -> val v = DoubleArray(m.vertexCount) { m.positions[it * 3] * a[0] + m.positions[it * 3 + 1] * a[1] + m.positions[it * 3 + 2] * a[2] }; v.sort(); val e = v.size / 500; v[e] to v[v.size - 1 - e] }
            val c = r.map { (it.first + it.second) / 2 }; val t = r[2].second - r[2].first
            // 箱は外側の面を基準に、ほかは物の中ほどを基準にする
            val z = if (box) r[2].second else c[2]
            Frame(n, DoubleArray(3) { c[0] * ex[it] + c[1] * ey[it] + z * n[it] }, ex, ey, (r[0].second - r[0].first) / 2, (r[1].second - r[1].first) / 2, if (box) 0.012 else t / 2, if (box) min(0.06, 0.6 * t) else t / 2, !box) }
    }

    fun run(mesh: Mesh, plane: IntArray?, frames: List<Frame>, poses: List<Pose>, hi: (Int) -> ScanRefine.Img?, threads: Int, log: StringBuilder, rims: List<DoubleArray> = emptyList()): Out? {
        var m = mesh; var pl = plane; val out = ArrayList<Layer>()
        for ((i, f) in frames.withIndex()) {
            val pick = views(f, poses); if (pick.size < MIN_VIEWS) { log.append("透ける層 面 $i 写真不足 ${pick.size}\n"); continue }
            val px = max(0.0005, 2 * max(f.hu, f.hv) / 380); val vs = pick.mapNotNull { k -> hi(k)?.let { View(f, it, px / 2) } }
            val g = Grid(f, px, vs, threads, rims.filter { dot(doubleArrayOf(it[3], it[4], it[5]), f.n) > 0.97 }); g.raise(g.made, m.positions, m.indices, m.triangleCount); if (f.sparse) { g.made.copyInto(g.know); for (l in out) g.raise(g.know, l.pos, l.idx, l.back) }
            g.solve(log, i) ?: continue
            val (a, b) = cut(m, pl, g); m = a; pl = b; out += g.layer(log)
        }
        return if (out.isEmpty()) null else Out(m, pl, out)
    }

    /** 面の正面から 50° 以内の写真 */
    private fun views(f: Frame, poses: List<Pose>): List<Int> {
        val d = poses.map { p -> val v = DoubleArray(3) { p.t[it] - f.o[it] }; val l = sqrt(dot(v, v)); DoubleArray(3) { v[it] / l } }
        // 正面に近い順。斜めの写真ほど、姿勢のわずかな誤差が細かい模様をずらす
        return d.indices.filter { dot(d[it], f.n) > MIN_COS && dot(DoubleArray(3) { k -> (poses[it].t[k] - f.o[k]) }, f.n) > f.top + 0.05 }.sortedByDescending { dot(d[it], f.n) }.take(MAX_VIEWS)
    }

    /** 写真 1 枚を、基準の面（高さ 0）の細かい格子（間隔 q）へ写したもの。奥や手前も写るよう、まわりを広げる */
    private class View(f: Frame, im: ScanRefine.Img, val q: Double) {
        private val c = DoubleArray(3) { im.pose.t[it] - f.o[it] }
        val cu = dot(c, f.ex); val cv = dot(c, f.ey); val ch = dot(c, f.n)
        private val pad = 0.35 * max(f.hu, f.hv)
        val u0 = -f.hu - pad; val v0 = -f.hv - pad; val w = ceil(2 * (f.hu + pad) / q).toInt(); val h = ceil(2 * (f.hv + pad) / q).toInt()
        val rgb = IntArray(w * h)
        /** 姿勢のわずかな誤差の補正（面の上のずれ [m]） */
        var su = 0.0; var sv = 0.0
        init {
            val k = im.k; val r = im.pose.r; val co = k.centerOffset
            fun cam(v: DoubleArray) = DoubleArray(3) { a -> r[a] * v[0] + r[3 + a] * v[1] + r[6 + a] * v[2] }
            val ax = cam(f.ex); val ay = cam(f.ey); val c0 = cam(c)
            for (y in 0 until h) for (x in 0 until w) {
                val a = u0 + (x + 0.5) * q; val b = v0 + (y + 0.5) * q
                val z = a * ax[2] + b * ay[2] - c0[2]; if (z < 0.03) continue
                val px = k.fx * (a * ax[0] + b * ay[0] - c0[0]) / z + k.cx - co; val py = k.fy * (a * ax[1] + b * ay[1] - c0[1]) / z + k.cy - co
                val xi = px.toInt(); val yi = py.toInt(); if (px < 0 || py < 0 || xi >= im.w - 1 || yi >= im.h - 1) continue
                val s = yi * im.w + xi; rgb[y * w + x] = (255 shl 24) or mix(im.rgb[s], im.rgb[s + 1], im.rgb[s + im.w], im.rgb[s + im.w + 1], px - xi, py - yi)
            }
        }
        /** 高さ z の点 (u, v) が写る、基準の面の格子の座標 */
        fun gx(u: Double, z: Double) = (su + cu + (u - cu) * ch / (ch - z) - u0) / q - 0.5
        fun gy(v: Double, z: Double) = (sv + cv + (v - cv) * ch / (ch - z) - v0) / q - 0.5
        fun at(u: Double, v: Double, z: Double): Int { val x = gx(u, z); val y = gy(v, z); val xi = x.toInt(); val yi = y.toInt(); if (x < 0 || y < 0 || xi >= w - 1 || yi >= h - 1) return 0
            val s = yi * w + xi; if ((rgb[s] ushr 24) == 0 || (rgb[s + w + 1] ushr 24) == 0) return 0
            return (255 shl 24) or mix(rgb[s], rgb[s + 1], rgb[s + w], rgb[s + w + 1], x - xi, y - yi) }
    }

    /** 粗い格子（間隔 px）での探索と、結果 */
    private class Grid(val f: Frame, val px: Double, val vs: List<View>, val threads: Int, val rims: List<DoubleArray>) {
        val w = ceil(2 * f.hu / px).toInt(); val h = ceil(2 * f.hv / px).toInt(); val n = w * h
        val front = FloatArray(n); val back = FloatArray(n); var region = BooleanArray(n); var proof = BooleanArray(n); var scale = 3; var loose = false
        /** 元の面を取り除く範囲（縁の重なりを除く） */
        var core: BooleanArray? = null
        /** いまの形のいちばん手前の高さ（made＝元の形だけ、know＝作った奥の面も含む） */
        val made = FloatArray(n) { -9f }; val know = FloatArray(n) { -9f }
        /** 三角形の列の後ろ last 枚の高さを重ねる */
        fun raise(o: FloatArray, p: FloatArray, idx: IntArray, last: Int) { val a = DoubleArray(9)
            for (t in idx.size / 3 - last until idx.size / 3) { for (k in 0..2) { val i = idx[t * 3 + k] * 3; val d = DoubleArray(3) { p[i + it] - f.o[it] }; a[k * 3] = (dot(d, f.ex) + f.hu) / px - 0.5; a[k * 3 + 1] = (dot(d, f.ey) + f.hv) / px - 0.5; a[k * 3 + 2] = dot(d, f.n) }
                val e = (a[3] - a[0]) * (a[7] - a[1]) - (a[6] - a[0]) * (a[4] - a[1]); if (abs(e) < 1e-9) continue
                for (y in max(0, ceil(min(a[1], min(a[4], a[7]))).toInt())..min(h - 1, max(a[1], max(a[4], a[7])).toInt())) for (x in max(0, ceil(min(a[0], min(a[3], a[6]))).toInt())..min(w - 1, max(a[0], max(a[3], a[6])).toInt())) {
                    val q = ((x - a[0]) * (a[7] - a[1]) - (a[6] - a[0]) * (y - a[1])) / e; val s = ((a[3] - a[0]) * (y - a[1]) - (x - a[0]) * (a[4] - a[1])) / e; if (q < -1e-6 || s < -1e-6 || q + s > 1.000001) continue
                    val z = (a[2] + q * (a[5] - a[2]) + s * (a[8] - a[2])).toFloat(); val i = y * w + x; if (z > o[i]) o[i] = z } } }
        fun u(x: Double) = -f.hu + (x + 0.5) * px; fun v(y: Double) = -f.hv + (y + 0.5) * px

        fun solve(log: StringBuilder, id: Int): Grid? {
            val range = f.top + f.deep; val dz = max(2 * px, range / 64); val nz = (range / dz).toInt() + 1; val zs = DoubleArray(nz) { f.top - it * dz }
            var best = 0; var note = "証拠なし"
            // すき間の大きさが分からないので、包絡の大きさを変えて、奥の証拠が多い方を使う
            for (r in intArrayOf(3, 7)) {
                val cs = par(vs) { C(it, r) }; var sc = sweep(cs, zs)
                // 大きな明暗で粗く、次に細かい模様で合わせてから、もう一度探す（細かい模様は繰り返しがあるので、はじめから使うと 1 目ずれる）
                peak(sc.second, zs).let { (z, m) -> align(cs, intArrayOf(1, 2), z, m, BACK_MIN, 4.0) }; sc = sweep(cs, zs)
                peak(sc.first, zs).let { (z, m) -> align(cs, intArrayOf(0), z, m, 0.12f, 1.5) }; sc = sweep(cs, zs)
                val (fs, bs) = sc; val fm = peak(fs, zs); val bm = peak(bs, zs)
                val fz = surface(fm.first, fm.second, dz) ?: continue
                dome(fm, fz, dz, log)
                val near = near(fs, zs, fz)
                // 奥の証拠：大きな明暗が手前の面より深い所でそろい、しかも同じ場所に手前の細かい模様もある（ただの凹んだ面なら、手前の面には何もない）
                val lay = layerOn(cs, fz); val coh = strength(lay); val den = density(lay, coh); val deep = strength(layerOn(cs, bm.first))
                var ev = BooleanArray(n) { bm.second[it] > BACK_MIN && bm.first[it] < fz[it] - max(4 * dz, 5 * r * px) && at(bs, zs, it, fz[it]) < 0.5f * bm.second[it] && coh[it] > 0.5f * deep[it] }
                // 塊ごとに、まわりの手前の面が実際に測れている（細かい模様の深さが面と合う升が多い）ものだけを採る
                val hit = BooleanArray(n) { fm.second[it] > 0.1f && abs(fm.first[it] - fz[it]) < 2 * dz }; val evs = BooleanArray(n); val reg = BooleanArray(n); val cand = ArrayList<Triple<Double, IntArray, BooleanArray>>()
                for (p in parts(open(ev, 3), bm.first, 3 * dz)) { if (p.size < MIN_AREA || p.any { it % w < EDGE || it % w >= w - EDGE || it / w < EDGE || it / w >= h - EDGE }) continue
                    val e = BooleanArray(n); for (i in p) e[i] = true; val disc = disc(p); val g = disc ?: spread(e, near, coh, den, r); val c = g.count { it }; if (c < (if (disc != null) p.size else 3 * p.size / 2)) continue; val k = (0 until n).count { g[it] && hit[it] } / c.toDouble()
                    log.append("  塊 ${p.size} 升 奥 %.1f mm 範囲 %.1f cm2 手前の一致 %.3f 証拠の割合 %.2f\n".format(med(bm.first, e) * 1000, c * px * px * 1e4, k, p.size / c.toDouble())); val need = if (disc == null) MIN_HIT else MIN_HIT - 0.12 * (((0 until n).count { ev[it] && g[it] } / c.toDouble() - 0.05) / 0.05).coerceIn(0.0, 1.0); if (k < need || p.count { g[it] } < 0.7 * p.size) continue
                    cand += Triple(k * sqrt(p.size.toDouble()) * (med(fz, e) - med(bm.first, e)), p, g) }
                for ((_, p, g) in cand.sortedByDescending { it.first }) { val o = (0 until n).count { g[it] && reg[it] }; if (o > 0 && p.count { reg[it] } < 0.7 * p.size) continue; for (i in p) evs[i] = true; if (o == 0) for (i in 0 until n) if (g[i]) reg[i] = true }
                ev = evs; val c = ev.count { it }
                System.getProperty("s3d.veildbg")?.let { o -> val cm = coh.max(); val a = arrayOf(fm.second, near, FloatArray(n) { den[it] * 1.5f }, bm.second); val b = arrayOf(fm.first, fz, bm.first); java.io.File("${o}_${id}_$r.png").writeBytes(ScanTexture.encodePng(IntArray(8 * n) { q -> val x = q % (8 * w); val i = (h - 1 - q / (8 * w)) * w + x % w; val p = x / w; val g = (if (p < 4) a[p][i] * 500 else if (p < 7) (b[p - 4][i] - zs.last().toFloat()) / (zs[0] - zs.last()).toFloat() * 255 else if (ev[i]) 255f else 0f).toInt().coerceIn(0, 255); g * 0x10101 }, 8 * w, h)) }
                if (c < MIN_AREA) { if (f.sparse) twigs(fs, fm, bm, zs, dz, r)?.let { note = it; best = 1; scale = r }; if (best > 0) break; continue }
                best = c; region = tidy(reg, evs.indices.filter { evs[it] }.let { disc(it.toIntArray()) != null }); for (i in 0 until n) if (!region[i]) ev[i] = false; proof = ev; scale = r; fz.copyInto(front); join(); fill(ev, bm.first, dz)
                // 縁の LAP 升は元の面を残し、その上に手前・奥の面を重ねる（すき間から箱の裏側が見えないように）
                val keep = erode(region, LAP); core = keep; for (i in 0 until n) if (!keep[i] && abs(made[i] - front[i]) < 0.015f) { front[i] = max(front[i], made[i] + 0.0006f); back[i] = max(back[i], made[i] + 0.0003f) }
                if (best > 0) note = "証拠 $c 升 範囲 %.1f cm2 手前 %.1f mm 奥 %.1f mm すき間 %.1f mm".format(reg.count { it } * px * px * 1e4, med(front, reg) * 1000, med(bm.first, ev) * 1000, 2 * r * px * 1000)
                break // 小さいすき間で説明できるなら、それを使う
            }
            log.append("透ける層 面 $id 写真 ${vs.size} $note\n"); return if (best == 0) null else this
        }

        // 写真ごとに 1 回だけ：基準の面の粗い画像 → 3 成分 → 明るさ・コントラストをそろえる
        private inner class C(val v: View, r: Int) { val w = v.w / 2; val h = v.h / 2; val a: Array<FloatArray>
            init {
                val g = FloatArray(w * h) { i -> val x = i % w * 2; val y = i / w * 2; var s = 0; for (j in intArrayOf(0, 1, v.w, v.w + 1)) { val c = v.rgb[y * v.w + x + j]; s += 2 * ((c shr 8) and 255) + ((c shr 16) and 255) + (c and 255) }; 16 * sqrt(s / 16f) }
                val up = morph(morph(g, w, h, r, true), w, h, r, false); val lo = morph(morph(g, w, h, r, false), w, h, r, true)
                val b = blur(g, w, h, 3); a = arrayOf(lcn(FloatArray(g.size) { g[it] - b[it] }, w, h, 3), lcn(blur(up, w, h, 1), w, h, 8), lcn(blur(lo, w, h, 1), w, h, 8), FloatArray(g.size) { g[it] - b[it] }) }
            /** 升 (x, y) の深さ z での、成分 q の値 */
            fun get(q: Int, x: Double, y: Double, z: Double): Float { val a0 = v.gx(u(x), z) / 2 - 0.25; val b0 = v.gy(v(y), z) / 2 - 0.25; val xi = a0.toInt(); val yi = b0.toInt(); if (a0 < 0 || b0 < 0 || xi >= w - 1 || yi >= h - 1) return 0f
                val fx = (a0 - xi).toFloat(); val fy = (b0 - yi).toFloat(); val g = a[q]; val o = yi * w + xi; return (g[o] * (1 - fx) + g[o + 1] * fx) * (1 - fy) + (g[o + w] * (1 - fx) + g[o + w + 1] * fx) * fy } }

        private fun <T, R> par(l: List<T>, job: (T) -> R): List<R> { val pool = Executors.newFixedThreadPool(max(1, threads)); try { return l.map { pool.submit<R> { job(it) } }.map { it.get() } } finally { pool.shutdownNow() } }

        /** 成分ごとの、深さ × 升の一致（写真どうしの正規化した相関の平均） */
        private fun sweep(cs: List<C>, zs: DoubleArray): Pair<Array<FloatArray>, Array<FloatArray>> {
            val res = par(zs.toList()) { z ->
                val s = Array(3) { FloatArray(n) }; val e = Array(3) { FloatArray(n) }; val cnt = FloatArray(n)
                for (c in cs) { val v = c.v; val x0 = v.gx(u(0.0), z) / 2 - 0.25; val kx = (v.gx(u(1.0), z) - v.gx(u(0.0), z)) / 2; val y0 = v.gy(v(0.0), z) / 2 - 0.25; val ky = (v.gy(v(1.0), z) - v.gy(v(0.0), z)) / 2
                    for (y in 0 until h) { val b = y0 + y * ky; val yi = b.toInt(); if (b < 0 || yi >= c.h - 1) continue; val fy = (b - yi).toFloat()
                        for (x in 0 until w) { val a = x0 + x * kx; val xi = a.toInt(); if (a < 0 || xi >= c.w - 1) continue; val fx = (a - xi).toFloat(); val o = yi * c.w + xi; val i = y * w + x; cnt[i]++
                            for (q in 0..2) { val g = c.a[q]; val t = (g[o] * (1 - fx) + g[o + 1] * fx) * (1 - fy) + (g[o + c.w] * (1 - fx) + g[o + c.w + 1] * fx) * fy; s[q][i] += t; e[q][i] += t * t } } } }
                val o = Array(3) { q -> val win = if (q == 0) 3 else 9; val a = blur(FloatArray(n) { s[q][it] * s[q][it] }, w, h, win); val b = blur(e[q], w, h, win); FloatArray(n) { val k = cnt[it]; if (k < MIN_VIEWS) 0f else (a[it] - b[it]) / ((k - 1) * (b[it] + 0.1f * k)) } }
                arrayOf(o[0], FloatArray(n) { max(o[1][it], o[2][it]) }) }
            return Array(zs.size) { res[it][0] } to Array(zs.size) { res[it][1] }
        }

        /** 写真ごとの小さなずれを消す：いまの深さで重ねた平均に、1 枚ずつ（自分を除いて）合わせる。q：使う成分、z・m：升の深さと確かさ、rad：探す幅 [升] */
        private fun align(cs: List<C>, qs: IntArray, z: FloatArray, m: FloatArray, lim: Float, rad: Double) {
            val ids = (0 until n).filter { m[it] > lim }.let { l -> l.filterIndexed { i, _ -> i % max(1, l.size / 6000) == 0 } }; if (ids.size < 200) return
            val x = ids.map { (it % w).toDouble() }; val y = ids.map { (it / w).toDouble() }
            val val0 = cs.map { c -> qs.map { q -> FloatArray(ids.size) { c.get(q, x[it], y[it], z[ids[it]].toDouble()) } } }
            val sh = par(cs.indices.toList()) { k -> val ref = qs.indices.map { q -> FloatArray(ids.size) { i -> var s = 0f; for (j in cs.indices) if (j != k) s += val0[j][q][i]; s } }
                fun score(a: Double, b: Double): Double { var s = 0.0; var e = 1e-9; for ((q, id) in qs.withIndex()) for (i in ids.indices) { val t = cs[k].get(id, x[i] + a, y[i] + b, z[ids[i]].toDouble()); s += t * ref[q][i]; e += t * t }; return s / sqrt(e) }
                var bx = 0.0; var by = 0.0; var b = score(0.0, 0.0); var st = rad / 2; while (st >= 0.2) { var up = true; while (up) { up = false; for ((dx, dy) in listOf(st to 0.0, -st to 0.0, 0.0 to st, 0.0 to -st)) { if (abs(bx + dx) > rad || abs(by + dy) > rad) continue; val t = score(bx + dx, by + dy); if (t > b) { b = t; bx += dx; by += dy; up = true } } }; st /= 2 }
                doubleArrayOf(bx, by) }
            val mx = sh.map { it[0] }.sorted()[sh.size / 2]; val my = sh.map { it[1] }.sorted()[sh.size / 2]
            for (k in cs.indices) { cs[k].v.su += (sh[k][0] - mx) * px; cs[k].v.sv += (sh[k][1] - my) * px }
        }

        private fun peak(s: Array<FloatArray>, zs: DoubleArray): Pair<FloatArray, FloatArray> { val z = FloatArray(n); val m = FloatArray(n)
            for (i in 0 until n) { var b = 0; for (k in s.indices) if (s[k][i] > s[b][i]) b = k; m[i] = s[b][i]; var o = 0.0; if (b > 0 && b < s.size - 1) { val p = s[b - 1][i]; val q = s[b + 1][i]; val d = p - 2 * m[i] + q; if (d < 0) o = (0.5 * (p - q) / d).coerceIn(-0.5, 0.5) }; z[i] = (zs[b] + o * (zs[1] - zs[0])).toFloat() }
            return z to m }
        private fun at(s: Array<FloatArray>, zs: DoubleArray, i: Int, z: Float): Float { val k = ((z - zs[0]) / (zs[1] - zs[0])).toInt().coerceIn(1, zs.size - 2); return max(s[k][i], max(s[k - 1][i], s[k + 1][i])) }
        private fun near(s: Array<FloatArray>, zs: DoubleArray, z: FloatArray) = blur(FloatArray(n) { at(s, zs, it, z[it]) }, w, h, 6)

        /** まばらな物：奥のひと続きの面と、その手前に浮いている細い物。どちらもはっきりしなければ null */
        private fun twigs(fs: Array<FloatArray>, fm: Pair<FloatArray, FloatArray>, bm: Pair<FloatArray, FloatArray>, zs: DoubleArray, dz: Double, r: Int): String? {
            val gap = max(6 * dz, 3 * r * px)
            for (p in parts(open(BooleanArray(n) { bm.second[it] > BACK_MIN }, 2), bm.first, 3 * dz).sortedByDescending { it.size }.take(6)) { if (p.size < 6 * MIN_AREA) break
                val e = BooleanArray(n); for (i in p) e[i] = true; val g = close(e, 3 * r); region = g; fill(e, bm.first, dz, true)
                // 奥の面より手前だけで、細かい模様のいちばん合う深さ
                val z = FloatArray(n); val m = FloatArray(n); for (i in 0 until n) if (g[i]) for (k in zs.indices) { if (zs[k] < back[i] + gap) break; if (fs[k][i] > m[i]) { m[i] = fs[k][i]; z[i] = zs[k].toFloat() } }
                val on = BooleanArray(n) { g[it] && m[it] > 0.22f && m[it] > 0.8f * at(fs, zs, it, back[it]) }; val part = parts(on, z, 3 * dz).filter { it.size >= 25 }; val c = part.sumOf { it.size }; val a = g.count { it }
                if (c < 0.02 * a || c > 0.6 * a) continue
                // 元の形がもう奥の面と合っているなら、手前の物は体の一部（腕・取っ手など）で、触る必要がない。合わない所だけを作り直す
                val thing = BooleanArray(n); for (q in part) for (i in q) thing[i] = true; val halo = dilate(thing, 2 * r); val bare = (0 until n).filter { g[it] && !halo[it] }
                if (bare.count { abs(made[it] - back[it]) < 0.008f } > 0.6 * bare.size) continue
                // 急な斜面（物の輪郭）は、隣の向きから見た方が正しい
                val turn = BooleanArray(n) { val x = it % w; val y = it / w; x < 3 || y < 3 || x >= w - 3 || y >= h - 3 || abs(back[it + 3] - back[it - 3]) + abs(back[it + 3 * w] - back[it - 3 * w]) > 6 * px }
                region = open(BooleanArray(n) { g[it] && !turn[it] && (halo[it] || abs(know[it] - back[it]) > 0.006f) }, 2); if (region.count { it } < MIN_AREA) continue
                // 物のない升は手前の面なし（奥と同じ）。ある升とそのすぐまわりは、その物の深さ
                val s = FloatArray(n); val t = FloatArray(n); for (q in part) for (i in q) { s[i] = m[i] * z[i]; t[i] = m[i] }; val sb = blur(s, w, h, 2); val tb = blur(t, w, h, 2)
                for (i in 0 until n) front[i] = if (tb[i] > 0.01f) sb[i] / tb[i] else back[i]
                loose = true; proof = e; return "まばら：奥の面 $a 升 %.1f mm 手前の物 ${part.size} 個 $c 升 %.1f mm".format(med(back, g) * 1000, med(z, on) * 1000) }
            region = BooleanArray(n); return null }

        /** 手前の面：確かな升から、なめらかな二次の面（合わなければ近くの平均）で全体に広げる */
        private fun surface(z: FloatArray, m: FloatArray, dz: Double): FloatArray? {
            // いちばん手前の層だけを使う：まわりの平均より奥にある升（すき間から見えた奥の輪郭）を外していく
            val use = BooleanArray(n) { m[it] > FRONT_MIN }
            for (rad in intArrayOf(40, 40, 40, 24, 16)) { val a = blur(FloatArray(n) { if (use[it]) m[it] * z[it] else 0f }, w, h, rad); val b = blur(FloatArray(n) { if (use[it]) m[it] else 0f }, w, h, rad); for (i in 0 until n) if (use[i] && z[i] < a[i] / max(1e-6f, b[i]) - 3 * dz) use[i] = false }
            val ok = (0 until n).filter { use[it] }; if (ok.size < MIN_AREA) return null
            var wt = DoubleArray(ok.size) { m[ok[it]].toDouble() }; var c = DoubleArray(6)
            fun row(i: Int): DoubleArray { val x = 2.0 * (i % w) / w - 1; val y = 2.0 * (i / w) / h - 1; return doubleArrayOf(1.0, x, y, x * x, x * y, y * y) }
            // いちばん手前寄りの 3 割の高さから始め、外れた点の重みを下げながら合わせる
            repeat(15) { val A = Array(6) { DoubleArray(7) }
                for ((k, i) in ok.withIndex()) { val r = row(i); for (a in 0..5) { for (b in 0..5) A[a][b] += wt[k] * r[a] * r[b]; A[a][6] += wt[k] * r[a] * z[i] } }
                for (a in 0..5) A[a][a] += 1e-6 * ok.size; c = gauss(A) ?: return null
                wt = DoubleArray(ok.size) { k -> val i = ok[k]; val r = row(i); var e = z[i].toDouble(); for (a in 0..5) e -= c[a] * r[a]; val t = e / (2 * dz); m[i] / ((1 + t * t) * (1 + t * t)) } }
            val q = FloatArray(n) { i -> val r = row(i); var s = 0.0; for (a in 0..5) s += c[a] * r[a]; s.toFloat() }
            // 二次の面から離れた升は、近くの確かな升の重みつき平均に従う（枝のように不ぞろいな物）
            val far = ok.count { abs(z[it] - q[it]) > 2 * dz } > ok.size / 2
            val a = FloatArray(n); val b = FloatArray(n); for (i in ok) if (far || abs(z[i] - q[i]) < 3 * dz) { a[i] = m[i] * z[i]; b[i] = m[i] }
            val a1 = blur(a, w, h, 6); val b1 = blur(b, w, h, 6); val a2 = if (far) blur(a, w, h, 24) else a1; val b2 = if (far) blur(b, w, h, 24) else b1
            return FloatArray(n) { val k = 0.02f; val l = if (far) (if (b2[it] > 1e-4f) a2[it] / b2[it] else med(z, use)) else q[it]; (a1[it] + k * l) / (b1[it] + k) }
        }

        /**
         * v0.113.0：部品の輪（ScanFront.rims）があれば、網は輪に張ってあるので、手前の面はその円の中で z = c0 + c1 (1 − ρ²)（ρ＝中心からの距離÷半径）の 1 枚。
         * 網目は繰り返し模様なので、升ごとの深さは 1 目ずれた所（222515 では 3〜4 mm 手前）にも合い、面が波打っていた。輪の高さの近くの升だけを使い、
         * 2 つの係数を重みつき最小二乗の式で決める
         */
        private fun dome(fm: Pair<FloatArray, FloatArray>, z: FloatArray, dz: Double, log: StringBuilder) { for (c in rims) { val d = DoubleArray(3) { c[it] - f.o[it] }; val cu = dot(d, f.ex); val cv = dot(d, f.ey); val h0 = dot(d, f.n)
            val t = DoubleArray(n) { val x = u((it % w).toDouble()) - cu; val y = v((it / w).toDouble()) - cv; 1 - (x * x + y * y) / (c[6] * c[6]) }; val ok = (0 until n).filter { t[it] > 0 && fm.second[it] > FRONT_MIN && fm.first[it] - h0 > -DOME_IN && fm.first[it] - h0 < DOME_OUT }
            var c0 = 0.0; var c1 = 0.0; val lam = 0.02 * ok.size + 1
            repeat(10) { var a = lam; var b = 0.0; var e = lam; var p = 0.0; var q = 0.0   // 係数は 0（輪の高さで平ら）へ弱く寄せる
                for (i in ok) { val y = fm.first[i] - h0; val r = (y - c0 - c1 * t[i]) / (2 * dz); val m = fm.second[i] / ((1 + r * r) * (1 + r * r)); a += m; b += m * t[i]; e += m * t[i] * t[i]; p += m * y; q += m * y * t[i] }
                val g = a * e - b * b; if (g > 1e-12) { c0 = (p * e - q * b) / g; c1 = (a * q - b * p) / g } }
            c0 = c0.coerceIn(-0.002, 0.002); c1 = c1.coerceIn(-0.002, 0.006); for (i in 0 until n) if (t[i] > 0) z[i] = (h0 + c0 + c1 * t[i]).toFloat()
            log.append("  網の面 輪の高さ %.1f mm からの差 縁 %.1f 中央 %.1f mm（升 ${ok.size}）\n".format(h0 * 1000, c0 * 1000, (c0 + c1) * 1000)) } }
        private val DOME_IN = 0.003; private val DOME_OUT = 0.005

        /** ひと続き（深さもつながっている）ごとに分ける */
        private fun parts(a: BooleanArray, z: FloatArray, step: Double): List<IntArray> { val id = BooleanArray(n); val q = IntArray(n); val o = ArrayList<IntArray>()
            for (s in 0 until n) if (a[s] && !id[s]) { id[s] = true; q[0] = s; var b = 0; var t = 1; while (b < t) { val i = q[b++]; val x = i % w; for (j in intArrayOf(if (x > 0) i - 1 else -1, if (x < w - 1) i + 1 else -1, i - w, i + w)) if (j in 0 until n && a[j] && !id[j] && abs(z[j] - z[i]) < step) { id[j] = true; q[t++] = j } }; o += q.copyOf(t) }
            return o }

        /** 手前の面で重ねた細かい模様（写真の平均）。奥や雑音は写真ごとに違うので消え、手前の物だけが残る */
        private fun layerOn(cs: List<C>, z: FloatArray): FloatArray { val s = FloatArray(n); for (part in par(cs) { c -> FloatArray(n) { c.get(3, (it % w).toDouble(), (it / w).toDouble(), z[it].toDouble()) } }) for (i in 0 until n) s[i] += part[i] / cs.size; return s }
        private fun strength(s: FloatArray): FloatArray { val b = blur(FloatArray(n) { s[it] * s[it] }, w, h, 3); return FloatArray(n) { sqrt(b[it]) } }
        /** 模様の詰まり具合：明暗の入れ替わりの密度。網・枝は密、部品の輪郭線は疎 */
        private fun density(s: FloatArray, e: FloatArray): FloatArray { fun f(a: Int, b: Int) = if (s[a] * s[b] < 0 && abs(s[a] - s[b]) > 0.5f * e[a]) 1f else 0f
            val a = blur(FloatArray(n) { if (it % w < w - 1) f(it, it + 1) else 0f }, w, h, 8); val b = blur(FloatArray(n) { if (it < n - w) f(it, it + w) else 0f }, w, h, 8); return FloatArray(n) { min(a[it], b[it]) } }

        /** 透けている範囲：細かい模様が手前の面にそろう所（囲まれた穴も含む）のうち、奥の証拠を含むひと続き */
        private fun spread(ev: BooleanArray, near: FloatArray, coh: FloatArray, den: FloatArray, r: Int): BooleanArray {
            // 証拠を囲む輪で、手前の模様がどれだけ強いかを基準にする。面の縁の線は除く
            val round = dilate(ev, 40); val q = (0 until n).filter { round[it] }.map { near[it] }.sorted(); val top = q[q.size * 9 / 10]; if (top < 0.1f) return BooleanArray(n)
            val ref = med(coh, BooleanArray(n) { round[it] && near[it] > 0.5f * top }); val rd = med(den, BooleanArray(n) { round[it] && near[it] > 0.5f * top }); val e = EDGE
            // 模様が面として詰まっている所だけ（輪郭の線・部品の縁は開く処理で消える）→ 証拠に近いひと続き → 囲まれた穴（奥が明るく網が見えにくい所など）を埋める
            val a = open(close(BooleanArray(n) { it % w in e until w - e && it / w in e until h - e && coh[it] > 0.2f * ref && den[it] > 0.65f * rd }, r), 4 * r)
            val wide = dilate(ev, 12 * r); val b = close(flood(a, (0 until n).filter { wide[it] }), 12 * r)
            val out = flood(BooleanArray(n) { !b[it] }, (0 until n).filter { it % w == 0 || it % w == w - 1 || it / w == 0 || it / w == h - 1 })
            return open(BooleanArray(n) { !out[it] }, 6 * r)
        }
        private fun flood(ok: BooleanArray, from: List<Int>): BooleanArray { val s = BooleanArray(n); val q = IntArray(n); var a = 0; var b = 0; for (i in from) if (ok[i] && !s[i]) { s[i] = true; q[b++] = i }
            while (a < b) { val i = q[a++]; val x = i % w; for (j in intArrayOf(if (x > 0) i - 1 else -1, if (x < w - 1) i + 1 else -1, i - w, i + w)) if (j in 0 until n && ok[j] && !s[j]) { s[j] = true; q[b++] = j } }; return s }

        /** 奥の証拠 p の 8 割以上を囲む部品の輪（ScanFront）があれば、その円。範囲を模様から推し量ると、面全体まで広がることがある（220745 で 146 cm2） */
        private fun disc(p: IntArray): BooleanArray? { for (c in rims) { val d = DoubleArray(3) { c[it] - f.o[it] }; val cu = dot(d, f.ex); val cv = dot(d, f.ey); val b = BooleanArray(n) { val x = u((it % w).toDouble()) - cu; val y = v((it / w).toDouble()) - cv; x * x + y * y < c[6] * c[6] }
                if (p.count { b[it] } > 0.8 * p.size) return b }; return null }
        /** 範囲の形を整える：部品の円はそのまま、そうでなければ輪郭をなめらかに。升目の角ばった縁をそのまま出さない */
        private fun tidy(a: BooleanArray, round: Boolean): BooleanArray { if (round) return a
            val s = blur(FloatArray(n) { if (a[it]) 1f else 0f }, w, h, 8); return BooleanArray(n) { s[it] > 0.5f } }
        /** 手前の面の縁を、まわりの元の面の高さへなめらかにつなぐ（縁が浮いて見えないように） */
        private fun join() { val o0 = erode(region, LAP); val on = BooleanArray(n) { region[it] && !o0[it] && abs(made[it] - front[it]) < 0.015f }; val a = FloatArray(n) { if (on[it]) made[it] + 0.0006f - front[it] else 0f }; val b = FloatArray(n) { if (on[it]) 1f else 0f }
            val off = FloatArray(n); val ok = BooleanArray(n); for (r in intArrayOf(5, 15, 40)) { val sa = blur(a, w, h, r); val sb = blur(b, w, h, r); for (i in 0 until n) if (!ok[i] && sb[i] > 0.01f) { ok[i] = true; off[i] = sa[i] / sb[i] } }
            val so = blur(off, w, h, 3); val m = blur(FloatArray(n) { if (region[it]) 1f else 0f }, w, h, 10); for (i in 0 until n) front[i] += so[i] * (2 * (1 - m[i])).coerceIn(0f, 1f) }

        /** 奥の面：証拠のある升は測れた深さ、ほかは範囲の縁（手前の面の少し奥）との間をなめらかにつなぐ */
        private fun fill(ev: BooleanArray, z: FloatArray, dz: Double, alone: Boolean = false) {
            val a = FloatArray(n) { if (ev[it] && region[it]) z[it] else 0f }; val b = FloatArray(n) { if (ev[it] && region[it]) 1f else 0f }; val sa = blur(a, w, h, 3); val sb = blur(b, w, h, 3)
            val fix = BooleanArray(n) { ev[it] || !region[it] }; for (i in 0 until n) back[i] = if (ev[i]) sa[i] / max(1e-6f, sb[i]) else if (alone) 0f else front[i] - dz.toFloat()
            // 縁に手前の面がない（まばらな物の奥）：近くの確かな升の深さから始める
            if (alone) for (rr in intArrayOf(8, 24, 60)) { val a0 = blur(a, w, h, rr); val b0 = blur(b, w, h, rr); for (i in 0 until n) if (!ev[i] && back[i] == 0f && b0[i] > 1e-4f) back[i] = a0[i] / b0[i] }
            // 粗い格子から順に解く（ラプラスの式）
            var st = 32; while (st >= 1) { repeat(if (st == 1) 30 else 60) { for (y in st until h - st) for (x in st until w - st) { val i = y * w + x; if (!fix[i]) back[i] = (back[i - st] + back[i + st] + back[i - st * w] + back[i + st * w]) / 4 } }; st /= 2 }
        }

        private fun lerp(a: FloatArray, x: Double, y: Double): Double { val p = x.coerceIn(0.0, w - 1.001); val q = y.coerceIn(0.0, h - 1.001); val i = p.toInt(); val j = q.toInt(); val fx = p - i; val fy = q - j; val o = j * w + i
            return (a[o] * (1 - fx) + a[o + 1] * fx) * (1 - fy) + (a[o + w] * (1 - fx) + a[o + w + 1] * fx) * fy }

        fun layer(log: StringBuilder): Layer {
            val big = dilate(region, 3); var x0 = w; var x1 = 0; var y0 = h; var y1 = 0; for (i in 0 until n) if (big[i]) { x0 = min(x0, i % w); x1 = max(x1, i % w); y0 = min(y0, i / w); y1 = max(y1, i / w) }
            val tw = (x1 - x0 + 1) * 2; val th = (y1 - y0 + 1) * 2; val nt = tw * th; val fr = IntArray(nt); val bk = IntArray(nt)
            // 手前：正面に近い 8 枚を手前の面で重ねる。写真ごとの小さなずれは、細かい成分が中央の絵に合うようにずらして消す
            val near = vs.sortedBy { (it.cu * it.cu + it.cv * it.cv) / (it.ch * it.ch) }.take(12); val sh = Array(near.size) { DoubleArray(2) }
            fun pull(v: View, s: DoubleArray, z: FloatArray) = IntArray(nt) { i -> val x = x0 + (i % tw - 0.5) / 2; val y = y0 + (i / tw - 0.5) / 2; v.at(u(x) + s[0], v(y) + s[1], lerp(z, x, y)) }
            if (loose) return build(x0, x1, y0, y1, big, twig(near, x0, y0, tw, th), tw, th)
            var st = near.mapIndexed { k, v -> pull(v, sh[k], front) }; var md = median(st, 0.5f)
            val sm = max(1, (0.35 * scale).toInt()); val hp = { p: IntArray -> val g = FloatArray(nt) { luma(p[it]) }; val b = blur(g, tw, th, 2 * scale); FloatArray(nt) { g[it] - b[it] } }
            repeat(2) { val ref = hp(md); for ((k, p) in st.withIndex()) { val g = hp(p); var b = -1e30; var bx = 0; var by = 0
                    for (dy in -2 * sm..2 * sm) for (dx in -2 * sm..2 * sm) { var s = 0.0; for (y in 8 until th - 8 step 2) for (x in 8 until tw - 8 step 2) s += ref[y * tw + x] * g[(y + dy) * tw + x + dx]; if (s > b) { b = s; bx = dx; by = dy } }
                    sh[k][0] += bx * px / 2; sh[k][1] += by * px / 2 }
                st = near.mapIndexed { k, v -> pull(v, sh[k], front) }; md = median(st, 0.5f) }
            // 細い部分とすき間を分ける。奥の証拠がある所では、奥の色に近い側がすき間、反対側が手前の物の色。ほかの所は、その色に近い側を手前の物とする
            val g = FloatArray(nt) { luma(md[it]) }; val r = 2 * scale; val up = blur(morph(g, tw, th, r, true), tw, th, r); val lo = blur(morph(g, tw, th, r, false), tw, th, r)
            val cell = IntArray(nt) { (y0 + it / tw / 2) * w + x0 + it % tw / 2 }; val rm = blur(FloatArray(n) { if (region[it]) 1f else 0f }, w, h, 1); val inR = BooleanArray(nt) { lerp(rm, x0 + (it % tw - 0.5) / 2, y0 + (it / tw - 0.5) / 2) > 0.5 }
            val seen = median(vs.map { pull(it, DoubleArray(2), back) }, 0.5f).let { m -> blur(FloatArray(nt) { luma(m[it]) }, tw, th, r) }; val avg = blur(g, tw, th, r)
            var c = 0.0; var cw = 1e-6; for (i in 0 until nt) if (inR[i] && proof[cell[i]]) { val d = seen[i] - avg[i]; val k = max(0f, abs(d) - 8f).toDouble().let { it * it }; c += k * (if (d > 0) lo[i] else up[i]); cw += k }; c /= cw
            // 奥と手前の明るさに差がなく決まらないときは、場所によらず色がそろう側
            if (cw < 50.0 * nt / 100) { var bc = Double.MAX_VALUE; for (t in 1..60) { val q = t * 4f; var e = 0.0; for (i in 0 until nt step 7) if (inR[i]) e += min(min(abs(up[i] - q), abs(lo[i] - q)), 40f); if (e < bc) { bc = e; c = q.toDouble() } } }
            // 網のように、線がつながり穴が 1 つずつ孤立しているなら、孤立している側がすき間（色は当てにならない：線は暗い物の前では明るく、明るい物の前では暗い）
            fun part(i: Int) = (g[i] - lo[i]) / max(2f, up[i] - lo[i])
            val most = 36 * scale * scale
            val dark = islands(BooleanArray(nt) { part(it) < 0.3f }, inR, tw, th, most); val light = islands(BooleanArray(nt) { part(it) > 0.7f }, inR, tw, th, most); val few = inR.count { it } / (4 * most)
            val solidUp0 = if (dark + light > few) dark > light else { val a = ids(inR).count { abs(up[it] - c) < abs(lo[it] - c) }; 2 * a > ids(inR).size }
            // 奥の物の明るさが、そこだけまわりと逆なら（暗い穴の並ぶ中の光るキャップなど）、そこはすき間の側も逆
            val mid = ids(inR).map { avg[it] }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
            val odd = blur(FloatArray(nt) { if (if (solidUp0) seen[it] > 1.6f * mid + 10 else seen[it] < mid / 1.6f - 10) 1f else 0f }, tw, th, scale); val solidUp = FloatArray(nt) { if (solidUp0 == (odd[it] < 0.5f)) 1f else 0f }
            log.append("  孤立した暗い穴 $dark 明るい穴 $light → 手前の物は${if (solidUp0) "明るい" else "暗い"}側\n")
            // v0.115.0：規則正しい網なら、1 目の型を並べたものを網とする（奥の明暗が網に焼き付かない）
            val lat = ScanLattice.fit(lcn(FloatArray(nt) { i -> g[i] - avg[i] }, tw, th, r), inR, tw, th)?.also { log.append("  網の繰り返し 周期 %.2f・%.2f mm 型で説明できる割合 %.2f 線の面積 %.2f\n".format(it.period[0] * px * 500, it.period[1] * px * 500, it.fit, it.area)) }
            if (lat != null && lat.fit > ScanLattice.MIN_FIT) { woven(lat, near, sh, md, inR, odd, x0, y0, tw, th, r, fr, bk); return build(x0, x1, y0, y1, big, fr to bk, tw, th) }
            for (i in 0 until nt) { val solid = if (solidUp[i] > 0.5f) part(i) > 0.4f else part(i) < 0.6f; fr[i] = if (inR[i] && solid && (md[i] ushr 24) != 0) (255 shl 24) or (md[i] and 0xFFFFFF) else (HOLE shl 24) or (md[i] and 0xFFFFFF) }
            // 奥：写真ごとにすき間の側の包絡をとってから重ねる（手前の細い物を消す）
            val all = vs.map { v -> val p = pull(v, DoubleArray(2), back); val a = envelope(p, tw, th, r, true); val b = envelope(p, tw, th, r, false); IntArray(nt) { if ((p[it] ushr 24) == 0) 0 else if (solidUp[it] > 0.5f) b[it] else a[it] } }
            median(all, 0.5f).let { m -> val holes = (0 until nt).firstOrNull { (m[it] ushr 24) != 0 }?.let { m[it] } ?: 0; for (i in 0 until nt) bk[i] = ((if (lerp(rm, x0 + (i % tw - 0.5) / 2, y0 + (i / tw - 0.5) / 2) > 0.5) 255 else HOLE) shl 24) or ((if ((m[i] ushr 24) != 0) m[i] else holes) and 0xFFFFFF) }
            return build(x0, x1, y0, y1, big, fr to bk, tw, th)
        }

        /**
         * 網の型 l から 2 枚の絵を作る。手前：型の線の側（色は、その場所のまわりの線の色）。奥：写真ごとに、視線が網の穴の中ほどを通った画素だけの中央値
         * （網を消すための包絡＝ぼかしが要らないので、奥の細部が残る）
         */
        private fun woven(l: ScanLattice.Fit, near: List<View>, sh: Array<DoubleArray>, md: IntArray, inR: BooleanArray, odd: FloatArray, x0: Int, y0: Int, tw: Int, th: Int, r: Int, fr: IntArray, bk: IntArray) { val nt = tw * th
            val solid = FloatArray(nt) { (if (l.up) l.v[it] else 1 - l.v[it]) - l.cut }; val far = max(tw, th) / 12
            // 線の色：奥が光る所（odd）を除いた、線の中ほどの画素を広くならす
            val wt = FloatArray(nt) { if (inR[it] && solid[it] > 0.12f && odd[it] < 0.1f && (md[it] ushr 24) != 0) 1f else 0f }; val wb = blur(wt, tw, th, far); val col = IntArray(nt)
            for (sf in intArrayOf(16, 8, 0)) { val a = blur(FloatArray(nt) { wt[it] * ((md[it] shr sf) and 255) }, tw, th, far); for (i in 0 until nt) col[i] = col[i] or ((a[i] / max(1e-4f, wb[i])).toInt().coerceIn(0, 255) shl sf) }
            for (i in 0 until nt) fr[i] = ((if (inR[i] && solid[i] > 0f) 255 else HOLE) shl 24) or col[i]
            // 奥
            fun back(tight: Float) = near.indices.map { k -> val v = near[k]; IntArray(nt) { i -> val x = x0 + (i % tw - 0.5) / 2; val y = y0 + (i / tw - 0.5) / 2; val zb = lerp(back, x, y); val a = u(x); val b = v(y)
                val q = (v.ch - lerp(front, x, y)) / (v.ch - zb); val p = v.cu + (a - v.cu) * q; val e = v.cv + (b - v.cv) * q   // 視線が手前の面を通る所
                val i1 = (((p + f.hu) / px - 0.5 - x0) * 2 + 1).toInt(); val j1 = (((e + f.hv) / px - 0.5 - y0) * 2 + 1).toInt()
                if (i1 in 0 until tw && j1 in 0 until th && inR[j1 * tw + i1] && solid[j1 * tw + i1] > tight) 0 else v.at(a + sh[k][0], b + sh[k][1], zb) } }
            val m = median(back(-0.2f), 0.5f); val m2 = median(back(0f), 0.5f); val any = m2.firstOrNull { (it ushr 24) != 0 } ?: 0
            for (i in 0 until nt) { val q = if ((m[i] ushr 24) != 0) m[i] else if ((m2[i] ushr 24) != 0) m2[i] else any; bk[i] = ((if (inR[i]) 255 else HOLE) shl 24) or (q and 0xFFFFFF) }
        }

        private fun build(x0: Int, x1: Int, y0: Int, y1: Int, big: BooleanArray, t: Pair<IntArray, IntArray>, tw: Int, th: Int): Layer { val nt = tw * th; val (fr, bk) = t
            // 絵は左に手前、右に奥。面は 4 升ごと（網は枠に沿わせるため 2 升ごと）の格子
            val tex = IntArray(2 * nt); for (y in 0 until th) { fr.copyInto(tex, y * 2 * tw, y * tw, y * tw + tw); bk.copyInto(tex, y * 2 * tw + tw, y * tw, y * tw + tw) }
            val pos = FloatList(); val uv = FloatList(); val idx = IntList(); val sg = if (loose) 4 else 2
            var tail = 0; for (s in 0..1) { val from = idx.toArray().size; val z = if (s == 0) front else back; val nx = (x1 - x0) / sg + 1; val ny = (y1 - y0) / sg + 1; val id = IntArray((nx + 1) * (ny + 1)) { -1 }; var nv = pos.toArray().size / 3
                fun vert(i: Int, j: Int): Int { val k = j * (nx + 1) + i; if (id[k] < 0) { val x = min(x0 + i * sg, x1).toDouble(); val y = min(y0 + j * sg, y1).toDouble(); val a = u(x); val b = v(y); val c2 = lerp(z, x, y); val p = DoubleArray(3) { f.o[it] + a * f.ex[it] + b * f.ey[it] + c2 * f.n[it] }; pos.add(p[0].toFloat(), p[1].toFloat(), p[2].toFloat())
                        uv.add(((s * tw + ((x - x0) * 2 + 1).coerceIn(1.0, tw - 1.0)) / (2 * tw)).toFloat()); uv.add((((y - y0) * 2 + 1).coerceIn(1.0, th - 1.0) / th).toFloat()); id[k] = nv++ }; return id[k] }
                for (j in 0 until ny) for (i in 0 until nx) { var hit = false; for (y in y0 + j * sg..min(y1, y0 + j * sg + sg)) for (x in x0 + i * sg..min(x1, x0 + i * sg + sg)) if (big[y * w + x]) hit = true; if (!hit) continue
                    val a = vert(i, j); val b = vert(i + 1, j); val c1 = vert(i, j + 1); val d = vert(i + 1, j + 1); idx.add(a, b, c1); idx.add(b, d, c1) }; tail = (idx.toArray().size - from) / 3 }
            return Layer(pos.toArray(), uv.toArray(), idx.toArray(), tex, 2 * tw, th, tail)
        }

        /** まばらな物の絵：奥は写真の中央値。手前は、写真ごとに「手前の色」と「その視線の先の奥の色」のどちらに近いかを数え、多数決で物かすき間かを決める */
        private fun twig(near: List<View>, x0: Int, y0: Int, tw: Int, th: Int): Pair<IntArray, IntArray> { val nt = tw * th
            fun ux(i: Int) = x0 + (i % tw - 0.5) / 2
            fun uy(i: Int) = y0 + (i / tw - 0.5) / 2
            fun pull(v: View, z: FloatArray) = IntArray(nt) { v.at(u(ux(it)), v(uy(it)), lerp(z, ux(it), uy(it))) }
            val bk = median(vs.map { pull(it, back) }, 0.5f); for (i in 0 until nt) bk[i] = (255 shl 24) or (bk[i] and 0xFFFFFF)
            val st = near.map { pull(it, front) }; val md = median(st, 0.5f); val yes = IntArray(nt); val no = IntArray(nt)
            fun far(a: Int, b: Int) = abs((a shr 16 and 255) - (b shr 16 and 255)) + abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))
            for ((k, v) in near.withIndex()) for (i in 0 until nt) { val x = ux(i); val y = uy(i); val zf = lerp(front, x, y); val c = st[k][i]; if ((c ushr 24) == 0 || zf < lerp(back, x, y) + 0.004) continue
                // 視線 → 奥の面との交点（数回の繰り返し）
                val a = u(x); val b = v(y); var p = x; var q = y; for (j in 0..3) { val zb = lerp(back, p, q); val t = (v.ch - zb) / (v.ch - zf); p = (v.cu + (a - v.cu) * t + f.hu) / px - 0.5; q = (v.cv + (b - v.cv) * t + f.hv) / px - 0.5 }
                val tx = ((p - x0) * 2 + 0.5).toInt().coerceIn(0, tw - 1); val ty = ((q - y0) * 2 + 0.5).toInt().coerceIn(0, th - 1); val df = far(c, md[i]); val db = far(c, bk[ty * tw + tx]); if (df + 12 < db) yes[i]++ else if (db < df + 12) no[i]++ }
            val fr = IntArray(nt) { (if (yes[it] >= 3 && yes[it] > no[it]) 255 shl 24 else HOLE shl 24) or (md[it] and 0xFFFFFF) }
            // 多数決の境目に残る点・細い線を除く
            val on = thin(BooleanArray(nt) { (fr[it] ushr 24) == 255 }, tw, th); for (i in 0 until nt) if (!on[i]) fr[i] = (HOLE shl 24) or (fr[i] and 0xFFFFFF)
            return fr to bk }

        private fun ids(on: BooleanArray) = (on.indices step 7).filter { on[it] }
        /** b の画素のうち、小さく孤立した塊の数 */
        private fun islands(b: BooleanArray, on: BooleanArray, w: Int, h: Int, most: Int): Int { val id = BooleanArray(b.size); val q = IntArray(b.size); var o = 0
            for (s in b.indices) if (b[s] && on[s] && !id[s]) { id[s] = true; q[0] = s; var a = 0; var t = 1; var edge = false; while (a < t) { val i = q[a++]; val x = i % w; for (j in intArrayOf(if (x > 0) i - 1 else -1, if (x < w - 1) i + 1 else -1, i - w, i + w)) { if (j < 0 || j >= b.size || !on[j]) { edge = true; continue }; if (b[j] && !id[j]) { id[j] = true; q[t++] = j } } }; if (!edge && t in 8..most) o++ }
            return o }
        /** 面の座標 (a, b)・高さ c が、置き換える範囲の中か */
        fun inside(a: Double, b: Double, c: Double): Boolean { val x = ((a + f.hu) / px).toInt(); val y = ((b + f.hv) / px).toInt(); if (a < -f.hu || b < -f.hv || x >= w || y >= h) return false; val i = y * w + x; return (core ?: region)[i] && (loose || c < front[i] + 0.008) && c > back[i] - 0.008 }
    }

    /** 透ける範囲にあった元の面を取り除く。境目の三角形は細かく割る */
    private fun cut(m: Mesh, plane: IntArray?, g: Grid): Pair<Mesh, IntArray?> {
        val f = g.f; val pos = FloatList(); for (x in m.positions) pos.add(x); val src = IntList(); for (i in 0 until m.vertexCount) src.add(i); var nv = m.vertexCount; val idx = IntList(); val np = IntList()
        fun loc(p: DoubleArray): Boolean { val d = DoubleArray(3) { p[it] - f.o[it] }; return g.inside(dot(d, f.ex), dot(d, f.ey), dot(d, f.n)) }
        fun go(p: Array<DoubleArray>, id: IntArray, s: Int, t: Int, depth: Int) {
            val l = max(dist(p[0], p[1]), max(dist(p[1], p[2]), dist(p[2], p[0]))); val k = ceil(l / 0.003).toInt().coerceIn(1, 60); var a = 0; var c = 0
            for (i in 0..k) for (j in 0..k - i) { val u = i / k.toDouble(); val v = j / k.toDouble(); c++; if (loc(DoubleArray(3) { p[0][it] * (1 - u - v) + p[1][it] * u + p[2][it] * v })) a++ }
            if (a == c) return
            if (a == 0 || l < 0.0012 || depth > 9) { if (a > c / 2) return; val q = IntArray(3) { if (id[it] >= 0) id[it] else { pos.add(p[it][0].toFloat(), p[it][1].toFloat(), p[it][2].toFloat()); src.add(s); nv++ } }; idx.add(q[0], q[1], q[2]); np.add(t); return }
            val e = Array(3) { i -> DoubleArray(3) { (p[i][it] + p[(i + 1) % 3][it]) / 2 } }
            go(arrayOf(p[0], e[0], e[2]), intArrayOf(id[0], -1, -1), s, t, depth + 1); go(arrayOf(e[0], p[1], e[1]), intArrayOf(-1, id[1], -1), s, t, depth + 1); go(arrayOf(e[2], e[1], p[2]), intArrayOf(-1, -1, id[2]), s, t, depth + 1); go(e, intArrayOf(-1, -1, -1), s, t, depth + 1)
        }
        for (t in 0 until m.triangleCount) { val v = IntArray(3) { m.indices[t * 3 + it] }; go(Array(3) { i -> DoubleArray(3) { m.positions[v[i] * 3 + it].toDouble() } }, v, v[0], plane?.get(t) ?: 0, 0) }
        val s = src.toArray(); val r = Mesh(pos.toArray(), FloatArray(nv * 3), IntArray(nv) { m.colors[s[it]] }, FloatArray(nv) { m.weights[s[it]] }, idx.toArray()); ScanSimplify.vertexNormals(r)
        return r to (if (plane == null) null else np.toArray())
    }

    // ---------------------------------------------------------------- 小道具

    private fun Grid.open(a: BooleanArray, r: Int) = dilate(erode(a, r), r)
    private fun Grid.close(a: BooleanArray, r: Int) = erode(dilate(a, r), r)
    private fun Grid.dilate(a: BooleanArray, r: Int): BooleanArray { val g = morph(FloatArray(n) { if (a[it]) 1f else 0f }, w, h, r, true); return BooleanArray(n) { g[it] > 0.5f } }
    private fun Grid.erode(a: BooleanArray, r: Int): BooleanArray { val g = morph(FloatArray(n) { if (a[it]) 1f else 0f }, w, h, r, false); return BooleanArray(n) { g[it] > 0.5f } }
    private fun thin(a: BooleanArray, w: Int, h: Int): BooleanArray { val g = morph(morph(FloatArray(a.size) { if (a[it]) 1f else 0f }, w, h, 1, false), w, h, 1, true); return BooleanArray(a.size) { g[it] > 0.5f } }
    private fun med(z: FloatArray, ok: BooleanArray): Float { val q = z.indices.filter { ok[it] }.map { z[it] }.sorted(); return if (q.isEmpty()) 0f else q[q.size / 2] }
    private fun luma(c: Int) = (2 * ((c shr 8) and 255) + ((c shr 16) and 255) + (c and 255)) / 4f
    private fun mix(a: Int, b: Int, c: Int, d: Int, fx: Double, fy: Double): Int { var o = 0; val wa = (1 - fx) * (1 - fy); val wb = fx * (1 - fy); val wc = (1 - fx) * fy; val wd = fx * fy
        for (s in intArrayOf(16, 8, 0)) o = o or ((((a shr s) and 255) * wa + ((b shr s) and 255) * wb + ((c shr s) and 255) * wc + ((d shr s) and 255) * wd + 0.5).toInt() shl s); return o }
    /** 画素ごと・色ごとの中央値（写っていない写真は除く） */
    private fun median(a: List<IntArray>, at: Float): IntArray { val b = IntArray(a.size); return IntArray(a[0].size) { i -> var o = 0; var k = 0; for (s in intArrayOf(16, 8, 0)) { k = 0; for (p in a) if ((p[i] ushr 24) != 0) b[k++] = (p[i] shr s) and 255; if (k == 0) break; java.util.Arrays.sort(b, 0, k); o = o or (b[(at * (k - 1) + 0.5f).toInt()] shl s) }; if (k == 0) 0 else (255 shl 24) or o } }
    /** 色の包絡（close：細い暗い物を消す、そうでなければ細い明るい物を消す） */
    private fun envelope(p: IntArray, w: Int, h: Int, r: Int, close: Boolean): IntArray { val o = IntArray(p.size); for (s in intArrayOf(16, 8, 0)) { val g = morph(morph(FloatArray(p.size) { ((p[it] shr s) and 255).toFloat() }, w, h, r, close), w, h, r, !close); val b = blur(g, w, h, max(1, r / 2)); for (i in p.indices) o[i] = o[i] or (b[i].toInt().coerceIn(0, 255) shl s) }; for (i in p.indices) o[i] = o[i] or (255 shl 24); return o }
    /** 局所の平均を引き、ばらつきで割る。模様のない所は 0 に近いまま */
    private fun lcn(g: FloatArray, w: Int, h: Int, r: Int): FloatArray { val m = blur(g, w, h, r); val d = FloatArray(g.size) { g[it] - m[it] }; val v = blur(FloatArray(g.size) { d[it] * d[it] }, w, h, r); return FloatArray(g.size) { d[it] / sqrt(v[it] + 36f) } }
    /** 一辺 2r+1 の最大・最小（縦横に分け、画素あたりの手間は r によらない：van Herk） */
    private fun morph(g: FloatArray, w: Int, h: Int, r: Int, mx: Boolean): FloatArray { val o = FloatArray(g.size); val k = 2 * r + 1; val s = if (mx) 1f else -1f
        fun line(src: FloatArray, dst: FloatArray, b: Int, st: Int, n: Int) { val m = n + 2 * r; val a = FloatArray(m); val c = FloatArray(m); fun q(i: Int) = s * src[b + (i - r).coerceIn(0, n - 1) * st]
            for (i in 0 until m) a[i] = if (i % k == 0) q(i) else max(a[i - 1], q(i)); for (i in m - 1 downTo 0) c[i] = if (i == m - 1 || i % k == k - 1) q(i) else max(c[i + 1], q(i)); for (i in 0 until n) dst[b + i * st] = s * max(c[i], a[i + 2 * r]) }
        val t = FloatArray(g.size); for (y in 0 until h) line(g, t, y * w, 1, w); for (x in 0 until w) line(t, o, x, w, h); return o }
    /** ぼかし（箱を 2 回。標準偏差がおよそ r） */
    private fun blur(g: FloatArray, w: Int, h: Int, r: Int): FloatArray { var a = g
        fun line(src: FloatArray, dst: FloatArray, b: Int, st: Int, n: Int) { var s = 0.0; for (i in -r..r) s += src[b + i.coerceIn(0, n - 1) * st]; for (i in 0 until n) { dst[b + i * st] = (s / (2 * r + 1)).toFloat(); s += src[b + min(n - 1, i + r + 1) * st] - src[b + max(0, i - r) * st] } }
        repeat(2) { val t = FloatArray(g.size); for (y in 0 until h) line(a, t, y * w, 1, w); val o = FloatArray(g.size)
            // 縦は列ごとの和を行の順に進める（メモリを順に読む。値は同じ）
            val c = DoubleArray(w); for (i in -r..r) { val b = i.coerceIn(0, h - 1) * w; for (x in 0 until w) c[x] += t[b + x].toDouble() }
            for (y in 0 until h) { val b = y * w; val p = min(h - 1, y + r + 1) * w; val q = max(0, y - r) * w; for (x in 0 until w) { o[b + x] = (c[x] / (2 * r + 1)).toFloat(); c[x] += (t[p + x] - t[q + x]).toDouble() } }
            a = o }; return a }
    private fun gauss(A: Array<DoubleArray>): DoubleArray? { val n = A.size; for (c in 0 until n) { var p = c; for (r in c + 1 until n) if (abs(A[r][c]) > abs(A[p][c])) p = r; if (abs(A[p][c]) < 1e-12) return null; val t = A[p]; A[p] = A[c]; A[c] = t; for (r in 0 until n) if (r != c) { val k = A[r][c] / A[c][c]; for (j in c..n) A[r][j] -= k * A[c][j] } }; return DoubleArray(n) { A[it][n] / A[it][it] } }
    private fun dist(a: DoubleArray, b: DoubleArray) = sqrt((0..2).sumOf { (a[it] - b[it]) * (a[it] - b[it]) })
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}
