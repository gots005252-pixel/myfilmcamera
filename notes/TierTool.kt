package com.myfilmcamera.scan3d
import java.io.*
/** <Scan_dir> <feat.bin> <out>：三角点の階級の付け方を比べる */
object TierTool { private fun get(o: Any, f: String): Any = o.javaClass.getDeclaredField(f).let { it.isAccessible = true; it.get(o) }
    @JvmStatic fun main(a: Array<String>) { val o = ObjectInputStream(BufferedInputStream(FileInputStream(a[1]), 1 shl 20)).use { it.readObject() }
        @Suppress("UNCHECKED_CAST") fun fl(f: String) = get(o, f) as List<FloatArray>
        @Suppress("UNCHECKED_CAST") val names = get(o, "names") as List<String>; val kp = fl("kp"); val des = fl("des"); val wh = get(o, "wh") as IntArray; val rot = fl("rot"); val pos = fl("pos"); val k = get(o, "k") as DoubleArray; val n = kp.size
        val b = Regex("\"center\":\\s*\\[([^\\]]*)\\],\\s*\"size\":\\s*([0-9.]+)").find(File(a[0], "scan.json").readText())!!.let { m -> m.groupValues[1].split(",").map { it.trim().toFloat() } + m.groupValues[2].toFloat() }; val c = floatArrayOf(b[0], b[1], b[2])
        val f = List(n) { ScanMatch.Features(kp[it], des[it], wh[0], wh[1]) }; val fr = ScanMatch.matchFree(f, ScanBA.selectPairs(rot), 2); val kps = f.map { it.kp }; val o1 = ScanNet.fix(kps, fr, rot, pos, k, StringBuilder()); val o2 = ScanNet.adjust(kps, fr, rot, pos, o1?.rot ?: rot, o1?.pos ?: pos, k, StringBuilder()); val R = o2?.rot ?: rot; val P = o2?.pos ?: pos
        val g = ScanMatch.match(f, ScanBA.selectPairs(R), R, P, k, List(n) { ScanMatch.zRange(R[it], P[it], c, b[3] * 1.3f) }, 2) { _, _ -> }; val ba0 = ScanBA.run(kps, g + fr, R, P, k); ScanJointBA.MODE = "now"; ScanJointBA.run(f, ba0, 2, fr); val pr = ScanJointBA.lastPairs
        fun at(p: List<FloatArray>, r: List<FloatArray>) = ScanBA.Result(r, p, ba0.fx, ba0.fy, ba0.cx, ba0.cy, ba0.k1, ba0.k2, ba0.reproj, ba0.points, "", ba0.xyz, ba0.obs3d)
        val res = HashMap<String, ScanBA.Result>()
        for ((nm, mode, prior, init) in listOf(arrayOf<Any>("now", "now", 0.02, ba0), arrayOf<Any>("all", "all", 0.02, ba0), arrayOf<Any>("strict", "strict", 0.02, ba0), arrayOf<Any>("camnet", "now", 0.0002, at(P, R)), arrayOf<Any>("camarc", "now", 0.0002, at(pos, rot)), arrayOf<Any>("half0", "half0", 0.02, ba0), arrayOf<Any>("half1", "half1", 0.02, ba0))) { val d = File(a[2], nm as String); d.mkdirs()
            ScanJointBA.MODE = mode as String; ScanJointBA.PRIOR_M = prior as Double; ScanJointBA.DUMP = File(d, "pts.txt").path; val t = System.nanoTime(); val x = ScanJointBA.run(f, init as ScanBA.Result, 2, given = pr); res[nm] = x; println("%-7s %s  %.1f s".format(nm, ScanJointBA.STAT, (System.nanoTime() - t) / 1e9))
            File(d, "poses.txt").printWriter().use { w -> for (i in 0 until n) w.println(names[i] + " " + x.rot[i].joinToString(" ") + " " + x.pos[i].joinToString(" ")); w.println("K ${x.fx} ${x.fy} ${x.cx} ${x.cy} ${x.k1} ${x.k2}") }
            File(d, "ba.bin").outputStream().use { w -> val bb = java.nio.ByteBuffer.allocate(x.xyz.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); x.xyz.forEach { bb.putFloat(it) }; w.write(bb.array()) }; File(d, "floor.txt").writeText("${ScanFloor.estimate(x.xyz, c, b[3], 0f)?.y ?: 0f}") } } }
