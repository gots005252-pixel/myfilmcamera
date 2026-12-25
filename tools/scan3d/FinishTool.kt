package com.myfilmcamera.scan3d
import java.io.*
/** 仕上げの最後（減らし→平面→直方体→凹凸→貼り付け）だけをやり直す（約 1 分）：<Scan_dir> <Harness の出力（field.bin は -Ds3d.dumpfield、poses.txt）> <out.glb>。-Ds3d.box=0 で直方体への置き換えなし */
fun main(a: Array<String>) {
    val inp = DataInputStream(File(a[1], "field.bin").inputStream().buffered()); val voxel = inp.readFloat(); val floorY = inp.readFloat()
    val lo = IntArray(3) { inp.readInt() }; val n = IntArray(3) { inp.readInt() }; val fe = FloatArray(n[0] * n[1] * n[2]) { inp.readFloat() }
    val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = voxel, voxelMaxM = voxel, depthMaxM = 3f, maxVoxels = 8_000_000), floatArrayOf(0f, 0f, 0f), 0.3f)
    ScanRefine.writeField(t, fe, lo, n, System.getProperty("s3d.fsig")?.toFloat() ?: ScanRefine.FIELD_SIGMA_VOX)
    val m = ScanFloor.cut(SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT), floorY - 0.001f); ScanRefine.smoothMesh(m)
    val L = File(a[1], "poses.txt").readLines(); val k = L.last().split(" ").drop(1).map { it.toDouble() }
    val ph = L.dropLast(1).map { l -> val f = l.split(" "); f[0] to Pose(FloatArray(9) { f[1 + it].toFloat() }, FloatArray(3) { f[10 + it].toFloat() }) }
    fun img(i: Int, ow: Int): ScanRefine.Img { val b = javax.imageio.ImageIO.read(File(a[0], ph[i].first)); val w = b.width; val h = b.height; val px = b.getRGB(0, 0, w, h, null, 0, w); val s = w.toDouble() / ScanMatch.WORK_WIDTH
        return ScanRefine.undistortImg(px, w, h, k[0] * s, k[1] * s, (k[2] + 0.5) * s - 0.5, (k[3] + 0.5) * s - 0.5, k[4], k[5], ow, ow * h / w, ph[i].second) }
    val imgs = ph.indices.map { img(it, 576) }; ScanRefine.recolor(m, imgs, 2)
    val r = ScanRefine.shapeAndPaint(ScanSimplify.run(m), imgs, 1920f / 576, { img(it, 1920) }, { img(it, 1920) }, null, { img(it, 960) }) { print(it + "\n") }
    print(r.second); r.first.also { print(it.log) }
    File(a[2]).outputStream().use { ScanExport.writeTexturedGlb(r.first, floatArrayOf(0f, 0f, 0f), it) }
}
