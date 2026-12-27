package com.myfilmcamera.scan3d
import java.io.*
/** <Scan_dir> <feat.bin> <out> 設定…（名前:種:B を省く:joint の三角:余裕） */
object TriTool { private fun get(o: Any, f: String): Any = o.javaClass.getDeclaredField(f).let { it.isAccessible = true; it.get(o) }
    @JvmStatic fun main(a: Array<String>) { val o = ObjectInputStream(BufferedInputStream(FileInputStream(a[1]), 1 shl 20)).use { it.readObject() }
        @Suppress("UNCHECKED_CAST") fun fl(f: String) = get(o, f) as List<FloatArray>
        @Suppress("UNCHECKED_CAST") val names = get(o, "names") as List<String>; val kp = fl("kp"); val des = fl("des"); val wh = get(o, "wh") as IntArray; val rot = fl("rot"); val pos = fl("pos"); val k = get(o, "k") as DoubleArray; val n = kp.size
        val b = Regex("\"center\":\\s*\\[([^\\]]*)\\],\\s*\"size\":\\s*([0-9.]+)").find(File(a[0], "scan.json").readText())!!.let { m -> m.groupValues[1].split(",").map { it.trim().toFloat() } + m.groupValues[2].toFloat() }; val c = floatArrayOf(b[0], b[1], b[2])
        val f = List(n) { ScanMatch.Features(kp[it], des[it], wh[0], wh[1]) }; val kps = f.map { it.kp }
        for (cfg in a.drop(3)) { val (nm, seed, skip, tri, zz) = cfg.split(":"); var t = System.nanoTime(); fun lap(): Double { val q = System.nanoTime(); return ((q - t) / 1e9).also { t = q } }
            ScanJointBA.TRI = tri == "1"; ScanJointBA.TRI_Z = zz.toFloat(); ScanMatch.stat.fill(0); ScanJointBA.tries.set(0); ScanMatch.cmp.set(0); ScanMatch.SEED = seed.toInt()
            val sel = ScanBA.selectPairs(rot); val fr = if (seed == "0") ScanMatch.matchFree(f, sel, 2) else ScanMatch.matchTri(f, sel, 2); val t1 = lap()
            val o1 = ScanNet.fix(kps, fr, rot, pos, k, StringBuilder()); val o2 = ScanNet.adjust(kps, fr, rot, pos, o1?.rot ?: rot, o1?.pos ?: pos, k, StringBuilder()); val R = o2?.rot ?: rot; val P = o2?.pos ?: pos; val t2 = lap()
            val done = if (skip == "1") fr.map { it.a to it.b }.toSet() else emptySet()
            val g = ScanMatch.match(f, sel.filter { it !in done }, R, P, k, List(n) { ScanMatch.zRange(R[it], P[it], c, b[3] * 1.3f) }, 2) { _, _ -> }; val t3 = lap()
            val ba0 = ScanBA.run(kps, g + fr, R, P, k); val t4 = lap(); val x = ScanJointBA.run(f, ba0, 2, fr); val t5 = lap()
            if (ScanJointBA.REF.isEmpty()) { ScanJointBA.REF = ScanJointBA.ALL.filter { it.size >= 10 }.filterIndexed { i, _ -> i % 5 == 0 }; println("検査の点 ${ScanJointBA.REF.size}") }
            val y = if (nm == "base") ScanJointBA.run(f, ba0, 2, given = ScanJointBA.lastPairs) else x
            println("%-8s 照合1 %.1f s（組 %d 点 %d 全探索 %d 三角 %d 線 %d） 網 %.1f 照合2 %.1f s（組 %d） BA %.1f 同時 %.1f s（比べた %d 万、追跡 %d 3枚以上 %d） 合計 %.1f s｜%s".format(nm, t1, fr.size, fr.sumOf { it.m.size / 2 }, ScanMatch.stat[0], ScanMatch.stat[1], ScanMatch.stat[2], t2, t3, g.size, t4, t5, ScanJointBA.tries.get() / 10000, ScanJointBA.ALL.size, ScanJointBA.ALL.count { it.size >= 6 }, t1 + t2 + t3 + t4 + t5, ScanJointBA.check(f, y)))
            val d = File(a[2], nm); d.mkdirs(); File(d, "poses.txt").printWriter().use { w -> for (i in 0 until n) w.println(names[i] + " " + y.rot[i].joinToString(" ") + " " + y.pos[i].joinToString(" ")); w.println("K ${y.fx} ${y.fy} ${y.cx} ${y.cy} ${y.k1} ${y.k2}") }
            File(d, "ba.bin").outputStream().use { w -> val bb = java.nio.ByteBuffer.allocate(y.xyz.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); y.xyz.forEach { bb.putFloat(it) }; w.write(bb.array()) }; File(d, "floor.txt").writeText("${ScanFloor.estimate(y.xyz, c, b[3], 0f)?.y ?: 0f}") } } }
