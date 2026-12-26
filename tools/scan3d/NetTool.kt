package com.myfilmcamera.scan3d
import java.io.*
/** 網（ScanNet）の重みの試験：無作為の跳びを入れ、直した位置と基準の姿勢（poses.txt）の差を比べる。<Scan_dir> <feat.bin> <基準のフォルダ> <組の保存先> [回数]。feat.bin は PairTool が作る */
object NetTool { 
    private fun get(o: Any, f: String): Any = o.javaClass.getDeclaredField(f).let { it.isAccessible = true; it.get(o) }
    @JvmStatic fun main(a: Array<String>) {
        val o = ObjectInputStream(BufferedInputStream(FileInputStream(a[1]), 1 shl 20)).use { it.readObject() }
        @Suppress("UNCHECKED_CAST") fun fl(f: String) = get(o, f) as List<FloatArray>
        @Suppress("UNCHECKED_CAST") val names = get(o, "names") as List<String>; val kp = fl("kp"); val des = fl("des"); val wh = get(o, "wh") as IntArray; val rot = fl("rot"); val pos = fl("pos"); val k = get(o, "k") as DoubleArray; val n = kp.size
        val pf = File(a[3]); if (!pf.exists()) { val fr = ScanMatch.matchFree(List(n) { ScanMatch.Features(kp[it], des[it], wh[0], wh[1]) }, ScanBA.selectPairs(rot), 2); ObjectOutputStream(FileOutputStream(pf)).use { w -> w.writeObject(ArrayList(fr.map { arrayListOf<Any>(it.a, it.b, it.m) })) } }
        @Suppress("UNCHECKED_CAST") val fr = (ObjectInputStream(FileInputStream(pf)).use { it.readObject() } as List<List<Any>>).map { ScanBA.Pair(it[0] as Int, it[1] as Int, it[2] as IntArray) }
        val L = File(a[2], "poses.txt").readLines(); val K = L.last().split(" ").drop(1).map { it.toDouble() }; val by = L.dropLast(1).associate { l -> val f = l.split(" "); f[0] to FloatArray(12) { f[1 + it].toFloat() } }
        val Rr = names.map { by[it]!!.copyOfRange(0, 9) }; val Pr = names.map { by[it]!!.copyOfRange(9, 12) }
        println("写真 $n 組 ${fr.size}"); stat(kp, fr, Rr, Pr, K, rot, pos)
        val rnd = java.util.Random(101); val T = a[4].toInt(); val sc = List(T) { val back = rnd.nextInt(3) > 0; val len = if (back) 6 + rnd.nextInt(n / 3) else n; val s = n / 6 + 2 + rnd.nextInt(n * 2 / 3); val mag = 0.02 * Math.pow(20.0, rnd.nextDouble()); val th = rnd.nextDouble() * 2 * Math.PI; doubleArrayOf(s.toDouble(), minOf(n, s + len).toDouble(), mag, th, rnd.nextGaussian() * 0.3, Math.toRadians(rnd.nextGaussian() * 1.5)) }
        for (m in listOf("ARCore のまま", "区間だけ", "網平均")) {
            val all = ArrayList<Double>(); val big = ArrayList<Double>(); var base = ""; val t0 = System.nanoTime(); val per = ArrayList<Double>()
            for (q in -1 until T) { val R = rot.map { it.copyOf() }.toMutableList(); val P = pos.map { it.copyOf() }.toMutableList()
                if (q >= 0) { val z = sc[q]; val s = z[0].toInt(); val e = z[1].toInt(); val c = Math.cos(z[5]); val si = Math.sin(z[5]); val m0 = P[s].copyOf(); for (i in s until e) { val r = rot[i]; R[i] = FloatArray(9) { val w = it % 3; when (it / 3) { 0 -> c * r[w] + si * r[6 + w]; 1 -> r[3 + w].toDouble(); else -> -si * r[w] + c * r[6 + w] }.toFloat() }
                    val x = (P[i][0] - m0[0]).toDouble(); val w = (P[i][2] - m0[2]).toDouble(); P[i] = floatArrayOf((m0[0] + c * x + si * w + z[2] * Math.cos(z[3])).toFloat(), (P[i][1] + z[2] * z[4]).toFloat(), (m0[2] - si * x + c * w + z[2] * Math.sin(z[3])).toFloat()) } }
                val lg = StringBuilder(); val o1 = if (m == "ARCore のまま") null else ScanNet.fix(kp, fr, R, P, k, lg); val out = if (m != "網平均") o1 else ScanNet.adjust(kp, fr, R, P, o1?.rot ?: R, o1?.pos ?: P, k, lg) ?: o1; val e = err(out?.pos ?: P, Pr); if (q < 0 && m == "網平均") println(lg.lines().filter { "網平均" in it }.joinToString())
                if (q < 0) { val s = e.sorted(); base = "そのまま 中央 %.1f 9割 %.1f 最大 %.1f".format(s[n / 2], s[n * 9 / 10], s.last()); continue }
                all += e.toList(); per += e.sorted()[n * 9 / 10]; for (i in sc[q][0].toInt() until sc[q][1].toInt()) big += e[i] }
            all.sort(); big.sort(); per.sort(); println("%-14s %s | 跳び $T 回：全写真 中央 %.1f 9割 %.1f  跳んだ写真 中央 %.1f 9割 %.1f  20mm超 %.1f%% 50mm超 %.1f%%  回ごとの9割の中央 %.1f  %.2f s/回".format(m, base, all[all.size / 2], all[all.size * 9 / 10], big[big.size / 2], big[big.size * 9 / 10], 100.0 * all.count { it > 20 } / all.size, 100.0 * all.count { it > 50 } / all.size, per[per.size / 2], (System.nanoTime() - t0) / 1e9 / (T + 1))) }
    }
    /** 鉛直まわりの向きと移動を、外れに強く合わせてからの差 [mm] */
    private fun err(P: List<FloatArray>, Q: List<FloatArray>): DoubleArray { val n = P.size; val w = DoubleArray(n) { 1.0 }; var e = DoubleArray(n)
        // 外れに引かれないよう、連続する 12 枚ずつの当てはめから、いちばん中央値の小さい物で始める
        fun fit(): DoubleArray { val s = w.sum(); val a = DoubleArray(3) { q -> (0 until n).sumOf { w[it] * P[it][q] } / s }; val b = DoubleArray(3) { q -> (0 until n).sumOf { w[it] * Q[it][q] } / s }; var x = 0.0; var y = 0.0
            for (i in 0 until n) { val px = P[i][0] - a[0]; val pz = P[i][2] - a[2]; val qx = Q[i][0] - b[0]; val qz = Q[i][2] - b[2]; x += w[i] * (px * qx + pz * qz); y += w[i] * (pz * qx - px * qz) }; val t = Math.atan2(y, x); val c = Math.cos(t); val d = Math.sin(t)
            return DoubleArray(n) { i -> val px = P[i][0] - a[0]; val pz = P[i][2] - a[2]; val u = c * px + d * pz + b[0] - Q[i][0]; val v = P[i][1] - a[1] + b[1] - Q[i][1]; val z = -d * px + c * pz + b[2] - Q[i][2]; 1000 * Math.sqrt(u * u + v * v + z * z) } }
        var bm = 1e9; var bw = w.copyOf(); for (s in 0..n - 12 step 6) { for (i in 0 until n) w[i] = if (i in s until s + 12) 1.0 else 1e-6; val m = fit().sorted()[n / 2]; if (m < bm) { bm = m; bw = w.copyOf() } }; bw.copyInto(w)
        repeat(25) { e = fit(); val s = maxOf(5.0, e.sorted()[n / 2]); for (i in 0 until n) w[i] = 1 / (1 + (e[i] / s) * (e[i] / s)).let { it * it } }; return e }
    /** 前提の確認：基準の姿勢での食い違いを、距離ごとに mm と画素で */
    private fun stat(kp: List<FloatArray>, fr: List<ScanBA.Pair>, R: List<FloatArray>, P: List<FloatArray>, K: List<Double>, r0: List<FloatArray>, p0: List<FloatArray>) {
        fun ray(i: Int, f: Int): DoubleArray { val x = (kp[i][f * 2] - K[2]) / K[0]; val y = (kp[i][f * 2 + 1] - K[3]) / K[1]; var u = x; var v = y; repeat(8) { val q = u * u + v * v; val d = 1 + K[4] * q + K[5] * q * q; u = x / d; v = y / d }; return ScanSurf.unit(DoubleArray(3) { R[i][it * 3] * u + R[i][it * 3 + 1] * v + R[i][it * 3 + 2] }) }
        val b = Array(8) { ArrayList<Double>() }; val g = Array(8) { ArrayList<Double>() }; val lim = doubleArrayOf(0.4, 0.6, 0.8, 1.1, 1.5, 2.2, 3.5, 99.0)
        for (p in fr) for (q in 0 until p.m.size / 2) { val a = ray(p.a, p.m[q * 2]); val c = ray(p.b, p.m[q * 2 + 1]); val d = DoubleArray(3) { (P[p.b][it] - P[p.a][it]).toDouble() }; val nn = ScanSurf.crossD(a, c); val l2 = nn.sumOf { it * it }; if (l2 < 2.5e-3) continue
            val x = ScanSurf.crossD(d, c); val y = ScanSurf.crossD(d, a); val za = (0..2).sumOf { x[it] * nn[it] } / l2; val zb = (0..2).sumOf { y[it] * nn[it] } / l2; if (za < 0.1 || zb < 0.1) continue
            val e = Math.abs((0..2).sumOf { d[it] * nn[it] }) / Math.sqrt(l2); val z = Math.sqrt(za * za + zb * zb); val px = e / z * K[0]; if (px > 12) continue; val h = lim.indexOfFirst { z / Math.sqrt(2.0) < it }; b[h] += e * 1000; g[h] += px }
        for (h in b.indices) if (b[h].size > 50) { b[h].sort(); g[h].sort(); println("  距離 〜%.1f m：%6d 本 食い違い 中央 %.2f mm（%.2f 画素）".format(lim[h], b[h].size, b[h][b[h].size / 2], g[h][g[h].size / 2])) }
    }
}
