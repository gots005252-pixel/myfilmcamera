package com.myfilmcamera.scan3d
import java.io.File
/**
 * 点検の数え上げ：撮影位置（上位）を決めたあと、記述子だけの照合（下位。姿勢で絞っていないので独立）が、その位置と食い違う組・写真を数える。
 *   InspectToolKt <Scan_dir> <out_dir>
 * 組の食い違い＝エピポーラ線からの距離の中央値［作業の幅の px］。「2枚だけ」は撮影位置の計算に使っていない点だけで測った値
 */
fun main(a: Array<String>) {
    class Stop : RuntimeException()
    var fs: List<ScanMatch.Features> = emptyList(); var r0: List<FloatArray> = emptyList(); var p0: List<FloatArray> = emptyList(); var k0 = DoubleArray(4); var used: List<Int> = emptyList()
    ScanFinish.featHook = { u, f, r, p, k -> used = u; fs = f; r0 = r; p0 = p; k0 = k; throw Stop() }
    val t0 = System.nanoTime(); fun s() = "%.0f s".format((System.nanoTime() - t0) / 1e9)
    try { Class.forName("com.myfilmcamera.scan3d.HarnessKt").getMethod("main", Array<String>::class.java).invoke(null, a) } catch (e: java.lang.reflect.InvocationTargetException) { if (e.targetException !is Stop) throw e.targetException }
    val n = fs.size; val js = File(a[0], "scan.json").readText(); val box = nums(Regex("\"box\":\\s*\\{[^}]*\\}").find(js)!!.value); val c = floatArrayOf(box[0], box[1], box[2])
    println("写真 $n 特徴点 ${s()}"); val kp = fs.map { it.kp }; val log = StringBuilder()
    // ScanFinish.run と同じ順番：網 → 照合 → 調整 → 同時の調整
    val sel = ScanBA.selectPairs(r0); val free = ScanMatch.matchFree(fs, sel, 2); var r = r0; var p = p0
    ScanNet.fix(kp, free, r, p, k0, log)?.let { r = it.rot; p = it.pos }; ScanNet.adjust(kp, free, r0, p0, r, p, k0, log)?.let { r = it.rot; p = it.pos }
    val zr = List(n) { ScanMatch.zRange(r[it], p[it], c, box[3] * 1.3f) }; val linked = free.map { it.a to it.b }.toSet()
    val guided = ScanMatch.match(fs, sel.filter { it !in linked }, r, p, k0, zr, 2) { _, _ -> }
    val b0 = ScanBA.run(kp, guided + free, r, p, k0); val ba = ScanJointBA.run(fs, b0, 2, free); println(ba.log.lines().filter { it.startsWith("joint: obs") || "島" in it || it.startsWith("  写真") }.joinToString("\n")); println("位置の計算まで ${s()}")
    // -Ds3d.dumpin=<file>：手元での試作用に、特徴点（弱い点も）・記述子・位置・点を書き出す
    System.getProperty("s3d.dumpin")?.let { fn -> val more = ScanJointBA.extend(fs, ba, 2, log); java.io.DataOutputStream(java.io.BufferedOutputStream(File(fn).outputStream(), 1 shl 20)).use { w ->
        fun fa(v: FloatArray) { w.writeInt(v.size); val b = java.nio.ByteBuffer.allocate(v.size * 4); b.asFloatBuffer().put(v); w.write(b.array()) }
        w.writeInt(n); fa(floatArrayOf(ba.fx.toFloat(), ba.fy.toFloat(), ba.cx.toFloat(), ba.cy.toFloat(), ba.k1.toFloat(), ba.k2.toFloat()))
        for (i in 0 until n) { w.writeInt(used[i]); fa(r0[i]); fa(p0[i]); fa(ba.rot[i]); fa(ba.pos[i]); fa(kp[i]); fa(fs[i].des); fa(fs[i].weak?.kp ?: FloatArray(0)); fa(fs[i].weak?.des ?: FloatArray(0)); fa(ba.obs3d[i]); fa(more?.second?.get(i) ?: FloatArray(0)) }
        w.writeInt(ScanJointBA.lastPairs.size); for (q in ScanJointBA.lastPairs) { w.writeInt(q.a); w.writeInt(q.b); w.writeInt(q.m.size / 2) } } }
    for ((nm, R, P) in listOf(Triple("網まで", r, p), Triple("同時の調整の後", ba.rot, ba.pos))) report(nm, kp, free, R, P, doubleArrayOf(ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2), ba, used)
}

private fun report(nm: String, kp: List<FloatArray>, free: List<ScanBA.Pair>, R: List<FloatArray>, P: List<FloatArray>, K: DoubleArray, ba: ScanBA.Result, used: List<Int>) {
    val n = kp.size; fun med(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.sorted()[v.size / 2]
    fun norm(i: Int, f: Int): DoubleArray { val x = (kp[i][f * 2] - K[2]) / K[0]; val y = (kp[i][f * 2 + 1] - K[3]) / K[1]; var u = x; var v = y; repeat(8) { val q = u * u + v * v; val d = 1 + K[4] * q + K[5] * q * q; u = x / d; v = y / d }; return doubleArrayOf(u, v, 1.0) }
    // 3 枚以上で使われた点（同じ座標の点を写す写真の数）
    val cnt = HashMap<Triple<Float, Float, Float>, Int>(); for (o in ba.obs3d) for (j in 0 until o.size / 4) cnt.merge(Triple(o[j * 4 + 1], o[j * 4 + 2], o[j * 4 + 3]), 1, Int::plus)
    val long = ba.obs3d.map { o -> (0 until o.size / 4).filter { j -> cnt[Triple(o[j * 4 + 1], o[j * 4 + 2], o[j * 4 + 3])]!! >= 3 }.map { j -> o[j * 4].toInt() }.toSet() }
    class E(val a: Int, val b: Int, val m: Int, val all: Double, val two: Double, val n2: Int)
    val es = free.filter { it.m.size / 2 >= 12 }.mapNotNull { q -> val A = R[q.a]; val B = R[q.b]
        val d = DoubleArray(3) { (P[q.b][it] - P[q.a][it]).toDouble() }; if (d.sumOf { it * it } < 1e-6) return@mapNotNull null
        fun toB(v: DoubleArray) = DoubleArray(3) { k -> B[k] * v[0] + B[3 + k] * v[1] + B[6 + k] * v[2] }   // 世界→b
        fun toA(v: DoubleArray) = DoubleArray(3) { k -> A[k] * v[0] + A[3 + k] * v[1] + A[6 + k] * v[2] }
        fun wr(M: FloatArray, v: DoubleArray) = DoubleArray(3) { M[it * 3] * v[0] + M[it * 3 + 1] * v[1] + M[it * 3 + 2] * v[2] }
        val all = ArrayList<Double>(); val two = ArrayList<Double>()
        for (j in 0 until q.m.size / 2) { val x = norm(q.a, q.m[j * 2]); val y = norm(q.b, q.m[j * 2 + 1])
            val la = toB(ScanSurf.crossD(d, wr(A, x))); val lb = toA(ScanSurf.crossD(d, wr(B, y))); val e = (0..2).sumOf { la[it] * y[it] }
            val px = Math.abs(e) / Math.sqrt(la[0] * la[0] + la[1] * la[1] + lb[0] * lb[0] + lb[1] * lb[1]) * K[0]; all += px   // Sampson
            if (q.m[j * 2] !in long[q.a] && q.m[j * 2 + 1] !in long[q.b]) two += px }
        E(q.a, q.b, all.size, med(all), if (two.size >= 8) med(two) else Double.NaN, two.size) }
    val x = es.map { it.all }.sorted(); val w = es.filter { !it.two.isNaN() }; val y = w.map { it.two }.sorted()
    println("== $nm：組 ${es.size}  食い違い 中央 %.2f 9割 %.2f 最大 %.1f px｜1px超 ${x.count { it > 1 }} 2px超 ${x.count { it > 2 }} 4px超 ${x.count { it > 4 }}".format(x[x.size / 2], x[x.size * 9 / 10], x.last()))
    if (y.isNotEmpty()) println("   使っていない点だけ：組 ${w.size}  中央 %.2f 9割 %.2f｜1px超 ${y.count { it > 1 }} 2px超 ${y.count { it > 2 }} 4px超 ${y.count { it > 4 }}".format(y[y.size / 2], y[y.size * 9 / 10]))
    val per = (0 until n).map { i -> es.filter { it.a == i || it.b == i } }
    val bad = (0 until n).filter { i -> per[i].size >= 2 && per[i].count { it.all > 2 } * 2 > per[i].size }; val few = (0 until n).filter { per[it].size < 2 }
    println("   半分より多くの組が 2px 超の写真 ${bad.size}/$n：" + bad.joinToString(" ") { i -> "${used[i]}(%d/%d %.1f)".format(per[i].count { it.all > 2 }, per[i].size, med(per[i].map { it.all })) } + "｜組が 2 未満で調べられない写真 ${few.size}")
    val obs = ba.obs3d.map { it.size / 4 }; println("   写真ごとの観測の数 最少 ${obs.min()} 中央 ${obs.sorted()[n / 2]}、40 未満 ${obs.count { it < 40 }}")
    val low = (0 until n).filter { obs[it] < 100 || per[it].size < 2 }; if (low.isNotEmpty()) println("   裏づけの弱い写真（番号:観測/特徴点/記述子の組/全部の組）" + low.joinToString(" ") { i -> "${used[i]}:${obs[i]}/${kp[i].size / 2}/${per[i].size}/${ScanJointBA.lastPairs.count { it.a == i || it.b == i }}" })
    es.filter { it.all > 2 }.sortedByDescending { it.all }.take(12).forEach { println("     ${used[it.a]}-${used[it.b]} 一致 ${it.m} 食い違い %.1f px 使っていない点 ${it.n2}（%.1f）".format(it.all, it.two)) }
}
