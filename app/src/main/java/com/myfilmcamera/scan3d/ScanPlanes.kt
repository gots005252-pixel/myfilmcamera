package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 減らした面の平らな所を平面に合わせる（v0.85.0）。Scan_20261220_091358：側面・天面・背面が数 mm 波打ち（4 面の歪み）、
 * 背面のシールが凹凸でちぎれ、縁がぎざぎざ。
 * 1) 法線が GROW_DEG 以内・面からの距離が GROW_DIST 以内でつながる三角形を集め、面積の重みで平面を当てはめる
 * 2) 平面ごとに RMS ≤ MAX_RMS・面積 ≥ MIN_AREA なら採用し、法線 ABSORB_DEG 以内・3 頂点が ABSORB_DIST 以内の三角形を取り込む
 * 3) 頂点を、属する平面が 1 つなら平面へ、2 つなら交線へ、3 つ以上なら交点へ動かす（SNAP_MAX を超える動きはしない）
 * 4) 向きが裏返った三角形の頂点は元に戻す
 */
object ScanPlanes {
    const val GROW_DEG = 20.0
    const val GROW_DIST = 0.004f
    const val MAX_RMS = 0.003
    const val MIN_AREA = 0.0015          // 15 cm²
    const val ABSORB_DEG = 40.0
    const val ABSORB_DIST = 0.010
    const val SNAP_MAX = 0.030   // 平面へ入れる判定（取り込み 10 mm・平らに 15 mm）で距離は決まる。島（とげ）は 13 mm ほど出ていた
    const val SNAP_MAX_EDGE = 0.030   // 稜・角（2〜3 平面）へは縁の欠けの分まで動かす
    const val CLIP_MIN = 0.0015
    const val CLIP_MAX = 0.012
    const val CLIP_BAND = 0.015
    const val DENT_MAX = 0.012
    const val DENT_MIN_DEG = 60.0
    const val DENT_MAX_DEG = 120.0
    const val MERGE_DEG = 22.0
    val FLAT_AREA = 0.005
    const val FLAT_DEG = 100.0
    const val FLAT_DIST = 0.015
    const val ISLAND_MAX_AREA = 0.006   // 60 cm²
    const val ISLAND_DEG = 45.0
    const val ISLAND_SPIKE_AREA = 0.002   // 20 cm²

    /** planes：平面ごとの (nx, ny, nz, d)（plane の番号の順） */
    class Result(val mesh: Mesh, val plane: IntArray, val log: String, val planes: List<DoubleArray> = emptyList())

    /** points：確かな特徴点（1 級、[ScanGrade]）。平面にすると点から離れる所は、平面とみなさない（v0.122.0） */
    fun run(m: Mesh, points: FloatArray = FloatArray(0)): Result {
        val p = m.positions; val F = m.indices; val nt = m.triangleCount; val nv = m.vertexCount
        val tn = DoubleArray(nt * 3); val ta = DoubleArray(nt); val tc = DoubleArray(nt * 3)
        for (t in 0 until nt) {
            val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
            val ux = (p[b * 3] - p[a * 3]).toDouble(); val uy = (p[b * 3 + 1] - p[a * 3 + 1]).toDouble(); val uz = (p[b * 3 + 2] - p[a * 3 + 2]).toDouble()
            val vx = (p[c * 3] - p[a * 3]).toDouble(); val vy = (p[c * 3 + 1] - p[a * 3 + 1]).toDouble(); val vz = (p[c * 3 + 2] - p[a * 3 + 2]).toDouble()
            val x = uy * vz - uz * vy; val y = uz * vx - ux * vz; val z = ux * vy - uy * vx; val l = sqrt(x * x + y * y + z * z)
            ta[t] = l / 2; if (l > 0) { tn[t * 3] = x / l; tn[t * 3 + 1] = y / l; tn[t * 3 + 2] = z / l }
            for (k in 0..2) tc[t * 3 + k] = (p[a * 3 + k] + p[b * 3 + k] + p[c * 3 + k]) / 3.0
        }
        val nb = IntArray(nt * 3) { -1 }
        run {
            val e = HashMap<Long, Int>()
            for (t in 0 until nt) for (k in 0..2) {
                val a = F[t * 3 + k]; val b = F[t * 3 + (k + 1) % 3]
                val key = if (a < b) (a.toLong() shl 32) or b.toLong() else (b.toLong() shl 32) or a.toLong()
                val o = e.remove(key)
                if (o == null) e[key] = t * 3 + k else { nb[t * 3 + k] = o / 3; nb[o] = t }
            }
        }
        // 1)・2) 平面を育てる
        val cosG = kotlin.math.cos(Math.toRadians(GROW_DEG)); val cosA = kotlin.math.cos(Math.toRadians(ABSORB_DEG))
        val seg = IntArray(nt) { -1 }; val planes = ArrayList<DoubleArray>()   // (nx, ny, nz, d)：n·x + d = 0
        val q = IntArray(nt)
        for (s0 in (0 until nt).sortedByDescending { ta[it] }) {
            if (seg[s0] >= 0) continue
            val id = -2 - planes.size   // 仮の番号（採用しなければ戻す）
            var h = 0; var tl = 0; q[tl++] = s0; seg[s0] = id
            var mx = tn[s0 * 3] * ta[s0]; var my = tn[s0 * 3 + 1] * ta[s0]; var mz = tn[s0 * 3 + 2] * ta[s0]
            var cx = tc[s0 * 3] * ta[s0]; var cy = tc[s0 * 3 + 1] * ta[s0]; var cz = tc[s0 * 3 + 2] * ta[s0]; var aw = ta[s0]
            while (h < tl) {
                val t = q[h++]
                for (k in 0..2) {
                    val o = nb[t * 3 + k]; if (o < 0 || seg[o] != -1) continue
                    val l = sqrt(mx * mx + my * my + mz * mz)
                    val nx = mx / l; val ny = my / l; val nz = mz / l
                    if (tn[o * 3] * nx + tn[o * 3 + 1] * ny + tn[o * 3 + 2] * nz < cosG) continue
                    val d = (tc[o * 3] - cx / aw) * nx + (tc[o * 3 + 1] - cy / aw) * ny + (tc[o * 3 + 2] - cz / aw) * nz
                    if (abs(d) > GROW_DIST) continue
                    seg[o] = id; q[tl++] = o
                    mx += tn[o * 3] * ta[o]; my += tn[o * 3 + 1] * ta[o]; mz += tn[o * 3 + 2] * ta[o]
                    cx += tc[o * 3] * ta[o]; cy += tc[o * 3 + 1] * ta[o]; cz += tc[o * 3 + 2] * ta[o]; aw += ta[o]
                }
            }
            val ts = q.copyOf(tl)
            val pl = if (aw >= MIN_AREA) fit(ts, F, p, ta) else null
            if (pl != null && rms(ts, F, p, pl) <= MAX_RMS) { planes += pl; for (t in ts) seg[t] = planes.size - 1 }
            else for (t in ts) seg[t] = -3   // 平面にならない（後で取り込みの対象）
        }
        // 取り込み：まだ平面でない三角形、または他の平面の三角形でも、近い平面へ（近い順）
        var absorbed = 0
        repeat(4) {
            for (t in 0 until nt) {
                if (seg[t] >= 0) continue
                var best = -1; var bd = Double.MAX_VALUE
                for ((i, pl) in planes.withIndex()) {
                    if (tn[t * 3] * pl[0] + tn[t * 3 + 1] * pl[1] + tn[t * 3 + 2] * pl[2] < cosA) continue
                    var md = 0.0
                    for (j in 0..2) { val v = F[t * 3 + j]; md = maxOf(md, abs(p[v * 3] * pl[0] + p[v * 3 + 1] * pl[1] + p[v * 3 + 2] * pl[2] + pl[3])) }
                    // 隣に同じ平面がある三角形だけ（離れた所の偶然の一致を取らない）
                    if (md <= ABSORB_DIST && md < bd && (0..2).any { nb[t * 3 + it] >= 0 && seg[nb[t * 3 + it]] == i }) { bd = md; best = i }
                }
                if (best >= 0) { seg[t] = best; absorbed++ }
            }
            // 取り込んだ三角形で当てはめ直す
            for (i in planes.indices) { val ts = (0 until nt).filter { seg[it] == i }.toIntArray(); fit(ts, F, p, ta)?.let { planes[i] = it } }
        }
        // 2a) 向きの近い隣どうしの平面をまとめ（MERGE_DEG）、外れに強い当てはめ（IRLS）でやり直す。
        //  前面が ±6° の 2 つの平面に割れて屋根の形になり、網・ホーンの所がとげとげになっていた
        var mergedPl = 0
        run {
            val cosM = kotlin.math.cos(Math.toRadians(MERGE_DEG))
            var changed = true
            while (changed) {
                changed = false
                val pairs = HashSet<Long>()
                for (t in 0 until nt) { val a = seg[t]; if (a < 0) continue
                    for (k in 0..2) { val o = nb[t * 3 + k]; if (o < 0) continue; val b = seg[o]; if (b < 0 || b == a) continue
                        pairs += (minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong() } }
                for (key in pairs) {
                    val a = (key shr 32).toInt(); val b = (key and 0xFFFFFFFFL).toInt()
                    val pa = planes[a]; val pb = planes[b]
                    if (pa[0] * pb[0] + pa[1] * pb[1] + pa[2] * pb[2] < cosM) continue
                    for (t in 0 until nt) if (seg[t] == b) seg[t] = a
                    val ts = (0 until nt).filter { seg[it] == a }.toIntArray()
                    planes[a] = robustFit(ts, F, p, ta) ?: pa
                    planes[b] = doubleArrayOf(0.0, 0.0, 0.0, 1e9)   // 使わない
                    mergedPl++; changed = true; break
                }
            }
            // 番号を詰める
            val alive = planes.indices.filter { planes[it][3] < 1e8 }
            val map = IntArray(planes.size) { -1 }; alive.forEachIndexed { i, o -> map[o] = i }
            val np0 = alive.map { planes[it] }; planes.clear(); planes.addAll(np0)
            for (t in 0 until nt) if (seg[t] >= 0) seg[t] = map[seg[t]]
        }
        // 2a') 大きな平面（FLAT_AREA 以上）は、隣から FLAT_DEG 以内の向きで FLAT_DIST 以内の凹凸を平面に入れる（1990 年代 CG の平らな面に）
        var flattened = 0
        run {
            val cosF = kotlin.math.cos(Math.toRadians(FLAT_DEG))
            val ar = DoubleArray(planes.size); for (t in 0 until nt) if (seg[t] >= 0) ar[seg[t]] += ta[t]
            var any = true
            while (any) {
                any = false
                for (t in 0 until nt) {
                    if (seg[t] >= 0) continue
                    var best = -1; var bd = Double.MAX_VALUE
                    for (k in 0..2) { val o = nb[t * 3 + k]; if (o < 0) continue; val i = seg[o]; if (i < 0 || ar[i] < FLAT_AREA) continue
                        val pl = planes[i]
                        if (tn[t * 3] * pl[0] + tn[t * 3 + 1] * pl[1] + tn[t * 3 + 2] * pl[2] < cosF) continue
                        // 他の大きな平面の向きの三角形（隣の面の縁）は取らない：網・ホーンのとげは向きがばらばらなので向きでは決めない
                        if (planes.indices.any { j -> j != i && ar[j] >= FLAT_AREA && tn[t * 3] * planes[j][0] + tn[t * 3 + 1] * planes[j][1] + tn[t * 3 + 2] * planes[j][2] > 0.7 }) continue
                        var md = 0.0; for (j in 0..2) { val v = F[t * 3 + j]; md = maxOf(md, abs(p[v * 3] * pl[0] + p[v * 3 + 1] * pl[1] + p[v * 3 + 2] * pl[2] + pl[3])) }
                        if (md <= FLAT_DIST && md < bd) { bd = md; best = i } }
                    if (best >= 0) { seg[t] = best; ar[best] += ta[t]; flattened++; any = true }
                }
            }
            for (i in planes.indices) if (ar[i] >= FLAT_AREA) { val ts = (0 until nt).filter { seg[it] == i }.toIntArray(); robustFit(ts, F, p, ta)?.let { planes[i] = it } }
        }
        if (System.getProperty("s3d.texdbg") == "1") { val ar = DoubleArray(planes.size); for (t in 0 until nt) if (seg[t] >= 0) ar[seg[t]] += ta[t]
            for ((i, pl) in planes.withIndex()) System.err.println("plane %d n %.2f %.2f %.2f d %.4f area %.0f cm2".format(i, pl[0], pl[1], pl[2], pl[3], ar[i] * 1e4))
            // 前面の近く（どの平面にも入らない三角形）の距離の分布
            for ((i, pl) in planes.withIndex()) { val ds = (0 until nt).filter { seg[it] < 0 }.map { t -> val v = F[t * 3]; p[v * 3] * pl[0] + p[v * 3 + 1] * pl[1] + p[v * 3 + 2] * pl[2] + pl[3] }.filter { abs(it) < 0.03 }
                System.err.println("  plane %d nonplane tris within 30mm %d".format(i, ds.size)) } }
        // 2b) 平面に囲まれた小さな島（シールの浮き・網の凹凸など）：まわりが 1 つの平面だけなら、その平面に入れる
        var islands = 0
        run {
            val comp = IntArray(nt) { -1 }; val qq = IntArray(nt)
            for (s0 in 0 until nt) {
                if (seg[s0] >= 0 || comp[s0] >= 0) continue
                var h = 0; var tl = 0; qq[tl++] = s0; comp[s0] = s0
                val border = HashSet<Int>(); var a = 0.0; var nx = 0.0; var ny = 0.0; var nz = 0.0; var open = false
                while (h < tl) { val t = qq[h++]; a += ta[t]; nx += tn[t * 3] * ta[t]; ny += tn[t * 3 + 1] * ta[t]; nz += tn[t * 3 + 2] * ta[t]
                    for (k in 0..2) { val o = nb[t * 3 + k]; if (o < 0) { open = true; continue }
                        if (seg[o] >= 0) border += seg[o] else if (comp[o] < 0) { comp[o] = s0; qq[tl++] = o } } }
                if (System.getProperty("s3d.texdbg") == "1" && a < ISLAND_MAX_AREA && tl > 3) System.err.println("island tris $tl area %.1f cm2 border $border open $open".format(a * 1e4))
                if (border.size != 1 || a > ISLAND_MAX_AREA || (open && a > ISLAND_SPIKE_AREA)) continue
                val pl = planes[border.first()]; val l = sqrt(nx * nx + ny * ny + nz * nz)
                // 向きは問わない（小さな島 ISLAND_SPIKE_AREA 以下は、とげ・折れなので向きがばらばら）
                if (a > ISLAND_SPIKE_AREA && (l <= 0 || (nx * pl[0] + ny * pl[1] + nz * pl[2]) / l < kotlin.math.cos(Math.toRadians(ISLAND_DEG)))) continue
                for (j in 0 until tl) seg[qq[j]] = border.first()
                islands++
            }
        }
        // 2c) 点との照合（v0.122.0）：岩のような物では、10〜15 mm の段まで平面に入れて起伏を消していた（点とのずれ 1.2 → 2.8 mm）
        val bumpy = check(p, F, seg, planes, ta, points) + curved(p, F, seg, planes, ta)
        if (bumpy.isNotEmpty()) { val map = IntArray(planes.size) { -1 }; var n = 0; val alive = planes.indices.filter { it !in bumpy }; for (i in alive) map[i] = n++; val keepP = alive.map { planes[it] }; planes.clear(); planes.addAll(keepP); for (t in 0 until nt) if (seg[t] >= 0) seg[t] = map[seg[t]] }
        // 3) 頂点を動かす
        val vp = Array(nv) { LinkedHashSet<Int>(2) }
        for (t in 0 until nt) if (seg[t] >= 0) for (j in 0..2) vp[F[t * 3 + j]] += seg[t]
        val area = DoubleArray(planes.size); for (t in 0 until nt) if (seg[t] >= 0) area[seg[t]] += ta[t]
        val np = p.copyOf(); var moved = 0; var maxMove = 0.0; var sumMove = 0.0
        for (v in 0 until nv) {
            if (vp[v].isEmpty()) continue
            val ps = vp[v].sortedByDescending { area[it] }.map { planes[it] }
            val x = doubleArrayOf(p[v * 3].toDouble(), p[v * 3 + 1].toDouble(), p[v * 3 + 2].toDouble())
            val y = snap(x, ps) ?: continue
            val d = sqrt((y[0] - x[0]) * (y[0] - x[0]) + (y[1] - x[1]) * (y[1] - x[1]) + (y[2] - x[2]) * (y[2] - x[2]))
            if (d > (if (vp[v].size >= 2) SNAP_MAX_EDGE else SNAP_MAX)) continue
            for (k in 0..2) np[v * 3 + k] = y[k].toFloat()
            moved++; sumMove += d; if (d > maxMove) maxMove = d
        }
        // 3b) 平面の縁から外へはみ出したひれ（側面の前の縁・天面の縁のぎざぎざ）：平面の縁から CLIP_BAND 以内で、
        //  平面の外側へ CLIP_MAX 以内に出ている頂点は平面まで戻す（網のホーンのように面の中ほどで出ている物は動かさない）
        var clipped = 0
        run {
            val bnd = Array(planes.size) { ArrayList<Int>() }
            for (t in 0 until nt) { val i = seg[t]; if (i < 0) continue
                for (k in 0..2) { val o = nb[t * 3 + k]; if (o < 0 || seg[o] != i) { bnd[i] += F[t * 3 + k]; bnd[i] += F[t * 3 + (k + 1) % 3] } } }
            for (v in 0 until nv) {
                val x = doubleArrayOf(np[v * 3].toDouble(), np[v * 3 + 1].toDouble(), np[v * 3 + 2].toDouble())
                val add = ArrayList<DoubleArray>()
                for ((i, pl) in planes.withIndex()) {
                    if (i in vp[v] || area[i] < MIN_AREA * 3) continue
                    val d = pl[0] * x[0] + pl[1] * x[1] + pl[2] * x[2] + pl[3]
                    if (d <= CLIP_MIN || d > CLIP_MAX) continue
                    val px = x[0] - d * pl[0]; val py = x[1] - d * pl[1]; val pz = x[2] - d * pl[2]
                    var near = false
                    for (b in bnd[i]) { val dx = np[b * 3] - px; val dy = np[b * 3 + 1] - py; val dz = np[b * 3 + 2] - pz
                        if (dx * dx + dy * dy + dz * dz < CLIP_BAND * CLIP_BAND) { near = true; break } }
                    if (near) add += pl
                }
                if (add.isEmpty()) continue
                val y = snap(x, vp[v].sortedByDescending { area[it] }.map { planes[it] } + add) ?: continue
                for (k in 0..2) np[v * 3 + k] = y[k].toFloat(); clipped++
            }
            // 戻した三角形が平面の上に乗ったら、その平面の三角形に
            for (t in 0 until nt) { if (seg[t] >= 0) continue
                for ((i, pl) in planes.withIndex()) {
                    if ((0..2).all { j -> val v = F[t * 3 + j]; abs(pl[0] * np[v * 3] + pl[1] * np[v * 3 + 1] + pl[2] * np[v * 3 + 2] + pl[3]) < 0.0015 }) { seg[t] = i; break } } }
        }
        // 3c) 凸の稜（側面と前面など、2 つの平面が DENT_MIN_DEG〜DENT_MAX_DEG で交わる所）の内側の欠け：
        //  どちらの平面にも入っていない頂点が、両方の平面の内側 DENT_MAX 以内にあれば、近い方の平面へ出す（縁の切り欠け・面取りの白い帯）
        var dents = 0
        run {
            val big = planes.indices.filter { area[it] >= MIN_AREA * 3 }
            val cmin = kotlin.math.cos(Math.toRadians(DENT_MAX_DEG)); val cmax = kotlin.math.cos(Math.toRadians(DENT_MIN_DEG))
            for (v in 0 until nv) {
                if (vp[v].isNotEmpty()) continue
                val x = doubleArrayOf(np[v * 3].toDouble(), np[v * 3 + 1].toDouble(), np[v * 3 + 2].toDouble())
                var best: DoubleArray? = null; var bd = Double.MAX_VALUE
                for (a in big) for (b in big) {
                    if (b <= a) continue
                    val pa = planes[a]; val pb = planes[b]
                    val c = pa[0] * pb[0] + pa[1] * pb[1] + pa[2] * pb[2]
                    if (c < cmin || c > cmax) continue
                    val da = pa[0] * x[0] + pa[1] * x[1] + pa[2] * x[2] + pa[3]; val db = pb[0] * x[0] + pb[1] * x[1] + pb[2] * x[2] + pb[3]
                    if (abs(da) > DENT_MAX || abs(db) > DENT_MAX) continue
                    // 稜の帯の中の頂点：両方の外なら稜の線へ、片方の外ならその平面へ、両方の内なら近い方の平面へ
                    val y = when {
                        da > 0 && db > 0 -> snap(x, listOf(pa, pb))
                        da > 0 -> snap(x, listOf(pa)); db > 0 -> snap(x, listOf(pb))
                        else -> snap(x, listOf(if (-da < -db) pa else pb))
                    } ?: continue
                    val mv = sqrt((y[0] - x[0]) * (y[0] - x[0]) + (y[1] - x[1]) * (y[1] - x[1]) + (y[2] - x[2]) * (y[2] - x[2]))
                    if (mv < bd) { bd = mv; best = y }
                }
                val y = best ?: continue
                for (k in 0..2) np[v * 3 + k] = y[k].toFloat(); dents++
            }
            // 平面の縁の頂点が稜より内側に引っ込んでいる（縁の切り欠け）：まわりの平面外の三角形が稜の面取りの向きなら、稜の線まで出す
            val vt = Array(nv) { ArrayList<Int>(6) }; for (t in 0 until nt) for (j in 0..2) vt[F[t * 3 + j]] += t
            for (v in 0 until nv) {
                if (vp[v].size != 1) continue
                val P = vp[v].first(); if (area[P] < MIN_AREA * 3) continue
                val others = vt[v].filter { seg[it] != P }; if (others.isEmpty()) continue
                val pa = planes[P]
                val x = doubleArrayOf(np[v * 3].toDouble(), np[v * 3 + 1].toDouble(), np[v * 3 + 2].toDouble())
                for (b in big) {
                    if (b == P) continue
                    val pb = planes[b]; val c = pa[0] * pb[0] + pa[1] * pb[1] + pa[2] * pb[2]
                    if (c < cmin || c > cmax) continue
                    val db = pb[0] * x[0] + pb[1] * x[1] + pb[2] * x[2] + pb[3]
                    if (db > -0.0015 || db < -DENT_MAX) continue
                    val ex = pa[1] * pb[2] - pa[2] * pb[1]; val ey = pa[2] * pb[0] - pa[0] * pb[2]; val ez = pa[0] * pb[1] - pa[1] * pb[0]
                    val el = sqrt(ex * ex + ey * ey + ez * ez)
                    val bevel = others.all { t -> val na = tn[t * 3] * pa[0] + tn[t * 3 + 1] * pa[1] + tn[t * 3 + 2] * pa[2]
                        val nbb = tn[t * 3] * pb[0] + tn[t * 3 + 1] * pb[1] + tn[t * 3 + 2] * pb[2]
                        val ne = abs(tn[t * 3] * ex + tn[t * 3 + 1] * ey + tn[t * 3 + 2] * ez) / el
                        na >= -0.2 && nbb >= -0.2 && ne < 0.5 }
                    if (!bevel) continue
                    val y = snap(x, listOf(pa, pb)) ?: continue
                    for (k in 0..2) np[v * 3 + k] = y[k].toFloat(); dents++; break
                }
            }
            for (t in 0 until nt) { if (seg[t] >= 0) continue
                for ((i, pl) in planes.withIndex()) {
                    if ((0..2).all { j -> val v = F[t * 3 + j]; abs(pl[0] * np[v * 3] + pl[1] * np[v * 3 + 1] + pl[2] * np[v * 3 + 2] + pl[3]) < 0.0015 }) { seg[t] = i; break } } }
        }
        // 4) 裏返りを戻す
        var reverted = 0
        repeat(5) {
            var any = false
            for (t in 0 until nt) {
                val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
                val ux = np[b * 3] - np[a * 3]; val uy = np[b * 3 + 1] - np[a * 3 + 1]; val uz = np[b * 3 + 2] - np[a * 3 + 2]
                val vx = np[c * 3] - np[a * 3]; val vy = np[c * 3 + 1] - np[a * 3 + 1]; val vz = np[c * 3 + 2] - np[a * 3 + 2]
                val x = uy * vz - uz * vy; val y = uz * vx - ux * vz; val z = ux * vy - uy * vx
                val l = sqrt(x * x + y * y + z * z)
                if (ta[t] < 1e-10) continue
                // 平面の三角形が平面の上で裏返った（もとの面の折れ）ものは戻さず、後で捨てる（戻すととげが残る：背面のシールの凹凸）
                if (seg[t] >= 0 && (0..2).all { j -> val v = F[t * 3 + j]; val pl = planes[seg[t]]; abs(pl[0] * np[v * 3] + pl[1] * np[v * 3 + 1] + pl[2] * np[v * 3 + 2] + pl[3]) < 0.0005 }) continue
                if (l < 1e-12 || (x * tn[t * 3] + y * tn[t * 3 + 1] + z * tn[t * 3 + 2]) / l < 0.2) {
                    for (v in intArrayOf(a, b, c)) if (np[v * 3] != p[v * 3] || np[v * 3 + 1] != p[v * 3 + 1] || np[v * 3 + 2] != p[v * 3 + 2]) {
                        for (k in 0..2) np[v * 3 + k] = p[v * 3 + k]; reverted++; any = true
                    }
                }
            }
            if (!any) return@repeat
        }
        // 5) 平面の上で裏返って重なった三角形（もとの面の折れ）は捨てる：側面に灰色の三角形として出ていた
        val keep = BooleanArray(nt) { true }; var dropped = 0
        for (t in 0 until nt) {
            val i = seg[t]; if (i < 0) continue
            val a = F[t * 3]; val b = F[t * 3 + 1]; val c = F[t * 3 + 2]
            val ux = np[b * 3] - np[a * 3]; val uy = np[b * 3 + 1] - np[a * 3 + 1]; val uz = np[b * 3 + 2] - np[a * 3 + 2]
            val vx = np[c * 3] - np[a * 3]; val vy = np[c * 3 + 1] - np[a * 3 + 1]; val vz = np[c * 3 + 2] - np[a * 3 + 2]
            val pl = planes[i]
            val d = (uy * vz - uz * vy) * pl[0] + (uz * vx - ux * vz) * pl[1] + (ux * vy - uy * vx) * pl[2]
            if (d < 0) { keep[t] = false; dropped++ }
        }
        val F2 = if (dropped == 0) F else IntArray((nt - dropped) * 3).also { var o = 0; for (t in 0 until nt) if (keep[t]) { for (j in 0..2) it[o++] = F[t * 3 + j] } }
        val seg2 = if (dropped == 0) seg else IntArray(nt - dropped).also { var o = 0; for (t in 0 until nt) if (keep[t]) it[o++] = seg[t] }
        val out = Mesh(np, m.normals.copyOf(), m.colors, m.weights, F2)
        ScanSimplify.vertexNormals(out)
        val inPlane = (0 until nt).filter { seg[it] >= 0 }.sumOf { ta[it] } / maxOf(1e-12, ta.sum())
        val log = "planes %d area %.2f absorbed %d merged $mergedPl flattened $flattened islands $islands snapped %d move avg %.1f max %.1f mm reverted %d clipped $clipped dents $dents dropped $dropped\n".format(
            planes.size, inPlane, absorbed, moved, if (moved > 0) sumMove / moved * 1000 else 0.0, maxMove * 1000, reverted)
        return Result(out, seg2, (if (points.isEmpty()) "" else lastCheck) + lastCurved + log, planes.map { it.copyOf() })
    }

    const val CHECK_MIN = 8; const val CHECK_M = 0.001; const val CHECK_NEAR = 0.012
    /**
     * 平面ごとに、近くの点から「平面」までと「元の面」までの距離の中央値を比べ、平面の方が CHECK_M 以上遠いものを返す。
     * 点が CHECK_MIN 未満の平面は、調べられた平面の過半（面積）に従う
     */
    private fun check(p: FloatArray, F: IntArray, seg: IntArray, planes: List<DoubleArray>, ta: DoubleArray, pts: FloatArray): Set<Int> {
        if (pts.isEmpty() || planes.isEmpty()) return emptySet(); val nt = seg.size; val lo = FloatArray(3) { 1e9f }; val hi = FloatArray(3) { -1e9f }; for (i in p.indices) { lo[i % 3] = minOf(lo[i % 3], p[i]); hi[i % 3] = maxOf(hi[i % 3], p[i]) }
         val dp = Array(planes.size) { ArrayList<Double>() }; val dm = Array(planes.size) { ArrayList<Double>() }
        for (i in 0 until pts.size / 3) { val x = DoubleArray(3) { pts[i * 3 + it].toDouble() }; var best = CHECK_NEAR * CHECK_NEAR; var bt = -1; var near = true; for (k in 0..2) if (x[k] < lo[k] - CHECK_NEAR || x[k] > hi[k] + CHECK_NEAR) near = false; if (!near) continue
            for (t in 0 until nt) { val a = F[t * 3] * 3; val b = F[t * 3 + 1] * 3; val c = F[t * 3 + 2] * 3; var far = false
                for (k in 0..2) if (minOf(p[a + k], p[b + k], p[c + k]) > x[k] + CHECK_NEAR || maxOf(p[a + k], p[b + k], p[c + k]) < x[k] - CHECK_NEAR) { far = true; break }; if (far) continue
                val d = triDist2(x, p, a, b, c); if (d < best) { best = d; bt = t } }
            if (bt < 0 || seg[bt] < 0) continue; val s = seg[bt]; val pl = planes[s]; dp[s] += abs(pl[0] * x[0] + pl[1] * x[1] + pl[2] * x[2] + pl[3]); dm[s] += sqrt(best) }
        val area = DoubleArray(planes.size); for (t in 0 until nt) if (seg[t] >= 0) area[seg[t]] += ta[t]
        val known = planes.indices.filter { dp[it].size >= CHECK_MIN }; val bad = known.filter { dp[it].sorted()[dp[it].size / 2] > dm[it].sorted()[dm[it].size / 2] + CHECK_M }.toHashSet()
        lastCheck = "平面と点の照合：調べた ${known.size}/${planes.size} 起伏あり ${bad.size}\n"
        if (bad.isNotEmpty() && bad.sumOf { area[it] } > 0.5 * known.sumOf { area[it] }) bad += planes.indices.filter { it !in known }
        return bad
    }
    private var lastCheck = ""
    const val CORE_COS = 0.9962; const val CORE_MIN = 0.3   // cos 5°
    const val BOW_MIN = 0.5
    /** v0.132.0：平面に集めた範囲が、実は曲面か。本当の平面には向きのそろった芯がある（水飲み場の大きな面・置物の底で 5° 以内が 55〜98 %）が、なめらかな曲面は向きが一様に散る（合成の置物 4〜17 %）。
     *  平らな面が測り方で波打つときも散るので、芯のない範囲の全体で、平面からのずれの BOW_MIN 以上が 2 次曲面で説明できるとき（一方向に曲がっているとき）だけ曲面とする（置物 0.7、波打ち 0） */
    private fun curved(p: FloatArray, F: IntArray, seg: IntArray, planes: List<DoubleArray>, ta: DoubleArray): Set<Int> {
        val all = DoubleArray(planes.size); val core = DoubleArray(planes.size)
        for (t in seg.indices) { val i = seg[t]; if (i < 0) continue; all[i] += ta[t]
            val v = Array(3) { j -> DoubleArray(3) { p[F[t * 3 + j] * 3 + it].toDouble() } }; val n = ScanSurf.crossD(sub(v[1], v[0]), sub(v[2], v[0])); if (dot(n, planes[i]) > CORE_COS * sqrt(dot(n, n))) core[i] += ta[t] }
        val cand = planes.indices.filter { core[it] < CORE_MIN * all[it] }; val out = if (cand.sumOf { all[it] * bow(it, p, F, seg, planes[it], ta) } < BOW_MIN * cand.sumOf { all[it] }) emptySet() else cand.toSet()
        // 大半が曲面の物では、残った平面（底など）が取り込んだ曲面の縁を返す（平面へ引き伸ばされて、とげになる）
        if (out.sumOf { all[it] } > 0.5 * all.sum()) for (t in seg.indices) { val i = seg[t]; if (i < 0 || i in out) continue; val pl = planes[i]
            val v = Array(3) { j -> DoubleArray(3) { p[F[t * 3 + j] * 3 + it].toDouble() } }; val n = ScanSurf.crossD(sub(v[1], v[0]), sub(v[2], v[0])); if (dot(n, pl) < Math.cos(Math.toRadians(GROW_DEG)) * sqrt(dot(n, n)) || v.any { abs(dot(it, pl) + pl[3]) > GROW_DIST }) seg[t] = -3 }
        lastCurved = if (out.isEmpty()) "" else "曲面とみなして外した平面 ${out.size}/${planes.size}\n"
        return out
    }
    private var lastCurved = ""
    /** 平面 i に集めた範囲の、平面からのずれのうち 2 次曲面で説明できる割合（0〜1） */
    private fun bow(i: Int, p: FloatArray, F: IntArray, seg: IntArray, pl: DoubleArray, ta: DoubleArray): Double {
        val n = doubleArrayOf(pl[0], pl[1], pl[2]); val e = if (abs(n[1]) < 0.9) doubleArrayOf(-n[2], 0.0, n[0]) else doubleArrayOf(0.0, n[2], -n[1]); val l = sqrt(dot(e, e)); for (k in 0..2) e[k] /= l; val g = ScanSurf.crossD(n, e)
        val ts = seg.indices.filter { seg[it] == i }; val c = DoubleArray(3); var w = 0.0; for (t in ts) for (j in 0..2) { w += ta[t]; for (k in 0..2) c[k] += ta[t] * p[F[t * 3 + j] * 3 + k] }; if (w <= 0) return 0.0; for (k in 0..2) c[k] /= w
        val r = sqrt(w / 3); val A = DoubleArray(36); val b = DoubleArray(6); var s2 = 0.0
        for (t in ts) for (j in 0..2) { val x = DoubleArray(3) { p[F[t * 3 + j] * 3 + it] - c[it] }; val u = dot(x, e) / r; val v = dot(x, g) / r; val h = dot(x, n) / r; val q = doubleArrayOf(1.0, u, v, u * u, u * v, v * v)
            s2 += ta[t] / w * h * h; for (y in 0..5) { b[y] += ta[t] / w * q[y] * h; for (z in 0..5) A[y * 6 + z] += ta[t] / w * q[y] * q[z] } }
        fun left(m: Int): Double { val x = ScanBA.solve(DoubleArray(m * m) { A[it / m * 6 + it % m] + if (it / m == it % m) 1e-9 else 0.0 }, b.copyOf(m), m) ?: return s2; return s2 - (0 until m).sumOf { x[it] * b[it] } }   // m = 3：平面、6：2 次曲面
        val flat = left(3); return if (flat < 1e-12) 0.0 else (1 - left(6) / flat).coerceIn(0.0, 1.0)
    }
    /** 点 x と三角形（頂点の位置の番号 a, b, c）の距離の 2 乗 */
    internal fun triDist2(x: DoubleArray, p: FloatArray, a: Int, b: Int, c: Int): Double {
        fun v(i: Int) = DoubleArray(3) { p[i + it].toDouble() }
        val A = v(a); val B = v(b); val C = v(c); val ab = sub(B, A); val ac = sub(C, A); val ap = sub(x, A); val n = ScanSurf.crossD(ab, ac); val nn = dot(n, n)
        if (nn > 1e-20) { val g = dot(ScanSurf.crossD(ab, ap), n) / nn; val h = dot(ScanSurf.crossD(ap, ac), n) / nn; if (g >= 0 && h >= 0 && g + h <= 1) return dot(ap, n).let { it * it / nn } }
        fun seg(s: DoubleArray, t: DoubleArray): Double { val d = sub(t, s); val w = (dot(sub(x, s), d) / (dot(d, d) + 1e-18)).coerceIn(0.0, 1.0); return (0..2).sumOf { (s[it] + w * d[it] - x[it]).let { q -> q * q } } }
        return minOf(seg(A, B), seg(B, C), seg(C, A)) }

    /** 面積の重みの主成分で平面（三角形の頂点と重心） */
    private fun fit(ts: IntArray, F: IntArray, p: FloatArray, ta: DoubleArray): DoubleArray? {
        if (ts.isEmpty()) return null
        var w = 0.0; val c = DoubleArray(3)
        for (t in ts) for (j in 0..2) { val v = F[t * 3 + j]; for (k in 0..2) c[k] += p[v * 3 + k] * ta[t]; w += ta[t] }
        if (w <= 0) return null
        for (k in 0..2) c[k] /= w
        val C = DoubleArray(9)
        for (t in ts) for (j in 0..2) { val v = F[t * 3 + j]
            val d = DoubleArray(3) { p[v * 3 + it] - c[it] }
            for (a in 0..2) for (b in 0..2) C[a * 3 + b] += d[a] * d[b] * ta[t] }
        val n = smallestEig(C)
        // 三角形の法線と同じ向きに
        var sx = 0.0; for (t in ts) { val a = F[t * 3]; val b = F[t * 3 + 1]; val cc = F[t * 3 + 2]
            val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[cc * 3] - p[a * 3]; val vy = p[cc * 3 + 1] - p[a * 3 + 1]; val vz = p[cc * 3 + 2] - p[a * 3 + 2]
            sx += (uy * vz - uz * vy) * n[0] + (uz * vx - ux * vz) * n[1] + (ux * vy - uy * vx) * n[2] }
        if (sx < 0) for (k in 0..2) n[k] = -n[k]
        return doubleArrayOf(n[0], n[1], n[2], -(n[0] * c[0] + n[1] * c[1] + n[2] * c[2]))
    }

    /** 外れに強い当てはめ：重み 面積 / max(|距離|, 2 mm) で 6 回やり直す */
    private fun robustFit(ts: IntArray, F: IntArray, p: FloatArray, ta: DoubleArray): DoubleArray? {
        var pl = fit(ts, F, p, ta) ?: return null
        repeat(6) {
            val w = DoubleArray(ta.size)
            for (t in ts) { var md = 0.0; for (j in 0..2) { val v = F[t * 3 + j]; md += abs(p[v * 3] * pl[0] + p[v * 3 + 1] * pl[1] + p[v * 3 + 2] * pl[2] + pl[3]) / 3 }
                w[t] = ta[t] / maxOf(md, 0.002) }
            pl = fit(ts, F, p, w) ?: return pl
        }
        return pl
    }

    private fun rms(ts: IntArray, F: IntArray, p: FloatArray, pl: DoubleArray): Double {
        var s = 0.0; var n = 0
        for (t in ts) for (j in 0..2) { val v = F[t * 3 + j]; val d = p[v * 3] * pl[0] + p[v * 3 + 1] * pl[1] + p[v * 3 + 2] * pl[2] + pl[3]; s += d * d; n++ }
        return if (n == 0) 0.0 else sqrt(s / n)
    }

    /** 3×3 対称行列の最小固有値の固有ベクトル（逆反復） */
    private fun smallestEig(C: DoubleArray): DoubleArray {
        val tr = C[0] + C[4] + C[8]
        val M = DoubleArray(9) { C[it] + (if (it % 4 == 0) 1e-12 + tr * 1e-9 else 0.0) }
        var x = doubleArrayOf(0.577, 0.577, 0.577)
        repeat(30) {
            val y = solve3(M, x) ?: return x
            val l = sqrt(y[0] * y[0] + y[1] * y[1] + y[2] * y[2]); x = doubleArrayOf(y[0] / l, y[1] / l, y[2] / l)
        }
        return x
    }

    private fun solve3(A: DoubleArray, b: DoubleArray): DoubleArray? {
        val det = A[0] * (A[4] * A[8] - A[5] * A[7]) - A[1] * (A[3] * A[8] - A[5] * A[6]) + A[2] * (A[3] * A[7] - A[4] * A[6])
        if (abs(det) < 1e-30) return null
        val x0 = (b[0] * (A[4] * A[8] - A[5] * A[7]) - A[1] * (b[1] * A[8] - A[5] * b[2]) + A[2] * (b[1] * A[7] - A[4] * b[2])) / det
        val x1 = (A[0] * (b[1] * A[8] - A[5] * b[2]) - b[0] * (A[3] * A[8] - A[5] * A[6]) + A[2] * (A[3] * b[2] - b[1] * A[6])) / det
        val x2 = (A[0] * (A[4] * b[2] - b[1] * A[7]) - A[1] * (A[3] * b[2] - b[1] * A[6]) + b[0] * (A[3] * A[7] - A[4] * A[6])) / det
        return doubleArrayOf(x0, x1, x2)
    }

    /** x を平面へ（1 つ）、交線へ（2 つ、角度が開いているとき）、交点へ（3 つ） */
    private fun snap(x: DoubleArray, ps: List<DoubleArray>): DoubleArray? {
        val use = ArrayList<DoubleArray>()
        for (pl in ps) { if (use.all { abs(dot(it, pl)) < 0.9 }) use += pl; if (use.size == 3) break }
        if (use.size >= 3) {
            val A = DoubleArray(9) { use[it / 3][it % 3] }
            solve3(A, doubleArrayOf(-use[0][3], -use[1][3], -use[2][3]))?.let { return it }
        }
        // 最小二乗：x に一番近い、使う平面すべての上の点（2 つまで、ラグランジュの代わりに交互の射影を繰り返す）
        val y = x.copyOf()
        repeat(if (use.size == 1) 1 else 50) { for (pl in use.take(2)) { val d = dot(pl, y) + pl[3]; for (k in 0..2) y[k] -= d * pl[k] } }
        return y
    }
}
