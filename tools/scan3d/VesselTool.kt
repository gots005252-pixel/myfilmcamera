package com.myfilmcamera.scan3d
import java.io.File
/** 花・木の入った器（ScanLathe.vessel）だけを試す：<Scan_dir> <Harness の出力（poses.txt・floor.txt）> [出力 glb] */
fun main(a: Array<String>) {
    val box = Regex("\"center\":\\s*\\[([^\\]]*)\\],\\s*\"size\":\\s*([0-9.]+)").find(File(a[0], "scan.json").readText())!!.let { m -> m.groupValues[1].split(",").map { it.trim().toFloat() } + m.groupValues[2].toFloat() }
    val L = File(a[1], "poses.txt").readLines(); val k = L.last().split(" ").drop(1).map { it.toDouble() }; val poses = ArrayList<Pose>(); var intr = DoubleArray(4)
    val views = L.dropLast(1).map { l -> val f = l.split(" "); val r = readPx(File(a[0], f[0]), false); val (px, w, h) = halve(r.first, r.second, r.third); val s = w.toDouble() / ScanMatch.WORK_WIDTH; val p = Pose(FloatArray(9) { f[1 + it].toFloat() }, FloatArray(3) { f[10 + it].toFloat() })
        val im = ScanImg.undistortImg(px, w, h, k[0] * s, k[1] * s, (k[2] + 0.5) * s - 0.5, (k[3] + 0.5) * s - 0.5, k[4], k[5], w, h, p); val c = im.k.centerOffset.toDouble(); val v = min(w, ScanLathe.WIDTH); val q = v.toDouble() / w; poses += p
        intr = doubleArrayOf(im.k.fx * q, im.k.fy * q, (im.k.cx - c + 0.5) * q - 0.5, (im.k.cy - c + 0.5) * q - 0.5); ScanLathe.view(im.rgb, w, h, v) }
    val log = StringBuilder(); val t = System.nanoTime(); val r = ScanLathe.vessel(views, poses, intr, floatArrayOf(box[0], box[1], box[2]), box[3], File(a[1], "floor.txt").readText().trim().split(Regex("\\s+"))[0].toFloat(), 2, log); println("$log${if (r == null) "器なし" else "器あり"} %.1f s".format((System.nanoTime() - t) / 1e9))
    if (r != null && a.size > 2) File(a[2]).outputStream().use { ScanExport.writeGlb(r.mesh, floatArrayOf(0f, 0f, 0f), it) }
}
private fun min(a: Int, b: Int) = kotlin.math.min(a, b)
