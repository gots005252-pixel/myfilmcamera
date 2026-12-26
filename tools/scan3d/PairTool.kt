package com.myfilmcamera.scan3d
import java.io.*
/** 写真の組の選び方・探索範囲を試す。1 回目は Harness で特徴点を作って保存し、2 回目からは読むだけ：<Scan_dir> <feat.bin> <out> [方式] */
private class FeatDump(val used: List<Int>, val names: List<String>, val kp: List<FloatArray>, val des: List<FloatArray>, val wkp: List<FloatArray>, val wdes: List<FloatArray>, val wh: IntArray, val rot: List<FloatArray>, val pos: List<FloatArray>, val k: DoubleArray) : Serializable
fun main(a: Array<String>) { val ff = File(a[1])
    if (!ff.exists()) { class Stop : RuntimeException()
        val all = Regex("\\{\"file\":\\s*\"([^\"]+)\"[^}]*?\"R\":").findAll(File(a[0], "scan.json").readText()).map { it.groupValues[1] }.toList()
        ScanFinish.featHook = { u, f, r, p, k -> ObjectOutputStream(BufferedOutputStream(FileOutputStream(ff), 1 shl 20)).use { it.writeObject(FeatDump(ArrayList(u), ArrayList(u.map { all[it] }), ArrayList(f.map { it.kp }), ArrayList(f.map { it.des }), ArrayList(f.map { it.weak?.kp ?: FloatArray(0) }), ArrayList(f.map { it.weak?.des ?: FloatArray(0) }), intArrayOf(f[0].width, f[0].height), ArrayList(r), ArrayList(p), k)) }; throw Stop() }
        File(a[2]).mkdirs(); try { harness(arrayOf(a[0], a[2])) } catch (e: Stop) { } }
    val d = ObjectInputStream(BufferedInputStream(FileInputStream(ff), 1 shl 20)).use { it.readObject() } as FeatDump; val n = d.kp.size
    val f = List(n) { ScanMatch.Features(d.kp[it], d.des[it], d.wh[0], d.wh[1]).also { q -> if (d.wkp[it].isNotEmpty()) q.weak = ScanMatch.Features(d.wkp[it], d.wdes[it], d.wh[0], d.wh[1]) } }
    val box = Regex("\"center\":\\s*\\[([^\\]]*)\\],\\s*\"size\":\\s*([0-9.]+)").find(File(a[0], "scan.json").readText())!!.let { m -> m.groupValues[1].split(",").map { it.trim().toFloat() } + m.groupValues[2].toFloat() }; val c = floatArrayOf(box[0], box[1], box[2])
    val el = IntArray(n) { val p = d.pos[it]; val e = Math.toDegrees(Math.atan2((p[1] - c[1]).toDouble(), Math.hypot((p[0] - c[0]).toDouble(), (p[2] - c[2]).toDouble()))); if (e < 10) 0 else if (e < 27) 1 else if (e < 46) 2 else 3 }
    fun tiers(t: String, ps: List<ScanBA.Pair>) { val m = Array(4) { IntArray(4) }; val q = Array(4) { IntArray(4) }; for (p in ps) { val x = minOf(el[p.a], el[p.b]); val y = maxOf(el[p.a], el[p.b]); m[x][y] += p.m.size / 2; q[x][y]++ }
        println("$t 段の間の組（一致の数）：" + (0..3).joinToString(" | ") { x -> (x..3).joinToString(" ") { y -> "$x-$y ${q[x][y]}(${m[x][y]})" } }) }
    println("段の枚数 " + (0..3).map { t -> el.count { it == t } }); val t0 = System.nanoTime(); fun s() = "%.1f s".format((System.nanoTime() - t0) / 1e9)
    // 試験：途中（-Ds3d.jumpat 番目の写真）から ARCore の位置が -Ds3d.jump mm 跳んだことにする
    System.getProperty("s3d.jump")?.toFloat()?.let { j -> val at = System.getProperty("s3d.jumpat")?.toInt() ?: (n / 2); val back = System.getProperty("s3d.jumpback")?.toInt() ?: n; for (i in at until back) { d.pos[i][0] += j / 1000 * 0.8f; d.pos[i][2] += j / 1000 * 0.6f } }
    val fr = ScanMatch.matchFree(f, ScanBA.selectPairs(d.rot), 2)
    if (System.getProperty("s3d.cut") != "0") { val l = StringBuilder(); val tn = System.nanoTime(); run { val r0 = d.rot.map { it.copyOf() }; val p0 = d.pos.map { it.copyOf() }; val o = ScanNet.fix(f.map { it.kp }, fr, d.rot, d.pos, d.k, l); if (System.getProperty("s3d.adj") == "0") o else ScanNet.adjust(f.map { it.kp }, fr, r0, p0, o?.rot ?: r0, o?.pos ?: p0, d.k, l) ?: o }?.let { o -> for (i in 0 until n) { o.rot[i].copyInto(d.rot[i]); o.pos[i].copyInto(d.pos[i]) } }; print(l); println("網 %.2f s".format((System.nanoTime() - tn) / 1e9)) }
    val zr = List(n) { ScanMatch.zRange(d.rot[it], d.pos[it], c, box[3] * 1.3f) }; val sel = ScanBA.selectPairs(d.rot)
    val g = ScanMatch.match(f, sel, d.rot, d.pos, d.k, zr, 2) { _, _ -> }; println("照合 ${s()} 組 ${sel.size}"); tiers("狙い", g); tiers("自由", fr)
    val ba0 = ScanBA.run(f.map { it.kp }, g + fr, d.rot, d.pos, d.k); println("調整 ${s()}"); val ba1 = ScanJointBA.run(f, ba0, 2, fr); tiers("同時", ScanJointBA.lastPairs)
    print(ba1.log.lines().filter { it.startsWith("joint") }.joinToString("\n", postfix = "\n")); println("全部 ${s()} 比べた記述子 ${ScanJointBA.tries.get() / 1000000} M")
    val s1 = System.nanoTime()
    fun seen(b: ScanBA.Result) = d.names.indices.toList().parallelStream().map { i -> val r = readPx(File(a[0], d.names[i]), false); val (px, w, h) = halve(r.first, r.second, r.third); val s = w.toDouble() / ScanMatch.WORK_WIDTH
        val im = ScanRefine.undistortImg(px, w, h, b.fx * s, b.fy * s, (b.cx + 0.5) * s - 0.5, (b.cy + 0.5) * s - 0.5, b.k1, b.k2, w, h, Pose(b.rot[i], b.pos[i])); val co = im.k.centerOffset
        ScanRound.Seen(ScanLathe.view(im.rgb, w, h, w), ScanLathe.Cam(DoubleArray(12) { if (it < 9) b.rot[i][it].toDouble() else b.pos[i][it - 9].toDouble() }, im.k.fx.toDouble(), im.k.fy.toDouble(), im.k.cx - co.toDouble(), im.k.cy - co.toDouble())) }.collect(java.util.stream.Collectors.toList())
    var ba = ba1
    if (System.getProperty("s3d.fix") != null) repeat(System.getProperty("s3d.fix").toInt()) { val l = StringBuilder(); val sn = seen(ba); val fl = ScanFloor.estimate(ba.xyz, c, box[3], 0f)?.y ?: 0f; val bx = ScanOuter.find(ba.xyz, c, box[3], fl, sn, l); print(l); val t1 = System.nanoTime()
        val mv = sn.map { bx?.let { b -> ScanOuter.align(b, it) } }; println("箱への合わせ %.2f s 測れた ${mv.count { it != null }} 動き[mm] ".format((System.nanoTime() - t1) / 1e9) + mv.indices.filter { (mv[it]?.move ?: 0.0) > 0.002 }.joinToString(" ") { "${d.names[it].substring(7, 11)}:%.1f(%.2f→%.2f)".format(mv[it]!!.move * 1000, mv[it]!!.before, mv[it]!!.after) })
        val thr = System.getProperty("s3d.fixthr")?.toDouble() ?: 0.002; val off = mv.indices.filter { (mv[it]?.move ?: 0.0) > thr && mv[it]!!.after > mv[it]!!.before + 0.1 }.toSet(); println("直す写真 ${off.size}")
        val r1 = List(n) { i -> if (i in off) FloatArray(9) { mv[i]!!.p[it].toFloat() } else ba.rot[i] }; val p1 = List(n) { i -> if (i in off) FloatArray(3) { mv[i]!!.p[9 + it].toFloat() } else ba.pos[i] }
        val nb = ScanBA.Result(r1, p1, ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2, ba.reproj, ba.points, "", ba.xyz, ba.obs3d); val fr2 = fr.filter { it.a !in off && it.b !in off }
        ba = ScanJointBA.run(f, nb, 2, if (System.getProperty("s3d.keepfree") == "1") fr else fr2, tight = off); tiers("直した後", ScanJointBA.lastPairs); print(ba.log.lines().filter { it.startsWith("joint: obs") }.joinToString("\n", postfix = "\n")) }
    val ii = d.names.indexOfFirst { "0189" in it }; val ob = ba.obs3d[ii]; println("0189 観測 ${ob.size / 4}：" + (0 until ob.size / 4).groupBy { q -> val y = ob[q * 4 + 2]; if (Math.hypot((ob[q * 4 + 1] - c[0]).toDouble(), (ob[q * 4 + 3] - c[2]).toDouble()) < 0.12 && y > 0.01) "物" else if (Math.abs(y) < 0.012) "床" else "背景" }.map { it.key + it.value.size } + " 観測の少ない写真 " + ba.obs3d.indices.filter { ba.obs3d[it].size / 4 < 60 }.map { d.names[it].substring(7, 11) + ":" + ba.obs3d[it].size / 4 })
    println("0189 の組 " + ScanJointBA.lastPairs.filter { it.a == ii || it.b == ii }.sortedByDescending { it.m.size }.take(12).joinToString(" ") { d.names[if (it.a == ii) it.b else it.a].substring(7, 11) + ":" + it.m.size / 2 })
    println("補正 %.1f s".format((System.nanoTime() - s1) / 1e9))
    val log = StringBuilder(); val more = ScanJointBA.extend(f, ba, 2, log); print(log); val xyz = if (more == null) ba.xyz else ba.xyz + more.first; val o = File(a[2]); o.mkdirs()
    fun poses(fn: String, b: ScanBA.Result) = File(o, fn).printWriter().use { w -> for (i in 0 until n) w.println(d.names[i] + " " + b.rot[i].joinToString(" ") + " " + b.pos[i].joinToString(" ")); w.println("K ${b.fx} ${b.fy} ${b.cx} ${b.cy} ${b.k1} ${b.k2}") }
    poses("poses.txt", ba); poses("poses0.txt", ba0); File(o, "ba.bin").outputStream().use { w -> val bb = java.nio.ByteBuffer.allocate(xyz.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); xyz.forEach { bb.putFloat(it) }; w.write(bb.array()) }
    File(o, "floor.txt").writeText("${ScanFloor.estimate(xyz, c, box[3], 0f)?.y ?: 0f}")
}
private fun harness(a: Array<String>) = Class.forName("com.myfilmcamera.scan3d.HarnessKt").getMethod("main", Array<String>::class.java).let { m -> try { m.invoke(null, a) } catch (e: java.lang.reflect.InvocationTargetException) { throw e.targetException } }
