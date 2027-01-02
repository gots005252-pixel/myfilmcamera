package com.myfilmcamera.scan3d

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.119.0：地面が見えている視線で空間を空ける（Android に依存しない）。
 *
 * 深度の取れない所は「見通せない＝中身」として埋まる（ScanField.carve）。手すりと石の間は幅 13 画素ほどで、奥の地面の深度が隣の写真との一致検査で落ち、埋まったままだった。
 * 地面は平面と分かっているので、深さを探さずに確かめられる：
 *  1) 全部の写真を地面へ写し、升ごとの中央値で「地面の見本」を作る（物に隠れた写真は少数なので消える）
 *  2) 写真の画素のまわり 7×7 が、その視線の先の見本と合えば（相関 MIN_NCC 以上）、カメラから地面までは空いている
 *  3) 2 枚以上でそうなった升を空ける。窓が物の縁にかかるので 1 画素内側だけを使う。見つけた円柱（手すりなど）のまわりだけは縁も使い、円柱の写る画素と中は除く
 * 模様のない床では何も起きない
 */
internal object ScanGround {
    const val CELL = 0.004f; const val HALF = 2f; const val MIN_NCC = 0.6; const val R = 3; const val VOTES = 2
    private const val SAMPLES = 30; private const val MIN_SAMPLES = 4; private const val MIN_SLOPE = 0.3f; private const val MIN_VAR = 9.0; private const val CYL_REACH = 0.045; private const val MIN_SEE = 8

    /**
     * v0.124.0：判定できた写真のうち、地面が見えた写真の割合の下限（円柱のまわり以外）。2 枚だけで空けると、机の色に似たリンゴの底や縁を 4.7 万升も削った。
     * 円柱のまわりの狭いすき間は、見通せる写真がもともと少ないので枚数だけで決める（割合にすると水飲み場の手すりのすき間が埋まった）
     */
    const val SHARE = 0.2
    /** 地面 y = a·x + b·z + c。pts：調整の 3D 点（x, y, z の並び）。近くの点が少なければ水平 */
    fun plane(pts: FloatArray?, center: FloatArray, floorY: Float, scale: Double = 0.006): DoubleArray {
        val flat = doubleArrayOf(0.0, 0.0, floorY.toDouble()); if (pts == null) return flat
        val id = (0 until pts.size / 3).filter { abs(pts[it * 3 + 1] - floorY) < 0.06f && abs(pts[it * 3] - center[0]) < HALF && abs(pts[it * 3 + 2] - center[2]) < HALF }; if (id.size < 200) return flat
        var p = flat; repeat(20) { val H = DoubleArray(9); val g = DoubleArray(3)
            for (i in id) { val v = doubleArrayOf(pts[i * 3].toDouble(), pts[i * 3 + 2].toDouble(), 1.0); val y = pts[i * 3 + 1].toDouble(); val e = (y - p[0] * v[0] - p[1] * v[1] - p[2]) / scale; val w = 1 / (1 + e * e); for (r in 0..2) { g[r] += w * v[r] * y; for (c in 0..2) H[r * 3 + c] += w * v[r] * v[c] } }
            p = ScanBA.solve(H, g, 3) ?: return flat }
        return if (abs(p[0]) < 0.1 && abs(p[1]) < 0.1) p else flat
    }

    /** 直す傾きの下限 [°]、平らな面とみなす厚み [m] と割合 */
    const val LEVEL_MIN_DEG = 0.5; private const val LEVEL_BAND = 0.003; private const val LEVEL_SHARE = 0.6
    /**
     * v0.124.0：机の面が ARCore の水平から傾いていれば、水平にする回転（行優先 3×3）と回転の中心を返す。床・底・輪郭の処理はどれも床を水平とみなすため
     * （リンゴ 12-27 の記録：3.0° の傾きで床を 7 mm 低く見て、底が欠けた）。砂利や屋外の地面のように厚みのある面は、本当の傾きかもしれないので直さない
     */
    fun level(pts: FloatArray, center: FloatArray, size: Float, floorY: Float, log: StringBuilder): Pair<FloatArray, FloatArray>? {
        val r2 = 4 * size * size; val id = (0 until pts.size / 3).filter { val x = pts[it * 3] - center[0]; val z = pts[it * 3 + 2] - center[2]; x * x + z * z < r2 }; val near = FloatArray(id.size * 3) { pts[id[it / 3] * 3 + it % 3] }
        fun off(q: DoubleArray, i: Int) = near[i * 3 + 1] - q[0] * near[i * 3] - q[1] * near[i * 3 + 2] - q[2]
        val m = near.size / 3
        fun on(q: DoubleArray) = (0 until m).count { abs(off(q, it)) < LEVEL_BAND }
        var p = plane(near, center, floorY); val b = (0 until m).count { abs(off(p, it)) < 0.03 }; var a = on(p)
        layers((0 until m).filter { abs(near[it * 3 + 1] - floorY) < 0.06f }.let { k -> FloatArray(k.size * 3) { near[k[it / 3] * 3 + it % 3] } }, center)?.let { (q, n0, n1) -> if (n0 + n1 > LEVEL_SHARE * b) { p = q; a = n0 + n1; log.append("床と敷物の 2 段（点 $n0・$n1）\n") } }
        val deg = Math.toDegrees(Math.atan(Math.hypot(p[0], p[1]))); val ok = deg >= LEVEL_MIN_DEG && a > LEVEL_SHARE * b
        log.append("床の傾き %.2f° 厚み ±3 mm に入る点 %.0f%% → %s\n".format(deg, 100.0 * a / max(1, b), if (ok) "水平に直す" else "そのまま")); if (!ok) return null
        // 法線 n を真上へ回す：軸 n×y、角度 deg
        val n = ScanSurf.unit(doubleArrayOf(-p[0], 1.0, -p[1])); val s = sqrt(n[0] * n[0] + n[2] * n[2]); val g = Math.atan2(s, n[1]); val R = ScanBA.rodrigues(-n[2] / s * g, 0.0, n[0] / s * g)
        return FloatArray(9) { R[it].toFloat() } to floatArrayOf(center[0], (p[0] * center[0] + p[1] * center[2] + p[2]).toFloat(), center[2])
    }
    /**
     * v0.139.0：床と、その上に敷かれた物（マットなど）の 2 段。床の面と、床・敷物の点の数。2 段でなければ null。
     * まとめて 1 つの面を合わせると、傾いた世界では床とマットを斜めに渡る面になった（生け花 095333）。無作為抽出で多い方を決め、そのすぐ下の平行な面を床とする
     */
    private fun layers(q: FloatArray, center: FloatArray): Triple<DoubleArray, Int, Int>? { val all = (0 until q.size / 3).toList(); if (all.size < 200) return null; val rnd = java.util.Random(7)
        fun off(p: DoubleArray, i: Int) = q[i * 3 + 1] - p[0] * q[i * 3] - p[1] * q[i * 3 + 2] - p[2]
        fun at(p: DoubleArray) = p[0] * center[0] + p[1] * center[2] + p[2]
        fun best(id: List<Int>, tries: Int, top: DoubleArray?): DoubleArray? { val some = id.shuffled(rnd).take(3000); var b: DoubleArray? = null; var bn = 0
            repeat(tries) { val t = IntArray(3) { id[rnd.nextInt(id.size)] }; val p = ScanBA.solve(DoubleArray(9) { k -> val i = t[k / 3]; when (k % 3) { 0 -> q[i * 3].toDouble(); 1 -> q[i * 3 + 2].toDouble(); else -> 1.0 } }, DoubleArray(3) { q[t[it] * 3 + 1].toDouble() }, 3) ?: return@repeat
                if (p.any { !it.isFinite() } || Math.hypot(p[0], p[1]) > 0.1 || top != null && (Math.hypot(p[0] - top[0], p[1] - top[1]) > PARALLEL || at(top) - at(p) !in ScanFloor.LAYER_MIN_M.toDouble()..ScanFloor.LAYER_MAX_M.toDouble())) return@repeat
                val n = some.count { abs(off(p, it)) < LEVEL_BAND }; if (n > bn) { bn = n; b = p } }
            repeat(10) { val p = b ?: return null; val H = DoubleArray(9); val g = DoubleArray(3); for (i in id) if (abs(off(p, i)) < LEVEL_BAND) { val v = doubleArrayOf(q[i * 3].toDouble(), q[i * 3 + 2].toDouble(), 1.0); for (r in 0..2) { g[r] += v[r] * q[i * 3 + 1]; for (c in 0..2) H[r * 3 + c] += v[r] * v[c] } }; b = ScanBA.solve(H, g, 3) ?: p }
            return b }
        val p = best(all, 600, null) ?: return null; val rest = all.filter { off(p, it) < -0.005 }; if (rest.size < 100) return null; val l = best(rest, 4000, p) ?: return null
        val n1 = all.count { abs(off(p, it)) < LEVEL_BAND }; val n0 = rest.count { abs(off(l, it)) < LEVEL_BAND }; return if (n0 >= ScanFloor.LAYER_SHARE * n1 && at(p) - at(l) > ScanFloor.LAYER_MIN_M) Triple(l, n0, n1) else null }
    private const val PARALLEL = 0.012
    /** 点 x（x, y, z の並び、from から step おき）を、中心 c のまわりに回す */
    fun turn(R: FloatArray, c: FloatArray, x: FloatArray, from: Int = 0, step: Int = 3) = x.copyOf().also { o -> var i = from; while (i + 2 < x.size) { for (r in 0..2) o[i + r] = c[r] + (0..2).sumOf { (R[r * 3 + it] * (x[i + it] - c[it])).toDouble() }.toFloat(); i += step } }
    fun turn(R: FloatArray, c: FloatArray, p: Pose) = Pose(FloatArray(9) { val r = it / 3; val k = it % 3; R[r * 3] * p.r[k] + R[r * 3 + 1] * p.r[3 + k] + R[r * 3 + 2] * p.r[6 + k] }, turn(R, c, p.t))

    /** 写真 1 枚の判定：near＝地面、sure＝まわり 8 画素も地面、tex＝その先の地面に模様があり判定できる */
    private const val BLOCK = 0.025f; private val NB = (2 * HALF / BLOCK).toInt(); private const val MIN_AGREE = 0.4
    /** 地面の区画：その上の、模様のある画素のうち見本と合った割合。机の外や段差（平面でない所）は低い */
    private class Floor(val x0: Float, val z0: Float, val pl: DoubleArray) { val tot = IntArray(NB * NB); val hit = IntArray(NB * NB); fun id(x: Double, z: Double): Int { val u = ((x - x0) / BLOCK).toInt(); val v = ((z - z0) / BLOCK).toInt(); return if (x < x0 || z < z0 || u >= NB || v >= NB) -1 else v * NB + u }
        fun flat(i: Int) = tot[i] >= 400 && hit[i] > MIN_AGREE * tot[i]
        /** カメラ t から点 x を通る視線が地面に着く区画。着かなければ −1 */
        fun beyond(t: FloatArray, x: DoubleArray): Int { val dx = x[0] - t[0]; val dy = x[1] - t[1]; val dz = x[2] - t[2]; val den = dy - pl[0] * dx - pl[1] * dz; if (den > -1e-6) return -1; val k = -(t[1] - pl[0] * t[0] - pl[1] * t[2] - pl[2]) / den; return if (k < 1) -1 else id(t[0] + k * dx, t[2] + k * dz) } }
    private class Look(val w: Int, val h: Int, val k: Intrinsics, val pose: Pose) { val near = java.util.BitSet(w * h); val sure = java.util.BitSet(w * h); val tex = java.util.BitSet(w * h); var hue: ScanHue.Mask? = null
        /** 点の写る画素。写らなければ −1 */
        fun px(x: Float, y: Float, z: Float, c: FloatArray): Int { pose.toCam(x, y, z, c); if (c[2] < 0.05f) return -1; val u = Math.round(k.fx * c[0] / c[2] + k.cx - k.centerOffset); val v = Math.round(k.fy * c[1] / c[2] + k.cy - k.centerOffset); return if (u < 0 || v < 0 || u >= w || v >= h) -1 else v * w + u } }

    /**
     * 地面の証拠。v0.120.0：1 回だけ作り、すき間を空ける処理と、回転体の検査（against・leftover）の両方で使う。
     * 同じ証拠で決めるので、片方が空けた所をもう片方が埋めることがない
     */
    class Seen private constructor(private val looks: List<Look?>, private val floor: Floor, private val threads: Int, private val hueNeed: Double, val log: String) {
        companion object {
            /** load：歪みを除いた写真（960 幅前後） */
            fun of(count: Int, load: (Int) -> ScanImg?, pl: DoubleArray, center: FloatArray, threads: Int, obs: List<FloatArray>? = null, size: Float = 0f, rise: Float = 0f): Seen = pool(threads) { par ->
                val g = (2 * HALF / CELL).toInt(); val x0 = center[0] - HALF; val z0 = center[2] - HALF
                // 1) 見本
                val pick = (0 until min(count, SAMPLES)).map { it * count / min(count, SAMPLES) }
                val lay = par(pick) { i -> val o = ByteArray(g * g); load(i as Int)?.let { im -> val c = FloatArray(3); val t = im.pose.t
                    for (v in 0 until g) for (u in 0 until g) { val x = x0 + (u + 0.5f) * CELL; val z = z0 + (v + 0.5f) * CELL; val y = (pl[0] * x + pl[1] * z + pl[2]).toFloat(); val dx = t[0] - x; val dy = t[1] - y; val dz = t[2] - z; if (dy < MIN_SLOPE * sqrt(dx * dx + dy * dy + dz * dz)) continue
                        im.pose.toCam(x, y, z, c); if (c[2] < 0.1f) continue; val a = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val b = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset; if (a < 1 || b < 1 || a > im.w - 2 || b > im.h - 2) continue
                        o[v * g + u] = bi(im.gray, im.w, a, b).toInt().coerceIn(1, 255).toByte() } }; o }.map { it as ByteArray }
                val ref = FloatArray(g * g); val h = IntArray(lay.size); for (q in ref.indices) { var m = 0; for (l in lay) { val v = l[q].toInt() and 255; if (v > 0) h[m++] = v }; if (m >= MIN_SAMPLES) { java.util.Arrays.sort(h, 0, m); ref[q] = h[m / 2].toFloat() } }
                // 2) 写真ごとに地面の画素を決める
                val hue = if (obs == null || System.getProperty("s3d.hue") == "0") null else ScanHue.Model(obs, center, size, pl, rise).takeIf { it.build({ l, f -> par(l) { i -> f(i as Int) } }) { i -> load(i) } }
                val fl = Floor(x0, z0, pl); val looks = par((0 until count).toList()) { i -> load(i as Int)?.let { im -> look(im, ref, g, x0, z0, pl, fl).also { l -> hue?.let { l.hue = it.mask(i, im) } } } }.map { it as Look? }
                Seen(looks, fl, threads, if (hue == null || hue.wrong > ScanHue.MAX_WRONG) 9.0 else (System.getProperty("s3d.hshare")?.toDouble() ?: max(ScanHue.SHARE, hue.wrong - ScanHue.STRAY)), "地面の見える視線：見本 %.2f 平らな区画 %.2f 地面の画素 %.0f/枚\n".format(ref.count { it > 0 }.toFloat() / ref.size, fl.tot.indices.count { fl.flat(it) }.toFloat() / max(1, fl.tot.count { it >= 400 }), looks.sumOf { (it?.near?.cardinality() ?: 0).toDouble() } / max(1, count)) + (if (hue == null) "" else "床の色の見分け：床の画素 %.0f/枚 物の点の誤り %.0f%%%s\n".format(looks.sumOf { (it?.hue?.see?.cardinality() ?: 0).toDouble() } / max(1, count), 100 * hue.wrong, if (hue.wrong > ScanHue.MAX_WRONG) " → 使わない" else ""))) }
            private fun <T> pool(threads: Int, f: ((List<Any>, (Any) -> Any?) -> List<Any?>) -> T): T { val p = Executors.newFixedThreadPool(max(1, threads)); try { return f { l, g -> l.map { i -> p.submit(Callable { g(i) }) }.map { it.get() } } } finally { p.shutdownNow() } }
        }

        /**
         * occ（0 以外＝中身）の升のうち、空いていると分かったものを 0 にする。戻り値は空けた升の番号。
         * cyls：見つけた円柱（まわりは縁の画素も使い、写る画素と中は除く）。keep：確かな部品の中（回転体）なら true。削らない
         */
        fun clear(occ: ByteArray, lo: IntArray, n: IntArray, voxel: Float, cyls: List<ScanCylinder.Cyl>, keep: ((DoubleArray) -> Boolean)?, out: StringBuilder): IntArray = pool(threads) { par ->
            val nx = n[0]; val ny = n[1]; val ids = IntArray(occ.count { it.toInt() != 0 }); var m = 0; for (q in occ.indices) if (occ[q].toInt() != 0) ids[m++] = q
            // 升と部品：1＝円柱のまわり、2＝部品の中
            val zone = ByteArray(ids.size); if (cyls.isNotEmpty() || keep != null) for (q in ids.indices) { val p = at(ids[q], nx, ny, lo, voxel); if (keep != null && keep(p)) { zone[q] = 2; continue }
                for (cy in cyls) { val w = DoubleArray(3) { p[it] - cy.o[it] }; val t = (0..2).sumOf { w[it] * cy.d[it] }; if (t < cy.lo || t > cy.hi) continue; val r = sqrt(max(0.0, w.sumOf { it * it } - t * t)); if (r < cy.r + 0.3 * voxel) zone[q] = 2 else if (r < cy.r + CYL_REACH && zone[q].toInt() == 0) zone[q] = 1 } }
            val votes = ByteArray(ids.size); val seen = ByteArray(ids.size); val hv = ByteArray(ids.size); val hs = ByteArray(ids.size)   // 地面が見えた写真と、地面かどうか判定できた写真の数
            par(looks.filterNotNull()) { l -> val im = l as Look; val c = FloatArray(3); val hit = IntArrayList(); val can = IntArrayList(); val hh = IntArrayList(); val hc = IntArrayList(); val ex = cover(im, cyls)
                for (q in ids.indices) { val id = ids[q]; if (zone[q].toInt() == 2) continue; val i = im.px((id % nx + lo[0]) * voxel, (id / nx % ny + lo[1]) * voxel, (id / (nx * ny) + lo[2]) * voxel, c); if (i < 0 || ex != null && ex[i]) continue
                    im.hue?.let { if (it.can[i]) { hc.add(q); if (it.see[i]) hh.add(q) } }
                    if (im.tex[i]) can.add(q); if (if (zone[q].toInt() == 1) im.near[i] else im.sure[i]) hit.add(q) }
                synchronized(votes) { for (k in 0 until can.size) if (seen[can[k]] < 100) seen[can[k]]++; for (k in 0 until hit.size) if (votes[hit[k]] < 100) votes[hit[k]]++; for (k in 0 until hc.size) if (hs[hc[k]] < 100) hs[hc[k]]++; for (k in 0 until hh.size) if (hv[hh[k]] < 100) hv[hh[k]]++ } }
            val cut = IntArrayList(); var near = 0; for (q in ids.indices) if (votes[q] >= VOTES && (zone[q].toInt() == 1 || votes[q] >= SHARE * seen[q]) || hv[q] >= ScanHue.VOTES && hv[q] >= hueNeed * hs[q]) { occ[ids[q]] = 0; cut.add(ids[q]); if (zone[q].toInt() == 1) near++ }
            out.append("空けた升 ${cut.size}（円柱のまわり $near）/ ${ids.size}\n"); IntArray(cut.size) { cut[it] } }

        /** 積み上げの面の内側のうち、空いていると分かった升を外側にする（輪郭の交わりを使わないとき。枝・葉の間に張った床の色の膜を外す） */
        fun clear(t: Tsdf, cyls: List<ScanCylinder.Cyl>, keep: ((DoubleArray) -> Boolean)?, out: StringBuilder) { val n = IntArray(3) { t.hi[it] - t.lo[it] + 1 }; val occ = ByteArray(n[0] * n[1] * n[2])
            fun each(f: (Int, Tsdf.Block, Int) -> Unit) { for (q in occ.indices) { val x = q % n[0] + t.lo[0]; val y = q / n[0] % n[1] + t.lo[1]; val z = q / (n[0] * n[1]) + t.lo[2]; t.find(x, y, z)?.let { f(q, it, t.local(x, y, z)) } } }
            each { q, b, l -> if (b.weight[l] > 0f && b.dist[l] <= 0f) occ[q] = 1 }; val cut = java.util.BitSet(); clear(occ, t.lo, n, t.voxel, cyls, keep, out).forEach { cut.set(it) }; if (!cut.isEmpty) each { q, b, l -> if (cut[q]) b.dist[l] = 0.7f } }

        /** 部品の中の点を通る視線のうち、地面が見えているものの割合。本物なら 0 に近い */
        fun against(p: List<DoubleArray>): Double { var a = 0; var b = 0; val c = FloatArray(3); for (l in looks) if (l != null) for (q in p) { val i = l.px(q[0].toFloat(), q[1].toFloat(), q[2].toFloat(), c); if (i >= 0 && l.tex[i] && floor.beyond(l.pose.t, q).let { it >= 0 && floor.flat(it) }) { b++; if (l.sure[i]) a++ } }; return if (b == 0) 0.0 else a.toDouble() / b }

        /** 箱の中で、見いだした部品の外にあり（known が false）、どの写真でも地面の見えない、いちばん大きな塊の体積 [cm3] */
        fun leftover(center: FloatArray, size: Float, floorY: Float, known: (DoubleArray) -> Boolean): Double = pool(threads) { par ->
            val c = max(0.003f, size / 60); val m = (size / c).toInt(); val n = m * m * m; val y0 = floorY + 0.01f; fun p(i: Int) = doubleArrayOf((center[0] - size / 2 + (i % m + 0.5f) * c).toDouble(), (y0 + (i / m % m + 0.5f) * c).toDouble(), (center[2] - size / 2 + (i / (m * m) + 0.5f) * c).toDouble())
            val top = center[1] + size / 2; val own = IntArrayList(); val pt = Array(n) { i -> p(i).takeIf { it[1] < top && !(known(it).also { k -> if (k) own.add(i) }) } }; val see = IntArray(n); val free = IntArray(n)
            par(looks.filterNotNull()) { l -> val im = l as Look; val q = FloatArray(3); val a = java.util.BitSet(n); val b = java.util.BitSet(n)
                // 分かっている部品の写る所は、その手前や奥の升について何も言えない（物の真上など）
                val hid = java.util.BitSet(im.w * im.h); for (j in 0 until own.size) { val x = p(own[j]); val k = im.px(x[0].toFloat(), x[1].toFloat(), x[2].toFloat(), q); if (k < 0) continue; val d = (im.k.fx * c / q[2] * 0.6f).toInt() + 1; val u = k % im.w; val v = k / im.w; for (yy in max(0, v - d)..min(im.h - 1, v + d)) hid.set(yy * im.w + max(0, u - d), yy * im.w + min(im.w - 1, u + d) + 1) }
                for (i in 0 until n) { val x = pt[i] ?: continue; val k = im.px(x[0].toFloat(), x[1].toFloat(), x[2].toFloat(), q); if (k >= 0 && !hid[k] && im.tex[k] && floor.beyond(im.pose.t, x).let { it >= 0 && floor.flat(it) }) { a.set(i); if (im.near[k]) b.set(i) } }
                synchronized(see) { for (i in 0 until n) { if (a[i]) see[i]++; if (b[i]) free[i]++ } } }
            val on = BooleanArray(n) { pt[it] != null && see[it] >= MIN_SEE && free[it] < VOTES }; var best = 0; val st = IntArrayList()
            for (s in 0 until n) if (on[s]) { on[s] = false; st.add(s); var h = 0; while (h < st.size) { val i = st[h++]; val x = i % m; val y = i / m % m; val z = i / (m * m); fun v(j: Int) { if (on[j]) { on[j] = false; st.add(j) } }
                if (x > 0) v(i - 1); if (x < m - 1) v(i + 1); if (y > 0) v(i - m); if (y < m - 1) v(i + m); if (z > 0) v(i - m * m); if (z < m - 1) v(i + m * m) }; best = max(best, h); st.clear() }
            best * (c * 100.0) * (c * 100.0) * (c * 100.0) }
    }

    private fun look(im: ScanImg, ref: FloatArray, g: Int, x0: Float, z0: Float, pl: DoubleArray, fl: Floor): Look {
        val w = im.w; val h = im.h; val N = w * h; val s = FloatArray(N); val ok = FloatArray(N); val r = im.pose.r; val t = im.pose.t; val bk = IntArray(N) { -1 }; val hh = t[1] - pl[0] * t[0] - pl[1] * t[2] - pl[2]
        for (y in 0 until h) for (x in 0 until w) { val a = (x + im.k.centerOffset - im.k.cx) / im.k.fx; val b = (y + im.k.centerOffset - im.k.cy) / im.k.fy; val dx = r[0] * a + r[1] * b + r[2]; val dy = r[3] * a + r[4] * b + r[5]; val dz = r[6] * a + r[7] * b + r[8]
            val den = dy - pl[0] * dx - pl[1] * dz; if (den > -1e-3) continue; val k = (-hh / den).toFloat(); if (k < 0) continue
            val u = (t[0] + k * dx - x0) / CELL - 0.5f; val v = (t[2] + k * dz - z0) / CELL - 0.5f; if (u < 0 || v < 0 || u >= g - 1 || v >= g - 1) continue; val q = v.toInt() * g + u.toInt(); if (ref[q] == 0f || ref[q + 1] == 0f || ref[q + g] == 0f || ref[q + g + 1] == 0f) continue
            s[y * w + x] = bi(ref, g, u, v); ok[y * w + x] = 1f; bk[y * w + x] = fl.id((t[0] + k * dx).toDouble(), (t[2] + k * dz).toDouble()) }
        val W1 = w + 1; val sz = W1 * (h + 1); fun sum(f: (Int) -> Float) = DoubleArray(sz).also { ScanImg.integral(FloatArray(N) { f(it) }, w, h, it) }
        val A = ((2 * R + 1) * (2 * R + 1)).toDouble(); val i1 = sum { im.gray[it] }; val i2 = sum { im.gray[it] * im.gray[it] }; val s1 = sum { s[it] }; val s2 = sum { s[it] * s[it] }; val c1 = sum { s[it] * im.gray[it] }; val o1 = sum { ok[it] }; val g0 = ByteArray(N); val l = Look(w, h, im.k, im.pose)
        for (y in R until h - R) for (x in R until w - R) { if (ScanImg.box(o1, W1, x, y, R) < A - 0.5) continue; val a = ScanImg.box(i1, W1, x, y, R); val b = ScanImg.box(s1, W1, x, y, R); val va = ScanImg.box(i2, W1, x, y, R) - a * a / A; val vb = ScanImg.box(s2, W1, x, y, R) - b * b / A; if (vb < MIN_VAR * A) continue; l.tex.set(y * w + x); if (va < MIN_VAR * A) continue
            if ((ScanImg.box(c1, W1, x, y, R) - a * b / A) / sqrt(va * vb) >= MIN_NCC) g0[y * w + x] = 1 }
        for (y in 1 until h - 1) for (x in 1 until w - 1) { val i = y * w + x; if (g0[i].toInt() == 0) continue; l.near.set(i); if (g0[i - 1] + g0[i + 1] + g0[i - w] + g0[i + w] + g0[i - w - 1] + g0[i - w + 1] + g0[i + w - 1] + g0[i + w + 1] == 8) l.sure.set(i) }
        val tot = IntArray(NB * NB); val hit = IntArray(NB * NB); var i = l.tex.nextSetBit(0); while (i >= 0) { val b = bk[i]; if (b >= 0) { tot[b]++; if (g0[i].toInt() == 1) hit[b]++ }; i = l.tex.nextSetBit(i + 1) }
        synchronized(fl) { for (b in tot.indices) { fl.tot[b] += tot[b]; fl.hit[b] += hit[b] } }; return l
    }
    /** 円柱の写る画素（縁 1 画素も）。そこは地面ではない */
    private fun cover(im: Look, cyls: List<ScanCylinder.Cyl>): java.util.BitSet? { if (cyls.isEmpty()) return null
        val w = im.w; val h = im.h; val t = im.pose.t; val out = java.util.BitSet(w * h); val q = FloatArray(3)
        for (cy in cyls) { val o = DoubleArray(3) { t[it] - cy.o[it] }; val nn = ScanSurf.unit(ScanSurf.crossD(cy.d, o)); val p = FloatArray(8); var front = true
            for ((k, e) in arrayOf(cy.lo to -1, cy.hi to -1, cy.hi to 1, cy.lo to 1).withIndex()) { val m = cy.at(e.first); im.pose.toCam((m[0] + e.second * cy.r * nn[0]).toFloat(), (m[1] + e.second * cy.r * nn[1]).toFloat(), (m[2] + e.second * cy.r * nn[2]).toFloat(), q); if (q[2] < 0.1f) { front = false; break }; p[k * 2] = im.k.fx * q[0] / q[2] + im.k.cx - im.k.centerOffset; p[k * 2 + 1] = im.k.fy * q[1] / q[2] + im.k.cy - im.k.centerOffset }
            if (!front) continue; val f = ScanEdgeHull.fillPoly(p, w, h); for (y in 1 until h - 1) for (x in 1 until w - 1) if (f[y * w + x].toInt() != 0) for (dy in -1..1) for (dx in -1..1) out.set((y + dy) * w + x + dx) }
        return out }
    private fun at(id: Int, nx: Int, ny: Int, lo: IntArray, v: Float) = doubleArrayOf((id % nx + lo[0]) * v.toDouble(), (id / nx % ny + lo[1]) * v.toDouble(), (id / (nx * ny) + lo[2]) * v.toDouble())
    private fun bi(a: FloatArray, w: Int, x: Float, y: Float): Float { val i = x.toInt(); val j = y.toInt(); val u = x - i; val v = y - j; val q = j * w + i; return (a[q] * (1 - u) + a[q + 1] * u) * (1 - v) + (a[q + w] * (1 - u) + a[q + w + 1] * u) * v }
}
