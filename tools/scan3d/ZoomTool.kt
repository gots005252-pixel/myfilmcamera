package com.myfilmcamera.scan3d
import java.io.File
/** 信頼できない所の測り直し（ScanZoom）と貼り付けだけをやり直す：<Scan_dir> <poses.txt のある出力> <RefineTool の -Ds3d.zoomdump> <out.glb>。-Ds3d.width= で幅 */
fun main(a: Array<String>) {
    val d = java.io.ObjectInputStream(File(a[2]).inputStream().buffered()).use { it.readObject() as Array<*> }; val ps0 = d[0] as FloatArray
    val m = Mesh(ps0, FloatArray(ps0.size), d[2] as IntArray, FloatArray(ps0.size / 3) { 1f }, d[1] as IntArray); val pl = d[3] as IntArray?; val planes = (d[4] as Array<*>?)?.map { it as DoubleArray }
    val cards = (d[5] as Array<*>).map { val q = it as Array<*>; @Suppress("UNCHECKED_CAST") ScanCard.Card(q[0] as Array<DoubleArray>, q[1] as DoubleArray, 9, 1.0) }
    val L = File(a[1], "poses.txt").readLines().map { it.split(" ") }; val K = L.last().drop(1).map { it.toDouble() }; val ps = L.dropLast(1); val refW = System.getProperty("s3d.width").toInt()
    fun img(i: Int, ow: Int, half: Boolean): ScanRefine.Img { val (p, w, h) = readPx(File(a[0], ps[i][0]), half); val s = w / 1280.0; val l = ps[i]; return ScanRefine.undistortImg(p, w, h, K[0] * s, K[1] * s, (K[2] + .5) * s - .5, (K[3] + .5) * s - .5, K[4], K[5], ow, ow * h / w, Pose(FloatArray(9) { l[1 + it].toFloat() }, FloatArray(3) { l[10 + it].toFloat() })) }
    val imgs = ps.indices.map { img(it, refW, true) }; val log = StringBuilder(); val r = ScanZoom.run(m, pl, planes, cards, imgs, { img(it, 1920, false) }, 2, log); print(log)
    val m0 = r?.first ?: m; val p0 = if (r == null) pl else r.second; val (fm, fp) = if (cards.isEmpty()) Pair(m0, p0) else ScanCard.attach(m0, p0, cards, log)
    val signs = ScanSign.compose(cards, fm, imgs, 1920, { img(it, 1920, false) }, 2, log); print(log.toString().substringAfter("板を足した"))
    val tx = ScanTexture.run(fm, imgs + signs.map { it.lo }, 1920f / refW, { if (it < imgs.size) img(it, 1920, false) else signs[it - imgs.size].hi() }, fp, if (cards.isEmpty()) Int.MAX_VALUE else m0.triangleCount, signs); println(tx.log); File(a[3]).outputStream().use { ScanExport.writeTexturedGlb(tx, floatArrayOf(0f, 0f, 0f), it) }
}
