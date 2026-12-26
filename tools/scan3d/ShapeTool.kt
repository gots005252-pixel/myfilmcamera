package com.myfilmcamera.scan3d
import java.io.*
import java.nio.*
/** 素の形（Harness の model.glb・poses.txt）から後（減らす→平面→凹凸→拡大→円柱→網→貼る）だけをやり直す：<Scan_dir> <出力のあるフォルダ> <out.glb> [削減 数/許容mm/上限] [円柱 "x,y,z,dx,dy,dz,半径,長さ(mm)"…] */
object ShapeTool { @JvmStatic fun main(a: Array<String>) {
    val b = ByteBuffer.wrap(File(a[1], "model.glb").readBytes()).order(ByteOrder.LITTLE_ENDIAN); val js = b.getInt(12); val js0 = String(b.array(), 20, js)
    val nv = Regex("\"count\":(\\d+)").find(js0)!!.groupValues[1].toInt(); val ni = Regex("\"count\":(\\d+)").findAll(js0).last().groupValues[1].toInt(); b.position(28 + js)
    val pos = FloatArray(nv * 3) { b.getFloat() }; val nr = FloatArray(nv * 3) { b.getFloat() }; b.position(b.position() + nv * 12); val m = Mesh(pos, nr, IntArray(nv), FloatArray(nv) { 1f }, IntArray(ni) { b.getInt() })
    val L = File(a[1], "poses.txt").readLines(); val k = L.last().split(" ").drop(1).map { it.toDouble() }
    val ph = L.dropLast(1).map { l -> val f = l.split(" "); f[0] to Pose(FloatArray(9) { f[1 + it].toFloat() }, FloatArray(3) { f[10 + it].toFloat() }) }
    fun img(i: Int, ow: Int): ScanRefine.Img { val p = javax.imageio.ImageIO.read(File(a[0], ph[i].first)); val w = p.width; val h = p.height; val px = p.getRGB(0, 0, w, h, null, 0, w); val s = w.toDouble() / 1280.0
        return ScanRefine.undistortImg(px, w, h, k[0] * s, k[1] * s, (k[2] + 0.5) * s - 0.5, (k[3] + 0.5) * s - 0.5, k[4], k[5], ow, ow * h / w, ph[i].second) }
    val imgs = ph.indices.map { img(it, 552) }; ScanRefine.recolor(m, imgs, 2); var t0 = System.nanoTime(); fun lap(s: String) { val t = System.nanoTime(); println("%s %.1f s".format(s, (t - t0) / 1e9)); t0 = t }
    val o = (a.getOrNull(3) ?: "9000/2/30000").split("/").map { it.toDouble() }; val s = ScanSimplify.run(m, o[0].toInt(), o[1] / 1000, o[2].toInt()); lap("simplify ${m.triangleCount} -> ${s.triangleCount}")
    File(a[2] + ".simp.glb").outputStream().use { ScanExport.writeGlb(s, floatArrayOf(0f, 0f, 0f), it) }; if (a.getOrNull(4) == "stop") return
    val cy = a.drop(4).map { c -> val v = c.split(",").map { it.toDouble() }; ScanCylinder.Cyl(DoubleArray(3) { v[it] / 1000 }, DoubleArray(3) { v[3 + it] }, v[6] / 1000, -v[7] / 2000, v[7] / 2000, 20, 180.0, 2.0, 0, 1.0, 0.0, 1.0, false, true) }
    val r = ScanRefine.shapeAndPaint(s, imgs, 1920f / 552, { img(it, 1920) }, { img(it, 1920) }, null, { img(it, 960) }, cyls = cy) { lap(it) }
    print(r.second); File(a[2]).outputStream().use { ScanExport.writeTexturedGlb(r.first, floatArrayOf(0f, 0f, 0f), it) }
} }
