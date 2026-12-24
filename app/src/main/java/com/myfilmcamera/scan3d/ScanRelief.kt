package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 大きな平面の凹凸（2.5 次元の高さの地図）を写真の平面掃引で測り、場に彫る（v0.86.0）。
 * 091358：輪郭の交わりにも場にも前面の凹凸は無く（網の奥のドーム −17 mm・ふち +5〜7 mm が平ら）、平面に合わせたのが原因ではなかった。
 * 試作（tools/scan3d/relief/sweep.py）：前面から −40〜+30 mm を 1 mm おきに、基準の写真 1 枚＋組 3〜4 枚の ZNCC 7×7 の平均が最大の高さ。
 * 基準を替えた 3 通りで一致した（ドーム −17 mm、雑音 1〜2 mm）。SGBM（2 枚・平行化）は不一致で不可。
 * 1) 平面ごとに、正面寄り（cos ≥ VIEW_COS）で面全体が写る写真から基準を REFS 枚（互いに離す）、組は基線 BASE_MIN〜BASE_MAX・向きの差 5〜30°
 * 2) 基準ごとに掃引 → 基準どうしの一致（AGREE_MM 以内が 2 つ以上）で確か、1 つしか基準が無ければ CONF_ONE 以上
 * 3) 確かな所の外（黒い穴の底・模様のない所）は縁から埋める（ラプラス）。面の縁 EDGE_MM は 0 へ寄せる（稜・角を動かさない）
 * 4) |高さ| < FLAT_MM は 0（平らな所は平らに）。外への高さは平らにする前の面（輪郭の交わり）＋HULL_MM を超えたら捨てる
 *    （物は必ず交わりの中にある。前面の左に +20 mm の偽の帯が出ていた）。確かな値は BLOCK 升の中央値にしてから埋める
 *    v0.102.0：高さの地図に回転体（軸が面に垂直。ユニットの網・コーン・ドーム）があれば、軸を探して輪ごとの中央値の断面に置き換える
 *    （測れた輪が一部でも全周が決まり、左右も必ずそろう）。残りの凹凸は、測れた所が塊の COVER_MIN 以上のものだけ残す
 *    （ホーンは 1/4 しか測れず、あいだを埋めた面がくしゃくしゃになっていた。平らなまま写真を貼る方がよい）
 * 5) displace：平面の三角形を、高さの地図が直線で表せない所（TOL_MM を超える）だけ辺の 2 分割で細かくし、頂点を法線の向きに動かす。
 *    平面に合わせた形と面ごとに 1 枚の写真はそのまま（場を彫って面を作り直すと、減らしで前面全体ががたがたになった）
 */
object ScanRelief {
    val MIN_AREA = System.getProperty("s3d.relarea")?.toDouble() ?: 0.006   // 60 cm²
    const val RES = 0.001          // 高さの地図の升 [m]
    const val H_MIN = -40; const val H_MAX = 30   // 掃引の範囲 [mm]
    const val WIN = 7
    val VIEW_COS = System.getProperty("s3d.relcos")?.toDouble() ?: 0.75
    const val BASE_MIN = 0.03; const val BASE_MAX = 0.15
    const val ANG_MIN = 3.0; const val ANG_MAX = 35.0
    const val REFS = 3; const val PARTNERS = 4
    val VAR_MIN = System.getProperty("s3d.relvar")?.toFloat() ?: 4f      // 窓の中の明るさの分散（暗い面の模様）
    val CONF_MIN = System.getProperty("s3d.relconf")?.toFloat() ?: 0.6f
    const val CONF_ONE = 0.75f
    const val AGREE_MM = 3f
    const val EDGE_MM = 5
    const val TAPER_MM = 12f
    /** 面の縁からこの升数の測りは使わない（窓に背景が入り、縁で +10 mm・側面で −30 mm の偽の高さが出た） */
    const val EDGE_SKIP = 10
    /** 縁を除いた面のうち測れた割合がこれ未満の面は凹凸を付けない（側面・天面は黒く模様がなく、縁の偽の値だけが残った） */
    val MIN_MEASURED = System.getProperty("s3d.relmin")?.toFloat() ?: 0.2f
    /** 平らでない所の塊がこの升数（1 mm²）未満なら捨てる（天面の映り込みの斑点） */
    const val MIN_BLOB = 150
    val FLAT_MM = System.getProperty("s3d.relflat")?.toFloat() ?: 2f
    const val BUMP_MAX_MM = 10f    // 外への出っ張りは輪郭の交わりの外へ大きく足さない
    const val HULL_MM = 2f
    const val BLOCK = 4
    val TOL_MM = System.getProperty("s3d.reltol")?.toFloat() ?: 1.5f       // 細かくする：地図と三角形の直線の差
    const val SPLIT_MIN = 0.0025   // これより短い辺は分けない [m]
    const val MAX_ADD = 8000       // 足す三角形の上限
    const val COVER_MIN = 0.5f
    const val LOW_MM = 4f          // 直方体に置き換えたとき、これより低い段（枠など）は雑音と区別できないので平らにする
    const val RING = 2             // 輪の幅 [mm]
    const val REV_MM = 1.2f        // 輪の中央値からこの範囲なら断面に合う
    const val REV_MIN = 1500       // 断面に合う升（mm²）の下限
    const val WORK_W = 960         // 掃引の画像の幅

    class Map(val plane: Int, val n: DoubleArray, val d: Double, val o: DoubleArray, val e1: DoubleArray, val e2: DoubleArray,
              val w: Int, val h: Int, val foot: BooleanArray, val hmm: FloatArray, val raw: FloatArray? = null) {
        /** 世界の点の高さの地図の値 [mm]（面の外・地図の外は null） */
        fun at(x: Double, y: Double, z: Double): Float? {
            val rx = x - o[0]; val ry = y - o[1]; val rz = z - o[2]
            val u = ((rx * e1[0] + ry * e1[1] + rz * e1[2]) / RES).toInt(); val v = ((rx * e2[0] + ry * e2[1] + rz * e2[2]) / RES).toInt()
            if (u < 0 || v < 0 || u >= w || v >= h) return null
            val i = v * w + u; return if (foot[i]) hmm[i] else null
        }
        fun dist(x: Double, y: Double, z: Double) = n[0] * x + n[1] * y + n[2] * z + d
        /** 双一次で補間した高さ [mm]（面の外は 0） */
        fun bi(x: Double, y: Double, z: Double): Float {
            val rx = x - o[0]; val ry = y - o[1]; val rz = z - o[2]
            val u = (rx * e1[0] + ry * e1[1] + rz * e1[2]) / RES - 0.5; val v = (rx * e2[0] + ry * e2[1] + rz * e2[2]) / RES - 0.5
            val u0 = kotlin.math.floor(u).toInt(); val v0 = kotlin.math.floor(v).toInt(); val fu = (u - u0).toFloat(); val fv = (v - v0).toFloat()
            fun g(a: Int, b: Int): Float { if (a < 0 || b < 0 || a >= w || b >= h) return 0f; val i = b * w + a; return if (foot[i]) hmm[i] else 0f }
            return (g(u0, v0) * (1 - fu) + g(u0 + 1, v0) * fu) * (1 - fv) + (g(u0, v0 + 1) * (1 - fu) + g(u0 + 1, v0 + 1) * fu) * fv
        }
    }

    var lastLog = ""

    private class G(val w: Int, val h: Int, val g: FloatArray, val k: Intrinsics, val pose: Pose)

    /** 高解像度の写真を WORK_W へ縮める（灰色だけ） */
    private fun shrink(im: ScanRefine.Img): G {
        if (im.w <= WORK_W) return G(im.w, im.h, im.gray, im.k, im.pose)
        val s = im.w.toDouble() / WORK_W; val ow = WORK_W; val oh = (im.h / s).toInt()
        val out = FloatArray(ow * oh); val r = max(1, s.toInt())
        for (y in 0 until oh) for (x in 0 until ow) {
            val x0 = (x * s).toInt(); val y0 = (y * s).toInt(); var a = 0f; var c = 0
            for (b in 0 until r) for (q in 0 until r) { val xx = x0 + q; val yy = y0 + b; if (xx < im.w && yy < im.h) { a += im.gray[yy * im.w + xx]; c++ } }
            out[y * ow + x] = a / max(1, c)
        }
        val k = im.k; val f = (1 / s).toFloat()
        val kk = Intrinsics(k.fx * f, k.fy * f, (k.cx + 0.5f) * f - 0.5f, (k.cy + 0.5f) * f - 0.5f, ow, oh)
        return G(ow, oh, out, kk, im.pose)
    }

    /**
     * mesh・plane：ScanPlanes の結果（三角形ごとの平面の番号、−1 は平面なし）、planes：(nx, ny, nz, d)。
     * poses：写真ごとの姿勢（選ぶため）、hi：写真の読み込み（null なら飛ばす）
     */
    fun measure(mesh: Mesh, plane: IntArray, planes: List<DoubleArray>, hull: Mesh, poses: List<Pose>, box: Boolean = false, hi: (Int) -> ScanRefine.Img?): List<Map> {
        val log = StringBuilder(); val out = ArrayList<Map>()
        val p = mesh.positions; val F = mesh.indices
        val cache = HashMap<Int, G?>()
        fun img(k: Int) = cache.getOrPut(k) { try { hi(k)?.let { shrink(it) } } catch (e: OutOfMemoryError) { null } }
        for ((pi, pl) in planes.withIndex()) {
            val ts = (0 until mesh.triangleCount).filter { plane[it] == pi }
            var area = 0.0; val cen = DoubleArray(3)
            for (t in ts) { val a = tri(p, F, t); area += a[3]; for (q in 0..2) cen[q] += a[q] * a[3] }
            if (area < MIN_AREA) continue
            for (q in 0..2) cen[q] /= area
            val n = doubleArrayOf(pl[0], pl[1], pl[2]); val d = pl[3]
            val sd = n[0] * cen[0] + n[1] * cen[1] + n[2] * cen[2] + d; for (q in 0..2) cen[q] -= sd * n[q]
            val a = if (abs(n[1]) < 0.9) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0)
            val e1 = norm(cross(a, n)); val e2 = cross(n, e1)
            // 面の範囲（平面の座標）
            var u0 = 1e9; var u1 = -1e9; var v0 = 1e9; var v1 = -1e9
            for (t in ts) for (j in 0..2) { val vi = F[t * 3 + j]
                val rx = p[vi * 3] - cen[0]; val ry = p[vi * 3 + 1] - cen[1]; val rz = p[vi * 3 + 2] - cen[2]
                val u = rx * e1[0] + ry * e1[1] + rz * e1[2]; val v = rx * e2[0] + ry * e2[1] + rz * e2[2]
                u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v) }
            val o = DoubleArray(3) { cen[it] + u0 * e1[it] + v0 * e2[it] }
            val w = ((u1 - u0) / RES).toInt() + 1; val h = ((v1 - v0) / RES).toInt() + 1
            if (w * h > 400 * 400) { log.append("relief plane $pi too big ${w}x$h\n"); continue }
            val foot = BooleanArray(w * h)
            for (t in ts) raster(p, F, t, o, e1, e2, w, h, foot)
            // 面の縁からの距離（升）：縁 EDGE_MM は測っても 0 へ寄せる
            val edge = edgeDist(foot, w, h)
            val X = DoubleArray(w * h * 3)
            for (v in 0 until h) for (u in 0 until w) for (q in 0..2) X[(v * w + u) * 3 + q] = o[q] + u * RES * e1[q] + v * RES * e2[q]
            // 写真を選ぶ
            val cand = poses.indices.mapNotNull { k ->
                val C = poses[k].t; val vx = C[0] - cen[0]; val vy = C[1] - cen[1]; val vz = C[2] - cen[2]
                val l = sqrt(vx * vx + vy * vy + vz * vz); val cs = (vx * n[0] + vy * n[1] + vz * n[2]) / l
                if (cs >= VIEW_COS) k to cs else null }.sortedByDescending { it.second }
            // 基準は正面寄りの順に試し、組が 2 枚以上取れたものを REFS 枚まで（互いに 3 cm 離す）
            val refs = ArrayList<Int>()
            val maps = ArrayList<Pair<FloatArray, FloatArray>>()
            val used = StringBuilder(); var tried = 0
            for ((r, _) in cand) {
                if (maps.size >= REFS || tried >= 12) break
                if (refs.any { dist(poses[it].t, poses[r].t) < 0.03 } || !inView(poses[r], X, foot, w, h)) continue
                tried++
                val partners = cand.map { it.first }.filter { k -> k != r && dist(poses[k].t, poses[r].t) in BASE_MIN..BASE_MAX &&
                        angle(poses[k], poses[r], cen) in ANG_MIN..ANG_MAX && inView(poses[k], X, foot, w, h) }
                    .sortedBy { k -> abs(dist(poses[k].t, poses[r].t) - 0.08) }.take(PARTNERS)
                if (partners.size < 2) continue
                val gr = img(r) ?: continue
                val gp = partners.mapNotNull { k -> img(k) }
                if (gp.size < 2) continue
                refs += r
                maps += sweep(gr, gp, X, n, foot, w, h)
                used.append(" $r+${gp.size}")
            }
            if (maps.isEmpty()) { log.append("relief plane $pi area %.0f cm² n %.2f %.2f %.2f cand ${cand.size} refs ${refs.size}: no pairs\n".format(area * 1e4, n[0], n[1], n[2])); continue }
            // 基準どうしの一致
            val hm = FloatArray(w * h) { Float.NaN }; var good = 0
            val vals = FloatArray(maps.size)
            for (i in 0 until w * h) { if (!foot[i]) continue
                var c = 0; for ((m, cf) in maps) if (!m[i].isNaN() && cf[i] >= CONF_MIN) vals[c++] = m[i]
                if (c == 0) continue
                if (maps.size == 1) { if (maps[0].second[i] >= CONF_ONE) { hm[i] = vals[0]; good++ }; continue }
                java.util.Arrays.sort(vals, 0, c); val med = vals[c / 2]
                if ((0 until c).count { abs(vals[it] - med) <= AGREE_MM } >= 2) { hm[i] = med; good++ } }
            median5(hm, w, h)
            for (i in 0 until w * h) if (edge[i] <= EDGE_SKIP) hm[i] = Float.NaN
            val hh = hullHeight(hull, n, d, o, e1, e2, w, h)
            var outside = 0
            for (i in 0 until w * h) if (!hm[i].isNaN() && hm[i] > (if (hh[i].isNaN()) 0f else hh[i]) + HULL_MM) { hm[i] = Float.NaN; outside++ }
            dropBlobs(hm, w, h)
            System.getProperty("s3d.reldump")?.let { dir -> java.io.DataOutputStream(java.io.File(dir, "rel$pi.bin").outputStream().buffered()).use { o ->
                o.writeInt(w); o.writeInt(h); o.writeInt(maps.size); for (i in 0 until w * h) o.writeFloat(hm[i]); for ((m, cf) in maps) { for (i in 0 until w * h) o.writeFloat(m[i]); for (i in 0 until w * h) o.writeFloat(cf[i]) } } }
            val nf = foot.count { it }
            val inner = (0 until w * h).count { edge[it] > EDGE_SKIP }; val meas = (0 until w * h).count { edge[it] > EDGE_SKIP && !hm[it].isNaN() }
            if (inner == 0 || meas < MIN_MEASURED * inner) {
                log.append("relief plane $pi area %.0f cm² refs$used measured %.2f of inner: skip\n".format(area * 1e4, meas.toFloat() / max(1, inner))); continue }
            val raw = hm.copyOf()   // 埋める前の、測れた高さだけ（ScanFront.inset が使う）
            val rev = revolve(hm, foot, edge, w, h)
            if (rev != null) log.append(rev.first)
            val known = BooleanArray(w * h) { !hm[it].isNaN() }
            // BLOCK 升ごとの中央値（はずれに強く）→ 縁は 0、確かでない所はラプラスで埋める → 元の升へ双一次
            run {
                val cw = (w + BLOCK - 1) / BLOCK; val chh = (h + BLOCK - 1) / BLOCK
                val cm = FloatArray(cw * chh) { Float.NaN }; val cf = BooleanArray(cw * chh); val buf = FloatArray(BLOCK * BLOCK)
                for (by in 0 until chh) for (bx in 0 until cw) { var c = 0; var nf2 = 0; var pin = false
                    for (y in by * BLOCK until min(h, by * BLOCK + BLOCK)) for (x in bx * BLOCK until min(w, bx * BLOCK + BLOCK)) { val i = y * w + x
                        if (foot[i]) { nf2++; if (edge[i] <= EDGE_MM) pin = true }; if (!hm[i].isNaN()) buf[c++] = hm[i] }
                    val j = by * cw + bx; cf[j] = nf2 * 2 >= BLOCK * BLOCK
                    if (pin) cm[j] = 0f else if (c >= BLOCK) { java.util.Arrays.sort(buf, 0, c); cm[j] = buf[c / 2] } }
                fill(cm, cf, cw, chh)
                for (y in 0 until h) for (x in 0 until w) {
                    val u = (x + 0.5f) / BLOCK - 0.5f; val v = (y + 0.5f) / BLOCK - 0.5f
                    val u0 = kotlin.math.floor(u).toInt(); val v0 = kotlin.math.floor(v).toInt(); val fu = u - u0; val fv = v - v0
                    fun g(a: Int, b: Int): Float { val aa = a.coerceIn(0, cw - 1); val bb = b.coerceIn(0, chh - 1); val j = bb * cw + aa; return if (cf[j]) cm[j] else 0f }
                    hm[y * w + x] = (g(u0, v0) * (1 - fu) + g(u0 + 1, v0) * fu) * (1 - fv) + (g(u0, v0 + 1) * (1 - fu) + g(u0 + 1, v0 + 1) * fu) * fv }
            }
            for (i in 0 until w * h) if (foot[i]) {
                val t = min(1f, (edge[i] - EDGE_MM).coerceAtLeast(0) / TAPER_MM)   // 縁から TAPER_MM の間でなだらかに（狭いと側面との稜に段が出た）
                var v = hm[i] * t; if (abs(v) < FLAT_MM) v = 0f
                // 直方体に作り直したとき（box）は、稜の丸みは面の方に入っているので、交わりの引っ込みで二重に下げない
                val inRev = rev != null && (i % w - rev.second[0]).let { it * it } + (i / w - rev.second[1]).let { it * it } <= rev.second[2] * rev.second[2]
                if (inRev) { hm[i] = v.coerceAtMost(BUMP_MAX_MM); continue } // 断面は輪の中央値で決まっているので、1 升ごとの交わりで欠けさせない
                val top = if (hh[i].isNaN()) 0f else if (box) max(0f, hh[i]) else hh[i]
                hm[i] = min(v, min(BUMP_MAX_MM, top + HULL_MM)) }
            dropGuessed(hm, known, rev?.second, if (box) LOW_MM else 0f, w, h)
            blur3(hm, foot, w, h)
            System.getProperty("s3d.reldump")?.let { dir -> java.io.DataOutputStream(java.io.File(dir, "fin$pi.bin").outputStream().buffered()).use { o ->
                o.writeInt(w); o.writeInt(h); o.writeInt(0); for (i in 0 until w * h) o.writeFloat(if (foot[i]) hm[i] else Float.NaN) } }
            val deep = (0 until w * h).filter { foot[it] }.map { hm[it] }.sorted()
            log.append("relief plane $pi area %.0f cm² n %.2f %.2f %.2f grid ${w}x$h refs$used outside-hull $outside measured %.2f relief %.2f p5 %.1f p95 %.1f mm\n".format(
                area * 1e4, n[0], n[1], n[2], good.toFloat() / nf, deep.count { abs(it) >= FLAT_MM }.toFloat() / nf,
                deep[(deep.size * 0.05).toInt()], deep[(deep.size * 0.95).toInt().coerceAtMost(deep.size - 1)]))
            out += Map(pi, n, d, o, e1, e2, w, h, foot, hm, raw)
        }
        lastLog = log.toString(); return out
    }

    /**
     * 平面の三角形を細かくして凹凸を付ける。戻り値は新しい面と三角形ごとの平面の番号（細かくした三角形も元の平面のまま＝写真は面に 1 枚）
     */
    fun displace(m: Mesh, plane: IntArray, maps: List<Map>, tolMm: Float = TOL_MM): Pair<Mesh, IntArray> {
        val byPlane = HashMap<Int, Map>(); for (mp in maps) byPlane[mp.plane] = mp
        val P = FloatList(); for (x in m.positions) P.add(x)
        val C = ArrayList<Int>(m.colors.toList()); val Wt = FloatList(); for (x in m.weights) Wt.add(x)
        val F = ArrayList<Int>(m.indices.toList()); val S = ArrayList<Int>(plane.toList())
        val nt0 = S.size
        // 面の中にあって平面に入らなかった三角形（島・網の凹凸）も、その面の地図で動かす（動かないと周りとの間がとげになった）
        var adopted = 0
        for (t in 0 until nt0) { if (S[t] >= 0) continue
            val c = DoubleArray(3) { k -> (0..2).sumOf { m.positions[F[t * 3 + it] * 3 + k].toDouble() } / 3 }
            val mp = maps.firstOrNull { abs(it.dist(c[0], c[1], c[2])) < 0.02 && it.at(c[0], c[1], c[2]) != null } ?: continue
            S[t] = mp.plane; adopted++ }
        fun px(v: Int, k: Int) = P.data[v * 3 + k].toDouble()
        fun H(mp: Map, x: Double, y: Double, z: Double) = mp.bi(x, y, z)
        fun Hv(mp: Map, v: Int) = H(mp, px(v, 0), px(v, 1), px(v, 2))
        fun len(a: Int, b: Int) = sqrt((0..2).sumOf { (px(a, it) - px(b, it)).let { d -> d * d } })
        /** 三角形を細かくする必要があるとき、分ける辺（0..2）を返す。要らなければ −1 */
        fun needSplit(t: Int): Int {
            val mp = byPlane[S[t]] ?: return -1
            val v = IntArray(3) { F[t * 3 + it] }; val hv = FloatArray(3) { Hv(mp, v[it]) }
            val L = DoubleArray(3) { len(v[it], v[(it + 1) % 3]) }
            val longest = (0..2).maxByOrNull { L[it] }!!
            if (L[longest] < SPLIT_MIN) return -1
            var worst = 0f; var we = -1
            for (e in 0..2) { if (L[e] < SPLIT_MIN) continue; val a = v[e]; val b = v[(e + 1) % 3]
                for (q in 1..3) { val tt = q / 4.0
                    val dv = abs(H(mp, px(a, 0) + (px(b, 0) - px(a, 0)) * tt, px(a, 1) + (px(b, 1) - px(a, 1)) * tt, px(a, 2) + (px(b, 2) - px(a, 2)) * tt) -
                            (hv[e] * (1 - tt) + hv[(e + 1) % 3] * tt).toFloat())
                    if (dv > worst) { worst = dv; we = e } } }
            // 中（重心と 3 点）：辺に出ない凹凸（ドーム）を見る
            for ((a, b, c) in arrayOf(Triple(1.0 / 3, 1.0 / 3, 1.0 / 3), Triple(0.6, 0.2, 0.2), Triple(0.2, 0.6, 0.2), Triple(0.2, 0.2, 0.6))) {
                val x = a * px(v[0], 0) + b * px(v[1], 0) + c * px(v[2], 0); val y = a * px(v[0], 1) + b * px(v[1], 1) + c * px(v[2], 1); val z = a * px(v[0], 2) + b * px(v[1], 2) + c * px(v[2], 2)
                val dv = abs(H(mp, x, y, z) - (a * hv[0] + b * hv[1] + c * hv[2]).toFloat())
                if (dv > worst) { worst = dv; we = longest } }
            return if (worst > tolMm) longest else -1   // いつも一番長い辺（細い三角形を作らない）
        }
        var added = 0; var passes = 0
        while (added < MAX_ADD && passes < 60) {
            passes++
            // 辺 → 三角形（向きつきの辺 a→b の三角形）
            val edge = HashMap<Long, Int>()
            for (t in 0 until S.size) for (k in 0..2) edge[(F[t * 3 + k].toLong() shl 32) or F[t * 3 + (k + 1) % 3].toLong()] = t
            val busy = BooleanArray(S.size); var any = false
            for (t in 0 until S.size) {
                if (busy[t] || added >= MAX_ADD) continue
                val e = needSplit(t); if (e < 0) continue
                val a = F[t * 3 + e]; val b = F[t * 3 + (e + 1) % 3]
                val o = edge[(b.toLong() shl 32) or a.toLong()]   // 向かいの三角形（縁なら null）
                if (o != null && busy[o]) continue
                // 中点
                val mv = P.size / 3
                for (k in 0..2) P.add(((px(a, k) + px(b, k)) / 2).toFloat())
                C.add(C[a]); Wt.add((Wt.data[a] + Wt.data[b]) / 2)
                for (tt in listOfNotNull(t, o)) {
                    busy[tt] = true
                    // tt の辺 (x→y) が a-b のどちらか。x→m→y で 2 つに
                    var k = 0; while (!((F[tt * 3 + k] == a && F[tt * 3 + (k + 1) % 3] == b) || (F[tt * 3 + k] == b && F[tt * 3 + (k + 1) % 3] == a))) k++
                    val x = F[tt * 3 + k]; val y = F[tt * 3 + (k + 1) % 3]; val z = F[tt * 3 + (k + 2) % 3]
                    F[tt * 3] = x; F[tt * 3 + 1] = mv; F[tt * 3 + 2] = z
                    F.add(mv); F.add(y); F.add(z); S.add(S[tt]); added++
                }
                any = true
            }
            if (!any) break
        }
        // 頂点を動かす：平面 1 つだけ（地図あり）の三角形に属する頂点
        val nv = P.size / 3; val owner = IntArray(nv) { -2 }
        for (t in 0 until S.size) for (k in 0..2) { val v = F[t * 3 + k]; val s = S[t]
            owner[v] = if (owner[v] == -2) s else if (owner[v] == s) s else -1 }
        var moved = 0; var maxD = 0f
        for (v in 0 until nv) { val mp = byPlane[owner[v]] ?: continue; val hh = Hv(mp, v); if (hh == 0f) continue
            for (k in 0..2) P.data[v * 3 + k] += (hh / 1000.0 * mp.n[k]).toFloat(); moved++; maxD = max(maxD, abs(hh)) }
        val out = Mesh(P.data.copyOf(P.size), FloatArray(P.size), C.toIntArray(), Wt.data.copyOf(Wt.size), F.toIntArray())
        ScanSimplify.vertexNormals(out)
        lastLog = "relief displace adopted $adopted tris $nt0 -> ${S.size} (passes $passes) moved $moved max %.1f mm\n".format(maxD)
        return out to S.toIntArray()
    }

    /** 掃引：基準 r の升ごとに、組との ZNCC の平均が最大の高さ [mm]（確かでなければ NaN）と、その値 */
    private fun sweep(r: G, ps: List<G>, X: DoubleArray, n: DoubleArray, foot: BooleanArray, w: Int, h: Int): Pair<FloatArray, FloatArray> {
        val nh = H_MAX - H_MIN + 1; val N = w * h
        val cost = Array(nh) { FloatArray(N) }
        val P = DoubleArray(N * 3)
        val a = FloatArray(N); val ok = BooleanArray(N); val b = FloatArray(N); val okb = BooleanArray(N)
        val ma = FloatArray(N); val va = FloatArray(N); val mb = FloatArray(N); val vb = FloatArray(N); val ab = FloatArray(N); val tmp = FloatArray(N)
        val s = FloatArray(N); val c = FloatArray(N)
        for (hi in 0 until nh) {
            val hm = (H_MIN + hi) * 1e-3
            for (i in 0 until N) for (q in 0..2) P[i * 3 + q] = X[i * 3 + q] + hm * n[q]
            warp(r, P, N, a, ok)
            boxMean(a, ma, w, h, tmp); for (i in 0 until N) b[i] = a[i] * a[i]; boxMean(b, va, w, h, tmp)
            for (i in 0 until N) { va[i] -= ma[i] * ma[i]; s[i] = 0f; c[i] = 0f }
            for (g in ps) {
                warp(g, P, N, b, okb)
                boxMean(b, mb, w, h, tmp)
                for (i in 0 until N) ab[i] = b[i] * b[i]; boxMean(ab, vb, w, h, tmp)
                for (i in 0 until N) ab[i] = a[i] * b[i]; boxMean(ab, ab, w, h, tmp)
                for (i in 0 until N) {
                    val vB = vb[i] - mb[i] * mb[i]
                    if (!foot[i] || !ok[i] || !okb[i] || va[i] < VAR_MIN || vB < VAR_MIN) continue
                    s[i] += ((ab[i] - ma[i] * mb[i]) / sqrt(max(va[i] * vB, 1e-3f))); c[i] += 1f
                }
            }
            val cc = cost[hi]; for (i in 0 until N) cc[i] = if (c[i] >= 2f) s[i] / c[i] else -1f
        }
        val H = FloatArray(N) { Float.NaN }; val CF = FloatArray(N) { -1f }
        for (i in 0 until N) { if (!foot[i]) continue
            var bi = 0; for (k in 1 until nh) if (cost[k][i] > cost[bi][i]) bi = k
            val cf = cost[bi][i]; CF[i] = cf
            if (bi == 0 || bi == nh - 1 || cf < CONF_MIN) continue
            val y0 = cost[bi - 1][i]; val y1 = cf; val y2 = cost[bi + 1][i]
            val den = y0 - 2 * y1 + y2; val off = if (abs(den) > 1e-6f) (0.5f * (y0 - y2) / den).coerceIn(-0.5f, 0.5f) else 0f
            H[i] = H_MIN + bi + off }
        return H to CF
    }

    private fun warp(g: G, P: DoubleArray, N: Int, out: FloatArray, ok: BooleanArray) {
        val c = FloatArray(3); val k = g.k
        for (i in 0 until N) {
            g.pose.toCam(P[i * 3].toFloat(), P[i * 3 + 1].toFloat(), P[i * 3 + 2].toFloat(), c)
            if (c[2] < 0.02f) { ok[i] = false; out[i] = 0f; continue }
            val u = k.fx * c[0] / c[2] + k.cx; val v = k.fy * c[1] / c[2] + k.cy
            val x0 = kotlin.math.floor(u).toInt(); val y0 = kotlin.math.floor(v).toInt()
            if (x0 < 3 || y0 < 3 || x0 >= g.w - 4 || y0 >= g.h - 4) { ok[i] = false; out[i] = 0f; continue }
            val fu = u - x0; val fv = v - y0; val j = y0 * g.w + x0
            out[i] = (g.g[j] * (1 - fu) + g.g[j + 1] * fu) * (1 - fv) + (g.g[j + g.w] * (1 - fu) + g.g[j + g.w + 1] * fu) * fv
            ok[i] = true
        }
    }

    /** WIN×WIN の平均（縁は詰める）。out と inp は同じでもよい */
    private fun boxMean(inp: FloatArray, out: FloatArray, w: Int, h: Int, tmp: FloatArray) {
        val r = WIN / 2
        for (y in 0 until h) { var acc = 0f; val row = y * w
            for (x in -r..r) acc += inp[row + x.coerceIn(0, w - 1)]
            for (x in 0 until w) { tmp[row + x] = acc / WIN; acc += inp[row + (x + r + 1).coerceAtMost(w - 1)] - inp[row + (x - r).coerceAtLeast(0)] } }
        for (x in 0 until w) { var acc = 0f
            for (y in -r..r) acc += tmp[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) { out[y * w + x] = acc / WIN; acc += tmp[(y + r + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - r).coerceAtLeast(0) * w + x] } }
    }

    /** 面の 90% 以上が写真の中に写るか（間引いて調べる） */
    private fun inView(pose: Pose, X: DoubleArray, foot: BooleanArray, w: Int, h: Int): Boolean {
        val c = FloatArray(3); var a = 0; var b = 0
        // 画角は作業の画像で決まらないので、正規化座標で ±0.75（横）・±0.42（縦）（画角 約 74°×45° の 9 割）
        for (v in 0 until h step 8) for (u in 0 until w step 8) { val i = v * w + u; if (!foot[i]) continue; a++
            pose.toCam(X[i * 3].toFloat(), X[i * 3 + 1].toFloat(), X[i * 3 + 2].toFloat(), c)
            if (c[2] > 0.05f && abs(c[0] / c[2]) < 0.75f && abs(c[1] / c[2]) < 0.42f) b++ }
        return a > 0 && b >= 0.8 * a
    }

    private fun angle(a: Pose, b: Pose, c: DoubleArray): Double {
        val u = DoubleArray(3) { a.t[it] - c[it] }; val v = DoubleArray(3) { b.t[it] - c[it] }
        val cs = (u[0] * v[0] + u[1] * v[1] + u[2] * v[2]) / sqrt((u[0] * u[0] + u[1] * u[1] + u[2] * u[2]) * (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]))
        return Math.toDegrees(kotlin.math.acos(cs.coerceIn(-1.0, 1.0)))
    }

    private fun dist(a: FloatArray, b: FloatArray) = sqrt(((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2])).toDouble())

    /** 三角形の重心と面積 */
    private fun tri(p: FloatArray, F: IntArray, t: Int): DoubleArray {
        val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
        val u = DoubleArray(3) { (p[b * 3 + it] - p[a * 3 + it]).toDouble() }; val v = DoubleArray(3) { (p[c * 3 + it] - p[a * 3 + it]).toDouble() }
        val x = cross(u, v); val ar = sqrt(x[0] * x[0] + x[1] * x[1] + x[2] * x[2]) / 2
        return doubleArrayOf((p[a * 3] + p[b * 3] + p[c * 3]) / 3.0, (p[a * 3 + 1] + p[b * 3 + 1] + p[c * 3 + 1]) / 3.0, (p[a * 3 + 2] + p[b * 3 + 2] + p[c * 3 + 2]) / 3.0, ar)
    }

    private fun raster(p: FloatArray, F: IntArray, t: Int, o: DoubleArray, e1: DoubleArray, e2: DoubleArray, w: Int, h: Int, foot: BooleanArray) {
        val U = DoubleArray(3); val V = DoubleArray(3)
        for (j in 0..2) { val vi = F[t * 3 + j]; val rx = p[vi * 3] - o[0]; val ry = p[vi * 3 + 1] - o[1]; val rz = p[vi * 3 + 2] - o[2]
            U[j] = (rx * e1[0] + ry * e1[1] + rz * e1[2]) / RES; V[j] = (rx * e2[0] + ry * e2[1] + rz * e2[2]) / RES }
        val ar = (U[1] - U[0]) * (V[2] - V[0]) - (U[2] - U[0]) * (V[1] - V[0]); if (abs(ar) < 1e-12) return
        for (v in max(0, kotlin.math.floor(V.min()).toInt())..min(h - 1, kotlin.math.ceil(V.max()).toInt()))
            for (u in max(0, kotlin.math.floor(U.min()).toInt())..min(w - 1, kotlin.math.ceil(U.max()).toInt())) {
                val x = u + 0.5; val y = v + 0.5
                val w0 = ((U[1] - x) * (V[2] - y) - (U[2] - x) * (V[1] - y)) / ar
                val w1 = ((U[2] - x) * (V[0] - y) - (U[0] - x) * (V[2] - y)) / ar
                if (w0 >= -1e-9 && w1 >= -1e-9 && 1 - w0 - w1 >= -1e-9) foot[v * w + u] = true }
    }

    /** 平らにする前の面（交わり）の、平面からの高さ [mm] の最大（升ごと。面が無ければ NaN）。平面に向く三角形だけ */
    private fun hullHeight(m: Mesh, n: DoubleArray, d: Double, o: DoubleArray, e1: DoubleArray, e2: DoubleArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h) { Float.NaN }; val p = m.positions; val F = m.indices
        val U = DoubleArray(3); val V = DoubleArray(3); val S = DoubleArray(3)
        for (t in 0 until m.triangleCount) {
            for (j in 0..2) { val vi = F[t * 3 + j]; val x = p[vi * 3].toDouble(); val y = p[vi * 3 + 1].toDouble(); val z = p[vi * 3 + 2].toDouble()
                S[j] = n[0] * x + n[1] * y + n[2] * z + d; val rx = x - o[0]; val ry = y - o[1]; val rz = z - o[2]
                U[j] = (rx * e1[0] + ry * e1[1] + rz * e1[2]) / RES; V[j] = (rx * e2[0] + ry * e2[1] + rz * e2[2]) / RES }
            if (S.all { it < -0.045 } || S.all { it > 0.035 }) continue
            val ar = (U[1] - U[0]) * (V[2] - V[0]) - (U[2] - U[0]) * (V[1] - V[0]); if (ar < 1e-9) continue   // 平面に向く（表）だけ
            for (v in max(0, kotlin.math.floor(V.min()).toInt())..min(h - 1, kotlin.math.ceil(V.max()).toInt()))
                for (u in max(0, kotlin.math.floor(U.min()).toInt())..min(w - 1, kotlin.math.ceil(U.max()).toInt())) {
                    val x = u + 0.5; val y = v + 0.5
                    val w0 = ((U[1] - x) * (V[2] - y) - (U[2] - x) * (V[1] - y)) / ar; val w1 = ((U[2] - x) * (V[0] - y) - (U[0] - x) * (V[2] - y)) / ar; val w2 = 1 - w0 - w1
                    if (w0 < -1e-9 || w1 < -1e-9 || w2 < -1e-9) continue
                    val sv = ((w0 * S[0] + w1 * S[1] + w2 * S[2]) * 1000).toFloat(); val i = v * w + u
                    if (out[i].isNaN() || sv > out[i]) out[i] = sv } }
        return out
    }

    /** 面の外（foot でない升）からの距離（升、4 近傍の段数） */
    private fun edgeDist(foot: BooleanArray, w: Int, h: Int): IntArray {
        val dd = IntArray(w * h) { if (foot[it]) Int.MAX_VALUE else 0 }; val q = ArrayDeque<Int>()
        for (i in 0 until w * h) if (!foot[i] || i % w == 0 || i % w == w - 1 || i / w == 0 || i / w == h - 1) { if (foot[i]) dd[i] = 1; q.add(i) }
        while (q.isNotEmpty()) { val i = q.removeFirst(); val x = i % w; val y = i / w
            for ((dx, dy) in arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) { val xx = x + dx; val yy = y + dy
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue; val j = yy * w + xx
                if (dd[j] > dd[i] + 1) { dd[j] = dd[i] + 1; q.add(j) } } }
        return dd
    }

    /** 5×5 の中央値（NaN でない値が 9 つ以上のときだけ。はずれの点を消す） */
    private fun median5(a: FloatArray, w: Int, h: Int) {
        val src = a.copyOf(); val buf = FloatArray(25)
        for (y in 0 until h) for (x in 0 until w) { if (src[y * w + x].isNaN()) continue; var c = 0
            for (b in -2..2) for (q in -2..2) { val xx = x + q; val yy = y + b; if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue; val v = src[yy * w + xx]; if (!v.isNaN()) buf[c++] = v }
            a[y * w + x] = if (c >= 9) { java.util.Arrays.sort(buf, 0, c); buf[c / 2] } else Float.NaN }
    }

    /** NaN の升をラプラス方程式で埋める（決まった升・面の外は動かさない。面の外は 0 とみなす） */
    private fun fill(a: FloatArray, foot: BooleanArray, w: Int, h: Int) {
        val free = BooleanArray(w * h) { foot[it] && a[it].isNaN() }
        for (i in 0 until w * h) if (free[i] || !foot[i]) a[i] = 0f
        if (free.none { it }) return
        repeat(1500) {
            var ch = 0f
            for (y in 0 until h) for (x in 0 until w) { val i = y * w + x; if (!free[i]) continue
                var s = 0f; var c = 0
                if (x > 0) { s += a[i - 1]; c++ }; if (x < w - 1) { s += a[i + 1]; c++ }; if (y > 0) { s += a[i - w]; c++ }; if (y < h - 1) { s += a[i + w]; c++ }
                val nv = s / c; ch = max(ch, abs(nv - a[i])); a[i] = a[i] + 1.8f * (nv - a[i]) }   // SOR
            if (ch < 0.01f) return
        }
    }

    /** |高さ| ≥ FLAT_MM の 8 近傍の塊のうち MIN_BLOB 升未満を NaN に */
    private fun dropBlobs(a: FloatArray, w: Int, h: Int) {
        val seen = BooleanArray(w * h); val q = IntArray(w * h)
        fun bump(i: Int) = !a[i].isNaN() && abs(a[i]) >= FLAT_MM
        for (s0 in 0 until w * h) { if (seen[s0] || !bump(s0)) continue
            var hd = 0; var tl = 0; q[tl++] = s0; seen[s0] = true
            while (hd < tl) { val i = q[hd++]; val x = i % w; val y = i / w
                for (dy in -1..1) for (dx in -1..1) { val xx = x + dx; val yy = y + dy; if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                    val j = yy * w + xx; if (!seen[j] && bump(j)) { seen[j] = true; q[tl++] = j } } }
            if (tl < MIN_BLOB) for (k in 0 until tl) a[q[k]] = Float.NaN }
    }

    /** 測れた所が COVER_MIN 未満、または高さの中央値が low 未満の凹凸の塊は 0 に戻す */
    private fun dropGuessed(a: FloatArray, known: BooleanArray, rev: IntArray?, low: Float, w: Int, h: Int) {
        // 回転体の円の中は断面で決まっているので触らず、外の塊とつながっているとも数えない
        val seen = BooleanArray(w * h) { i -> rev != null && (i % w - rev[0]) * (i % w - rev[0]) + (i / w - rev[1]) * (i / w - rev[1]) <= rev[2] * rev[2] }; val q = IntArray(w * h)
        for (s0 in 0 until w * h) { if (seen[s0] || a[s0] == 0f || a[s0].isNaN()) continue
            var hd = 0; var tl = 0; var ok = 0; q[tl++] = s0; seen[s0] = true
            while (hd < tl) { val i = q[hd++]; if (known[i]) ok++; val x = i % w; val y = i / w
                for (dy in -1..1) for (dx in -1..1) { val xx = x + dx; val yy = y + dy; if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                    val j = yy * w + xx; if (!seen[j] && a[j] != 0f && !a[j].isNaN()) { seen[j] = true; q[tl++] = j } } }
            val top = if (low > 0f) (0 until tl).map { abs(a[q[it]]) }.sorted()[tl / 2] else Float.MAX_VALUE
            if (ok < COVER_MIN * tl || top < low) for (k in 0 until tl) a[q[k]] = 0f }
    }

    /**
     * 面に垂直な軸の回転体を探し、見つかれば hm のその円の中を断面（輪ごとの中央値）で置き換える。戻り値は記録と（中心 u, v, 半径）。
     * 中心の候補を 3 mm おきに試し、「平らでない輪で、輪の値がそろう升の数」が最大の中心を 1 mm おきに詰める
     */
    private fun revolve(hm: FloatArray, foot: BooleanArray, edge: IntArray, w: Int, h: Int): Pair<String, IntArray>? {
        val nr = 80 / RING; val buf = Array(nr) { FloatArray(4000) }
        class R(val score: Int, val rMax: Int, val med: FloatArray)
        fun eval(cu: Int, cv: Int, st: Int): R {
            val n = IntArray(nr); val all = IntArray(nr); val lim = nr * RING
            for (y in max(0, cv - lim) until min(h, cv + lim) step st) for (x in max(0, cu - lim) until min(w, cu + lim) step st) {
                val k = (sqrt(((x - cu) * (x - cu) + (y - cv) * (y - cv)).toFloat()) / RING).toInt(); if (k >= nr) continue
                val i = y * w + x; all[k]++; if (foot[i] && !hm[i].isNaN() && n[k] < 4000) buf[k][n[k]++] = hm[i] }
            val med = FloatArray(nr) { Float.NaN }; var score = 0; var rm = 0; var miss = 0
            for (k in 0 until nr) {
                val full = 2 * Math.PI * (k + 0.5) * RING * RING / (st * st)
                var ok = false
                if (n[k] >= 0.35 * full && n[k] >= 4) { java.util.Arrays.sort(buf[k], 0, n[k]); val m = buf[k][n[k] / 2]; val c = (0 until n[k]).count { abs(buf[k][it] - m) < REV_MM }
                    if (c >= 0.7 * n[k]) { ok = true; med[k] = m; if (abs(m) >= FLAT_MM) { score += c * st * st; rm = k } } }
                if (ok) miss = 0 else if (score > 0 && ++miss > 3) break // 途切れたら、そこまでが回転体
            }
            return R(score, rm, med)
        }
        var bu = 0; var bv = 0; var best = R(0, 0, FloatArray(0))
        for (v in 12 until h - 12 step 3) for (u in 12 until w - 12 step 3) { if (edge[v * w + u] < 12) continue; val r = eval(u, v, 2); if (r.score > best.score) { best = r; bu = u; bv = v } }
        if (best.score < REV_MIN) return null
        val u0 = bu; val v0 = bv; best = eval(bu, bv, 1); for (v in v0 - 3..v0 + 3) for (u in u0 - 3..u0 + 3) { val r = eval(u, v, 1); if (r.score > best.score) { best = r; bu = u; bv = v } }
        // 断面 h = a + b r²（測れない中ほどを補う）と、測れた輪の中央値
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var t0 = 0.0; var t1 = 0.0
        for (k in 0..best.rMax) { val m = best.med[k]; if (m.isNaN()) continue; val r2 = ((k + 0.5) * RING).let { it * it }; val wt = k + 0.5; s0 += wt; s1 += wt * r2; s2 += wt * r2 * r2; t0 += wt * m; t1 += wt * r2 * m }
        val den = s0 * s2 - s1 * s1; if (abs(den) < 1e-9) return null
        val a = (t0 * s2 - t1 * s1) / den; val b = (s0 * t1 - s1 * t0) / den
        val prof = FloatArray(best.rMax + 2) { k -> if (k in 3..best.rMax && !best.med[k].isNaN()) best.med[k] else (a + b * ((k + 0.5) * RING).let { it * it }).toFloat() }
        val rr = (best.rMax + 1) * RING
        for (y in max(0, bv - rr) until min(h, bv + rr + 1)) for (x in max(0, bu - rr) until min(w, bu + rr + 1)) {
            val r = sqrt(((x - bu) * (x - bu) + (y - bv) * (y - bv)).toFloat()); if (r > rr || !foot[y * w + x]) continue
            val f = (r / RING - 0.5f).coerceAtLeast(0f); val k = min(f.toInt(), prof.size - 2); hm[y * w + x] = prof[k] + (f - k) * (prof[k + 1] - prof[k]) }
        return "relief revolve axis at $bu,$bv r $rr mm support ${best.score} mm² height %.1f..%.1f mm (rim %.1f)\n".format(prof.min(), prof.max(), prof[best.rMax]) to intArrayOf(bu, bv, rr)
    }

    private fun blur3(a: FloatArray, foot: BooleanArray, w: Int, h: Int) {
        repeat(5) { val s = a.copyOf()
            for (y in 0 until h) for (x in 0 until w) { val i = y * w + x; if (!foot[i]) continue; var t = 0f; var c = 0
                for (b in -1..1) for (q in -1..1) { val xx = x + q; val yy = y + b; if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue; val j = yy * w + xx; if (foot[j]) { t += s[j]; c++ } }
                a[i] = t / c } }
    }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun norm(a: DoubleArray): DoubleArray { val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]); return doubleArrayOf(a[0] / l, a[1] / l, a[2] / l) }
}
