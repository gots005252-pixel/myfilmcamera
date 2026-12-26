package com.myfilmcamera.scan3d
import java.io.*
/** <Scan_dir> <poses のフォルダ> <out> <幅> <段数> <半径> */
object DepthTool { @JvmStatic fun main(a: Array<String>) {
    val L = File(a[1], "poses.txt").readLines(); val k = L.last().split(" ").drop(1).map { it.toDouble() }; val ow = a[3].toInt()
    val b = Regex("\"center\":\\s*\\[([^\\]]*)\\],\\s*\"size\":\\s*([0-9.]+)").find(File(a[0], "scan.json").readText())!!.let { m -> m.groupValues[1].split(",").map { it.trim().toFloat() } + m.groupValues[2].toFloat() }; val c = floatArrayOf(b[0], b[1], b[2])
    // a[6]：アプリの画像のフォルダ、a[7]：spec（白飛びを外す）/ nospec / orig（元の画像に大きい箱）
    val bx = a.getOrNull(6)?.let { File(it, "box.txt").readText().split(" ").map { v -> v.toFloat() } }; if (bx != null) { for (q in 0..2) c[q] = bx[q] }; val bs = bx?.get(3) ?: b[3]
    val base = L.dropLast(1).toList().parallelStream().map { l -> val f = l.split(" "); val p = javax.imageio.ImageIO.read(File(a[0], f[0])); val w = p.width; val h = p.height; val px = p.getRGB(0, 0, w, h, null, 0, w); val s = w.toDouble() / 1280.0
        ScanRefine.undistortImg(px, w, h, k[0] * s, k[1] * s, (k[2] + 0.5) * s - 0.5, (k[3] + 0.5) * s - 0.5, k[4], k[5], ow, Math.round(ow.toFloat() * h / w), Pose(FloatArray(9) { f[1 + it].toFloat() }, FloatArray(3) { f[10 + it].toFloat() })) }.collect(java.util.stream.Collectors.toList())
    val imgs = if (a.getOrNull(7) == null || a[7] == "orig") base else DataInputStream(BufferedInputStream(FileInputStream(a[6] + "/rgb.bin"), 1 shl 20)).use { d -> base.map { m -> val rgb = IntArray(m.w * m.h) { d.readInt() }; val g = FloatArray(m.w * m.h) { d.readFloat() }; ScanRefine.Img(m.w, m.h, g, if (a[7] == "spec") rgb else IntArray(rgb.size), m.k, m.pose) } }
    println("白飛びの画素 %.1f%%".format(100.0 * imgs.sumOf { it.spec.count { v -> v } } / imgs.sumOf { it.w * it.h }))
    val o = ScanRefine.Options(planes = a[4].toInt(), radius = a[5].toInt()); val nb = ScanRefine.neighbors(imgs, 4); val t0 = System.nanoTime()
    val raw = imgs.indices.toList().parallelStream().map { i -> if (nb[i].size < 2) FloatArray(imgs[i].w * imgs[i].h) else { val (l, h) = ScanRefine.depthRange(imgs[i], c, bs); ScanRefine.depthMap(imgs[i], nb[i].map { imgs[it] }, l, h, o, c, bs).first } }.collect(java.util.stream.Collectors.toList())
    val (fin, kept) = ScanRefine.consistency(imgs, raw, nb, o); println("%d 段 幅 %d 半径 %d：%.0f s 一致 %.2f".format(o.planes, ow, o.radius, (System.nanoTime() - t0) / 1e9, kept)); File(a[2]).mkdirs()
    fun w(n: String, l: List<FloatArray>) = DataOutputStream(BufferedOutputStream(FileOutputStream(a[2] + "/" + n), 1 shl 20)).use { q -> for (x in l) for (v in x) q.writeFloat(v) }
    w("raw.bin", raw); w("fin.bin", fin)
    File(a[2], "cam.txt").printWriter().use { q -> for (im in imgs) q.println("${im.w} ${im.h} ${im.k.fx} ${im.k.fy} ${im.k.cx - im.k.centerOffset} ${im.k.cy - im.k.centerOffset} " + im.pose.r.joinToString(" ") + " " + im.pose.t.joinToString(" ")) }; File(a[2], "nb.txt").printWriter().use { q -> for (x in nb) q.println(x.joinToString(" ")) } } }
