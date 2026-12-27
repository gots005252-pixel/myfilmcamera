package com.myfilmcamera.scan3d
import java.io.File
/** 姿勢の調整を飛ばして形から作り直す：<Scan_dir> <Harness の出力（poses.txt・ba.bin・obs.txt・floor.txt）> <out.glb>。-Ds3d.width= で幅 */
fun main(a: Array<String>) {
    ScanZoomDump = { f, m, p, pl, c -> java.io.ObjectOutputStream(File(f).outputStream().buffered()).use { o -> o.writeObject(arrayOf(m.positions, m.indices, m.colors, p, pl?.toTypedArray(), c.map { arrayOf(it.p, it.n) }.toTypedArray())) } }
    val js = File(a[0], "scan.json").readText(); val b = nums(Regex("\"box\":\\s*\\{[^}]*\\}").find(js)!!.value); val L = File(a[1], "poses.txt").readLines().map { it.split(" ") }; val K = L.last().drop(1).map { it.toDouble() }; val ps = L.dropLast(1)
    val pose = ps.map { l -> Pose(FloatArray(9) { l[1 + it].toFloat() }, FloatArray(3) { l[10 + it].toFloat() }) }; val fl = File(a[1], "floor.txt").readText().trim().toFloat(); val refW = System.getProperty("s3d.width").toInt()
    fun img(i: Int, ow: Int, half: Boolean): ScanRefine.Img { val (p, w, h) = readPx(File(a[0], ps[i][0]), half); val s = w / 1280.0; return ScanRefine.undistortImg(p, w, h, K[0] * s, K[1] * s, (K[2] + .5) * s - .5, (K[3] + .5) * s - .5, K[4], K[5], ow, ow * h / w, pose[i]) }
    val imgs = ps.indices.map { img(it, refW, true) }; val bb = java.nio.ByteBuffer.wrap(File(a[1], "ba.bin").readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN); val xyz = FloatArray(bb.remaining() / 4) { bb.getFloat() }
    val obs = Array(ps.size) { ArrayList<Float>() }; File(a[1], "obs.txt").forEachLine { l -> val q = l.split(" "); obs[q[0].toInt()].apply { add(0f); add(q[3].toFloat()); add(q[4].toFloat()); add(q[5].toFloat()) } }
    val (c0, s0) = ScanFloor.grownBox(floatArrayOf(b[0], b[1], b[2]), b[3], fl, ScanFinish.FLOOR_MARGIN_M); val sh = ScanPrior.fit(xyz, c0, s0, fl); val (c, s) = sh?.grow(c0, s0) ?: (c0 to s0); val hi: (Int) -> ScanRefine.Img? = { img(it, 1920, false) }
    val r = ScanRefine.run(imgs, c, s, fl, ScanRefine.Options(prior = sh, threads = 2, capPoints = ScanCap.baPoints(obs.map { it.toFloatArray() }, pose.map { it.t }), viewPoints = obs.map { o -> FloatArray(o.size / 4 * 3) { o[it / 3 * 4 + 1 + it % 3] } }, focus = floatArrayOf(b[0], b[1], b[2]), focusSize = b[3]), 1920f / refW, hi, emptyList(), { _, _, _ -> }, hi, { img(it, 960, true) }, { img(it, 960, true) })
    print(r.log); File(a[2]).outputStream().use { ScanExport.writeTexturedGlb(r.textured!!, floatArrayOf(0f, 0f, 0f), it) }
}
