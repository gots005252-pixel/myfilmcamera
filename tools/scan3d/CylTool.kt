package com.myfilmcamera.scan3d
import java.io.File
/** 軸線・円柱（ScanCylinder）だけを試す：<Scan_dir> <Harness の出力（poses.txt・floor.txt）> [表示する数]。-Ds3d.half=0/1 で写真を半分に */
fun main(a: Array<String>) {
    val box = Regex("\"center\":\\s*\\[([^\\]]*)\\],\\s*\"size\":\\s*([0-9.]+)").find(File(a[0], "scan.json").readText())!!.let { m -> m.groupValues[1].split(",").map { it.trim().toDouble() } + m.groupValues[2].toDouble() }
    val L = File(a[1], "poses.txt").readLines(); val k = L.last().split(" ").drop(1).map { it.toDouble() }; val h = System.getProperty("s3d.half")?.toInt(); val ls = L.dropLast(1).filterIndexed { i, _ -> h == null || i % 2 == h }
    val seen = ls.parallelStream().map { l -> val f = l.split(" "); val r = readPx(File(a[0], f[0]), false); val (px, w, h1) = halve(r.first, r.second, r.third); val s = w.toDouble() / ScanMatch.WORK_WIDTH
        val im = ScanRefine.undistortImg(px, w, h1, k[0] * s, k[1] * s, (k[2] + 0.5) * s - 0.5, (k[3] + 0.5) * s - 0.5, k[4], k[5], w, h1, Pose(FloatArray(9) { f[1 + it].toFloat() }, FloatArray(3) { f[10 + it].toFloat() })); val c = im.k.centerOffset
        ScanRound.Seen(ScanLathe.view(im.rgb, w, h1, w), ScanLathe.Cam(DoubleArray(12) { f[1 + it].toDouble() }, im.k.fx.toDouble(), im.k.fy.toDouble(), im.k.cx - c.toDouble(), im.k.cy - c.toDouble())) }.collect(java.util.stream.Collectors.toList())
    ScanCylinder.SHOW = a.getOrNull(2)?.toInt() ?: 6; val log = StringBuilder(); ScanCylinder.find(seen, DoubleArray(3) { box[it] }, box[3], File(a[1], "floor.txt").readText().trim().toDouble(), 2, log); print(log)
}
