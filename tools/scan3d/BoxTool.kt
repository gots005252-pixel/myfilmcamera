package com.myfilmcamera.scan3d
import java.io.File
/** 外形（ScanOuter）→ 部品 → 貼り付けだけ：<Scan_dir> <Harness の出力（ba.bin・poses.txt・floor.txt）> <out.glb>。-Ds3d.veil=0 -Ds3d.card=0 で速い */
fun main(a: Array<String>) {
    val box = Regex("\"center\":\\s*\\[([^\\]]*)\\],\\s*\"size\":\\s*([0-9.]+)").find(File(a[0], "scan.json").readText())!!.let { m -> m.groupValues[1].split(",").map { it.trim().toFloat() } + m.groupValues[2].toFloat() }; val cen = floatArrayOf(box[0], box[1], box[2])
    val L = File(a[1], "poses.txt").readLines(); val k = L.last().split(" ").drop(1).map { it.toDouble() }; val ph = L.dropLast(1).map { it.split(" ") }; val pose = ph.map { f -> Pose(FloatArray(9) { f[1 + it].toFloat() }, FloatArray(3) { f[10 + it].toFloat() }) }
    val bb = java.nio.ByteBuffer.wrap(File(a[1], "ba.bin").readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer(); val xyz = FloatArray(bb.remaining()); bb.get(xyz)
    fun load(i: Int, half: Boolean, ow: Int = 0): ScanRefine.Img { var r = readPx(File(a[0], ph[i][0]), false); if (half) r = halve(r.first, r.second, r.third); val (px, w, h) = r; val s = w.toDouble() / ScanMatch.WORK_WIDTH; val o = if (ow == 0) w else ow
        return ScanRefine.undistortImg(px, w, h, k[0] * s, k[1] * s, (k[2] + 0.5) * s - 0.5, (k[3] + 0.5) * s - 0.5, k[4], k[5], o, Math.round(o.toFloat() * h / w), pose[i]) }
    val both = ph.indices.toList().parallelStream().map { i -> val im = load(i, true); val c = im.k.centerOffset.toDouble(); load(i, true, 552) to ScanRound.Seen(ScanLathe.view(im.rgb, im.w, im.h, im.w), ScanLathe.Cam(DoubleArray(12) { ph[i][1 + it].toDouble() }, im.k.fx.toDouble(), im.k.fy.toDouble(), im.k.cx - c, im.k.cy - c)) }.collect(java.util.stream.Collectors.toList())
    val log = StringBuilder(); val b = ScanOuter.find(xyz, cen, box[3], File(a[1], "floor.txt").readText().trim().toFloat(), both.map { it.second }, log); print(log); if (b == null) return
    val r = ScanRefine.runBox(ScanBox.of(b), both.map { it.second }, both.map { it.first }, cen, box[3], 1920f / 552, { load(it, false) }, { load(it, true) }, 2, { _, _, _ -> }); print(r.log)
    File(a[2]).outputStream().use { ScanExport.writeTexturedGlb(r.textured!!, floatArrayOf(0f, 0f, 0f), it) }
}
