package com.myfilmcamera.scan3d

import kotlin.math.exp
import kotlin.math.ln

/**
 * 写真ごとの明るさの違い（自動露出）をそろえる（v0.68.0）。色かぶりは直さない（暗い面で不安定）。
 * 照合した特徴点（同じ物の点）のまわり 5×5 の色を 2 枚で比べ、組ごとに log の比の中央値を取り、
 * 写真ごと・色ごとの倍率 e^g を最小二乗で解く（全体の中央値を 1 にする）。
 * 深度（ZNCC）と特徴点は明るさに強いので、効くのは色の取り直しと貼り付け（境目の段差が減る）。
 */
object ScanPhoto {
    const val MIN_PAIRS = 20
    private const val LO = 20f; private const val HI = 240f

    /** 写真の特徴点（作業の幅 workW での座標 kp）ごとの平均の色（r, g, b の並び。使えない点は −1） */
    fun sample(px: IntArray, w: Int, h: Int, kp: FloatArray, workW: Int): FloatArray {
        val s = w.toFloat() / workW; val n = kp.size / 2; val out = FloatArray(n * 3) { -1f }
        for (i in 0 until n) {
            val cx = Math.round(kp[i * 2] * s); val cy = Math.round(kp[i * 2 + 1] * s)
            if (cx < 2 || cy < 2 || cx >= w - 2 || cy >= h - 2) continue
            var r = 0f; var g = 0f; var b = 0f
            for (dy in -2..2) for (dx in -2..2) { val c = px[(cy + dy) * w + cx + dx]; r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255 }
            r /= 25; g /= 25; b /= 25
            if (minOf(r, g, b) < LO || maxOf(r, g, b) > HI) continue
            out[i * 3] = r; out[i * 3 + 1] = g; out[i * 3 + 2] = b
        }
        return out
    }

    /** 写真ごと・色ごとの log の倍率（n×3）。写真 i の色を e^(−g) 倍するとそろう */
    fun gains(n: Int, pairs: List<ScanBA.Pair>, col: List<FloatArray>): FloatArray {
        class Rel(val a: Int, val b: Int, val r: FloatArray)
        val rel = ArrayList<Rel>()
        for (p in pairs) {
            val ca = col[p.a]; val cb = col[p.b]; val ds = Array(3) { ArrayList<Float>() }
            var i = 0
            while (i < p.m.size) {
                val ia = p.m[i]; val ib = p.m[i + 1]; i += 2
                if (ia * 3 >= ca.size || ib * 3 >= cb.size || ca[ia * 3] < 0f || cb[ib * 3] < 0f) continue
                for (c in 0..2) ds[c] += ln(ca[ia * 3 + c] / cb[ib * 3 + c])
            }
            if (ds[0].size < MIN_PAIRS) continue
            // 明るさ（露出）の倍率だけを色共通で使う。色ごとにすると暗い黒い面で色かぶりが強まった（v0.68.0 の試し）
            val lum = ArrayList<Float>(ds[0].size)
            for (q in ds[0].indices) lum += 0.299f * ds[0][q] + 0.587f * ds[1][q] + 0.114f * ds[2][q]
            val med = lum.sorted()[lum.size / 2]
            rel += Rel(p.a, p.b, floatArrayOf(med, med, med))
        }
        val g = FloatArray(n * 3)
        val adj = Array(n) { ArrayList<Rel>() }
        for (r in rel) { adj[r.a] += r; adj[r.b] += r }
        repeat(200) {
            for (i in 0 until n) {
                if (adj[i].isEmpty()) continue
                for (c in 0..2) {
                    var s = 0f
                    for (r in adj[i]) s += if (r.a == i) g[r.b * 3 + c] + r.r[c] else g[r.a * 3 + c] - r.r[c]
                    g[i * 3 + c] = s / adj[i].size
                }
            }
        }
        for (c in 0..2) {
            val med = (0 until n).filter { adj[it].isNotEmpty() }.map { g[it * 3 + c] }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
            for (i in 0 until n) g[i * 3 + c] = if (adj[i].isEmpty()) 0f else g[i * 3 + c] - med
        }
        return g
    }

    /** 倍率をかけた写真（rgb と gray） */
    fun apply(im: ScanRefine.Img, g: FloatArray, i: Int): ScanRefine.Img {
        val f = FloatArray(3) { exp(-g[i * 3 + it]) }
        if (f.all { kotlin.math.abs(it - 1f) < 0.01f }) return im
        val rgb = IntArray(im.rgb.size) { k ->
            val c = im.rgb[k]
            (c and (0xFF shl 24)) or ((((c shr 16) and 255) * f[0] + 0.5f).toInt().coerceIn(0, 255) shl 16) or
                ((((c shr 8) and 255) * f[1] + 0.5f).toInt().coerceIn(0, 255) shl 8) or (((c and 255) * f[2] + 0.5f).toInt().coerceIn(0, 255))
        }
        val fl = 0.299f * f[0] + 0.587f * f[1] + 0.114f * f[2]
        val gray = FloatArray(im.gray.size) { im.gray[it] * fl }
        return ScanRefine.Img(im.w, im.h, gray, rgb, im.k, im.pose)
    }

    fun log(g: FloatArray): String {
        val n = g.size / 3; if (n == 0) return "photometric none\n"
        val l = (0 until n).map { 0.299f * g[it * 3] + 0.587f * g[it * 3 + 1] + 0.114f * g[it * 3 + 2] }.sorted()
        return "photometric gain x%.2f..x%.2f (median of |log| %.3f)\n".format(exp(l.first()), exp(l.last()), l.map { kotlin.math.abs(it) }.sorted()[n / 2])
    }
}
