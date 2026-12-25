package com.myfilmcamera.scan3d
import java.io.File
/** 透ける層（ScanVeil）だけを試す：<Scan_dir> <poses.txt のある所> <box.txt：軸 3×3・中心・寸法 [m]> <出力の頭>。層ごとに <頭>_<面>.png（手前・奥の絵）と GLB */
fun main(a: Array<String>) {
    val L = File(a[1], "poses.txt").readLines(); val k = L.last().split(" ").drop(1).map { it.toDouble() }; val b = File(a[2]).readText().trim().split(Regex("\\s+")).map { it.toDouble() }
    val ph = L.dropLast(1).map { l -> val f = l.split(" "); f[0] to Pose(FloatArray(9) { f[1 + it].toFloat() }, FloatArray(3) { f[10 + it].toFloat() }) }; val W = System.getProperty("s3d.hi")?.toInt() ?: 1920
    fun img(i: Int): ScanRefine.Img { val q = javax.imageio.ImageIO.read(File(a[0], ph[i].first)); val w = q.width; val h = q.height; val s = w / 1280.0
        return ScanRefine.undistortImg(q.getRGB(0, 0, w, h, null, 0, w), w, h, k[0] * s, k[1] * s, (k[2] + 0.5) * s - 0.5, (k[3] + 0.5) * s - 0.5, k[4], k[5], W, W * h / w, ph[i].second) }
    val v = FloatArray(24); for (i in 0..7) for (c in 0..2) { var x = b[9 + c]; for (q in 0..2) x += ((i shr q and 1) - 0.5) * b[12 + q] * b[3 * q + c]; v[i * 3 + c] = x.toFloat() }
    val f = intArrayOf(0,2,1, 1,2,3, 4,5,6, 5,7,6, 0,1,4, 1,5,4, 2,6,3, 3,6,7, 0,4,2, 2,4,6, 1,3,5, 3,7,5); val pl = IntArray(12) { it / 2 }
    val planes = listOf(2 to -1, 2 to 1, 1 to -1, 1 to 1, 0 to -1, 0 to 1).map { (q, s) -> val n = DoubleArray(3) { s * b[3 * q + it] }; doubleArrayOf(n[0], n[1], n[2], -(0..2).sumOf { n[it] * b[9 + it] } - b[12 + q] / 2) }
    val m = Mesh(v, FloatArray(24), IntArray(8) { 0x808080 }, FloatArray(8), f); val log = StringBuilder(); val t0 = System.nanoTime()
    val box = System.getProperty("s3d.dirs") != "1"; val r = ScanVeil.run(m, pl, ScanVeil.frames(m, planes, box), ph.map { it.second }, { img(it) }, 2, log); println("$log %.1f s".format((System.nanoTime() - t0) / 1e9)); r ?: return
    for ((i, l) in r.layers.withIndex()) File("${a[3]}_$i.png").writeBytes(ScanTexture.encodePng(l.tex, l.w, l.h, true))
    val e = ScanTexture.Result(r.mesh.positions, r.mesh.normals, FloatArray(r.mesh.vertexCount * 2), r.mesh.colors, r.mesh.indices, IntArray(2048 * 2048) { 0x808080 }, 2048, "").plus(r.layers); File("${a[3]}.glb").outputStream().use { ScanExport.writeTexturedGlb(e, floatArrayOf(0f, 0f, 0f), it) }
}
