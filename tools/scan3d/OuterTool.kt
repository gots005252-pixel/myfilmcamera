package com.myfilmcamera.scan3d
import java.io.File
/** 外形（ScanOuter）だけを試す：<Scan_dir> <Harness の出力（ba.bin・poses.txt・floor.txt。-Ds3d.baonly=1 でよい）>… */
fun main(a: Array<String>) {
    val box = Regex("\"center\":\\s*\\[([^\\]]*)\\],\\s*\"size\":\\s*([0-9.]+)").find(File(a[0], "scan.json").readText())!!.let { m -> m.groupValues[1].split(",").map { it.trim().toFloat() } + m.groupValues[2].toFloat() }
    for (d in a.drop(1)) { val L = File(d, "poses.txt").readLines(); val k = L.last().split(" ").drop(1).map { it.toDouble() }
        val bb = java.nio.ByteBuffer.wrap(File(d, "ba.bin").readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer(); val xyz = FloatArray(bb.remaining()); bb.get(xyz)
        val seen = L.dropLast(1).toList().parallelStream().map { l -> val f = l.split(" "); val r = readPx(File(a[0], f[0]), false); val (px, w, h) = halve(r.first, r.second, r.third); val s = w.toDouble() / ScanMatch.WORK_WIDTH
            val im = ScanRefine.undistortImg(px, w, h, k[0] * s, k[1] * s, (k[2] + 0.5) * s - 0.5, (k[3] + 0.5) * s - 0.5, k[4], k[5], w, h, Pose(FloatArray(9) { f[1 + it].toFloat() }, FloatArray(3) { f[10 + it].toFloat() }))
            val c = im.k.centerOffset; ScanRound.Seen(ScanLathe.view(im.rgb, w, h, w), ScanLathe.Cam(DoubleArray(12) { f[1 + it].toDouble() }, im.k.fx.toDouble(), im.k.fy.toDouble(), im.k.cx - c.toDouble(), im.k.cy - c.toDouble())) }.collect(java.util.stream.Collectors.toList())
        val log = StringBuilder(); val t = System.nanoTime(); val b = ScanOuter.find(xyz, floatArrayOf(box[0], box[1], box[2]), box[3], File(d, "floor.txt").readText().trim().toFloat(), seen, log)
        println("== $d %.1f s\n$log".format((System.nanoTime() - t) / 1e9)); b?.let { println("  丸み " + it.rad.joinToString(" / ") { r -> r.joinToString(",") { "%.1f".format(it * 1000) } } + " 軸 " + it.ax.joinToString(" ") { x -> x.joinToString(",") { "%.4f".format(it) } }) } }
}
