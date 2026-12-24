package com.myfilmcamera.scan3d
import java.io.File
/** 板（貼り紙）だけを探す：<Scan_dir> <Harness の出力>。-Ds3d.quads=<file> で写真ごとの四角形を書く */
fun main(a: Array<String>) {
    val js = File(a[0], "scan.json").readText(); val b = nums(Regex("\"box\":\\s*\\{[^}]*\\}").find(js)!!.value); val L = File(a[1], "poses.txt").readLines().map { it.split(" ") }; val K = L.last().drop(1).map { it.toDouble() }; val t0 = System.nanoTime()
    val q = L.dropLast(1).map { l -> val (p, w, h) = readPx(File(a[0], l[0]), true); val s = w / 1280.0; ScanCard.detect(ScanRefine.undistortImg(p, w, h, K[0] * s, K[1] * s, (K[2] + .5) * s - .5, (K[3] + .5) * s - .5, K[4], K[5], ScanCard.WIDTH, ScanCard.WIDTH * h / w, Pose(FloatArray(9) { l[1 + it].toFloat() }, FloatArray(3) { l[10 + it].toFloat() }))) }
    System.getProperty("s3d.quads")?.let { f -> File(f).printWriter().use { w -> q.forEachIndexed { i, x -> for (c in x.list) w.println(L[i][0] + " " + c.joinToString(" ") { "%.1f".format(it) }) } } }
    val lg = StringBuilder(); ScanCard.find(q, floatArrayOf(b[0], b[1], b[2]), b[3], File(a[1], "floor.txt").readText().trim().toFloat(), lg); print(lg); println("%.1f s".format((System.nanoTime() - t0) / 1e9))
}
